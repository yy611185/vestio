import time
from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta
from decimal import Decimal

import pytest
from sqlalchemy import select

from ledger import worker
from ledger.db import Snapshot, ValuationJob, now, write
from ledger.market import daily
from test_ledger import check, fx


@pytest.fixture
def book(fx, monkeypatch):
    monkeypatch.setenv("MANUAL_VALUATION_MODE", "worker")
    monkeypatch.setenv("MANUAL_VALUATION_COOLDOWN_SECONDS", "30")
    return fx


def submit(book):
    return check(book.ledger_call("POST", "/valuations"), 202)["id"]


def status(book, job):
    return check(book.ledger_call("GET", f"/valuations/{job}"))


def test_permissions(book):
    job = submit(book)
    viewer = book.register("guest", check(book.ledger_call("POST", "/invites"), 201)["invite"])
    other = check(book.call("POST", "/ledgers", json={"name": "other"}), 201)["id"]
    check(book.call("GET", f"/ledgers/{other}/valuations/{job}"), 404)
    for method, suffix in [("POST", ""), ("GET", f"/{job}")]:
        check(book.ledger_call(method, "/valuations" + suffix, user=viewer), 403)
        for path in ["/family", "/ledgers/family", "/ledgers/0"]:
            check(book.call(method, path + "/valuations" + suffix), 403)


def test_queue(book, monkeypatch):
    sessions = book.app.state.sessions
    product = book.product("us_stock", "TEST")
    book.product("fund", "000001")
    book.add(product, "opening", 4, quantity="2", amount="10")
    job = submit(book)
    assert status(book, job)["status"] == "queued"
    day = book.days[4]

    def collect(targets):
        assert status(book, job)["status"] == "running"
        assert submit(book) == job
        assert [t[1] for t in targets] == ["HKD", "USD", "TEST"]
        return [(dict(market=m, code=c, kind=k, currency=u, value=Decimal("7.2"),
                      source="mock", as_of=daily(str(day)), business_date=day,
                      fetched_at=now(), status="fresh", session="regular"), [], None)
                for m, c, k, u in targets]

    monkeypatch.setattr("ledger.worker.historical_quotes", lambda *args: [])
    monkeypatch.setattr(worker, "collect_targets", collect)
    monkeypatch.setattr(worker, "historical_fx", lambda *args: [])
    assert worker.run_job(sessions)
    result = status(book, job)
    assert result["status"] == "completed" and result["updated_count"] == 3
    assert not worker.run_job(sessions)
    with sessions() as db:
        assert db.scalar(select(Snapshot).where(Snapshot.product_id == product))
    assert Decimal(book.report()["positions"][0]["market_value"]) == Decimal("14.4")
    assert "秒" in check(book.ledger_call("POST", "/valuations"), 429)["detail"]
    monkeypatch.setenv("MANUAL_VALUATION_COOLDOWN_SECONDS", "0")
    monkeypatch.setattr("ledger.worker.historical_quotes", lambda *args: [])
    monkeypatch.setattr(worker, "collect_targets", lambda targets: [(None, [], None)] * len(targets))
    new = submit(book)
    assert worker.run_job(sessions, new)
    assert status(book, new)["missing_count"] == 3
    position = book.report()["positions"][0]
    assert position["accounts"][0]["valuation"]["status"] == "stale_fallback"
    assert Decimal(position["market_value"]) == Decimal("14.4")


def test_concurrency_and_timeout(book):
    with ThreadPoolExecutor(4) as pool:
        jobs = list(pool.map(lambda _: submit(book), range(8)))
    assert len(set(jobs)) == 1
    sessions = book.app.state.sessions
    with sessions() as db, write(db):
        db.get(ValuationJob, jobs[0]).created_at = now() - timedelta(minutes=6)
    job = submit(book)
    assert job != jobs[0] and status(book, jobs[0])["status"] == "failed"
    with ThreadPoolExecutor(4) as pool:
        assert sum(pool.map(lambda _: worker.run_job(sessions, job, lambda *_: (2, 0, 0, 0)), range(4))) == 1


@pytest.mark.parametrize("failure", [False, True])
def test_inline(book, monkeypatch, failure):
    monkeypatch.setenv("MANUAL_VALUATION_MODE", "inline")

    def runner(sessions, ledger_id):
        if failure:
            raise RuntimeError("private")
        return 2, 1, 1, 4

    book.app.state.valuation_runner = runner
    job = submit(book)
    for _ in range(100):
        result = status(book, job)
        if result["finished_at"]:
            break
        time.sleep(.02)
    assert result["status"] == ("failed" if failure else "completed")
    assert "private" not in result["message"]
    assert result["history_fx_count"] == (0 if failure else 4)


def test_poll_only_fills_history_for_requested_ledger(book, monkeypatch):
    sessions = book.app.state.sessions
    first = book.ledger
    other = check(book.call("POST", "/ledgers", json={"name": "other"}), 201)["id"]
    book.ledger = other
    account = book.add_account("other")
    book.add(book.product("us_stock", "OTHER"), "opening", 0, account, quantity="1", amount="1")
    book.ledger = first
    book.add(book.product("us_stock", "HELD"), "opening", 4, quantity="1", amount="10")
    job = submit(book)
    day = book.days[4]
    calls = []

    def history(currency, start, end):
        calls.append((currency, start, end))
        return [dict(market="FX", code=currency, kind="fx", currency="CNY", value=Decimal("7.01"),
                     as_of=daily(str(day)), business_date=day, session="daily_reference",
                     source="mock", fetched_at=now(), status="fresh")]

    def collect(targets):
        assert [t[1] for t in targets] == ["HKD", "USD", "HELD"]
        return [(None, [], None)] * len(targets)

    def stop(delay):
        assert delay == 1.5
        raise StopIteration

    monkeypatch.setattr("ledger.worker.historical_quotes", lambda *args: [])
    monkeypatch.setattr(worker, "collect_targets", collect)
    monkeypatch.setattr(worker, "historical_fx", history)
    monkeypatch.setattr(worker, "time", type("Clock", (), {"sleep": staticmethod(stop)}))
    with pytest.raises(StopIteration):
        worker.poll_jobs(sessions)
    assert calls == [("USD", day - timedelta(days=7), day)]
    result = status(book, job)
    assert result["history_fx_count"] == 1 and result["missing_count"] == 3
    assert book.report()["positions"][0]["accounts"][0]["valuation"]["status"] == "pending_valuation"
    with sessions() as db:
        snapshot = db.scalar(select(Snapshot).where(Snapshot.account_id == book.account, Snapshot.date == day))
        assert Decimal(snapshot.data["cost_cny"]) == Decimal("70.10")


@pytest.mark.parametrize("replacement", [False, True])
def test_expired_runner_cannot_publish_late_result(book, monkeypatch, replacement):
    sessions = book.app.state.sessions
    book.add(book.product("fund", "100001"), "buy", 0, price="1", quantity="1")
    job = submit(book)

    def replace(targets):
        with sessions() as db, write(db):
            running = db.get(ValuationJob, job)
            assert running.heartbeat_at == running.started_at
            running.heartbeat_at = now() - timedelta(minutes=6)
        if replacement:
            assert submit(book) != job
        return [(None, [], None)] * len(targets)

    def delayed(target, start, end):
        return [dict(market="FUND", code="100001", kind="nav", currency="CNY", value=Decimal("1"),
                     as_of=daily(str(start)), business_date=start, session="nav",
                     source="mock", fetched_at=now(), status="fresh")]

    monkeypatch.setattr(worker, "historical_quotes", delayed)
    monkeypatch.setattr(worker, "collect_targets", replace)
    assert worker.run_job(sessions, job)
    assert status(book, job)["status"] == "failed"
    with sessions() as db:
        assert db.scalar(select(worker.Probe)) is None
        assert db.scalar(select(worker.Quote)) is None


def test_late_heartbeat_cannot_revive_lost_lease(book):
    job = submit(book)
    sessions = book.app.state.sessions

    def stalled(sessions, ledger_id):
        with sessions() as db, write(db):
            db.get(ValuationJob, job).heartbeat_at = now() - timedelta(minutes=6)
        ticks = iter((False, True))
        stop = type("Stop", (), {"wait": lambda self, delay: next(ticks)})()
        worker.keep_alive(sessions, job, stop)
        return 1, 0, 0, 0

    worker.run_job(sessions, job, stalled)
    assert status(book, job)["status"] == "failed"
