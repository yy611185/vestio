import csv
from datetime import timedelta
from decimal import Decimal

from sqlalchemy import text

from ledger import worker
from ledger.db import ValuationJob, initialize, now, write
from ledger.market import daily
from test_funds import post
from test_import import send, stock, xlsx
from test_ledger import check, fx


def test_recreated_account_cannot_reuse_original_check_identity(fx):
    product = fx.product("fund", "123456")
    old = fx.add_account("B")
    fx.add(product, "buy", 0, account_id=old, quantity="1", price="10")
    post(fx, "check", account=old, metric="quantity", product_id=product, actual="1")
    check(fx.ledger_call("POST", f"/accounts/{old}/manage", json={"action": "merge", "target_id": fx.account}))
    new = fx.add_account("B")
    assert new != old
    check(fx.ledger_call("POST", f"/accounts/{new}/manage", json={"action": "delete"}))
    row = stock("buy", 1, 1)
    row[:2] = ["B", "B"]
    check(send(fx, xlsx(row), "commit"))
    accounts = check(fx.ledger_call("GET", "/accounts"))
    assert not {new, old}.intersection(a["id"] for a in accounts)
    historical, = check(fx.ledger_call("GET", "/funds"))["checks"]
    assert historical["original_account_id"] == old and historical["account_id"] == fx.account


def test_check_identity_through_merges_and_export(fx):
    p = fx.product("fund", "111111")
    a, b, c = fx.account, fx.add_account("B"), fx.add_account("C")
    source = fx.ledger
    for account, qty in [(a, "8"), (b, "2")]:
        fx.add(p, "buy", 0, account_id=account, price="10", quantity=qty)
        post(fx, "check", account=account, metric="quantity", product_id=p, actual=qty)
    check(fx.ledger_call("PUT", f"/accounts/{b}", json={"platform": "renamed", "name": "new"}))
    for src, dest in [(b, a), (a, c)]:
        check(fx.ledger_call("POST", f"/accounts/{src}/manage", json=dict(action="merge", target_id=dest)))
    target = check(fx.call("POST", "/ledgers", json={"name": "next"}), 201)["id"]
    check(fx.ledger_call("POST", "/manage", json=dict(action="merge", target_id=target)))
    fx.ledger = target
    post(fx, "check", account=c, metric="quantity", product_id=p, actual="10")
    rows = check(fx.ledger_call("GET", "/funds"))["checks"]
    assert [(r["original_ledger_id"], r["original_account_id"], r["original_account_name"],
             r["expected"], r["difference"], r["account_id"]) for r in rows] == [
        (target, c, "C", "10", "0", c), (source, b, "B", "2", "0", c), (source, a, "IBKR", "8", "0", c)]
    exported = list(csv.DictReader(fx.ledger_call("GET", "/funds.csv").content.decode("utf-8-sig").splitlines()))
    assert [r["original_platform"] for r in exported] == ["C", "B", "IBKR"]


def test_upgrade_v2_only_backfills_proven_ids(fx):
    post(fx, "deposit", amount="100")
    post(fx, "check", metric="cash", actual="99")
    engine = fx.app.state.engine
    with engine.begin() as conn:
        conn.execute(text("DELETE FROM write_receipts WHERE key LIKE 'check:%'"))
    post(fx, "check", metric="cash", actual="100")
    with engine.begin() as conn:
        conn.execute(text("DELETE FROM schema_versions WHERE version>=3"))
        for column in ("original_ledger_id", "original_account_id", "original_platform", "original_account_name"):
            conn.execute(text(f"ALTER TABLE reconciliations DROP COLUMN {column}"))
        conn.execute(text("ALTER TABLE valuation_jobs DROP COLUMN heartbeat_at"))
    initialize(engine)
    initialize(engine)
    row, unknown = check(fx.ledger_call("GET", "/funds"))["checks"]
    assert unknown["original_account_id"] is None and unknown["original_ledger_id"] is None
    assert unknown["difference"] == "-1"
    assert (row["original_account_id"], row["original_ledger_id"]) == (fx.account, fx.ledger)
    assert row["original_platform"] is None and row["original_account_name"] is None


def test_removal_preview_start_and_revision(fx):
    entry = post(fx, "opening", amount="1000", day=0)
    p = fx.product("fund", "111111")
    fx.add(p, "buy", 1, quantity="8", price="100")
    post(fx, "deposit", amount="100", day=2)
    path = f"/funds/{entry['id']}"
    params = {"revision": entry["recorded_at"]}
    url = path + "/removal-preview"
    viewer = fx.register("viewer", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    check(fx.ledger_call("GET", url, params=params, user=viewer), 403)
    preview = check(fx.ledger_call("GET", url, params=params))
    assert preview["changes"] == [dict(account_id=fx.account, currency="CNY", before="300", after="100",
        old_start=str(fx.days[0]), new_start=str(fx.days[2]), excluded_trades=1)]
    post(fx, "deposit", amount="1", day=3)
    check(fx.ledger_call("DELETE", path, params=dict(params, preview_token=preview["token"])), 409)
    updated = check(fx.ledger_call("GET", url, params=params))
    check(fx.ledger_call("DELETE", path, params=dict(params, preview_token=updated["token"])), 204)
    assert fx.report()["totals"]["cash_cny"] == "101"
    assert len(check(fx.ledger_call("GET", "/trades"))) == 1


def test_transfer_counts_are_distinct_from_trades(fx):
    p = fx.product("us_stock", "AAPL")
    b = fx.add_account("B")
    fx.add(p, "buy", 0, quantity="10", price="100")
    for day in (1, 2):
        post(fx, "stock_transfer", currency="USD", product_id=p, target_id=b, day=day, quantity="5")
        r = fx.report()
        pos, = r["positions"]
        assert pos["transfer_count"] == day
    assert pos["trade_count"] == 0 and pos["last_trade_date"] is None
    closed, = r["closed_positions"]
    assert closed["trade_count"] == 1 and closed["last_trade_date"] == str(fx.days[0])
    assert closed["last_transfer_date"] == str(fx.days[2])
    assert len(check(fx.ledger_call("GET", "/trades"))) == 1


def test_stale_fx_on_exit_and_zero_cash(fx):
    p = fx.product("us_stock", "AAPL")
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.quote("US", "AAPL", "price", 0, "100")
    fx.add(p, "buy", 0, price="100", quantity="1")
    fx.add(p, "sell", 1, price="110", quantity="1")
    post(fx, "interest", currency="USD", day=2, amount="1")
    post(fx, "fee", currency="USD", day=2, amount="1")
    fx.add(p, "dividend", 3, amount="2")
    post(fx, "withdrawal", currency="USD", day=3, amount="2")
    days = check(fx.ledger_call("GET", "/analysis"))["days"]
    assert days[1]["gain"] == "70"
    assert [d["stale"] for d in days[:5]] == [False, True, True, True, False]


def test_recent_gap_backfills_drawdown_once(fx, monkeypatch):
    start = fx.days[-1] - timedelta(days=fx.days[-1].weekday()+7)
    fx.days[:3] = [start + timedelta(days=i) for i in range(3)]
    p = fx.product("fund", "111111")
    fx.quote("FUND", "111111", "nav", 0, "10")
    fx.quote("FUND", "111111", "nav", 2, "10")
    fx.add(p, "buy", 0, price="10", quantity="10")
    assert Decimal(check(fx.ledger_call("GET", "/analysis"))["drawdown"]) == 0
    calls = []
    def fetch(target, first, last):
        calls.append(target)
        day = fx.days[1]
        assert first <= day <= last
        return [dict(market="FUND", code="111111", kind="nav", currency="CNY", value=Decimal("8"),
                     as_of=daily(str(day)), business_date=day, session="nav",
                     source="mock", fetched_at=now(), status="fresh")]
    monkeypatch.setattr(worker, "historical_quotes", fetch)
    monkeypatch.setattr(worker, "collect_targets", lambda ts: [(None, [], [])] * len(ts))
    for _ in range(2):
        worker.run_cycle(fx.app.state.sessions, fx.ledger)
    assert len(calls) == 1
    assert Decimal(check(fx.ledger_call("GET", "/analysis"))["drawdown"]) == Decimal(".2")
    snap, = check(fx.ledger_call("GET", "/snapshots", params={"date": str(fx.days[1])}))
    assert snap["data"]["market_value"] == "80"


def test_valuation_lease_and_recovery(fx):
    check(fx.call("POST", "/ledgers", json={"name": "备用"}), 201)
    sessions = fx.app.state.sessions
    old = now() - timedelta(days=3)
    with sessions() as db, write(db):
        job = ValuationJob(ledger_id=fx.ledger, requested_by=fx.owner["user_id"], created_at=old,
                           started_at=old, status="running", heartbeat_at=now())
        db.add(job)
    check(fx.ledger_call("POST", "/manage", json={"action": "archive"}), 409)
    with sessions() as db, write(db):
        db.get(ValuationJob, job.id).heartbeat_at = old
    assert not worker.run_job(sessions)
    with sessions() as db:
        assert db.get(ValuationJob, job.id).status == "failed"
    check(fx.ledger_call("POST", "/manage", json={"action": "archive"}))
