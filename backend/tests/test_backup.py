import os
from pathlib import Path
from types import SimpleNamespace

from scripts import backup_restore as backup


def test_daily_retention_requires_restorable_dump(tmp_path, monkeypatch):
    old = tmp_path / "ledger_pg_20220101T000000Z.dump"
    old.write_bytes(b"old")
    checksum = old.with_suffix(".dump.sha256")
    checksum.write_text(backup.sha256_file(old))
    os.utime(old, (1, 1))
    args = SimpleNamespace(pg_dsn="fixture", out_dir=tmp_path, keep_days=1)
    completed = []

    def fake_dump(command, **kwargs):
        assert command[0] == "pg_dump"
        Path(command[command.index("--file") + 1]).write_bytes(b"new")

    def fail_drill(path):
        raise RuntimeError("restore failed")

    monkeypatch.setattr(backup.subprocess, "run", fake_dump)
    monkeypatch.setattr(backup, "heartbeat", lambda dsn, service: completed.append(service))
    monkeypatch.setattr(backup, "verify_dump", lambda path, checksum: backup.sha256_file(path))
    monkeypatch.setattr(backup, "drill_postgres", fail_drill)
    monkeypatch.setenv("OFFSITE_ENABLED", "1")
    monkeypatch.setattr(backup, "offsite", lambda path: None)
    backup.daily_tasks(args)
    assert completed == ["backup", "offsite"]
    assert old.exists() and checksum.exists()

    monkeypatch.setattr(backup, "drill_postgres", lambda path: None)
    backup.daily_tasks(args)
    assert completed[-3:] == ["backup", "drill", "offsite"]
    assert not old.exists() and not checksum.exists()
    assert len(list(tmp_path.glob("*.dump"))) == 2


def test_sqlite_retention_ignores_sibling_prefix_files(tmp_path):
    import sqlite3

    src = tmp_path / "ledger.sqlite3"
    conn = sqlite3.connect(str(src))
    conn.execute("CREATE TABLE t (id INTEGER PRIMARY KEY)")
    conn.commit()
    conn.close()

    out = tmp_path / "backups"
    out.mkdir()
    expired_backup = out / "ledger_20220101T000000Z.sqlite3"
    sibling_archive = out / "ledger_archive.sqlite3"
    sibling_other = out / "ledger_test_20220101T000000Z.sqlite3"
    for p in (expired_backup, sibling_archive, sibling_other):
        p.write_bytes(b"placeholder")
        os.utime(p, (1, 1))

    result = backup.backup_sqlite(src, out, keep_days=1)
    assert str(expired_backup) in result["pruned"]
    assert not expired_backup.exists()
    assert sibling_archive.exists()
    assert sibling_other.exists()
