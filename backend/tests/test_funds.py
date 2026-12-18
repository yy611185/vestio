import csv
import io
from uuid import uuid4

from test_ledger import amounts, check, fx


def post(f, kind, *, account=None, currency="CNY", day=1, status=201, user=None, key=None, **values):
    body = dict(account_id=account or f.account, currency=currency, date=str(f.days[day]), **values)
    route = "/checks" if kind == "check" else "/funds"
    if route == "/funds":
        body["kind"] = kind
    return check(f.ledger_call("POST", route, json=body, user=user, params={"request_id": key or str(uuid4())}), status)


def test_cash_and_reconciliation(fx):
    other = fx.add_account("other")
    p = fx.product("fund", "123456")
    fx.quote("FUND", "123456", "nav", 5, "2")
    fx.add(p, "buy", 0, price="2", quantity="10")
    amounts(fx.report()["totals"], cash_cny=0, net_assets_cny=20)
    key = str(uuid4())
    for _ in range(2):
        post(fx, "opening", amount="500", key=key)
    post(fx, "opening", amount="500", status=409)
    post(fx, "deposit", amount="100")
    post(fx, "withdrawal", amount="10")
    post(fx, "interest", amount="2")
    post(fx, "tax", amount="0.5")
    post(fx, "fee", amount="0.2")
    post(fx, "transfer", amount="50", target_id=other)
    fx.add(p, "buy", 1, quantity="10", price="2", fee="1")
    fx.add(p, "sell", 2, quantity="5", price="3", fee="1")
    fx.add(p, "dividend", 3, amount="4", fee="1")
    fx.add(p, "reinvest", 4, amount="2", quantity="1")
    amounts(fx.report()["totals"], cash_cny="587.3", cash_income_cny="1.3", net_assets_cny="619.3")
    rows = check(fx.ledger_call("GET", "/funds"))
    amounts(rows["balances"][0], amount="537.3")
    amounts(rows["balances"][1], amount=50)
    amounts(post(fx,"check",metric="cash",day=5,actual="538"),expected="537.3",difference="0.7")
    amounts(post(fx,"check",metric="quantity",day=3,product_id=p,actual="15"),difference=0)
    amounts(post(fx,"check",metric="net_assets_cny",day=5,actual="569.3"),difference=0)
    assert len(check(fx.ledger_call("GET", "/funds"))["checks"]) == 3


def test_exchange_and_permissions(fx):
    viewer = fx.register("reader", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    other = check(fx.call("GET", "/ledgers", user=viewer))
    target = next(l["id"] for l in other if l["role"]=="owner")
    account = check(fx.call("POST", f"/ledgers/{target}/accounts",user=viewer,
                     json=dict(name="private", platform="private")),201)["id"]
    post(fx,"transfer",amount="20",target_id=account,status=404)
    post(fx,"deposit",amount="20",user=viewer,status=403)
    post(fx,"check",actual="1",metric="cash",user=viewer,status=403)
    post(fx,"deposit",amount="100")
    post(fx,"exchange",amount="70",target_currency="CNY",received="10",status=422)
    entry=post(fx,"exchange",amount="70",target_currency="USD",received="10.000000000000000000000001",note="=SUM(1)")
    assert fx.report()["totals"]["net_assets_cny"] is None
    fx.quote("FX","USD","fx",5,"7")
    amounts(fx.report()["totals"],net_assets_cny="100.000000000000000000000007")
    assert len(check(fx.call("GET","/family/funds",user=viewer))["balances"]) == 2
    assert fx.ledger_call("GET","/funds.csv",user=viewer).status_code == 403
    rows=list(csv.DictReader(io.StringIO(fx.ledger_call("GET","/funds.csv").content.decode("utf-8-sig"))))
    assert rows[0]["note"].startswith("'=") and rows[0]["received"]==entry["received"]
    path="/funds/"+str(entry["id"])
    params=dict(revision=entry["recorded_at"])
    assert fx.ledger_call("DELETE",path,user=viewer,params=params).status_code == 403
    check(fx.ledger_call("DELETE",path,params=params),204)
    amounts(fx.report()["totals"],cash_cny=100)


def test_transfer_fifo_and_correction(fx):
    p = fx.product("us_stock","AAPL")
    b, c = fx.add_account("B"), fx.add_account("C")
    for day in range(6):
        fx.quote("FX","USD","fx",day,str(6+day))
    opening=fx.add(p,"buy",0,quantity="4",price="10",fee="4")
    fx.add(p,"buy",1,quantity="3",price="15")
    fx.add(p,"buy",1,quantity="1",price="25",account_id=b)
    move=dict(currency="USD",product_id=p,target_id=b)
    post(fx,"stock_transfer",day=2,quantity="8",status=422,**move)
    first=post(fx,"stock_transfer",day=2,quantity="5",**move)
    post(fx,"stock_transfer",day=3,quantity="3",currency="USD",product_id=p,account=b,target_id=c)
    amounts(fx.report()["positions"][0],cost=114,quantity=8,realized=0)
    sale=fx.add(p,"sell",4,quantity="2",price="20",account_id=c)
    amounts(sale,realized=18,realized_cny=268)
    path="/trades/"+str(opening["id"])
    params=dict(revision=opening["recorded_at"])
    assert fx.ledger_call("DELETE",path,params=params).status_code == 422
    check(fx.ledger_call("PUT",path,params=params,json=fx.payload(p,"buy",0,quantity="4",price="12")))
    snap=check(fx.ledger_call("GET","/snapshots",params=dict(date=str(fx.days[5]))))
    amounts(next(r["data"] for r in snap if r["account_id"]==c),cost=12,realized_cny=256)
    assert fx.ledger_call("DELETE", "/funds/"+str(first["id"]),params=dict(revision=first["recorded_at"])).status_code == 422
    assert len(check(fx.ledger_call("GET","/trades"))) == 4


def test_archive_and_merge(fx):
    def manage(url, action, **values):
        return fx.ledger_call("POST",url+"/manage",json=dict(action=action,**values))
    a = fx.add_account("B")
    p = fx.product("fund","123456")
    fx.add(p,"opening",1,quantity="1",amount="4",account_id=a)
    path = f"/accounts/{a}"
    check(manage(path,"archive"))
    assert fx.ledger_call("POST","/trades",params=dict(request_id=str(uuid4())),
                          json=fx.payload(p,"buy",3,a,quantity="2",price="2")).status_code==409
    check(manage(path,"restore"))
    check(manage(path,"merge",target_id=fx.account))
    assert len(check(fx.ledger_call("GET","/accounts"))) == 1
    amounts(fx.report()["positions"][0],cost=4)
    assert manage("","archive").status_code==409
    target=check(fx.call("POST","/ledgers",json={"name":"new"}),201)["id"]
    check(manage("","rename",name="renamed"))
    check(manage("","archive"))
    assert check(fx.call("GET","/archived-ledgers"))[0]["name"]=="renamed"
    check(manage("","restore"))
    check(manage("","merge",target_id=target))
    assert fx.ledger_call("GET","/portfolio").status_code==404
    amounts(check(fx.call("GET",f"/ledgers/{target}/portfolio"))["positions"][0],cost=4)


def test_split_then_multiple_transfers(fx):
    stock = fx.product("us_stock", "AAPL")
    b, c = fx.add_account("B"), fx.add_account("C")
    fx.quote("US", "AAPL", "price", 0, "100")
    fx.add(stock, "buy", 0, quantity="5", price="90")
    fx.add(stock, "split", 1, ratio="2")
    for day in (2, 3):
        post(fx, "stock_transfer", day=day, product_id=stock, currency="USD", target_id=b, quantity="4")
    post(fx, "stock_transfer", day=4, product_id=stock, currency="USD", account=b, target_id=c, quantity="3")
    amounts(fx.report()["positions"][0], quantity=10, cost=450, market_value=500, total_pnl=50)
    fx.quote("US", "AAPL", "price", 5, "55")
    amounts(fx.report()["positions"][0], market_value=550, total_pnl=100)


def test_cash_only_historical_fx(fx, monkeypatch):
    from ledger import worker

    post(fx, "tax", currency="HKD", amount="2")
    calls = []
    monkeypatch.setattr(worker, "collect_targets", lambda targets: [(None, [], None)] * len(targets))
    monkeypatch.setattr(worker, "historical_fx", lambda c, start, end: calls.append((c, start, end)) or [])
    worker.run_cycle(fx.app.state.sessions, fx.ledger)
    assert len(calls) == 1 and calls[0][0] == "HKD" and calls[0][1] <= fx.days[1] <= calls[0][2]
    assert fx.report()["totals"]["net_pnl_cny"] is None
    fx.quote("FX", "HKD", "fx", 1, "0.8")
    amounts(fx.report()["totals"], net_pnl_cny="-1.6")


def test_check_keeps_fallback_observations(fx):
    stock = fx.product("us_stock", "AAPL")
    fx.add(stock, "opening", 0, quantity="1", amount="8")
    fx.quote("US", "AAPL", "price", 1, "10")
    fx.quote("FX", "USD", "fx", 2, "7")
    result = post(fx, "check", day=3, metric="net_assets_cny", actual="71")
    amounts(result, expected=70, difference=1)
    assert len(result["sources"]) == 2
    for source in result["sources"]:
        assert source["status"] == "stale_fallback"
        assert source["source"] and source["as_of"] and source["fetched_at"]
    fx.quote("US", "AAPL", "price", 3, "11")
    saved = check(fx.ledger_call("GET", "/funds"))["checks"][0]
    assert saved == result
    assert "stale_fallback" in fx.ledger_call("GET", "/funds.csv").text


def test_shared_ledger_controls(fx):
    viewer = fx.register("reader", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    destination = check(fx.call("POST", "/ledgers", json={"name": "B"}), 201)["id"]
    assert fx.ledger_call("POST", "/manage", user=viewer, json={"action": "archive"}).status_code == 403
    assert fx.ledger_call("POST", f"/accounts/{fx.account}/manage", user=viewer,
                          json={"action": "archive"}).status_code == 403
    assert fx.call("POST", f"/ledgers/{destination}/manage",
                   json={"action": "merge", "target_id": fx.ledger}).status_code == 409
    post(fx, "deposit", amount="100")
    check(fx.ledger_call("POST", "/manage", json={"action": "archive"}))
    assert not check(fx.call("GET", "/family/funds", user=viewer))["balances"]
    check(fx.ledger_call("POST", "/manage", json={"action": "restore"}))
    assert fx.ledger_call("GET", "/funds", user=viewer).status_code == 403
    amounts(fx.report()["totals"], cash_cny=100)


def test_ledger_merge_blocks_duplicate_account_names_and_archived_writes(fx):
    other_ledger = check(fx.call("POST", "/ledgers", json={"name": "Second"}), 201)["id"]
    check(fx.call("POST", f"/ledgers/{other_ledger}/accounts", json={"platform": "IBKR", "name": "IBKR"}), 201)
    merge_res = fx.ledger_call("POST", "/manage", json={"action": "merge", "target_id": other_ledger})
    assert merge_res.status_code == 409
    assert "IBKR · IBKR" in merge_res.json()["detail"]

    # Archived account blocks edit/delete of trades and removal of manual movements
    p = fx.product("fund", "123456")
    t = fx.add(p, "buy", 1, price="2", quantity="10")
    m = post(fx, "deposit", amount="100", day=1)
    check(fx.ledger_call("POST", f"/accounts/{fx.account}/manage", json={"action": "archive"}))
    assert fx.ledger_call("PUT", f"/trades/{t['id']}", params={"revision": t["recorded_at"]},
                          json=fx.payload(p, "buy", 1, quantity="5", price="2")).status_code == 409
    assert fx.ledger_call("DELETE", f"/trades/{t['id']}", params={"revision": t["recorded_at"]}).status_code == 409
    assert fx.ledger_call("DELETE", f"/funds/{m['id']}", params={"revision": m["recorded_at"]}).status_code == 409
    check(fx.ledger_call("POST", f"/accounts/{fx.account}/manage", json={"action": "restore"}))

    # Missing request_id / revision on funds/checks returns 428
    assert fx.ledger_call("POST", "/funds", json=dict(
        account_id=fx.account, currency="CNY", date=str(fx.days[1]), kind="deposit", amount="10")).status_code == 428
    assert fx.ledger_call("DELETE", f"/funds/{m['id']}").status_code == 428
