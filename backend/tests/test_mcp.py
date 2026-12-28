from datetime import timedelta

from ledger.access import digest
from ledger.db import McpToken, now, write
from test_ledger import check, fx


def issue(fx, scopes, user=None):
    data = check(fx.call("POST", "/mcp/tokens", user=user, json=dict(
        name="Desktop", ledger_ids=[fx.ledger], scopes=scopes, expires_days=30)), 201)
    return {"access_token": data["token"]}, data["grant"]["id"]


def query(fx, key, tool, **params):
    return fx.call("POST", "/mcp/query/" + tool, user=key, json=params)


def test_token_lifecycle(fx):
    assert fx.call("POST", "/mcp/tokens", json=dict(
        name="x", ledger_ids=[fx.ledger], scopes=["family:read"], expires_days=1)).status_code == 422
    key, identifier = issue(fx, ["portfolio:read"])
    assert check(fx.call("GET", "/mcp/verify", user=key))["ledger_ids"] == [fx.ledger]
    assert fx.call("GET", "/mcp/verify").status_code == 401
    for path in ["/mcp/tokens", "/ledgers", "/mcp/logs"]:
        assert fx.call("GET", path, user=key).status_code == 401
    assert fx.ledger_call("POST", "/invites", user=key).status_code == 401
    assert query(fx, key, "list_trades", ledger_id=fx.ledger).status_code == 403
    assert query(fx, key, "get_family_portfolio").status_code == 403
    assert query(fx, key, "get_portfolio", ledger_id=fx.ledger, write=True).status_code == 422
    assert query(fx, key, "delete_trade").status_code == 404
    assert check(query(fx, key, "list_ledgers"))[0]["id"] == fx.ledger
    with fx.app.state.sessions() as db:
        assert db.get(McpToken, identifier).digest == digest(key["access_token"])
    logs = check(fx.call("GET", "/mcp/logs"))
    assert [x["status"] for x in logs] == [200, 404, 422, 403, 403]
    grants = check(fx.call("GET", "/mcp/tokens"))
    assert grants[0]["last_used_at"] and "digest" not in grants[0]
    assert key["access_token"] not in str([grants, logs])
    check(fx.call("DELETE", f"/mcp/tokens/{identifier}"), 204)
    assert query(fx, key, "list_ledgers").status_code == 401


def test_dynamic_permissions(fx):
    viewer = fx.register("viewer", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    key, identifier = issue(fx, ["portfolio:read", "family:read", "analysis:read"], viewer)
    other = check(fx.call("POST", "/ledgers", user=viewer, json={"name": "private"}), 201)["id"]
    assert fx.call("DELETE", f"/mcp/tokens/{identifier}").status_code == 404
    assert query(fx, key, "get_portfolio", ledger_id=other).status_code == 403
    for tool in ["get_family_portfolio", "get_analysis"]:
        assert check(query(fx, key, tool))["ledger_ids"] == [fx.ledger]
    assert not check(fx.call("GET", "/mcp/logs"))
    check(fx.ledger_call("DELETE", f"/grants/{viewer['user_id']}"), 204)
    assert check(query(fx, key, "list_ledgers")) == []
    assert query(fx, key, "get_family_portfolio").status_code == 403
    assert query(fx, key, "list_accounts", ledger_id=fx.ledger).status_code == 403
    assert fx.call("POST", "/mcp/tokens", user=viewer, json=dict(
        name="x", ledger_ids=[fx.ledger], scopes=["portfolio:read"], expires_days=1)).status_code == 403


def test_queries(fx):
    product = fx.product("us_stock", "AAPL")
    fx.add(product, "buy", 0, quantity="1.012345", price="100")
    key, _ = issue(fx, ["portfolio:read", "analysis:read"])
    lid = fx.ledger
    assert check(query(fx, key, "list_accounts", ledger_id=lid))[0]["id"] == fx.account
    positions = check(query(fx, key, "get_portfolio", ledger_id=lid))["positions"]
    assert positions == fx.report()["positions"] and positions[0]["market_value_cny"] is None
    assert check(query(fx, key, "search_products", query="aap"))[0]["id"] == product
    assert query(fx, key, "get_snapshot", ledger_id=lid, date=0).status_code == 422
    assert check(query(fx, key, "get_snapshot", ledger_id=lid, date=str(fx.days[0])))
    assert check(query(fx, key, "get_exchange_rate", currency="USD", day=str(fx.days[0])))["value"] is None
    chart = check(query(fx, key, "get_product_performance", ledger_id=lid, product_id=product))
    assert chart["points"] and all("events" not in x for x in chart["points"])
    key, _ = issue(fx, ["trades:read"])
    assert query(fx, key, "list_trades", ledger_id=lid, limit=101).status_code == 422
    assert check(query(fx, key, "list_trades", ledger_id=lid))["items"][0]["quantity"] == "1.012345"


def test_expiry_and_password_change(fx):
    key, identifier = issue(fx, ["analysis:read"])
    with fx.app.state.sessions() as db, write(db):
        db.get(McpToken, identifier).expires_at = now() - timedelta(seconds=1)
    assert fx.call("GET", "/mcp/verify", user=key).status_code == 401
    key, _ = issue(fx, ["analysis:read"])
    check(fx.call("POST", "/auth/password", json=dict(current_password="pass1234", new_password="pass12345")), 204)
    assert fx.call("GET", "/mcp/verify", user=key).status_code == 401
