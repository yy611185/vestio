import csv
from decimal import Decimal
from io import BytesIO

import httpx
import pytest
from openpyxl import load_workbook

from ledger.db import Product, initialize, write
from ledger.market import daily, hong_kong
from ledger.worker import run_cycle
from test_import import send, xlsx
from test_ledger import amounts, check, fx


def register(fx, code="0700.HK", market="HKEX", currency="HKD"):
    return fx.ledger_call("POST", "/products", json=dict(
        kind="hk_stock", code=code, market=market, currency=currency, name="腾讯"))


def test_hk_quote_identity_and_time():
    def reply(request):
        assert request.url.path.endswith("/0700.HK")
        return httpx.Response(200, text=body)

    body = ('{"chart":{"result":[{"meta":{"currency":"HKD","symbol":"0700.HK",'
            '"regularMarketTime":1735781400,"regularMarketPrice":123.456789012345678901}}]}}')
    with httpx.Client(transport=httpx.MockTransport(reply)) as client:
        price, _, timestamp, day, session, source = hong_kong(client, "00700")
        assert price == Decimal("123.456789012345678901")
        assert str(day) == "2025-01-02" and str(timestamp.tzinfo) == "Asia/Hong_Kong"
        assert session == "regular" and source == "Yahoo Finance HK"
        body = body.replace("HKD", "USD")
        with pytest.raises(ValueError):
            hong_kong(client, "00700")


def test_fifo_export_and_replay(fx):
    product = check(register(fx), 201)
    assert (product["market"], product["code"]) == ("HK", "00700")
    assert check(register(fx, "00700", "HK"), 201) == product
    assert register(fx, "00000").status_code == register(fx, "AAPL").status_code == 422
    assert register(fx, currency="USD").status_code == register(fx, market="NASDAQ").status_code == 422
    hk = product["id"]
    for i, rate in enumerate(["0.6", "0.7", "0.8", "0.9", "1", "1.1"]):
        fx.quote("FX", "HKD", "fx", i, rate)
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.quote("HK", "00700", "price", 5, "40")
    opening = fx.add(hk, "opening", 0, quantity="10", amount="100")
    fx.add(hk, "buy", 1, quantity="5", price="20", fee="5")
    sale = fx.add(hk, "sell", 2, quantity="12", price="30", fee="10")
    amounts(sale, cash=350, realized=208, realized_cny="190.6", fx_rate="0.8")
    fx.add(hk, "dividend", 3, amount="10", fee="2")
    fx.add(hk, "reinvest", 4, amount="30", quantity="1")
    split = fx.add(hk, "split", 5, ratio="2")
    pos = fx.report()["positions"][0]
    amounts(pos, quantity=8, cost=93, cost_cny="74.1", market_value=320,
            market_value_cny=352, dividends=38, dividends_cny="37.2", unrealized=227,
            unrealized_cny="277.9", total_pnl=473, total_pnl_cny="505.7")
    assert pos["accounts"][0]["cost_method"] == "fifo"
    viewer = fx.register("viewer", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    assert len(check(fx.ledger_call("GET", "/trades", user=viewer))) == 6
    assert fx.ledger_call("DELETE", f"/trades/{split['id']}", params={"revision": split["recorded_at"]}, user=viewer).status_code == 403
    for ext in ("csv", "xlsx"):
        assert fx.ledger_call("GET", "/export/" + ext, user=viewer).status_code == 403
    rows = list(csv.DictReader(fx.ledger_call("GET", "/export/csv").content.decode("utf-8-sig").splitlines()))
    assert {r["currency"] for r in rows} == {"HKD"}
    amounts(next(r for r in rows if r["kind"] == "sell"), realized_cny="190.6", cash_cny=280)
    book = load_workbook(BytesIO(fx.ledger_call("GET", "/export/xlsx").content))
    for sheet in book:
        values = iter(sheet.values)
        headers = next(values)
        records = [dict(zip(headers, row)) for row in values]
        assert all(row["currency"] == "HKD" for row in records)
        if sheet.title == "持仓":
            amounts(records[0], market_value=320, market_value_cny=352)
        else:
            amounts(next(r for r in records if r["kind"] == "sell"), realized_cny="190.6")
    check(fx.ledger_call("PUT", f"/trades/{opening['id']}", params={"revision": opening["recorded_at"]},
                         json=fx.payload(hk, "opening", 0, quantity="10", amount="200")))
    assert fx.ledger_call("DELETE", f"/trades/{split['id']}", params={"revision": split["recorded_at"]}).status_code == 204
    snap = check(fx.ledger_call("GET", "/snapshots", params={"date": str(fx.days[5])}))[0]
    amounts(snap["data"], realized=108, realized_cny="130.6", quantity=4)
    fx.add(hk, "buy", 5, account_id=fx.add_account("长桥"), quantity="1", price="50")
    assert len(fx.report()["positions"][0]["accounts"]) == 2


def test_hk_import(fx):
    buy = ["IBKR", "IBKR", "港股", None, 700, "腾讯", None, fx.days[0], "买入", 2, "10.25"]
    sell = ["IBKR", "IBKR", "hk_stock", "HKEX", "0700.HK", "腾讯", "HKD", fx.days[1], "卖出", 3, 20]
    assert send(fx, xlsx(buy, sell), "commit").status_code == 422
    assert not fx.report()["positions"]
    sell[9] = 1
    data = xlsx(buy, sell)
    assert len(check(send(fx, data))["new_products"]) == 1
    assert check(send(fx, data, "commit"))["created_products"] == 1
    amounts(fx.report()["positions"][0], cost="10.25", realized="9.75")
    assert check(send(fx, data))["summary"]["duplicate_rows"] == 2


def test_historical_worker(fx, monkeypatch):
    hk = check(register(fx), 201)["id"]
    fx.add(hk, "buy", 1, quantity="2", price="100")
    assert fx.report()["hkd_cny"]["status"] == "pending_valuation"
    def history(currency, start, end):
        assert currency == "HKD" and start < end == fx.days[4]
        return [dict(market="FX", code=currency, kind="fx", currency="CNY",
                     value=Decimal("0.91234567890123456789"), source="fixture",
                     as_of=daily(str(fx.days[0])), business_date=fx.days[0],
                     fetched_at=daily(str(fx.days[5])), session="daily_reference", status="fresh")]
    monkeypatch.setattr("ledger.worker.historical_fx", history)
    monkeypatch.setattr("ledger.worker.historical_quotes", lambda *args: [])
    monkeypatch.setattr("ledger.worker.collect_targets", lambda ts: [(None, [], []) for _ in ts])
    fx.quote("HK", "00700", "price", 4, "110")
    run_cycle(fx.app.state.sessions)
    account = fx.report()["positions"][0]["accounts"][0]
    assert account["valuation"]["status"] == account["fx"]["status"] == "stale_fallback"
    rate = check(fx.call("GET", "/fx", params={"currency": "HKD", "day": str(fx.days[1])}))
    assert rate["value"] == "0.91234567890123456789"
    snap = check(fx.ledger_call("GET", "/snapshots", params={"date": str(fx.days[1])}))[0]
    amounts(snap["data"], cost_cny="182.469135780246913578")


def test_legacy_stock_migration(fx):
    product = check(fx.ledger_call("POST", "/products", json=dict(
        kind="stock", market="NASDAQ", name="苹果", code="AAPL", currency="USD")), 201)
    assert product["kind"] == "us_stock"
    fx.add(product["id"], "buy", 5, quantity="1", price="10")
    with fx.app.state.sessions() as db, write(db):
        db.get(Product, product["id"]).kind = "stock"
    initialize(fx.app.state.engine)
    initialize(fx.app.state.engine)
    pos = fx.report()["positions"][0]
    assert pos["kind"] == "us_stock" and pos["product_id"] == product["id"]
    amounts(pos, cost=10)
