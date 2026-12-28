from decimal import Decimal

from ledger.mcp_reports import advanced_analysis, build_report
from test_funds import post
from test_ledger import amounts, check, fx


def test_report_precision_drawdown_and_isolation(fx):
    other = check(fx.call("POST", "/ledgers", json={"name": "other"}), 201)["id"]
    product = fx.product("fund", "123456")
    fx.add(product, "buy", 0, quantity="1.012345", price="10", note="private")
    for day, price in enumerate(["10", "12", "9", "10", "10", "11"]):
        fx.quote("FUND", "123456", "nav", day, price)
    with fx.app.state.sessions() as db:
        data = build_report(db, [fx.ledger], 3)
        empty = build_report(db, [other], 3)
    amounts(data, drawdown=".25", net_assets_cny="11.135795", net_pnl_cny="1.012345", twr=".1")
    amounts(data["currency_exposure"]["CNY"], value_cny="11.135795", weight=1)
    amounts(data["pnl_contribution"], fund="1.012345")
    assert data["concentration"]["kind"] == "fund"
    assert Decimal(data["excess"]) < Decimal(data["twr"])
    assert "25.00%" in data["report"] and "private" not in str(data)
    assert not empty["currency_exposure"] and empty["start_date"] is None
    assert empty["drawdown"] is None and empty["concentration"] is None


def test_missing_fx_preserves_known_cash(fx):
    product = fx.product("us_stock", "AAPL")
    fx.add(product, "buy", 0, quantity="1", price="10")
    fx.quote("NASDAQ", "AAPL", "price", 5, "12")
    post(fx, "opening", amount="50")
    post(fx, "interest", amount="1.25", day=2)
    with fx.app.state.sessions() as db:
        data = advanced_analysis(db, [fx.ledger], 3)
    assert data["net_assets_cny"] is data["net_pnl_cny"] is data["concentration"] is None
    assert data["currency_exposure"]["USD"]["value_cny"] is None
    amounts(data["currency_exposure"]["CNY"], value_cny="51.25")
    assert data["allocation"]["cash"]["weight"] is None
    assert data["pnl_contribution"]["us_stock"] is None
    amounts(data["pnl_contribution"], cash="1.25")
