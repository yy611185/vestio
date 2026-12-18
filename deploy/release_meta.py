"""Run plan from repository root or publish from the server's deployment root."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from datetime import datetime, timezone


def code(version):
    if not re.fullmatch(r"v(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]?)\.(?:0|[1-9][0-9]?)", version):
        raise ValueError(f"版本格式错误或 minor/patch 超限: {version}")
    a, b, c = map(int, version[1:].split("."))
    value = a * 10000 + b * 100 + c
    if value > 2100000000:
        raise ValueError("超出 Android 版本上限")
    return value


def next_version(tag, messages, bump="patch"):
    base = code(tag or "v1.0.0")
    if bump == "patch":
        bump = next((x for x in ("major", "minor") if f"[bump:{x}]" in messages), bump)
    unit = {"major": 10000, "minor": 100, "patch": 1}[bump]
    n = (base // unit + 1) * unit
    version = f"v{n // 10000}.{n // 100 % 100}.{n % 100}"
    code(version)
    return version


def notes(source, titles):
    source = source.replace("\r\n", "\n").replace("\r", "\n")
    source = re.sub(r"<!--.*?-->", "", source, flags=re.S).strip()
    meta = {}
    if source.startswith("---\n"):
        head, source = source[4:].split("\n---", 1)
        for line in head.splitlines():
            if not line.strip():
                continue
            key, value = line.split(":", 1)
            meta[key.strip()] = value.strip()
    force = meta.get("force_update", "false").lower()
    if force not in ("true", "false"):
        raise ValueError("force_update 必须是 true 或 false")
    lines = [x for x in source.strip().splitlines()
             if x.strip().lstrip("-* ").strip() not in ("TODO", "待填写", "在此填写更新说明", "…", "...")]
    body = "\n".join(lines).strip()
    if not body:
        clean = [re.sub(r"\[bump:\w+\]", "", x).strip() for x in titles.splitlines()]
        body = "\n".join("- " + x for x in dict.fromkeys(clean) if x and not x.startswith("Merge ")) or "- 例行维护"
    return body, meta.get("min_supported_version", ""), force == "true"


def git(*args):
    return subprocess.check_output(["git", *args], encoding="utf8").strip()


def plan():
    tags = [x for x in git("tag", "--list", "v*").splitlines()
            if re.fullmatch(r"v(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]?)\.(?:0|[1-9][0-9]?)", x)]
    tag = max(tags, key=code, default=None)
    span = [f"{tag}..HEAD"] if tag else ["-1", "HEAD"]
    version = next_version(tag, git("log", "--format=%B", *span), os.getenv("BUMP_TYPE") or "patch")
    changed = not tag or git("diff", "--name-only", tag, "HEAD", "--", "RELEASE_NOTES.md")
    source = Path("RELEASE_NOTES.md").read_text(encoding="utf-8-sig") if changed and Path("RELEASE_NOTES.md").exists() else ""
    body, minimum, force = notes(source, git("log", "--format=%s", *span))
    minimum = os.getenv("MIN_SUPPORTED_VERSION") or minimum
    if minimum and code(minimum) > code(version):
        raise ValueError("最低支持版本不能超过发布版本")
    return dict(version=version, version_code=code(version), notes_b64=base64.b64encode(body.encode()).decode(),
                min_supported_version=minimum, force_update=force or os.getenv("FORCE_UPDATE") == "true")


def publish(root, info, apk=None, expected=None):
    root.mkdir(parents=True, exist_ok=True)
    if os.name != "nt":
        root.chmod(0o755)
    path = root / "manifest.json"
    history = json.loads(path.read_text(encoding="utf8"))["history"] if path.exists() else []
    version = info["version"]
    n = code(version)
    if n != info["version_code"] or any(x["version_code"] > n for x in history):
        raise ValueError("版本不一致或倒退")
    minimum = info.get("min_supported_version") or None
    item = dict(version=version, version_code=n, released_at=datetime.now(timezone.utc).isoformat(),
                notes=base64.b64decode(info["notes_b64"], validate=True).decode(),
                min_supported_version=minimum, min_supported_version_code=code(minimum) if minimum else None,
                force_update=bool(info.get("force_update", False)), apk_available=False, apk_filename=None, apk_size=None, apk_sha256=None)
    if apk:
        digest = hashlib.sha256()
        with apk.open("rb") as stream:
            for block in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(block)
        if digest.hexdigest() != expected or not apk.stat().st_size:
            raise ValueError("安装包校验失败")
        name = f"vestio-{version}.apk"
        item.update(apk_available=True, apk_size=apk.stat().st_size, apk_sha256=expected, apk_filename=name)
        apk.chmod(0o644)
        os.replace(apk, root / name)
    history = [item] + [x for x in history if x["version"] != version]
    keep = set()
    for entry in history:
        name = entry["apk_filename"]
        available = bool(name and name == f"vestio-{entry['version']}.apk" and (root / name).is_file())
        entry["apk_available"] = available and len(keep) < 5
        if entry["apk_available"]:
            keep.add(name)
    with tempfile.NamedTemporaryFile(dir=root, delete=False, mode="w", encoding="utf8") as out:
        json.dump(dict(latest=item, history=history), out, ensure_ascii=False, indent=2)
    temp = Path(out.name)
    temp.chmod(0o644)
    os.replace(temp, path)
    for old in root.glob("vestio-v*.apk"):
        if old.name not in keep and re.fullmatch(r"vestio-v[0-9]+\.[0-9]+\.[0-9]+\.apk", old.name):
            old.unlink()


if __name__ == "__main__":
    if sys.argv[1:] == ["plan"]:
        for key, value in plan().items():
            print(f"{key}={json.dumps(value) if isinstance(value, bool) else value}")
    elif sys.argv[1:] == ["publish"]:
        info = json.loads(Path(".release-plan.json").read_text(encoding="utf8"))
        if info["version"] != os.environ["APP_VERSION"]:
            raise ValueError("发布计划与镜像版本不匹配")
        sha = os.getenv("APK_SHA256")
        publish(Path("releases"), info, Path("releases/.incoming") if sha else None, sha)
    else:
        sys.exit("usage: release_meta.py plan|publish")
