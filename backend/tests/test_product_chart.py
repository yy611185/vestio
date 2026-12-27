import pytest

from test_funds import post
from test_hk import register
from test_ledger import amounts, check, fx


def chart(fx, p, account=None):
    params = {} if account is None else {"account_id": account}
    path = f"/products/{p}/chart"
    full = check(fx.ledger_call("GET", path, params=params))
    preview = check(fx.ledger_call("GET", path, params=params | {"compact": True}))
    assert preview["points"] == [{"price": d["price"]} for d in full["points"][-90:]]
    return full


def aligned(point, position):
    for key, field in (("quantity", "quantity"), ("pnl", "total_pnl"), ("pnl_cny", "total_pnl_cny")):
        assert point[key] == position[field]


@pytest.mark.parametrize("kind", ["fund", "qdii"])
def test_fund_and_compression(fx, kind):
    p = fx.product(kind, "040046")
    fx.quote("FUND", "040046", "nav", 0, "4.9310")
    fx.quote("FUND", "040046", "nav", 4, "5")
    fx.add(p, "buy", 0, quantity="20.26", price="4.9310", fee="0.12")
    fx.add(p, "reinvest", 2, quantity="1", amount="5", fee="0.1")
    r = chart(fx, p)
    assert [v["date"] for v in r["points"]] == [str(fx.days[i]) for i in (0, 2, 4, 5)]
    first, event, quote, end = r["points"]
    amounts(first, pnl_cny="-.12", gain_cny="-.12")
    amounts(event["events"][0], price="4.9")
    amounts(quote, gain_cny="1.46694")
    assert end["stale"] and not quote["stale"]
    aligned(end, fx.report()["positions"][0])


@pytest.mark.parametrize("market,code,currency", [("US", "AAPL", "USD"), ("HK", "00700", "HKD")])
def test_fx_and_missing(fx, market, code, currency):
    p = fx.product("us_stock", code) if market == "US" else check(register(fx), 201)["id"]
    fx.add(p, "buy", 0, quantity="2", price="10")
    fx.quote(market, code, "price", 2, "12")
    first, second, end = chart(fx, p)["points"]
    assert first["price"] is first["pnl"] is first["pnl_cny"] is None
    amounts(second, pnl=4)
    assert second["pnl_cny"] is end["gain_cny"] is None
    fx.quote("FX", currency, "fx", 0, "7")
    fx.quote("FX", currency, "fx", 1, "7.1")
    second, end = chart(fx, p)["points"][1:]
    assert second["gain_cny"] is None and second["stale"]
    amounts(end, pnl=4, pnl_cny="30.4", gain_cny=0)
    aligned(end, fx.report()["positions"][0])


def test_shared_split_and_carried_price(fx):
    p = fx.product("us_stock", "AAPL")
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.quote("US", "AAPL", "price", 0, "110")
    fx.quote("US", "AAPL", "price", 4, "11")
    fx.add(p, "opening", 0, quantity="1", amount="100")
    b = fx.add_account("B")
    fx.add(p, "buy", 0, b, quantity="1", price="100")
    for a in (fx.account, b):
        fx.add(p, "split", 2, a, ratio="10")
    r = chart(fx, p)
    assert r["product"]["split_adjusted"]
    for point in r["points"]:
        amounts(point, price=11, avg_cost=10, pnl_cny=140)
    for item in r["points"][0]["events"]:
        amounts(item, price=10)
    amounts(r["points"][1], quantity=20)
    aligned(r["points"][-1], fx.report()["positions"][0])


def test_reopen_and_post_close(fx):
    p = fx.product("fund", "123456")
    fx.add(p, "buy", 0, quantity="1", price="10")
    fx.add(p, "sell", 1, quantity="1", price="11")
    r = chart(fx, p)
    assert r["product"]["closed"] and not r["product"]["post_close_tracking"]
    assert r["points"][-1]["date"] == r["product"]["closed_date"] == str(fx.days[1])
    fx.quote("FUND", "123456", "nav", 2, "12")
    fx.add(p, "buy", 3, quantity="1", price="12")
    r = chart(fx, p)
    assert not r["product"]["closed"] and r["product"]["closed_date"] is None
    amounts(r["points"][3], avg_cost=12)
    fx.add(p, "sell", 4, quantity="1", price="15")
    fx.quote("FUND", "123456", "nav", 5, "20")
    r = chart(fx, p)
    assert r["product"]["closed_date"] == str(fx.days[4])
    assert r["product"]["post_close_tracking"]
    for i in (1, 2, 4, 5):
        point = r["points"][i]
        assert point["avg_cost"] is None and not point["stale"]
        amounts(point, pnl_cny=1 if i < 4 else 4)
    aligned(r["points"][-1], fx.report()["closed_positions"][0])


def test_intraday_round_trip_after_previous_close(fx):
    p = fx.product("us_stock", "AAPL")
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.quote("US", "AAPL", "price", 2, "12")
    fx.add(p, "buy", 0, quantity="1", price="10")
    fx.add(p, "sell", 1, quantity="1", price="11")
    fx.add(p, "buy", 3, quantity="2", price="12")
    fx.add(p, "sell", 3, quantity="2", price="14")
    r = chart(fx, p)
    assert r["product"]["closed_date"] == str(fx.days[3])
    assert r["product"]["closed"] and not r["product"]["post_close_tracking"]
    assert r["points"][-1]["date"] == str(fx.days[3])
    amounts(r["points"][-1], quantity=0, pnl_cny=35)


def test_transfer_and_account_filter(fx):
    p = fx.product("us_stock", "AAPL")
    b = fx.add_account("B")
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.quote("US", "AAPL", "price", 0, "12")
    fx.add(p, "buy", 0, quantity="2", price="10")
    post(fx, "stock_transfer", day=2, product_id=p, target_id=b, quantity="2", currency="USD")
    r = chart(fx, p)
    assert len(r["points"]) == 2 and not r["points"][-1]["events"]
    amounts(r["points"][-1], quantity=2, avg_cost=10, pnl_cny=28)
    assert [a["closed"] for a in r["accounts"]] == [True, False]
    for account, kind, index in ((fx.account, "transfer_out", 1), (b, "transfer_in", 0)):
        single = chart(fx, p, account)
        assert single["accounts"] == r["accounts"]
        assert single["points"][index]["events"][0]["kind"] == kind
    empty = chart(fx, p, fx.add_account("C"))
    assert empty["accounts"] == r["accounts"] and empty["points"] == []
    assert empty["product"]["first_trade_date"] is None and not empty["product"]["closed"]


def test_family_and_revocation(fx):
    p = fx.product("fund", "123456")
    fx.add(p, "buy", 0, quantity="2", price="10")
    path = f"/products/{p}/chart"
    invite = check(fx.ledger_call("POST", "/invites"), 201)["invite"]
    viewer = fx.register("viewer", invite)
    other = check(fx.call("POST", "/ledgers", json={"name": "other"}), 201)["id"]
    b = check(fx.call("POST", f"/ledgers/{other}/accounts",
                      json={"name": "B", "platform": "B"}), 201)["id"]
    assert fx.ledger_call("GET", path, params={"account_id": b}).status_code == 404
    assert fx.call("GET", "/family" + path, user=viewer, params={"account_id": b}).status_code == 404
    shared = check(fx.ledger_call("GET", path, user=viewer))
    scope = check(fx.call("GET", "/family/portfolio", user=viewer))["ledger_ids"]
    assert check(fx.call("GET", "/family" + path, user=viewer)) == shared | {"ledger_ids": scope}
    amounts(shared["points"][-1], quantity=2)
    check(fx.ledger_call("DELETE", f"/grants/{viewer['user_id']}"), 204)
    assert fx.ledger_call("GET", path, user=viewer).status_code == 403
    assert check(fx.call("GET", "/family" + path, user=viewer))["accounts"] == []


def test_invalid_products(fx):
    p = fx.product("money", "000198")
    for path in ("/family", f"/ledgers/{fx.ledger}"):
        assert fx.call("GET", path + "/products/99999/chart").status_code == 404
        error = check(fx.call("GET", path + f"/products/{p}/chart"), 422)
        assert error["detail"] == "货币基金无净值走势，不支持走势图"


def test_split_inherited_after_stock_transfer_single_account_chart(fx):
    from test_funds import post

    stock = fx.product("us_stock", "AAPL")
    b = fx.add_account("B")
    c = fx.add_account("C")
    fx.quote("US", "AAPL", "price", 0, "100")
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.add(stock, "buy", 0, quantity="5", price="100")
    fx.add(stock, "split", 1, ratio="2")
    post(fx, "stock_transfer", day=2, product_id=stock, currency="USD", target_id=b, quantity="10")
    post(fx, "stock_transfer", day=3, product_id=stock, currency="USD", account=b, target_id=c, quantity="4")

    for target_acc in (b, c):
        chart = check(fx.ledger_call("GET", f"/products/{stock}/chart", params={"account_id": target_acc}))
        assert chart["product"]["split_adjusted"] is True
        latest_point = chart["points"][-1]
        amounts(latest_point, price=50, avg_cost=50, pnl=0)
