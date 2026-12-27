"""HTTP response size and correctness of optional read models. Run with pytest -s."""
from datetime import timedelta
from decimal import Decimal
from time import perf_counter

from ledger.calc import today
from ledger.db import Trade, write
from test_ledger import check, fx


def sample(f, path, **params):
    start = perf_counter()
    result = f.ledger_call("GET", path, params=params)
    print(path, params, len(result.content), "bytes", round((perf_counter() - start) * 1000, 1), "ms")
    return check(result)


def test_first_page_and_previews(fx):
    p = fx.product("fund", "123456")
    fx.days = [today() - timedelta(days=i) for i in reversed(range(100))]
    fx.quote("FUND", "123456", "nav", 4, "10.21")
    with fx.app.state.sessions() as db, write(db):
        db.add_all(Trade(account_id=fx.account, product_id=p, currency="CNY", date=day, kind="buy",
                         price=Decimal("10.21"), quantity=Decimal(q), fee=Decimal(0), note="")
                   for day in fx.days for q in ("0.001", "1.25"))
    full = sample(fx, "/trades")
    page = sample(fx, "/trades", limit=16)
    assert page["total"] == 200
    rows = page["items"]
    while page["next_cursor"]:
        page = check(fx.ledger_call("GET", "/trades", params={"limit": 17, "cursor": page["next_cursor"]}))
        rows.extend(page["items"])
    assert rows == [t | {"ledger_id": fx.ledger} for t in full]
    chart = f"/products/{p}/chart"
    points = sample(fx, chart)["points"]
    assert sample(fx, chart, compact=True)["points"] == [{"price": d["price"]} for d in points[-90:]]
    days = sample(fx, "/analysis")["days"]
    assert sample(fx, "/analysis", compact=True)["days"] == [
        {k: d[k] for k in ("date", "assets", "gain", "stale")} for d in days]


def test_cursor_filter_correction_and_access(fx):
    p = fx.product("fund", "123456")
    fx.add(p, "buy", 0, quantity="2", price="10")
    buy = fx.add(p, "buy", 1, quantity="1", price="20")
    fx.add(p, "sell", 3, quantity="1", price="20")
    sale = check(fx.ledger_call("GET", "/trades"))[0]
    assert check(fx.ledger_call("GET", "/trades", params={"kind": "sell", "limit": 1}))["items"] == [
        sale | {"ledger_id": fx.ledger}]
    for params in ({"limit": 0}, {"limit": 201}, {"cursor": "missing"}, {"limit": 16, "cursor": "bad"}):
        check(fx.ledger_call("GET", "/trades", params=params), 422)
    first = check(fx.ledger_call("GET", "/trades", params={"limit": 1}))
    params = {"limit": 1, "cursor": first["next_cursor"]}
    check(fx.ledger_call("GET", "/trades", params=params | {"kind": "buy"}), 409)
    check(fx.ledger_call("PUT", f"/trades/{buy['id']}", params={"revision": buy["recorded_at"]},
                         json=fx.payload(p, "buy", 4, quantity="1", price="20")))
    check(fx.ledger_call("GET", "/trades", params=params), 409)
    assert check(fx.ledger_call("GET", "/trades", params={"limit": 1}))["items"][0]["id"] == buy["id"]
    viewer = fx.register("viewer", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    shared = check(fx.call("GET", "/family/trades", user=viewer, params={"limit": 1}))
    assert shared["total"] == 3
    def verify_scope():
        ids = check(fx.call("GET", "/family/portfolio", user=viewer))["ledger_ids"]
        for path in ("/trades", "/analysis", "/analysis?compact=true", "/funds",
                     f"/products/{p}/chart", f"/products/{p}/chart?compact=true"):
            assert check(fx.call("GET", "/family" + path, user=viewer))["ledger_ids"] == ids
        return ids
    assert fx.ledger in verify_scope()
    check(fx.ledger_call("DELETE", f"/grants/{viewer['user_id']}"), 204)
    assert fx.ledger not in verify_scope()
    check(fx.call("GET", "/family/trades", user=viewer, params={"cursor": shared["next_cursor"]}), 409)
    assert check(fx.call("GET", "/family/trades", user=viewer))["items"] == []
    check(fx.ledger_call("GET", "/trades", user=viewer, params={"limit": 16}), 403)
