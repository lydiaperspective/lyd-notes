"""LYD Notes: SQLite-backed, account-scoped notes service."""
import hashlib
import hmac
import json
import os
import re
import secrets
import sqlite3
import time
import uuid
from contextlib import contextmanager
from http import HTTPStatus
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Lock
from urllib.parse import urlsplit

DB = Path(os.getenv("LYD_DB", "/data/notes.sqlite3"))
WEB = Path(__file__).parent / "webui"
REGISTRATION = os.getenv("LYD_ALLOW_REGISTRATION", "1") == "1"
SECURE_COOKIE = os.getenv("LYD_SECURE_COOKIE", "0") == "1"
TTL = 30 * 24 * 60 * 60
MAX_BODY = 2_000_000
AUTH_LOCK = Lock()
AUTH_ATTEMPTS = {}
USERNAME = re.compile(r"[A-Za-z0-9_.-]{3,40}\Z")


@contextmanager
def db():
    con = sqlite3.connect(DB, timeout=15)
    con.row_factory = sqlite3.Row
    con.execute("PRAGMA foreign_keys=ON")
    try:
        with con:
            yield con
    finally:
        con.close()


def init():
    DB.parent.mkdir(parents=True, exist_ok=True)
    with db() as con:
        con.execute("PRAGMA journal_mode=WAL")
        con.executescript("""
            CREATE TABLE IF NOT EXISTS users (
                id INTEGER PRIMARY KEY, username TEXT NOT NULL COLLATE NOCASE UNIQUE,
                salt TEXT NOT NULL, password_hash TEXT NOT NULL,
                role TEXT NOT NULL CHECK(role IN ('admin','user'))
            );
            CREATE TABLE IF NOT EXISTS sessions (
                token_hash TEXT PRIMARY KEY, user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                expires INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS notes (
                id TEXT PRIMARY KEY, user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                title TEXT NOT NULL, body TEXT NOT NULL, version INTEGER NOT NULL,
                created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS notes_owner ON notes(user_id, updated_at);
        """)


class ApiError(Exception):
    def __init__(self, status, message):
        self.status, self.message = status, message


def check(condition, status, message):
    if not condition:
        raise ApiError(status, message)


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def password_hash(password, salt):
    return hashlib.scrypt(password.encode(), salt=bytes.fromhex(salt), n=32768, r=8, p=1, maxmem=64*1024*1024).hex()


def credentials(data, creating):
    name, password = data.get("username"), data.get("password")
    check(isinstance(name, str) and USERNAME.fullmatch(name), 400,
          "Username must be 3–40 characters: letters, numbers, dots, underscores or hyphens.")
    check(isinstance(password, str) and len(password) <= 256, 400, "Invalid password.")
    if creating:
        check(len(password) >= 10, 400, "Use a password with at least 10 characters.")
    return name, password


def profile(user):
    return {"username": user["username"], "role": user["role"]}


def note_json(row):
    return {k: row[k] for k in ("id", "title", "body", "version", "created_at", "updated_at")}


def cookie(token="", expires=TTL):
    return f"lyd_session={token}; Path=/api; HttpOnly; SameSite=Strict; Max-Age={expires}" + ("; Secure" if SECURE_COOKIE else "")


class Handler(BaseHTTPRequestHandler):
    server_version = "LYDNotes/0.1"

    def setup(self):
        super().setup()
        self.connection.settimeout(20)

    def common(self, status, kind, body, extra=None):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")
        for key, value in (extra or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(body)

    def reply(self, status, data, extra=None):
        self.common(status, "application/json; charset=utf-8", json.dumps(data, ensure_ascii=False).encode(), extra)

    def payload(self):
        check(self.headers.get_content_type() == "application/json", 415, "Expected JSON.")
        try:
            length = int(self.headers.get("Content-Length", "0"))
            check(0 < length <= MAX_BODY, 413, "Invalid body size.")
            data = json.loads(self.rfile.read(length))
        except (ValueError, UnicodeDecodeError):
            raise ApiError(400, "Invalid JSON.")
        check(isinstance(data, dict), 400, "Expected JSON object.")
        return data

    def token(self):
        auth = self.headers.get("Authorization", "")
        if auth.startswith("Bearer "):
            return auth[7:]
        try:
            cookies = SimpleCookie(self.headers.get("Cookie", ""))
            return cookies["lyd_session"].value if "lyd_session" in cookies else ""
        except Exception:
            return ""

    def user(self, con):
        token = self.token()
        check(bool(token) and len(token) <= 256, 401, "Sign in required.")
        row = con.execute("""SELECT u.* FROM users u JOIN sessions s ON u.id=s.user_id
                          WHERE s.token_hash=? AND s.expires>?""", (digest(token), int(time.time()))).fetchone()
        check(row is not None, 401, "Session expired. Sign in again.")
        return row

    def auth_limit(self):
        now = time.monotonic()
        ip = self.client_address[0]
        with AUTH_LOCK:
            for key, (start, _) in list(AUTH_ATTEMPTS.items()):
                if now - start >= 60:
                    del AUTH_ATTEMPTS[key]
            start, count = AUTH_ATTEMPTS.get(ip, (now, 0))
            check(count < 15, 429, "Too many sign-in attempts. Try again in a minute.")
            AUTH_ATTEMPTS[ip] = (start, count + 1)

    def authenticate(self, path):
        self.auth_limit()
        creating = path != "/api/auth/login"
        name, password = credentials(self.payload(), creating)
        with db() as con:
            if creating:
                salt = secrets.token_hex(16)
                hashed = password_hash(password, salt)
                con.execute("BEGIN IMMEDIATE")
                exists = con.execute("SELECT 1 FROM users LIMIT 1").fetchone()
                if path == "/api/auth/setup":
                    check(not exists, 409, "An administrator already exists. Please sign in.")
                    role = "admin"
                else:
                    check(exists, 409, "Create the administrator first.")
                    check(REGISTRATION, 403, "Registration is disabled.")
                    role = "user"
                try:
                    con.execute("INSERT INTO users(username,salt,password_hash,role) VALUES(?,?,?,?)",
                                (name, salt, hashed, role))
                except sqlite3.IntegrityError:
                    raise ApiError(409, "Username is already taken.")
            user = con.execute("SELECT * FROM users WHERE username=?", (name,)).fetchone()
            if not creating:
                actual = password_hash(password, user["salt"] if user else "00"*16)
                check(user is not None and hmac.compare_digest(actual, user["password_hash"]), 401,
                      "Incorrect username or password.")
            token = secrets.token_urlsafe(32)
            now = int(time.time())
            con.execute("DELETE FROM sessions WHERE expires<=?", (now,))
            con.execute("INSERT INTO sessions VALUES(?,?,?)", (digest(token), user["id"], now+TTL))
            result = {"user": profile(user)}
        extra = {}
        if self.headers.get("X-Lyd-Client") == "android":
            result["token"] = token
        else:
            extra["Set-Cookie"] = cookie(token)
        self.reply(201 if creating else 200, result, extra)

    def route(self):
        path = urlsplit(self.path).path
        method = self.command
        if method == "GET" and path in ("/", "/webui/"):
            return self.common(302, "text/plain", b"", {"Location": "/webui"})
        if method == "GET" and path in ("/webui", "/webui/app.js", "/webui/style.css"):
            name, mime = {"/webui": ("index.html", "text/html; charset=utf-8"),
                          "/webui/app.js": ("app.js", "application/javascript; charset=utf-8"),
                          "/webui/style.css": ("style.css", "text/css; charset=utf-8")}[path]
            return self.common(200, mime, (WEB/name).read_bytes())
        if method == "GET" and path == "/api/status":
            with db() as con:
                initialized = bool(con.execute("SELECT 1 FROM users LIMIT 1").fetchone())
            return self.reply(200, {"service": "lyd-notes", "api_version": 1,
                                    "setup_required": not initialized, "registration_enabled": REGISTRATION})
        if method != "GET":
            check(self.headers.get("X-Lyd-Client") in ("android", "web"), 403, "Client header required.")
        if method == "POST" and path in ("/api/auth/setup", "/api/auth/register", "/api/auth/login"):
            return self.authenticate(path)
        with db() as con:
            user = self.user(con)
            owner = user["id"]
            if method == "GET" and path == "/api/me":
                result, status = {"user": profile(user)}, 200
            elif method == "POST" and path == "/api/auth/logout":
                con.execute("DELETE FROM sessions WHERE token_hash=?", (digest(self.token()),))
                result, status = {"ok": True}, 200
            elif method == "GET" and path == "/api/notes":
                rows = con.execute("SELECT * FROM notes WHERE user_id=? ORDER BY updated_at DESC,id", (owner,))
                result, status = {"notes": [note_json(row) for row in rows]}, 200
            elif method == "POST" and path == "/api/notes":
                title, body = self.note_fields(self.payload())
                now = int(time.time()*1000)
                id_ = str(uuid.uuid4())
                con.execute("INSERT INTO notes VALUES(?,?,?,?,?,?,?)", (id_, owner, title, body, 1, now, now))
                result, status = note_json(con.execute("SELECT * FROM notes WHERE id=?", (id_,)).fetchone()), 201
            elif method in ("PUT", "DELETE") and re.fullmatch(r"/api/notes/[a-f0-9-]{36}", path):
                id_ = path.rsplit("/", 1)[-1]
                data = self.payload()
                version = data.get("version")
                check(type(version) is int and version > 0, 400, "A valid note version is required.")
                con.execute("BEGIN IMMEDIATE")
                row = con.execute("SELECT * FROM notes WHERE id=? AND user_id=?", (id_, owner)).fetchone()
                check(row is not None, 404, "Note not found.")
                check(row["version"] == version, 409, "This note changed on another device. Copy your draft before refreshing.")
                if method == "DELETE":
                    con.execute("DELETE FROM notes WHERE id=? AND user_id=?", (id_, owner))
                    result = {"ok": True}
                else:
                    title, body = self.note_fields(data)
                    con.execute("UPDATE notes SET title=?,body=?,version=version+1,updated_at=? WHERE id=? AND user_id=?",
                                (title, body, int(time.time()*1000), id_, owner))
                    result = note_json(con.execute("SELECT * FROM notes WHERE id=?", (id_,)).fetchone())
                status = 200
            else:
                raise ApiError(404, "Not found.")
        self.reply(status, result, {"Set-Cookie": cookie(expires=0)} if path == "/api/auth/logout" else None)

    @staticmethod
    def note_fields(data):
        title, body = data.get("title", ""), data.get("body", "")
        check(isinstance(title, str) and len(title) <= 250, 400, "Title is too long.")
        check(isinstance(body, str) and len(body) <= 250_000, 400, "Note is too long.")
        return title, body

    def handle_request(self):
        try:
            self.route()
        except ApiError as error:
            self.reply(error.status, {"error": error.message})
        except (BrokenPipeError, ConnectionResetError, TimeoutError):
            pass
        except Exception as error:
            self.log_error("Internal error: %s", type(error).__name__)
            self.reply(500, {"error": "Server error. Please try again."})

    do_GET = do_POST = do_PUT = do_DELETE = handle_request


def main():
    os.umask(0o077)
    init()
    server = ThreadingHTTPServer(("0.0.0.0", int(os.getenv("LYD_PORT", "8080"))), Handler)
    print("LYD Notes is listening", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
