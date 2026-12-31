import base64
import json
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPConnection
from pathlib import Path

import app


class IntegrationTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        app.DB = Path(self.temp.name) / "test.sqlite"
        app.REGISTRATION = True
        app.AUTH_ATTEMPTS.clear()
        app.init()
        self.server = app.ThreadingHTTPServer(("127.0.0.1", 0), app.Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()
        self.temp.cleanup()

    def req(self, path, method="GET", data=None, token=None, client="android", cookie=None):
        conn = HTTPConnection("127.0.0.1", self.server.server_port, timeout=10)
        headers = {}
        if client:
            headers["X-Lyd-Client"] = client
        if token:
            headers["Authorization"] = "Bearer " + token
        if cookie:
            headers["Cookie"] = cookie
        if data is not None:
            headers["Content-Type"] = "application/json"
        try:
            conn.request(method, path, json.dumps(data) if data is not None else None, headers)
            res = conn.getresponse()
            raw = res.read()
            result = json.loads(raw) if "application/json" in res.getheader("Content-Type", "") else raw
            return res.status, result, dict(res.getheaders())
        finally:
            conn.close()

    def auth(self, mode, name, **kwargs):
        return self.req("/api/auth/" + mode, "POST", {"username": name, "password": "my-test-password"}, **kwargs)

    def test_setup_and_accounts(self):
        status, result, _ = self.req("/api/status")
        self.assertEqual(status, 200)
        self.assertTrue(result["setup_required"])
        self.assertEqual(self.auth("register", "first")[0], 409)
        status, result, _ = self.auth("setup", "admin")
        self.assertEqual(status, 201)
        self.assertEqual(result["user"]["role"], "admin")
        self.assertFalse(self.req("/api/status")[1]["setup_required"])
        self.assertEqual(self.auth("setup", "newadmin")[0], 409)
        self.assertEqual(self.auth("register", "second")[1]["user"]["role"], "user")
        self.assertEqual(self.auth("register", "ADMIN")[0], 409)
        self.assertEqual(self.auth("login", "ADMIN")[0], 200)
        self.assertEqual(self.req("/api/auth/login", "POST", {"username":"admin","password":"wrong"})[0], 401)
        self.assertEqual(self.req("/api/me")[0], 401)
        app.REGISTRATION = False
        self.assertEqual(self.auth("register", "third")[0], 403)

    def test_atomic_first_admin(self):
        with ThreadPoolExecutor(2) as pool:
            codes = list(pool.map(lambda n: self.auth("setup", n)[0], ["first", "second"]))
        self.assertEqual(sorted(codes), [201, 409])

    def test_notes_sync_and_isolation(self):
        admin = self.auth("setup", "admin")[1]["token"]
        second = self.auth("register", "second")[1]["token"]
        other_device = self.auth("login", "admin")[1]["token"]
        data = {"title": "Test", "body": "# Heading\n**Bold**"}
        status, note, _ = self.req("/api/notes", "POST", data, token=admin)
        self.assertEqual(status, 201)
        self.assertEqual(self.req("/api/notes", token=other_device)[1]["notes"], [note])
        self.assertEqual(self.req("/api/notes", token=second)[1]["notes"], [])
        path = "/api/notes/" + note["id"]
        changed = {**data, "body":"changed", "version": 1}
        self.assertEqual(self.req(path, "PUT", changed, token=second)[0], 404)
        self.assertEqual(self.req(path, "PUT", changed, token=other_device)[1]["version"], 2)
        self.assertEqual(self.req(path, "PUT", changed, token=admin)[0], 409)
        self.assertEqual(self.req(path, "DELETE", {"version":1}, token=admin)[0], 409)
        self.assertEqual(self.req(path, "DELETE", {"version":2}, token=admin)[0], 200)
        self.assertEqual(self.req("/api/notes", token=other_device)[1]["notes"], [])
        self.assertEqual(self.req("/api/auth/logout", "POST", {}, token=admin)[0], 200)
        self.assertEqual(self.req("/api/me", token=admin)[0], 401)

    def test_browser_session_and_csrf(self):
        status, result, headers = self.auth("setup", "admin", client="web")
        self.assertEqual(status, 201)
        self.assertNotIn("token", result)
        self.assertIn("HttpOnly", headers["Set-Cookie"])
        self.assertIn("SameSite=Strict", headers["Set-Cookie"])
        cookie = headers["Set-Cookie"].split(";")[0]
        self.assertEqual(self.req("/api/me", cookie=cookie)[1]["user"]["role"], "admin")
        self.assertEqual(self.req("/api/notes", "POST", {"title":"x"}, cookie=cookie, client=None)[0], 403)
        self.assertEqual(self.req("/api/notes", "POST", {"title":"web"}, cookie=cookie, client="web")[0], 201)
        token = self.auth("login", "admin")[1]["token"]
        self.assertEqual(self.req("/api/notes", token=token)[1]["notes"][0]["title"], "web")
        for path in ["/webui", "/webui/app.js", "/webui/editor.js", "/webui/canvas.js", "/webui/reminders.js", "/webui/style.css"]:
            self.assertEqual(self.req(path)[0], 200)
        self.assertEqual(self.req("/api/auth/logout", "POST", {}, cookie=cookie, client="web")[0], 200)
        self.assertEqual(self.req("/api/me", cookie=cookie)[0], 401)

    def test_organization_backup_and_photos(self):
        status, result, _ = self.req("/api/auth/setup", "POST", {"username": "admin", "password": "eight123"})
        self.assertEqual(status, 201)
        token = result["token"]
        second = self.auth("register", "other")[1]["token"]
        # JPEG marker validation and account isolation.
        photo = base64.b64encode(b"\xff\xd8\xfftest\xff\xd9").decode()
        status, result, _ = self.req("/api/photos", "POST", {"data": photo}, token=token)
        self.assertEqual(status, 201)
        image_path = "/api/photos/" + result["id"]
        self.assertEqual(self.req(image_path, token=token)[1], base64.b64decode(photo))
        self.assertEqual(self.req(image_path, token=second)[0], 404)
        self.assertEqual(self.req("/api/photos", "POST", {"data":"bad"}, token=token)[0], 400)
        data = {"title": "Journal", "body": "![Photo](" + image_path + ")", "tags": [" Home ", "Home"],
                "archived": True, "pinned": True}
        status, note, _ = self.req("/api/notes", "POST", data, token=token)
        self.assertEqual(status, 201)
        self.assertEqual(note["tags"], ["Home"])
        self.assertTrue(note["archived"] and note["pinned"])
        path = "/api/notes/" + note["id"]
        status, changed, _ = self.req(path, "PUT", {"title":"New","body":note["body"],"version":1}, token=token)
        self.assertEqual(status, 200)
        self.assertEqual(changed["tags"], ["Home"])  # Older clients preserve metadata.
        self.assertTrue(changed["archived"] and changed["pinned"])
        backup = self.req("/api/backup", token=token)[1]
        self.assertEqual(len(backup["photos"]), 1)
        self.assertEqual(self.req("/api/backup", token=second)[1]["notes"], [])
        self.assertEqual(self.req("/api/backup", "POST", backup, token=second)[0], 409)
        self.assertEqual(self.req("/api/backup", "POST", backup, token=token)[1], {"imported":0,"skipped":1})
        self.assertEqual(self.req(path,"DELETE",{"version":2},token=token)[0],200)
        self.assertEqual(self.req("/api/backup", "POST", backup, token=token)[1], {"imported":1,"skipped":0})
        note = self.req("/api/notes", token=token)[1]["notes"][0]
        self.assertEqual(note["id"], changed["id"])
        self.assertEqual(note["tags"], ["Home"])

    def test_canvas_validation(self):
        token = self.auth("setup", "admin")[1]["token"]
        drawing = json.dumps({"strokes":[{"tool":"line","color":-1,"points":[[0,0],[10,10]]}]})
        status, note, _ = self.req("/api/notes","POST",{"title":"Drawing","body":drawing,"kind":"canvas"},token=token)
        self.assertEqual(status,201)
        self.assertEqual(note["kind"],"canvas")
        path = "/api/notes/" + note["id"]
        self.assertEqual(self.req(path,"PUT",{"title":"Changed","body":"invalid","version":1},token=token)[0],400)
        self.assertEqual(self.req(path,"PUT",{"title":"Changed","body":drawing,"kind":"text","version":1},token=token)[0],400)
        status, changed, _ = self.req(path,"PUT",{"title":"Changed","body":drawing,"version":1},token=token)
        self.assertEqual(status,200)
        self.assertEqual(changed["kind"],"canvas")

    def test_canvas_paper_and_pressure_round_trip(self):
        token = self.auth("setup", "admin")[1]["token"]
        paper = {"color": -14669531, "pattern": "grid", "spacing": 64,
                 "patternColor": -1, "patternOpacity": 0.25}
        stroke = {"tool": "pen", "color": -1, "points": [[1, 2], [3, 4]],
                  "width": 6.5, "opacity": 0.35, "pressures": [0.4, 1.2]}
        body = json.dumps({"strokes": [stroke], "paper": paper})
        status, note, _ = self.req("/api/notes", "POST", {"title": "Styled canvas", "body": body, "kind": "canvas"}, token=token)
        self.assertEqual(status, 201)
        path = "/api/notes/" + note["id"]
        self.assertEqual(json.loads(self.req(path, token=token)[1]["body"]), json.loads(body))
        for bad in ({"width": 81}, {"opacity": 0}, {"pressures": [1]}, {"pressures": [0.5, 3]}):
            damaged = json.dumps({"strokes": [{**stroke, **bad}], "paper": paper})
            self.assertEqual(self.req(path, "PUT", {"title": note["title"], "body": damaged, "version": 1}, token=token)[0], 400)
        for bad in ({"pattern": "other"}, {"spacing": 1}, {"patternOpacity": 2}):
            damaged = json.dumps({"strokes": [stroke], "paper": {**paper, **bad}})
            self.assertEqual(self.req(path, "PUT", {"title": note["title"], "body": damaged, "version": 1}, token=token)[0], 400)
        self.assertEqual(self.req(path, token=token)[1]["body"], body)

    def test_embedded_drawings_merge_with_prose_but_not_same_drawing(self):
        token = self.auth("setup", "admin")[1]["token"]
        fence = "```lyd-drawing 5fb4e59a-31a5-427e-a6ae-68adea8ccdab\n"
        drawing = '{"strokes":[{"tool":"pen","color":-1,"points":[[1,2],[3,4]]}]}'
        body = "Before\n" + fence + drawing + "\n```\nAfter"
        status, note, _ = self.req("/api/notes", "POST", {"title":"Mixed", "body":body}, token=token)
        self.assertEqual(status, 201)
        path = "/api/notes/" + note["id"]
        first = body.replace("[1,2]", "[8,2]")
        second = body.replace("[3,4]", "[3,9]")
        self.assertEqual(self.req(path, "PUT", {"title":"Mixed","body":first,"version":1}, token=token)[0], 200)
        stale = {"title":"Mixed","body":second,"version":1,"base_title":"Mixed","base_body":body}
        self.assertEqual(self.req(path, "PUT", stale, token=token)[0], 409)
        prose = {**stale, "body":body.replace("After", "New paragraph")}
        status, saved, _ = self.req(path, "PUT", prose, token=token)
        self.assertEqual(status, 200)
        self.assertEqual(saved["body"], first.replace("After", "New paragraph"))
        self.assertEqual(saved["kind"], "text")

    def test_lock_isolation_unlock_and_backup(self):
        first = self.auth("setup","admin")[1]["token"]
        second = self.auth("login","admin")[1]["token"]
        stranger = self.auth("register","stranger")[1]["token"]
        photo = base64.b64encode(b"\xff\xd8\xffsecret\xff\xd9").decode()
        photo_id = self.req("/api/photos","POST",{"data":photo},token=first)[1]["id"]
        image_path = "/api/photos/" + photo_id
        body = "Secret ![Photo](" + image_path + ")"
        note = self.req("/api/notes","POST",{"title":"Private","body":body},token=first)[1]
        path = "/api/notes/" + note["id"]
        lock = {"password":"my-test-password","locked":True,"version":1}
        code, result, _ = self.req(path+"/lock","POST",lock,token=first)
        self.assertEqual(code,200)
        self.assertTrue(result["locked"])
        self.assertEqual(result["body"],"")
        self.assertEqual(self.req("/api/notes",token=second)[1]["notes"][0]["body"],"")
        self.assertEqual(self.req(image_path,token=second)[0],423)
        self.assertEqual(self.req(path,"PUT",{"title":"Oops","body":"","version":2},token=second)[0],423)
        self.assertEqual(self.req(path+"/unlock","POST",{"password":"my-test-password"},token=stranger)[0],404)
        self.assertEqual(self.req(path+"/unlock","POST",{"password":"incorrect"},token=second)[0],403)
        device = "f"*64
        self.assertEqual(self.req(path+"/unlock","POST",{"password":"my-test-password","device_key":device},token=first)[1]["body"],body)
        self.assertEqual(self.req(image_path,token=first)[0],200)
        self.assertEqual(self.req(image_path,token=second)[0],423)
        self.assertEqual(self.req("/api/backup",token=first)[0],423)
        backup = self.req("/api/backup/export","POST",{"password":"my-test-password"},token=first)[1]
        self.assertEqual(backup["notes"][0]["body"],body)
        self.assertTrue(backup["notes"][0]["locked"])
        self.assertEqual(self.req(path+"/relock","POST",{},token=first)[0],200)
        self.assertEqual(self.req(image_path,token=first)[0],423)
        self.assertEqual(self.req(path+"/unlock","POST",{"device_key":device},token=second)[0],403)
        self.assertEqual(self.req(path+"/unlock","POST",{"device_key":device},token=first)[1]["body"],body)
        self.assertEqual(self.req(path+"/lock","POST",{"password":"my-test-password","locked":False,"version":2},token=first)[0],200)
        self.assertEqual(self.req("/api/notes",token=second)[1]["notes"][0]["body"],body)

    def test_live_merge_nonoverlap_and_conflict(self):
        first = self.auth("setup","admin")[1]["token"]
        second = self.auth("login","admin")[1]["token"]
        self.assertTrue(self.req("/api/status")[1]["live_sync"])
        initial = {"title":"Test","body":"one two three"}
        note = self.req("/api/notes","POST",initial,token=first)[1]
        path="/api/notes/"+note["id"]
        self.assertEqual(self.req(path,token=second)[1]["body"],initial["body"])
        base={"base_title":initial["title"],"base_body":initial["body"],"version":1,"title":"Test"}
        self.assertEqual(self.req(path,"PUT",{**base,"body":"ONE two three"},token=first)[0],200)
        status, merged, _ = self.req(path,"PUT",{**base,"body":"one two THREE"},token=second)
        self.assertEqual(status,200)
        self.assertEqual(merged["body"],"ONE two THREE")
        self.assertEqual(self.req(path,"PUT",{**base,"body":"FIRST two three"},token=second)[0],409)
        self.assertEqual(self.req(path,token=first)[1]["body"],"ONE two THREE")
        self.assertEqual(app.merge_text("ab","aXb","aYb"),"aXYb")

    def test_invalid_input(self):
        self.assertEqual(self.req("/api/auth/setup", "POST", {"username":"bad name","password":"short"})[0], 400)
        token = self.auth("setup", "admin")[1]["token"]
        self.assertEqual(self.req("/api/notes", "POST", {"title":2}, token=token)[0], 400)
        self.assertEqual(self.req("/api/notes", "POST", {"title":"x"*251}, token=token)[0], 400)


if __name__ == "__main__":
    unittest.main()
