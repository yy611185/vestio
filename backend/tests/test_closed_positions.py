import csv
from io import BytesIO

import pytest
from openpyxl import load_workbook

from ledger import worker
from test_hk import register
from test_ledger import amounts, check, fx


@pytest.mark.parametrize("kind", ["us_stock", "hk_stock", "fund", "qdii"])
def test_closed_without_quote(fx, kind):
    product = (check(register(fx), 201)["id"] if kind == "hk_stock" else
               fx.product(kind, "AAPL" if kind == "us_stock" else "270002"))
    fx.add(product, "buy", 0, quantity="2", price="10")
    sale = fx.add(product, "sell", 1, quantity="2", price="12")
    report = fx.report()
    assert not report["positions"]
    pos, = report["closed_positions"]
    assert pos["trade_count"] == 2 and pos["last_trade_date"] == str(fx.days[1])
    amounts(pos, quantity=0, cost=0, cost_cny=0, market_value=0, market_value_cny=0,
            unrealized=0, unrealized_cny=0, realized=4, total_pnl=4)
    amounts(report["totals"], market_value_cny=0, unrealized_cny=0)
    if kind.endswith("stock"):
        assert report["totals"]["total_pnl_cny"] is None
    else:
        amounts(report["totals"], total_pnl_cny=4)
    check(fx.ledger_call("DELETE", f"/trades/{sale['id']}", params={"revision": sale["recorded_at"]}), 204)
    assert not fx.report()["closed_positions"]
    amounts(fx.report()["positions"][0], quantity=2)


def test_manual_valuation_skips_closed_quotes_but_requests_history(fx, monkeypatch):
    stock = fx.product("us_stock", "SOLD")
    fx.add(stock, "buy", 0, quantity="1", price="10")
    fx.add(stock, "sell", 1, quantity="1", price="15")
    currencies = []

    def collect(targets):
        assert {t[1] for t in targets} == {"USD", "HKD"}
        return [(None, [], None)] * len(targets)

    def history(currency, start, end):
        currencies.append(currency)
        assert start <= fx.days[0] and end >= fx.days[1]
        return []

    monkeypatch.setattr("ledger.worker.historical_quotes", lambda *args: [])
    monkeypatch.setattr(worker, "collect_targets", collect)
    monkeypatch.setattr(worker, "historical_fx", history)
    worker.run_cycle(fx.app.state.sessions, fx.ledger)
    assert currencies == ["USD"]


def test_money_zero_and_order(fx):
    for code in ["000198", "000199"]:
        product = fx.product("money", code)
        fx.add(product, "money_update", 0, balance="100", income="5", income_mode="cumulative")
        fx.add(product, "money_update", 1, balance="0", income="2", income_mode="incremental")
    report = fx.report()
    assert not report["positions"]
    assert [p["code"] for p in report["closed_positions"]] == ["000199", "000198"]
    amounts(report["totals"], market_value_cny=0, realized_cny=14, total_pnl_cny=14)


def test_mixed_accounts_family_and_exports(fx):
    product = fx.product("us_stock", "AAPL")
    other = fx.add_account("B")
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.quote("US", "AAPL", "price", 5, "12")
    fx.add(product, "buy", 0, quantity="1", price="10")
    fx.add(product, "dividend", 1, amount="1")
    fx.add(product, "buy", 0, other, quantity="2", price="10")
    fx.add(product, "dividend", 2, other, amount="4", fee="1")
    sale = fx.add(product, "sell", 3, other, quantity="2", price="15")
    viewer = fx.register("viewer", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    for report in [fx.report(), check(fx.ledger_call("GET", "/portfolio", user=viewer)),
                   check(fx.call("GET", "/family/portfolio", user=viewer))]:
        active, = report["positions"]
        closed, = report["closed_positions"]
        assert [a["account_id"] for a in active["accounts"]] == [fx.account]
        assert [a["account_id"] for a in closed["accounts"]] == [other]
        assert closed["accounts"][0]["trade_count"] == 3
        amounts(report["totals"], realized_cny=70, dividends_cny=28, unrealized_cny=14,
                market_value_cny=84, total_pnl_cny=112)
    assert fx.ledger_call("DELETE", f"/trades/{sale['id']}", params={"revision": sale["recorded_at"]}, user=viewer).status_code == 403
    assert len(check(fx.ledger_call("GET", f"/trades?product_id={product}", user=viewer))) == 5
    book = load_workbook(BytesIO(fx.ledger_call("GET", "/export/xlsx").content))
    assert book["持仓"].max_row == 2 and book["交易"].max_row == 6
    rows = csv.DictReader(fx.ledger_call("GET", "/export/csv").content.decode("utf-8-sig").splitlines())
    assert len(list(rows)) == 5
    check(fx.ledger_call("PUT", f"/trades/{sale['id']}", params={"revision": sale["recorded_at"]},
                         json=fx.payload(product, "sell", 3, other, quantity="1", price="15")))
    assert not fx.report()["closed_positions"]
    amounts(fx.report()["positions"][0], quantity=2)
