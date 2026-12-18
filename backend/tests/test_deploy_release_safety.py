import io
import os
import unittest
from contextlib import redirect_stdout
from unittest.mock import patch
from pathlib import Path

RELEASE = Path(__file__).resolve().parents[2] / 'deploy' / 'release.sh'

class ReleaseSafetyTests(unittest.TestCase):
    def probe(self, service, **env):
        text = RELEASE.read_text(encoding="utf-8")
        snippet = text.split(f" {service} -c '\n", 1)[1].split("\n' | tr", 1)[0]
        output = io.StringIO()
        with patch.dict(os.environ, env, clear=True), redirect_stdout(output):
            exec(snippet, {})
        return output.getvalue().strip()

    def test_effective_database_targets(self):
        for db in ("ledger", "restored_42"):
            expected = f"db|5432|{db}"
            self.assertEqual(self.probe("init", POSTGRES_HOST="db", POSTGRES_DB=db), expected)
            self.assertEqual(self.probe("init", DATABASE_URL=f"postgresql+psycopg://db/{db}"), expected)
            for dsn in (db, f"host=db dbname={db}", f"postgresql://db:5432/{db}"):
                self.assertEqual(self.probe("backup", PGHOST="db", POSTGRES_BACKUP_DSN=dsn), expected)

    def test_ambiguous_database_targets_abort_before_migration(self):
        for dsn in ("", " ledger ", "postgresql://db//ledger", "postgresql://db/ledger?host=other",
                    "postgresql://db/ledger?port=5433", "dbname=ledger hostaddr=192.0.2.1",
                    "dbname=ledger host=other host=db", "postgresql://db:0/ledger"):
            with self.subTest(dsn=dsn), self.assertRaises(SystemExit):
                self.probe("backup", PGHOST="db", POSTGRES_BACKUP_DSN=dsn)
        for url in ("", "postgresql+psycopg://db//ledger", "postgresql://db/ledger?host=other"):
            with self.subTest(url=url), self.assertRaises(SystemExit):
                self.probe("init", DATABASE_URL=url)
        for key in ("PGHOSTADDR", "PGSERVICE", "PGDATABASE", "PGPORT"):
            with self.subTest(key=key), self.assertRaises(SystemExit):
                self.probe("init", POSTGRES_HOST="db", POSTGRES_DB="ledger", **{key: "other"})
            with self.subTest(key=key), self.assertRaises(SystemExit):
                self.probe("backup", PGHOST="db", POSTGRES_BACKUP_DSN="ledger", **{key: "other"})

    def test_no_global_image_pruning(self):
        self.assertNotIn('docker image prune', RELEASE.read_text(encoding="utf-8"))

    def test_no_orphan_container_removal(self):
        self.assertNotIn('--remove-orphans', RELEASE.read_text(encoding="utf-8"))

    def test_init_is_one_off_without_stopping_database(self):
        text = RELEASE.read_text(encoding="utf-8")
        self.assertIn('run --rm --no-deps init', text)
        self.assertNotIn('--exit-code-from init', text)

    def test_legacy_stock_writers_stop_before_init(self):
        text = RELEASE.read_text(encoding="utf-8")
        stop = text.index('stop api market')
        self.assertLess(text.index("WHERE kind = 'stock'"), stop)
        self.assertLess(stop, text.index("run --rm --no-deps init"))

    def test_database_probe_must_fail_closed(self):
        self.assertNotIn("2>/dev/null | tr -d '[:space:]' || true", RELEASE.read_text(encoding="utf-8"))

    def test_registry_login_is_isolated_from_user_credentials(self):
        text = RELEASE.read_text(encoding="utf-8")
        self.assertIn('export DOCKER_CONFIG=', text)
        self.assertNotIn('docker logout ghcr.io', text)

    def test_database_checks_follow_compose_target_db(self):
        text = RELEASE.read_text(encoding="utf-8")
        self.assertNotIn('-d ledger', text)
        self.assertIn('DATABASE_URL', text)
        self.assertIn('POSTGRES_DB', text)
        self.assertIn('POSTGRES_BACKUP_DSN', text)
        self.assertIn('APP_HOST', text)
        self.assertIn('BACKUP_HOST', text)
        self.assertIn('-d "${APP_DB}"', text)
        self.assertLess(text.index('RESTORE_WRITERS_ON_ERROR=1'), text.index('stop api market'))

if __name__ == '__main__':
    unittest.main()
