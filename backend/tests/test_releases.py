import base64
import hashlib
import json
from pathlib import Path
import sys

import pytest
from test_ledger import fx

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "deploy"))
import release_meta as meta
sys.path.pop(0)


@pytest.mark.parametrize("tag,messages,bump,result", [
    (None, "", "patch", "v1.0.1"),
    ("v1.0.1", "[bump:minor]", "patch", "v1.1.0"),
    ("v1.0.2", "[bump:minor]\n[bump:major]", "patch", "v2.0.0"),
    ("v1.0.2", "[bump:major]", "minor", "v1.1.0"),
    ("v1.99.99", "", "patch", "v2.0.0"),
])
def test_version(tag, messages, bump, result):
    assert meta.next_version(tag, messages, bump) == result
    assert meta.code(result) > meta.code(tag or "v1.0.0")


@pytest.mark.parametrize("tag", ["1.0", "v1.100.1", "v1.1.100", "v1.2.3-beta", "v01.0.1"])
def test_invalid(tag):
    with pytest.raises(ValueError):
        meta.code(tag)


def test_plan(monkeypatch, tmp_path):
    monkeypatch.chdir(tmp_path)
    Path("RELEASE_NOTES.md").touch()
    for key in ["BUMP_TYPE", "FORCE_UPDATE", "MIN_SUPPORTED_VERSION"]:
        monkeypatch.delenv(key, raising=False)
    def git(*args):
        return {"tag": "v1.9.0\nv1.10.0\nv1.100.0\nv2.0.0-rc", "log": "Merge branch\n修复 [bump:minor]", "diff": ""}[args[0]]
    monkeypatch.setattr(meta, "git", git)
    info = meta.plan()
    assert info["version"] == "v1.11.0"
    assert base64.b64decode(info["notes_b64"]).decode() == "- 修复"
    monkeypatch.setenv("MIN_SUPPORTED_VERSION", "v2.0.0")
    with pytest.raises(ValueError):
        meta.plan()
    assert meta.notes("---\nforce_update: true\nmin_supported_version: v1.0.1\n---\n<!-- 注释 -->\n- 新功能", "") == (
        "- 新功能", "v1.0.1", True)
    assert meta.notes("---\r\nforce_update: true\r\n\r\nmin_supported_version: v1.0.1\r\n---\r\n- Windows 换行", "") == (
        "- Windows 换行", "v1.0.1", True)
    assert meta.notes("<!-- 模板 -->\n- 待填写", "更新")[0] == "- 更新"
    with pytest.raises(ValueError):
        meta.notes("---\nforce_update: yes\n---", "")


def test_releases(tmp_path, monkeypatch, fx):
    root = tmp_path / "releases"
    monkeypatch.setenv("RELEASES_DIR", str(root))
    monkeypatch.delenv("APP_VERSION", raising=False)
    url = "/app/releases"
    for suffix in ["", "/latest/apk"]:
        assert fx.client.get("/api/v1" + url + suffix).status_code == 401
    def get(suffix=""):
        return fx.call("GET", url + suffix)
    assert get().json() == dict(server_version="dev", latest=None, history=[])
    apk = tmp_path / "incoming"
    sha = hashlib.sha256(b"abc").hexdigest()
    # GitHub Actions toJSON(needs.*.outputs) omits empty-string keys like min_supported_version.
    apk.write_bytes(b"abc")
    meta.publish(root, dict(version="v1.0.0", version_code=10000, notes_b64="YWJj"), apk, sha)
    assert get().json()["latest"]["min_supported_version"] is None
    assert get().json()["latest"]["force_update"] is False
    for i in range(1, 8):
        info = dict(version=f"v1.0.{i}", version_code=10000+i, notes_b64="YWJj",
                    min_supported_version="v1.0.1", force_update=True)
        apk.write_bytes(b"abc")
        meta.publish(root, info, apk, sha)
    data = get().json()
    assert data["server_version"] == "v1.0.7"
    assert data["latest"]["min_supported_version_code"] == 10001
    assert [x["apk_available"] for x in data["history"]] == [True]*5 + [False]*3
    assert len(list(root.glob("*.apk"))) == 5
    for suffix in ["/latest/apk", "/v1.0.3/apk"]:
        response = get(suffix)
        assert response.content == b"abc"
        assert response.headers["x-content-sha256"] == sha
        assert response.headers["content-length"] == "3"
        assert response.headers["cache-control"] == "no-store"
    for bad in ["v1.0.2", "v8.0.0", "v1..0", "v1.0.7%00", "..%2Fetc"]:
        assert get(f"/{bad}/apk").status_code == 404
    apk.write_bytes(b"bad")
    with pytest.raises(ValueError):
        meta.publish(root, info, apk, sha)
    (root / data["latest"]["apk_filename"]).unlink()
    assert not get().json()["latest"]["apk_available"]
    data["latest"]["apk_filename"] = "../incoming.apk"
    (root / "manifest.json").write_text(json.dumps(data))
    assert get("/latest/apk").status_code == 404
    monkeypatch.setenv("APP_VERSION", "dev-test")
    assert get().json()["server_version"] == "dev-test"

    # Malformed manifest items (missing version, non-string sha256/notes) must never 500
    (root / "manifest.json").write_text(json.dumps({
        "latest": {"version": "v1.0.9", "version_code": 10009, "notes": {"bad": 1}, "apk_available": True, "apk_filename": "x.apk", "apk_sha256": 123},
        "history": [{"version_code": 1}, {"version": "v1.0.9", "version_code": True},
                    {"version": "broken", "version_code": 10009},
                    {"version": "v1.0.9", "version_code": 10010},
                    {"version": "v1.0.9", "version_code": 10009, "min_supported_version_code": {}}],
    }))
    bad_resp = get()
    assert bad_resp.status_code == 200
    assert bad_resp.json()["latest"]["apk_available"] is False
    assert bad_resp.json()["latest"]["notes"] == ""
    assert bad_resp.json()["latest"]["released_at"] == ""
    assert bad_resp.json()["history"] == []
    assert get("/v1.0.0/apk").status_code == 404


def test_git_range(tmp_path, monkeypatch):
    monkeypatch.chdir(tmp_path)
    for key in ["BUMP_TYPE", "FORCE_UPDATE", "MIN_SUPPORTED_VERSION"]:
        monkeypatch.delenv(key, raising=False)
    git = meta.git
    git("init", "-q")
    git("config", "user.email", "test@example.invalid")
    git("config", "user.name", "Release test")
    git("config", "commit.gpgsign", "false")
    git("config", "tag.gpgSign", "false")
    git("commit", "--allow-empty", "-m", "[bump:major] old")
    Path("RELEASE_NOTES.md").write_text("first")
    git("add", "RELEASE_NOTES.md")
    git("commit", "-m", "initial")
    assert meta.plan()["version"] == "v1.0.1"
    git("tag", "v1.0.1")
    git("commit", "--allow-empty", "-m", "change", "-m", "[bump:minor]")
    git("commit", "--allow-empty", "-m", "fix")
    info = meta.plan()
    assert info["version"] == "v1.1.0"
    assert base64.b64decode(info["notes_b64"]) == b"- fix\n- change"
    Path("RELEASE_NOTES.md").write_text("---\nforce_update: true\n---\nsecond")
    git("commit", "-am", "notes")
    assert meta.plan()["force_update"]
