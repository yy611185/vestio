"""Database online backup and restore utility for SQLite and PostgreSQL.

Supports:
  - SQLite hot backup via sqlite3.Connection.backup() + PRAGMA integrity_check + SHA-256
  - PostgreSQL backup/restore via pg_dump / pg_restore
"""
from __future__ import annotations

import argparse
import tempfile
import logging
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
        pattern = re.compile(re.escape(db_path.stem) + r"_\d{8}T\d{6}(?:\d{6})?Z\.sqlite3")
        for item in sorted(out_dir.glob(f"{db_path.stem}_*.sqlite3")):
            if item == backup_path or item.is_symlink() or not item.is_file() or not pattern.fullmatch(item.name):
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
    pruned = prune_postgres(path, keep_days)
    return dict(engine="postgresql", backup=str(path.resolve()), sha256=digest,
                bytes=path.stat().st_size, pruned=pruned)


def prune_postgres(path: Path, keep_days: int) -> list[str]:
    pruned = []
    if keep_days > 0:
        cutoff = datetime.now(timezone.utc) - timedelta(days=keep_days)
        for item in path.parent.glob("ledger_pg_*.dump"):
            if item == path or item.is_symlink() or not re.fullmatch(r"ledger_pg_\d{8}T\d{6}(?:\d{6})?Z\.dump", item.name):
                continue
            if item.stat().st_mtime < cutoff.timestamp():
                item.unlink()
                item.with_suffix(".dump.sha256").unlink(missing_ok=True)
                pruned.append(item.name)
    return pruned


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


def drill_postgres(path: Path):
    """Restore only into a disposable local cluster. No network or inherited PG settings."""
    verify_dump(path)
    with tempfile.TemporaryDirectory(prefix="vestio-drill-", dir="/tmp") as work:
        env = {"PATH": os.environ["PATH"], "HOME": work, "LANG": "C",
               "PGHOST": work, "PGUSER": "drill", "PGDATABASE": "postgres"}
        cluster = str(Path(work) / "data")

        def run(*args):
            subprocess.run(args, check=True, env=env, cwd=work)

        run("initdb", "-D", cluster, "-U", "drill", "--no-locale", "-E", "UTF8",
            "--auth-local=trust", "--auth-host=reject")
        ctl = ("pg_ctl", "-D", cluster, "-w")
        run(*ctl, "-o", f"-c listen_addresses='' -k {work} -c shared_buffers=16MB -c max_connections=10",
            "-l", str(Path(work) / "postgres.log"), "start")
        try:
            run("pg_restore", "--exit-on-error", "--single-transaction", "--no-owner",
                "--no-privileges", "-d", "postgres", str(path.resolve()))
            run("psql", "-X", "-v", "ON_ERROR_STOP=1", "-c",
                "SELECT (SELECT count(*) FROM users), (SELECT count(*) FROM trades), "
                "(SELECT count(*) FROM daily_snapshots); "
                "DO $$ BEGIN IF EXISTS (SELECT 1 FROM trades t LEFT JOIN accounts a "
                "ON a.id=t.account_id LEFT JOIN products p ON p.id=t.product_id "
                "WHERE a.id IS NULL OR p.id IS NULL OR t.currency<>p.currency) "
                "THEN RAISE EXCEPTION 'invalid restored trade'; END IF; END $$;")
        finally:
            run(*ctl, "-m", "fast", "stop")


def offsite(path: Path):
    if not os.environ.get("RESTIC_PASSWORD_FILE") or not os.environ.get("RESTIC_REPOSITORY"):
        raise ValueError("missing restic repository or key file")
    verify_dump(path)
    env = {k: v for k, v in os.environ.items() if not k.startswith(("PG", "POSTGRES_"))}
    subprocess.run(["restic", "--no-cache", "backup", "--host", "vestio", "--tag", "ledger",
                    str(path), str(path) + ".sha256"], env=env, check=True, timeout=7200)


def heartbeat(dsn, service):
    if service not in {"backup", "drill", "offsite"}:
        raise ValueError("unknown service")
    subprocess.run(["psql", "-X", "-v", "ON_ERROR_STOP=1", "-d", dsn, "-c",
                    f"INSERT INTO service_heartbeat(service,completed_at) VALUES ('{service}',now()) "
                    "ON CONFLICT(service) DO UPDATE SET completed_at=excluded.completed_at"],
                   check=True, timeout=30)


def daily_tasks(args):
    # A readable archive directory alone does not guarantee a usable restore.
    result = backup_postgres(args.pg_dsn, Path(args.out_dir), keep_days=0)
    print(json.dumps(result), flush=True)
    path = Path(result["backup"])
    tasks = {"backup": None, "drill": drill_postgres}
    if os.getenv("OFFSITE_ENABLED") == "1":
        tasks["offsite"] = offsite
    restored = False
    for service, action in tasks.items():
        try:
            if action:
                action(path)
                if service == "drill":
                    restored = True
            heartbeat(args.pg_dsn, service)
        except Exception:
            logging.exception("backup service failed: %s", service)
    if restored:
        pruned = prune_postgres(path, args.keep_days)
        if pruned:
            print(json.dumps({"pruned": pruned}), flush=True)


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

    for command in ("drill", "offsite"):
        sub.add_parser(command).add_argument("--backup", required=True)

    p_rs = sub.add_parser("restore", help="Restore a verified backup")
    p_rs.add_argument("--backup", required=True, help="Backup file path")
    p_rs.add_argument("--db", default="ledger.db", help="Target SQLite DB path")
    p_rs.add_argument("--pg-dsn", default=os.getenv("POSTGRES_BACKUP_DSN", ""), help="PostgreSQL libpq DSN")

    args = parser.parse_args()
    if args.cmd in ("drill", "offsite"):
        {"drill": drill_postgres, "offsite": offsite}[args.cmd](Path(args.backup))
        return
    if args.cmd == "daily":
        if not args.pg_dsn or args.keep_days < 1:
            parser.error("daily needs a PostgreSQL DSN and positive retention")
        backoff = 300
        while True:
            try:
                daily_tasks(args)
                backoff = 300
                time.sleep(86400)
            except Exception:
                logging.exception("daily backup cycle failed; retrying in %ds", backoff)
                time.sleep(backoff)
                backoff = min(backoff * 2, 3600)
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
