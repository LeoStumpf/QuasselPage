from fastapi.testclient import TestClient

from quasselpage.library import Library
from quasselpage.server import create_app


def client(tmp_path):
    return TestClient(create_app(Library(tmp_path), start_renderer=False))


def test_import_text_and_position(tmp_path):
    c = client(tmp_path)
    r = c.post("/api/import/text", json={"text": "Hello there. General Kenobi.", "title": "T"})
    assert r.status_code == 200
    doc_id = r.json()["id"]
    assert [d["id"] for d in c.get("/api/docs").json()] == [doc_id]
    assert c.post(f"/api/docs/{doc_id}/position", json={"sid": 1, "playing": False}).json()["ok"]
    assert c.get(f"/api/docs/{doc_id}").json()["meta"]["position"] == 1
    assert c.get(f"/api/docs/{doc_id}/page.html").status_code == 200
    assert c.delete(f"/api/docs/{doc_id}").json()["ok"]
    assert c.get("/api/docs").json() == []


def test_rejects_foreign_origin_and_host(tmp_path):
    c = client(tmp_path)
    r = c.post("/api/import/text", json={"text": "x."}, headers={"Origin": "https://evil.example"})
    assert r.status_code == 403
    assert c.get("/api/docs", headers={"Host": "evil.example"}).status_code == 403


def test_unknown_doc_and_bad_id(tmp_path):
    c = client(tmp_path)
    assert c.get("/api/docs/abc123").status_code == 404
    assert c.get("/api/docs/..%2F..").status_code == 404


def test_original_view(tmp_path):
    lib = Library(tmp_path)
    c = TestClient(create_app(lib, start_renderer=False))
    doc_id = lib.create({"kind": "web", "title": "T", "lang": "en", "url": "https://example.org/",
                         "html": '<p><span class="s" data-s="0">Hi there.</span></p>',
                         "original": "<html><body><script>x()</script><p>Hi there.</p></body></html>",
                         "sentences": [{"id": 0, "text": "Hi there.", "para_end": True}]})
    r = c.get(f"/api/docs/{doc_id}/original.html")
    assert r.status_code == 200
    assert "script-src 'none'" in r.headers["content-security-policy"]
    assert "<script" not in r.text and "Hi there." in r.text
    t = c.post("/api/import/text", json={"text": "No original. Really.", "title": "X"}).json()
    assert c.get(f"/api/docs/{t['id']}/original.html").status_code == 404


def test_server_mode_requires_login(tmp_path):
    c = TestClient(create_app(Library(tmp_path), start_renderer=False, password="geheim"),
                   base_url="http://192.168.2.46:8743")
    assert c.get("/api/docs").status_code == 401
    r = c.get("/", follow_redirects=False)
    assert r.status_code == 303 and r.headers["location"].startswith("/login")
    assert c.get("/static/app.css").status_code == 200
    assert c.post("/login", data={"password": "falsch"}).status_code == 401
    r = c.post("/login", data={"password": "geheim", "next": "/"}, follow_redirects=False)
    assert r.status_code == 303 and "qp_session" in r.cookies
    assert c.get("/api/docs").json() == []
    assert c.get("/api/status").json()["server_mode"] is True
    assert c.post("/api/quit").status_code == 403
    origin = {"Origin": "http://192.168.2.46:8743"}
    assert c.post("/api/import/text", json={"text": "Hi there."}, headers=origin).status_code == 200
    evil = {"Origin": "https://evil.example"}
    assert c.post("/api/import/text", json={"text": "Hi there."}, headers=evil).status_code == 403


def test_public_static_paths_cannot_traverse(tmp_path):
    c = TestClient(create_app(Library(tmp_path), start_renderer=False, password="geheim"),
                   base_url="http://192.168.2.46:8743")
    r = c.get("/static/vendor/fonts/%2e%2e/%2e%2e/library.js", follow_redirects=False)
    assert r.status_code == 303
    r = c.get("/static/vendor/fonts/../../library.js", follow_redirects=False)
    assert r.status_code == 303


def test_login_redirect_stays_on_site(tmp_path):
    c = TestClient(create_app(Library(tmp_path), start_renderer=False, password="geheim"))
    r = c.post("/login", data={"password": "geheim", "next": "//evil.example/"}, follow_redirects=False)
    assert r.headers["location"] == "/"


def test_android_app_download_needs_login(tmp_path):
    c = TestClient(create_app(Library(tmp_path), start_renderer=False, password="geheim"),
                   base_url="http://192.168.2.46:8743")
    assert c.get("/api/app").status_code == 401
    assert c.get("/api/app/quasselpage.apk").status_code == 401
    c.post("/login", data={"password": "geheim"})
    assert c.get("/api/app").status_code == 404                 # nothing published yet
    assert c.get("/api/app/quasselpage.apk").status_code == 404
    d = tmp_path / "android"
    d.mkdir()
    (d / "quasselpage.apk").write_bytes(b"PK\x03\x04apk")
    (d / "version.json").write_text('{ "versionCode": 3, "versionName": "0.3" }')
    assert c.get("/api/app").json() == {"versionCode": 3, "versionName": "0.3"}
    r = c.get("/api/app/quasselpage.apk")
    assert r.status_code == 200 and r.content == b"PK\x03\x04apk"
    assert r.headers["content-type"] == "application/vnd.android.package-archive"
    c.cookies.clear()
    assert c.get("/api/app/quasselpage.apk").status_code == 401
