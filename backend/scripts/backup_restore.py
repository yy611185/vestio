"""Database online backup and restore utility for SQLite and PostgreSQL.

Supports:
  - SQLite hot backup via sqlite3.Connection.backup() + PRAGMA integrity_check + SHA-256
  - PostgreSQL backup/restore via pg_dump / pg_restore
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import time
import sqlite3
import subprocess
from datetime import datetime, timedelta, timezone
from pathlib import Path


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def check_sqlite_integrity(path: Path) -> str:
    conn = sqlite3.connect(str(path))
    try:
        row = conn.execute("PRAGMA integrity_check").fetchone()
        result = row[0] if row else "unknown"
        if result != "ok":
            raise RuntimeError(f"SQLite integrity check failed for {path}: {result}")
        return result
    finally:
        conn.close()


def backup_sqlite(db_path: Path, out_dir: Path, keep_days: int) -> dict:
    if not db_path.exists():
        raise FileNotFoundError(f"Source SQLite database not found: {db_path}")
    out_dir.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    backup_path = out_dir / f"{db_path.stem}_{stamp}.sqlite3"
    tmp_path = backup_path.with_suffix(".sqlite3.tmp")

    src = sqlite3.connect(str(db_path))
    dst = sqlite3.connect(str(tmp_path))
    try:
        src.backup(dst)
        dst.commit()
    finally:
        dst.close()
        src.close()

    integrity = check_sqlite_integrity(tmp_path)
    tmp_path.replace(backup_path)
    digest = sha256_file(backup_path)

    pruned: list[str] = []
    if keep_days > 0:
        cutoff = datetime.now(timezone.utc) - timedelta(days=keep_days)
        for item in sorted(out_dir.glob(f"{db_path.stem}_*.sqlite3")):
            if item == backup_path:
                continue
            mtime = datetime.fromtimestamp(item.stat().st_mtime, tz=timezone.utc)
            if mtime < cutoff:
                item.unlink()
                pruned.append(str(item))

    return {
        "engine": "sqlite",
        "source": str(db_path.resolve()),
        "backup": str(backup_path.resolve()),
        "bytes": backup_path.stat().st_size,
        "sha256": digest,
        "integrity": integrity,
        "pruned": pruned,
    }


def restore_sqlite(backup_path: Path, target_path: Path) -> dict:
    if target_path.exists() or any(Path(str(target_path) + ext).exists() for ext in ("-wal", "-shm", "-journal")):
        raise FileExistsError("Restore to a new SQLite path")
    if not backup_path.exists():
        raise FileNotFoundError(f"Backup file not found: {backup_path}")
    integrity = check_sqlite_integrity(backup_path)
    target_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_restore = target_path.with_suffix(target_path.suffix + ".restoring")

    src = sqlite3.connect(str(backup_path))
    dst = sqlite3.connect(str(tmp_restore))
    try:
        src.backup(dst)
        dst.commit()
    finally:
        dst.close()
        src.close()

    check_sqlite_integrity(tmp_restore)
    tmp_restore.replace(target_path)

    return {
        "engine": "sqlite",
        "restored_from": str(backup_path.resolve()),
        "target": str(target_path.resolve()),
        "bytes": target_path.stat().st_size,
        "sha256": sha256_file(target_path),
        "integrity": integrity,
    }


def verify_dump(path: Path, checksum: bool = True) -> str:
    digest = sha256_file(path)
    if checksum and Path(str(path) + ".sha256").read_text(encoding="ascii").strip() != digest:
        raise ValueError("PostgreSQL archive checksum mismatch")
    subprocess.run(["pg_restore", "--list", str(path)], stdout=subprocess.DEVNULL, check=True)
    return digest


def backup_postgres(dsn: str, out_dir: Path, keep_days: int = 14) -> dict:
    out_dir.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    path = out_dir / f"ledger_pg_{stamp}.dump"
    tmp = path.with_suffix(".part")
    try:
        subprocess.run(["pg_dump", "--format=custom", "--file", str(tmp), "--dbname", dsn], check=True)
        digest = verify_dump(tmp, checksum=False)
        tmp.replace(path)
        path.with_suffix(".dump.sha256").write_text(digest + "\n", encoding="ascii")
    finally:
        tmp.unlink(missing_ok=True)
    pruned = []
    if keep_days > 0:
        cutoff = datetime.now(timezone.utc) - timedelta(days=keep_days)
        for item in out_dir.glob("ledger_pg_*.dump"):
            if item == path or item.is_symlink() or not re.fullmatch(r"ledger_pg_\d{8}T\d{6}(?:\d{6})?Z\.dump", item.name):
                continue
            if item.stat().st_mtime < cutoff.timestamp():
                item.unlink()
                item.with_suffix(".dump.sha256").unlink(missing_ok=True)
                pruned.append(item.name)
    return dict(engine="postgresql", backup=str(path.resolve()), sha256=digest,
                bytes=path.stat().st_size, pruned=pruned)


def restore_postgres(backup_path: Path, dsn: str) -> dict:
    digest = verify_dump(backup_path)
    # Intentionally no --clean. A non-empty ledger must not be overwritten.
    subprocess.run(["pg_restore", "--exit-on-error", "--single-transaction",
                    "--no-owner", "--no-privileges", "--dbname", dsn, str(backup_path)], check=True)
    subprocess.run(["psql", "-X", "-v", "ON_ERROR_STOP=1", "-d", dsn, "-c",
                    "SELECT (SELECT count(*) FROM users) AS users, "
                    "(SELECT count(*) FROM trades) AS trades, "
                    "(SELECT count(*) FROM daily_snapshots) AS snapshots"], check=True)
    return dict(engine="postgresql", restored_from=str(backup_path.resolve()), sha256=digest)


def main() -> None:
    os.umask(0o077)
    parser = argparse.ArgumentParser(description="Ledger database backup & restore utility")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_bk = argparse.ArgumentParser(add_help=False)
    p_bk.add_argument("--db", default="ledger.db", help="SQLite DB path (ignored if --pg-dsn is set)")
    p_bk.add_argument("--pg-dsn", default=os.getenv("POSTGRES_BACKUP_DSN", ""), help="PostgreSQL libpq DSN")
    p_bk.add_argument("--out-dir", default="backups", help="Backup output directory")
    p_bk.add_argument("--keep-days", type=int, default=int(os.getenv("BACKUP_KEEP_DAYS", "14")), help="Retention in days")

    sub.add_parser("backup", parents=[p_bk])
    sub.add_parser("daily", parents=[p_bk])

    p_rs = sub.add_parser("restore", help="Restore a verified backup")
    p_rs.add_argument("--backup", required=True, help="Backup file path")
    p_rs.add_argument("--db", default="ledger.db", help="Target SQLite DB path")
    p_rs.add_argument("--pg-dsn", default=os.getenv("POSTGRES_BACKUP_DSN", ""), help="PostgreSQL libpq DSN")

    args = parser.parse_args()
    if args.cmd == "daily":
        if not args.pg_dsn or args.keep_days < 1:
            parser.error("daily needs a PostgreSQL DSN and positive retention")
        while True:
            print(json.dumps(backup_postgres(args.pg_dsn, Path(args.out_dir), args.keep_days)), flush=True)
            time.sleep(86400)
    if args.cmd == "backup":
        result = backup_postgres(args.pg_dsn, Path(args.out_dir), args.keep_days) if args.pg_dsn else backup_sqlite(
            Path(args.db), Path(args.out_dir), args.keep_days
        )
    else:
        result = restore_postgres(Path(args.backup), args.pg_dsn) if args.pg_dsn else restore_sqlite(
            Path(args.backup), Path(args.db)
        )
    print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    main()
