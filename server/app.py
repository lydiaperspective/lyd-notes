"""LYD Notes: SQLite-backed, account-scoped notes service."""
import base64
import binascii
import hashlib
import hmac
import json
import math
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
MAX_BACKUP = 32_000_000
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
            CREATE TABLE IF NOT EXISTS note_grants (
                session TEXT NOT NULL REFERENCES sessions(token_hash) ON DELETE CASCADE,
                note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
                expires INTEGER NOT NULL, PRIMARY KEY(session,note_id)
            );
            CREATE TABLE IF NOT EXISTS note_devices (
                session TEXT NOT NULL REFERENCES sessions(token_hash) ON DELETE CASCADE,
                note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
                secret_hash TEXT NOT NULL, PRIMARY KEY(session,note_id)
            );
            CREATE TABLE IF NOT EXISTS photos (
                id TEXT PRIMARY KEY, user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                data BLOB NOT NULL
            );
        """)
        columns = {r["name"] for r in con.execute("PRAGMA table_info(notes)")}
        for name, definition in (
            ("archived", "INTEGER NOT NULL DEFAULT 0"),
            ("pinned", "INTEGER NOT NULL DEFAULT 0"),
            ("tags", "TEXT NOT NULL DEFAULT '[]'"),
            ("kind", "TEXT NOT NULL DEFAULT 'text'"),
            ("locked", "INTEGER NOT NULL DEFAULT 0"),
        ):
            if name not in columns:
                con.execute(f"ALTER TABLE notes ADD COLUMN {name} {definition}")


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
        check(len(password) >= 8, 400, "Use a password with at least 8 characters.")
    return name, password


def profile(user):
    return {"username": user["username"], "role": user["role"]}


def note_json(row, unlocked=False):
    result = {**{k: row[k] for k in ("id", "title", "body", "version", "created_at", "updated_at")},
              "archived": bool(row["archived"]), "pinned": bool(row["pinned"]), "tags": json.loads(row["tags"]),
              "kind": row["kind"], "locked": bool(row["locked"])}
    if result["locked"] and not unlocked:
        result["body"] = ""
    return result


def metadata(data, previous=None):
    archived = data.get("archived", bool(previous["archived"]) if previous else False)
    pinned = data.get("pinned", bool(previous["pinned"]) if previous else False)
    tags = data.get("tags", json.loads(previous["tags"]) if previous else [])
    check(type(archived) is bool and type(pinned) is bool, 400, "Invalid note flags.")
    check(isinstance(tags, list) and len(tags) <= 50 and
          all(isinstance(t, str) and 0 < len(t.strip()) <= 64 for t in tags), 400, "Invalid tags.")
    tags = list(dict.fromkeys(t.strip() for t in tags))
    kind = data.get("kind", previous["kind"] if previous else "text")
    check(kind in ("text", "canvas"), 400, "Invalid note type.")
    if previous:
        check(kind == previous["kind"], 400, "A note's type cannot be changed.")
    return int(archived), int(pinned), json.dumps(tags, ensure_ascii=False), kind


def drawing_values(text):
    """Identify complete app-owned drawing fences, not examples inside other code."""
    if "lyd-drawing " not in text:
        return {}
    result = {}
    lines = text.split("\n")
    i = 0
    while i < len(lines):
        opening = re.fullmatch(r" {0,3}(`{3,}|~{3,})(.*)", lines[i].rstrip("\r"))
        if not opening or (opening[1][0] == "`" and "`" in opening[2]):
            i += 1
            continue
        marker, info = opening[1], opening[2].strip()
        close = re.compile(r" {0,3}" + re.escape(marker[0]) + r"{" + str(len(marker)) + r",}[ \t]*")
        end = i + 1
        while end < len(lines) and not close.fullmatch(lines[end].rstrip("\r")):
            end += 1
        if end == len(lines):
            break
        drawing = re.fullmatch(r"lyd-drawing ([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})", info)
        if drawing:
            result.setdefault(drawing[1], []).append("\n".join(lines[i + 1:end]).removesuffix("\r"))
        i = end + 1
    return result


def drawing_merge_conflict(base, remote, local):
    b, r, l = (drawing_values(v) for v in (base, remote, local))
    return any(r.get(id_) != value and l.get(id_) != value and r.get(id_) != l.get(id_) for id_, value in b.items())


def merge_text(base, remote, local):
    """Merge two non-overlapping contiguous edits; reject overlapping changes."""
    if remote == base or local == remote:
        return local
    if local == base:
        return remote
    if drawing_merge_conflict(base, remote, local):
        raise ApiError(409, "The same drawing was edited on another device. Keep your local draft or reload the server note.")
    def change(value):
        start = 0
        while start < min(len(base), len(value)) and base[start] == value[start]:
            start += 1
        end = 0
        while end < min(len(base),len(value))-start and base[-end-1] == value[-end-1]:
            end += 1
        return start, len(base)-end, value[start:len(value)-end]
    a, b = change(remote), change(local)
    if a[0] == a[1] == b[0] == b[1]:
        return base[:a[0]] + a[2] + b[2] + base[a[0]:]
    if a[0] < b[0] and a[1] <= b[0]:
        first, second = a,b
    elif b[0] < a[0] and b[1] <= a[0]:
        first, second = b,a
    else:
        raise ApiError(409,"Concurrent edits overlap. Keep your local draft or reload the server note.")
    return base[:first[0]]+first[2]+base[first[1]:second[0]]+second[2]+base[second[1]:]


def validate_canvas(body, kind):
    if kind != "canvas" or not body:
        return
    try:
        value = json.loads(body)
        strokes = value["strokes"]
        def number_between(v, minimum, maximum):
            return type(v) in (int, float) and math.isfinite(v) and minimum <= v <= maximum
        def argb(v):
            return type(v) is int and -2147483648 <= v <= 2147483647
        if "paper" in value:
            paper = value["paper"]
            check(isinstance(paper, dict) and paper.get("pattern", "none") in ("none", "lines", "dots", "grid")
                  and argb(paper.get("color", -131591))
                  and argb(paper.get("patternColor", -9931154))
                  and number_between(paper.get("spacing", 48), 12, 200)
                  and number_between(paper.get("patternOpacity", .22), 0, 1), 400, "Invalid canvas paper.")
        check(isinstance(strokes, list) and len(strokes) <= 5000, 400, "Invalid canvas.")
        for stroke in strokes:
            check(isinstance(stroke, dict) and stroke.get("tool") in ("pen", "line", "rectangle", "ellipse")
                  and type(stroke.get("color")) is int and -2147483648 <= stroke["color"] <= 2147483647,
                  400, "Invalid canvas stroke.")
            check(number_between(stroke.get("width", 3), .5, 80)
                  and number_between(stroke.get("opacity", 1), .05, 1), 400, "Invalid canvas brush.")
            points = stroke.get("points")
            check(isinstance(points, list) and 1 <= len(points) <= 4000 and all(
                isinstance(point, list) and len(point) == 2 and all(type(v) in (int, float) and
                math.isfinite(v) and abs(v) <= 1_000_000 for v in point) for point in points), 400, "Invalid canvas points.")
            if "pressures" in stroke:
                pressures = stroke["pressures"]
                check(isinstance(pressures, list) and len(pressures) == len(points)
                      and all(number_between(v, .1, 2) for v in pressures), 400, "Invalid canvas pressure.")
    except (ValueError, TypeError, KeyError, OverflowError):
        raise ApiError(400, "Invalid canvas.")


def photo_data(encoded):
    check(isinstance(encoded, str) and len(encoded) <= 1_400_000, 400, "Photo is too large.")
    try:
        data = base64.b64decode(encoded, validate=True)
    except (ValueError, binascii.Error):
        raise ApiError(400, "Invalid photo data.")
    check(4 <= len(data) <= 1_000_000 and data.startswith(b"\xff\xd8\xff") and data.endswith(b"\xff\xd9"),
          400, "Expected a JPEG photo of at most 1 MB.")
    return data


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
        self.send_header("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")
        for key, value in (extra or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(body)

    def reply(self, status, data, extra=None):
        self.common(status, "application/json; charset=utf-8", json.dumps(data, ensure_ascii=False).encode(), extra)

    def payload(self, limit=MAX_BODY):
        check(self.headers.get_content_type() == "application/json", 415, "Expected JSON.")
        try:
            length = int(self.headers.get("Content-Length", "0"))
            check(0 < length <= limit, 413, "Invalid body size.")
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

    def has_grant(self, con, id_):
        return bool(con.execute("SELECT 1 FROM note_grants WHERE session=? AND note_id=? AND expires>?",
                                (digest(self.token()), id_, int(time.time()))).fetchone())

    def require_password(self, user, password):
        self.auth_limit()
        check(isinstance(password, str) and len(password) <= 256, 400, "Invalid password.")
        check(hmac.compare_digest(password_hash(password, user["salt"]), user["password_hash"]), 403, "Incorrect password.")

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
        if method == "GET" and path in ("/webui", "/webui/app.js", "/webui/editor.js", "/webui/canvas.js", "/webui/reminders.js", "/webui/style.css"):
            name, mime = {"/webui": ("index.html", "text/html; charset=utf-8"),
                          "/webui/app.js": ("app.js", "application/javascript; charset=utf-8"),
                          "/webui/editor.js": ("editor.js", "application/javascript; charset=utf-8"),
                          "/webui/canvas.js": ("canvas.js", "application/javascript; charset=utf-8"),
                          "/webui/reminders.js": ("reminders.js", "application/javascript; charset=utf-8"),
                          "/webui/style.css": ("style.css", "text/css; charset=utf-8")}[path]
            return self.common(200, mime, (WEB/name).read_bytes())
        if method == "GET" and path == "/api/status":
            with db() as con:
                initialized = bool(con.execute("SELECT 1 FROM users LIMIT 1").fetchone())
            return self.reply(200, {"service": "lyd-notes", "api_version": 1,
                                    "setup_required": not initialized, "registration_enabled": REGISTRATION, "live_sync": True})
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
                rows = con.execute("SELECT * FROM notes WHERE user_id=? ORDER BY pinned DESC,updated_at DESC,id", (owner,))
                result, status = {"notes": [note_json(row) for row in rows]}, 200
            elif method == "GET" and re.fullmatch(r"/api/notes/[a-f0-9-]{36}", path):
                id_ = path.rsplit("/",1)[-1]
                row = con.execute("SELECT * FROM notes WHERE id=? AND user_id=?", (id_,owner)).fetchone()
                check(row is not None,404,"Note not found.")
                check(not row["locked"] or self.has_grant(con,id_),423,"Unlock this note first.")
                result,status = note_json(row, unlocked=True),200
            elif method == "POST" and path == "/api/photos":
                data = photo_data(self.payload().get("data"))
                id_ = str(uuid.uuid4())
                con.execute("INSERT INTO photos VALUES(?,?,?)", (id_, owner, data))
                result, status = {"id": id_}, 201
            elif method == "GET" and re.fullmatch(r"/api/photos/[a-f0-9-]{36}", path):
                id_ = path.rsplit("/", 1)[-1]
                row = con.execute("SELECT data FROM photos WHERE id=? AND user_id=?", (id_, owner)).fetchone()
                check(row is not None, 404, "Photo not found.")
                locked = con.execute("SELECT id FROM notes WHERE user_id=? AND locked=1 AND instr(body,?)>0",
                                     (owner, "/api/photos/" + id_))
                check(all(self.has_grant(con, r["id"]) for r in locked), 423, "Unlock the photo's note first.")
                return self.common(200, "image/jpeg", row["data"])
            elif (method, path) in (("GET", "/api/backup"), ("POST", "/api/backup/export")):
                con.execute("BEGIN")
                if method == "POST":
                    self.require_password(user, self.payload().get("password"))
                else:
                    check(not con.execute("SELECT 1 FROM notes WHERE user_id=? AND locked=1 LIMIT 1", (owner,)).fetchone(),
                          423, "Confirm your account password to export locked notes.")
                total_photo_bytes = con.execute("SELECT COALESCE(SUM(length(data)),0) FROM photos WHERE user_id=?",(owner,)).fetchone()[0]
                check(total_photo_bytes * 4 // 3 <= MAX_BACKUP, 413, "Backup exceeds 32 MB.")
                rows = con.execute("SELECT * FROM notes WHERE user_id=? ORDER BY id", (owner,))
                photos = con.execute("SELECT id,data FROM photos WHERE user_id=?", (owner,))
                result = {"format": "lyd-notes-backup", "version": 1, "notes": [note_json(row, unlocked=True) for row in rows],
                          "photos": [{"id": p["id"], "data": base64.b64encode(p["data"]).decode("ascii")} for p in photos]}
                check(len(json.dumps(result, ensure_ascii=False).encode()) <= MAX_BACKUP, 413, "Backup exceeds 32 MB; contact your server administrator.")
                status = 200
            elif method == "POST" and path == "/api/backup":
                data = self.payload(MAX_BACKUP)
                records = data.get("notes")
                check(data.get("format") == "lyd-notes-backup" and data.get("version") == 1 and
                      isinstance(records, list) and len(records) <= 10000, 400, "Invalid backup format.")
                con.execute("BEGIN IMMEDIATE")
                photos = data.get("photos", [])
                check(isinstance(photos, list) and len(photos) <= 10000, 400, "Invalid photo backup.")
                seen_photos = set()
                for photo in photos:
                    check(isinstance(photo, dict), 400, "Invalid backup photo.")
                    id_ = photo.get("id")
                    check(isinstance(id_, str) and re.fullmatch(r"[a-f0-9-]{36}", id_) and id_ not in seen_photos,
                          400, "Invalid or duplicate backup photo ID.")
                    seen_photos.add(id_)
                    image = photo_data(photo.get("data"))
                    existing = con.execute("SELECT user_id,data FROM photos WHERE id=?", (id_,)).fetchone()
                    if existing:
                        check(existing["user_id"] == owner and existing["data"] == image, 409, "A photo ID is unavailable; no notes were imported.")
                    else:
                        con.execute("INSERT INTO photos VALUES(?,?,?)", (id_, owner, image))
                imported = skipped = 0
                seen = set()
                for record in records:
                    check(isinstance(record, dict), 400, "Invalid backup note.")
                    id_ = record.get("id")
                    check(isinstance(id_, str) and re.fullmatch(r"[a-f0-9-]{36}", id_) and id_ not in seen,
                          400, "Invalid or duplicate backup note ID.")
                    seen.add(id_)
                    title, body = self.note_fields(record)
                    flags = metadata(record)
                    locked = record.get("locked", False)
                    check(type(locked) is bool, 400, "Invalid lock flag.")
                    validate_canvas(body, flags[-1])
                    existing = con.execute("SELECT user_id FROM notes WHERE id=?", (id_,)).fetchone()
                    if existing:
                        check(existing["user_id"] == owner, 409, "A backup ID is unavailable; no notes were imported.")
                        skipped += 1
                        continue
                    created = record.get("created_at")
                    updated = record.get("updated_at")
                    check(all(type(t) is int and 0 <= t <= 253402300799999 for t in (created, updated)),
                          400, "Invalid backup timestamps.")
                    con.execute("""INSERT INTO notes(id,user_id,title,body,version,created_at,updated_at,archived,pinned,tags,kind,locked)
                                   VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""", (id_, owner, title, body, 1, created, updated, *flags, int(locked)))
                    imported += 1
                result, status = {"imported": imported, "skipped": skipped}, 200
            elif method == "POST" and path == "/api/notes":
                data = self.payload()
                title, body = self.note_fields(data)
                flags = metadata(data)
                validate_canvas(body, flags[-1])
                now = int(time.time()*1000)
                id_ = str(uuid.uuid4())
                con.execute("""INSERT INTO notes(id,user_id,title,body,version,created_at,updated_at,archived,pinned,tags,kind)
                               VALUES(?,?,?,?,?,?,?,?,?,?,?)""", (id_, owner, title, body, 1, now, now, *flags))
                result, status = note_json(con.execute("SELECT * FROM notes WHERE id=?", (id_,)).fetchone()), 201
            elif method == "POST" and re.fullmatch(r"/api/notes/[a-f0-9-]{36}/(lock|unlock|relock)", path):
                _, id_, action = path.rsplit("/", 2)
                data = self.payload()
                con.execute("BEGIN IMMEDIATE")
                row = con.execute("SELECT * FROM notes WHERE id=? AND user_id=?", (id_, owner)).fetchone()
                check(row is not None, 404, "Note not found.")
                session = digest(self.token())
                if action == "relock":
                    con.execute("DELETE FROM note_grants WHERE session=? AND note_id=?", (session,id_))
                    result = {"ok": True}
                elif action == "lock":
                    self.require_password(user, data.get("password"))
                    locked = data.get("locked")
                    check(type(locked) is bool and data.get("version") == row["version"], 409, "Refresh the note and try again.")
                    con.execute("UPDATE notes SET locked=?,version=version+1,updated_at=? WHERE id=? AND user_id=?",
                                (int(locked),int(time.time()*1000),id_,owner))
                    con.execute("DELETE FROM note_grants WHERE note_id=?", (id_,))
                    con.execute("DELETE FROM note_devices WHERE note_id=?", (id_,))
                    result = note_json(con.execute("SELECT * FROM notes WHERE id=?", (id_,)).fetchone())
                else:
                    check(row["locked"], 409, "This note is not locked.")
                    if "password" in data:
                        self.require_password(user,data["password"])
                        key = data.get("device_key")
                        if key is not None:
                            check(isinstance(key,str) and re.fullmatch(r"[a-f0-9]{64}",key),400,"Invalid device key.")
                            con.execute("INSERT OR REPLACE INTO note_devices VALUES(?,?,?)",(session,id_,digest(key)))
                    else:
                        self.auth_limit()
                        key = data.get("device_key")
                        device = con.execute("SELECT secret_hash FROM note_devices WHERE session=? AND note_id=?",(session,id_)).fetchone()
                        check(isinstance(key,str) and len(key)==64 and device is not None and
                              hmac.compare_digest(digest(key),device["secret_hash"]),403,"Biometric access expired; use your password.")
                    con.execute("INSERT OR REPLACE INTO note_grants VALUES(?,?,?)",(session,id_,int(time.time())+900))
                    result = note_json(row, unlocked=True)
                status = 200
            elif method in ("PUT", "DELETE") and re.fullmatch(r"/api/notes/[a-f0-9-]{36}", path):
                id_ = path.rsplit("/", 1)[-1]
                data = self.payload()
                version = data.get("version")
                check(type(version) is int and version > 0, 400, "A valid note version is required.")
                con.execute("BEGIN IMMEDIATE")
                row = con.execute("SELECT * FROM notes WHERE id=? AND user_id=?", (id_, owner)).fetchone()
                check(row is not None, 404, "Note not found.")
                check(not row["locked"] or self.has_grant(con,id_), 423, "Unlock this note first.")
                stale = row["version"] != version
                merge = stale and method == "PUT" and row["kind"] == "text" and version < row["version"] and "base_body" in data and "base_title" in data and not any(k in data for k in ("archived","pinned","tags"))
                check(not stale or merge, 409, "This note changed on another device. Copy your draft before refreshing.")
                if method == "DELETE":
                    con.execute("DELETE FROM notes WHERE id=? AND user_id=?", (id_, owner))
                    result = {"ok": True}
                else:
                    title, body = self.note_fields(data)
                    if merge:
                        base_title, base_body = self.note_fields({"title":data["base_title"],"body":data["base_body"]})
                        title = merge_text(base_title,row["title"],title)
                        body = merge_text(base_body,row["body"],body)
                        self.note_fields({"title":title,"body":body})
                    flags = metadata(data, row)
                    validate_canvas(body, flags[-1])
                    con.execute("""UPDATE notes SET title=?,body=?,archived=?,pinned=?,tags=?,kind=?,version=version+1,updated_at=?
                                   WHERE id=? AND user_id=?""",
                                (title, body, *flags, int(time.time()*1000), id_, owner))
                    result = note_json(con.execute("SELECT * FROM notes WHERE id=?", (id_,)).fetchone(), unlocked=True)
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
