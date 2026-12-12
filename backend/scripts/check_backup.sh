#!/bin/sh
# Standalone integration check as an unprivileged user. All data stays in a temporary directory.
set -eu
umask 077
root=$(mktemp -d /tmp/vestio-backup-check.XXXXXXXX)
script=${BACKUP_SCRIPT:-/backup_restore.py}
export PGHOST="$root" PGDATABASE=postgres PGUSER=fixture HOME="$root"
unset PGSERVICE PGHOSTADDR PGPASSWORD PGPORT RESTIC_PASSWORD RESTIC_PASSWORD_COMMAND
export RESTIC_REPOSITORY="$root/repo" RESTIC_PASSWORD_FILE="$root/key"
cd "$root"
initdb -D db -U fixture --no-locale -E UTF8 --auth-local=trust --auth-host=reject >/dev/null
pg_ctl -D db -w -o "-c listen_addresses='' -k $root" -l db.log start
cleanup() {
    pg_ctl -D db -w -m fast stop
    case "$root" in /tmp/vestio-backup-check.????????) rm -rf -- "$root" ;; esac
}
trap cleanup EXIT
psql -X -v ON_ERROR_STOP=1 <<'SQL'
CREATE TABLE service_heartbeat(service text PRIMARY KEY, completed_at timestamptz);
CREATE TABLE users(id int);
CREATE TABLE accounts(id int);
CREATE TABLE products(id int, currency text);
CREATE TABLE trades(account_id int, product_id int, currency text);
CREATE TABLE daily_snapshots(id int);
INSERT INTO accounts VALUES (1);
INSERT INTO products VALUES (2, 'USD');
INSERT INTO trades VALUES (1, 2, 'USD');
SQL
python3 "$script" backup --pg-dsn postgres --out-dir "$root/archive"
set -- "$root"/archive/*.dump
dump="$1"
python3 "$script" drill --backup "$dump"
head -c 32 /dev/urandom | base64 > "$RESTIC_PASSWORD_FILE"
restic --no-cache init
OFFSITE_ENABLED=1 python3 - "$script" "$root/daily" <<'PY'
import runpy
import sys
from types import SimpleNamespace

daily = runpy.run_path(sys.argv[1])["daily_tasks"]
daily(SimpleNamespace(pg_dsn="postgres", out_dir=sys.argv[2], keep_days=1))
PY
test "$(psql -X -Atc 'SELECT count(*) FROM service_heartbeat')" = 3
set -- "$root"/daily/*.dump
dump="$1"
restic --no-cache restore latest --target "$root/recovered"
cmp "$dump" "$root/recovered$dump"
cmp "$dump.sha256" "$root/recovered$dump.sha256"
echo "Backup, isolated restore and encrypted round trip passed"
