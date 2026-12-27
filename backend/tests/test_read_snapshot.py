"""Force a second HTTP transaction between the reads of a single request."""
from io import BytesIO
from time import monotonic

from openpyxl import load_workbook
import pytest

from ledger import api, cash, queries
from test_funds import post
from test_ledger import check, fx


@pytest.fixture
def ledger(fx):
    engine = fx.app.state.engine
    if engine.dialect.name == "sqlite":
        # Allow the independent writer to commit before the reader finishes.
        with engine.connect() as conn:
            assert conn.exec_driver_sql("PRAGMA journal_mode=WAL").scalar() == "wal"
    fx.fund = fx.product("fund", "123456")
    fx.quote("FUND", "123456", "nav", 0, "10")
    post(fx, "deposit", amount="100", day=0)
    return fx


def interleave(monkeypatch, module, name, mutate):
    original = getattr(module, name)

    def between(db, *args, **kwargs):
        monkeypatch.setattr(module, name, original)
        if db.bind.dialect.name == "postgresql":
            assert db.connection().exec_driver_sql("SHOW transaction_isolation").scalar() == "repeatable read"
            assert db.connection().exec_driver_sql("SHOW transaction_read_only").scalar() == "on"
        start = monotonic()
        mutate()
        print(f"{db.bind.dialect.name} {name} writer including HTTP: {monotonic()-start:.3f}s")
        return original(db, *args, **kwargs)

    monkeypatch.setattr(module, name, between)


@pytest.mark.parametrize("family", [False, True])
def test_atomic_portfolio(ledger, monkeypatch, family):
    f = ledger
    interleave(monkeypatch, cash, "cash_summary", lambda: f.add(f.fund, "buy", 1, quantity="2", price="10"))
    r = check(f.call("GET", "/family/portfolio")) if family else f.report()
    assert r["positions"] == [] and r["totals"]["net_assets_cny"] == "100"
    assert f.report()["totals"]["cash_cny"] == "80"


def test_deleted_during_history(ledger, monkeypatch):
    f = ledger
    t = f.add(f.fund, "buy", 1, quantity="2", price="10")
    interleave(monkeypatch, queries, "trades_for", lambda: check(f.ledger_call(
        "DELETE", f"/trades/{t['id']}", params={"revision": t["recorded_at"]}), 204))
    assert check(f.ledger_call("GET", "/trades")) == [t]
    assert check(f.ledger_call("GET", "/trades")) == []


def test_corrected_during_export(ledger, monkeypatch):
    f = ledger
    t = f.add(f.fund, "buy", 1, quantity="2", price="10")
    interleave(monkeypatch, api, "portfolio", lambda: check(f.ledger_call(
        "PUT", f"/trades/{t['id']}", params={"revision": t["recorded_at"]},
        json=f.payload(f.fund, "buy", 1, quantity="3", price="10"))))
    book = load_workbook(BytesIO(f.ledger_call("GET", "/export/xlsx").content))
    for sheet in book:
        headers, row = sheet.values
        assert row[headers.index("quantity")] == "2"
    assert f.report()["positions"][0]["quantity"] == "3"
    assert any(e["action"] == "export.xlsx" for e in check(f.ledger_call("GET", "/events")))
