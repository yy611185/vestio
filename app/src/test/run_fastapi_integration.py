"""Run from the project root: backend/.venv/Scripts/python.exe -B app/src/test/run_fastapi_integration.py."""
import asyncio
import hashlib
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
from decimal import Decimal
from tempfile import TemporaryDirectory
from threading import Thread
from time import monotonic, sleep

import uvicorn

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "backend"))

from ledger.api import create_app, issue
from ledger.calc import today
from ledger.db import write
from ledger.market import daily, record


def main():
    with TemporaryDirectory() as temp:
        os.environ["RELEASES_DIR"] = temp
        apk = Path(temp) / "vestio-v1.0.1.apk"
        apk.write_bytes(b"abc")
        release = dict(version="v1.0.1", version_code=10001, released_at="2026-12-18T00:00:00Z",
                       notes="测试", apk_available=True, apk_filename=apk.name, apk_size=3,
                       apk_sha256=hashlib.sha256(apk.read_bytes()).hexdigest())
        (Path(temp) / "manifest.json").write_text(json.dumps(dict(latest=release, history=[release])))
        app = create_app("sqlite:///" + (Path(temp) / "ledger.db").as_posix())
        app.state.valuation_runner = lambda sessions, ledger_id: (4, 0, 1, 0)
        os.environ["MANUAL_VALUATION_MODE"] = "inline"
        os.environ["MANUAL_VALUATION_COOLDOWN_SECONDS"] = "30"
        try:
            return run_tests(app)
        finally:
            app.state.engine.dispose()


def run_tests(app):
    day = today()
    with app.state.sessions() as db, write(db):
        invite = issue(db, None)["invite"]
        for target, value, source in [
            (("US", "AAPL", "price", "USD"), "40.125", "fixture-stock"),
            (("HK", "00700", "price", "HKD"), "222.50", "fixture-hk"),
            (("FX", "HKD", "fx", "CNY"), "0.91", "fixture-hkd"),
            (("FX", "USD", "fx", "CNY"), "7.25", "fixture-fx"),
        ]:
            market, code, kind, currency = target
            record(db, target, dict(
                market=market, code=code, kind=kind, currency=currency,
                value=Decimal(value), annualized=None, as_of=daily(str(day)),
                session="regular", fetched_at=daily(str(day)), business_date=day,
                source=source, status="fresh",
            ))

    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen()
        port = listener.getsockname()[1]
        server = uvicorn.Server(uvicorn.Config(app, access_log=True))
        def serve():
            loop_factory = asyncio.SelectorEventLoop if os.name == "nt" else None
            asyncio.run(server.serve(sockets=[listener]), loop_factory=loop_factory)

        thread = Thread(target=serve, daemon=True)
        thread.start()
        try:
            deadline = monotonic() + 10
            while not server.started and thread.is_alive() and monotonic() < deadline:
                sleep(0.05)
            if not server.started:
                raise RuntimeError("FastAPI fixture did not start")
            env = os.environ | {
                "LEDGER_ANDROID_TEST_ADDRESS": f"http://127.0.0.1:{port}",
                "LEDGER_ANDROID_TEST_INVITE": invite,
            }
            command = ["cmd.exe", "/c", "gradlew.bat"] if os.name == "nt" else ["./gradlew"]
            return subprocess.call(command + ["testDebugUnitTest"], cwd=ROOT, env=env)
        finally:
            server.should_exit = True
            thread.join(timeout=10)


if __name__ == "__main__":
    sys.exit(main())
