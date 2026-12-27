from decimal import Decimal

from ledger.analysis import xirr
from ledger.api import issue
from ledger.db import write
from test_funds import post
from test_ledger import amounts, check, fx


def test_daily_returns(fx):
    p = fx.product("fund", "123456")
    for i, price in enumerate(["10", "12", "9", "10"]):
        fx.quote("FUND", "123456", "nav", i, price)
    fx.add(p, "buy", 0, price="10", quantity="10")
    fx.add(p, "dividend", 3, amount="3", fee="1")
    r = check(fx.ledger_call("GET", "/analysis?benchmark=0"))
    amounts(r, drawdown="0.25", benchmark=0, dividend_total=2, fx_total=0)
    assert abs(Decimal(r["twr"]) - Decimal(".02")) < Decimal("1e-25")
    amounts(r["days"][-1], assets=100, pnl=2)
    amounts(r["days"][3], gain=12, dividend=2)
    assert r["days"][-1]["stale"]
    assert sum(Decimal(m["gain"]) for m in r["months"]) == 2
    amounts(r["allocation"]["fund"], value=100, weight=1)


def test_cash_flows(fx):
    post(fx, "opening", amount="500")
    post(fx, "deposit", amount="100", day=2)
    post(fx, "withdrawal", amount="100", day=3)
    post(fx, "interest", amount="5", day=4)
    r = check(fx.call("GET", "/family/analysis"))
    amounts(r, twr=".01", drawdown=0)
    amounts(r["days"][-1], assets=505, pnl=5)
    assert abs(xirr([Decimal(-100)] + [0]*364 + [Decimal(110)]) - Decimal(".1")) < Decimal("1e-24")


def test_missing_and_fx(fx):
    p = fx.product("us_stock", "AAPL")
    fx.quote("US", "AAPL", "price", 0, "10")
    fx.add(p, "buy", 0, price="10", quantity="1")
    r = check(fx.ledger_call("GET", "/analysis"))
    assert r["days"][0]["assets"] is None and r["twr"] is None
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.quote("FX", "USD", "fx", 1, "7.1")
    r = check(fx.ledger_call("GET", "/analysis"))
    amounts(r["days"][1], fx=1, gain=1, assets=71)
    amounts(r, fx_total=1)


def test_same_day_inflow_and_outflow(fx):
    # Day-0 buy and full sell with profit (zero opening and closing assets)
    p = fx.product("fund", "270002")
    fx.quote("FUND", "270002", "nav", 0, "10")
    fx.add(p, "buy", 0, price="10", quantity="10")
    fx.add(p, "sell", 0, price="11", quantity="10")
    r = check(fx.ledger_call("GET", "/analysis?benchmark=0"))
    amounts(r, twr="0.1", drawdown=0)
    amounts(r["days"][-1], assets=0, pnl=10)
    assert r["allocation"] == {}

    # Same-day deposit, withdrawal and interest on an active cash pocket
    post(fx, "opening", amount="500", day=1)
    post(fx, "deposit", amount="100", day=2)
    post(fx, "withdrawal", amount="100", day=2)
    post(fx, "interest", amount="6", day=2)
    r = check(fx.ledger_call("GET", "/analysis?benchmark=0"))
    # Day 0: 1.1; Day 2: (506 + 100) / (500 + 100) = 1.01 -> 1.1 * 1.01 - 1 = 0.111
    amounts(r, twr="0.111", drawdown=0)
    amounts(r["days"][-1], assets=506, pnl=16)


def test_exit_with_no_historical_fx_stays_unknown_even_after_later_quote(fx):
    product = fx.product("us_stock", "AAPL")
    fx.add(product, "buy", 0, price="100", quantity="1")
    fx.add(product, "sell", 0, price="110", quantity="1")
    fx.quote("FX", "USD", "fx", 1, "7")
    for path in ("/analysis", "/analysis?compact=true"):
        days = check(fx.ledger_call("GET", path))["days"]
        amounts(days[0], assets=0)
        assert days[0]["gain"] is None and days[1]["gain"] is None
    assert fx.report()["totals"]["net_pnl_cny"] is None


def test_shared_permissions_and_revocation(fx):
    empty = check(fx.ledger_call("GET", "/analysis"))
    assert empty["days"] == [] and empty["twr"] is None
    amounts(empty, dividend_total=0, fx_total=0)
    assert fx.ledger_call("GET", "/analysis?benchmark=-1").status_code == 422
    assert fx.ledger_call("GET", "/analysis?benchmark=101").status_code == 422

    post(fx, "opening", amount="200", day=0)
    post(fx, "interest", amount="10", day=2)
    invite = check(fx.ledger_call("POST", "/invites"), 201)["invite"]
    viewer = fx.register("viewer", invite)
    with fx.app.state.sessions() as db, write(db):
        code = issue(db, None)["invite"]
    outsider = fx.register("outsider", code)
    assert fx.ledger_call("GET", "/analysis", user=outsider).status_code == 403

    shared = check(fx.ledger_call("GET", "/analysis?benchmark=5", user=viewer))
    family = check(fx.call("GET", "/family/analysis?benchmark=5", user=viewer))
    amounts(shared, twr="0.05", drawdown=0)
    amounts(shared["days"][-1], assets=210, pnl=10)
    amounts(family["days"][-1], assets=210, pnl=10)

    assert fx.ledger_call("DELETE", f"/grants/{viewer['user_id']}").status_code == 204
    assert fx.ledger_call("GET", "/analysis", user=viewer).status_code == 403
    after = check(fx.call("GET", "/family/analysis", user=viewer))
    assert after["days"] == []


def test_history_correction_and_portfolio_alignment(fx):
    stock = fx.product("us_stock", "AAPL")
    hk = check(fx.ledger_call("POST", "/products", json=dict(
        kind="hk_stock", code="00700", name="00700", market="HK", currency="HKD")), 201)["id"]
    money = fx.product("money", "000198")
    for i, rate in enumerate(["7", "7.1", "7.2", "7.2", "7.2", "7.2"]):
        fx.quote("FX", "USD", "fx", i, rate)
    for i in range(6):
        fx.quote("FX", "HKD", "fx", i, "0.9")
        fx.quote("US", "AAPL", "price", i, str(10 + i))
        fx.quote("HK", "00700", "price", i, "100")

    buy = fx.add(stock, "buy", 0, quantity="2", price="10")
    fx.add(stock, "dividend", 1, amount="2", fee="0.5")
    fx.add(hk, "buy", 0, quantity="1", price="100")
    fx.add(hk, "sell", 2, quantity="1", price="110")
    fx.add(money, "money_update", 1, balance="100", income="1", income_mode="cumulative")
    post(fx, "opening", amount="50", day=2)
    post(fx, "fee", amount="1", day=3)

    report = fx.report()["totals"]
    before = check(fx.ledger_call("GET", "/analysis?benchmark=3"))
    amounts(before["days"][-1], assets=report["net_assets_cny"], pnl=report["net_pnl_cny"])
    amounts(before, dividend_total=report["dividends_cny"])
    assert set(before["allocation"]) == {"us_stock", "money", "cash"}
    weight_sum = sum(Decimal(item["weight"]) for item in before["allocation"].values())
    assert abs(weight_sum - Decimal(1)) < Decimal("1e-25")

    # Correct the initial US stock purchase price from 10 to 12 and check full recalculation
    check(fx.ledger_call("PUT", f"/trades/{buy['id']}",
                         params={"revision": buy["recorded_at"]},
                         json=fx.payload(stock, "buy", 0, quantity="2", price="12")))
    report_after = fx.report()["totals"]
    after = check(fx.ledger_call("GET", "/analysis?benchmark=3"))
    amounts(after["days"][-1], assets=report_after["net_assets_cny"], pnl=report_after["net_pnl_cny"])
    assert Decimal(after["days"][-1]["pnl"]) == Decimal(before["days"][-1]["pnl"]) - Decimal("28")
    assert sum(Decimal(y["gain"]) for y in after["years"]) == Decimal(after["days"][-1]["pnl"])


def test_transfer_without_fx_must_not_cancel_unknown_balances(fx):
    other = fx.add_account("other")
    post(fx, "transfer", currency="USD", amount="50", target_id=other)
    assert fx.report()["totals"]["net_assets_cny"] is None
    for path in (f"/ledgers/{fx.ledger}/analysis", "/family/analysis"):
        report = check(fx.call("GET", path))
        assert report["days"][-1]["assets"] is None
        assert report["allocation"]["cash"] == {"value": None, "weight": None}
        assert report["twr"] is None
    fx.quote("FX", "USD", "fx", 2, "7")
    report = check(fx.ledger_call("GET", "/analysis"))
    assert report["days"][0]["assets"] is None
    amounts(report["days"][-1], assets=0, pnl=0)
    assert report["days"][-1]["stale"]
    assert report["allocation"] == {}


def test_transfer_exchange_trade_and_undo_align_with_portfolio(fx):
    other = fx.add_account("other")
    stock = fx.product("us_stock", "AAPL")
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.quote("US", "AAPL", "price", 0, "9")
    post(fx, "deposit", amount="700", day=0)
    post(fx, "exchange", amount="700", target_currency="USD", received="100")
    move = post(fx, "transfer", currency="USD", amount="50", target_id=other, day=2)
    fx.add(stock, "buy", 2, account_id=other, quantity="5", price="8", fee="1")
    report = check(fx.ledger_call("GET", "/analysis"))
    amounts(report["days"][-1], assets=728, pnl=28)
    amounts(report["allocation"]["cash"], value=413)
    amounts(report, twr="0.04")
    check(fx.ledger_call("DELETE", f"/funds/{move['id']}", params={"revision": move["recorded_at"]}), 204)
    report = check(fx.ledger_call("GET", "/analysis"))
    totals = fx.report()["totals"]
    amounts(report["days"][-1], assets=totals["net_assets_cny"], pnl=totals["net_pnl_cny"])
    amounts(report["allocation"]["cash"], value=700)


def test_xirr_solves_large_daily_moves():
    drop = xirr([Decimal("-100"), Decimal("80")])
    assert drop is not None
    expected_drop = Decimal("0.8") ** 365 - Decimal("1")
    assert abs(drop - expected_drop) < Decimal("1e-24")

    gain = xirr([Decimal("-100"), Decimal("120")])
    assert gain is not None
    expected_gain = Decimal("1.2") ** 365 - Decimal("1")
    assert abs(gain - expected_gain) / expected_gain < Decimal("1e-24")

    # Multiple sign changes with non-unique roots (0.9, 1.0, 1.1) must return None
    assert xirr([Decimal("-100"), Decimal("300"), Decimal("-299"), Decimal("99")]) is None

    # Multiple sign changes with a unique positive root (f=1 -> 0%) must still solve
    multi_unique = xirr([Decimal("-100"), Decimal("10"), Decimal("-10"), Decimal("100")])
    assert multi_unique is not None and abs(multi_unique) < Decimal("1e-24")

    # Extreme single-root move stays solvable
    extreme = xirr([Decimal("-1"), Decimal("200000")])
    assert extreme is not None and extreme > Decimal("0")


def test_xirr_positive_axis_and_close_roots():
    # Roots at 1, 1.02 and 1.03 fall between the old fixed sample points.
    for amounts in ((-10000, 30500, -31006, 10506), (-10506, 31006, -30500, 10000)):
        assert xirr(list(map(Decimal, amounts))) is None
    # A root at 1 and a double root at 2 also have an ambiguous return.
    assert xirr(list(map(Decimal, (-1, 5, -8, 4)))) is None
    assert abs(xirr([Decimal("-1"), Decimal("1e18")]) / Decimal("1e6570") - 1) < Decimal("1e-24")
    # -(x - 2)(x^2 + 1) has a single positive root away from 1.
    assert abs(xirr(list(map(Decimal, (-1, 2, -1, 2)))) / (Decimal(2) ** 365) - 1) < Decimal("1e-24")
