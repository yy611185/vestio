import unittest
from pathlib import Path

RELEASE = Path(__file__).resolve().parents[2] / 'deploy' / 'release.sh'

class ReleaseSafetyTests(unittest.TestCase):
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

if __name__ == '__main__':
    unittest.main()
