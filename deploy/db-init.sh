#!/bin/sh
set -e
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
\getenv app_password LEDGER_DB_PASSWORD
CREATE ROLE ledger_app LOGIN PASSWORD :'app_password' NOSUPERUSER NOCREATEDB NOCREATEROLE;
GRANT CONNECT ON DATABASE ledger TO ledger_app;
GRANT USAGE, CREATE ON SCHEMA public TO ledger_app;
SQL
