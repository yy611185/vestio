from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta
from uuid import uuid4

from sqlalchemy import select

from ledger.db import McpDraft, Receipt, Snapshot, Trade, now, write
from test_ledger import check, fx
from test_mcp import issue, query

SCOPES = ["trades:write", "trades:read", "portfolio:read"]


def payload(fx):
    product = fx.product("us_stock", "AAPL")
    return dict(ledger_id=fx.ledger, request_id=str(uuid4()),
                trade=fx.payload(product, "buy", 0, price="100", quantity="0.0000000123456789"))


def test_preview_and_concurrent_confirmation(fx):
    key, _ = issue(fx, SCOPES)
    args = payload(fx)
    draft = check(query(fx, key, "preview_trade", **args))
    assert draft["trade"]["quantity"] == args["trade"]["quantity"] == draft["quantity_after"]
    assert draft["product_code"] == "AAPL" and draft["market"] == "NASDAQ"
    assert draft["cash"] == "-0.0000012345678900" and draft["cash_cny"] is None
    assert draft["status"] == "pending" and draft["trade_id"] is None
    assert check(query(fx, key, "preview_trade", **args)) == draft
    assert check(fx.call("GET", "/mcp/drafts")) == [draft]
    with fx.app.state.sessions() as db:
        for model in (Receipt, Trade, Snapshot):
            assert db.scalar(select(model)) is None
    conflict = args | {"trade": args["trade"] | {"price": "99"}}
    check(query(fx, key, "preview_trade", **conflict), 409)
    other, _ = issue(fx, SCOPES)
    check(query(fx, other, "preview_trade", **args), 409)
    path = f"/mcp/drafts/{draft['id']}/confirm"
    check(fx.call("POST", path, user=key, json={}), 401)
    check(fx.call("POST", "/mcp/drafts/2147483648/confirm", json={}), 422)
    check(fx.call("POST", path, json={"trade": {}}), 422)
    with ThreadPoolExecutor(2) as pool:
        a, b = pool.map(lambda _: check(fx.call("POST", path, json={})), range(2))
    assert a == b == check(query(fx, key, "preview_trade", **args))
    assert a["status"] == "confirmed"
    assert check(fx.call("GET", "/mcp/drafts")) == []
    receipt = check(fx.ledger_call("POST", "/trades", json=args["trade"],
                                   params={"request_id": args["request_id"]}), 201)
    assert a["trade_id"] == receipt["id"]
    with fx.app.state.sessions() as db:
        assert db.scalars(select(Trade.id)).all() == [receipt["id"]]
        assert db.scalar(select(Snapshot)) is not None


def test_draft_permissions_and_rejection(fx):
    viewer = fx.register("viewer", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    check(fx.call("POST", "/mcp/tokens", user=viewer, json=dict(
        name="x", ledger_ids=[fx.ledger], scopes=SCOPES, expires_days=1)), 403)
    args = payload(fx)
    readonly, _ = issue(fx, ["trades:read"])
    check(query(fx, readonly, "preview_trade", **args), 403)
    key, _ = issue(fx, SCOPES)
    check(query(fx, key, "preview_trade", **(args | {"request_id": "bad"})), 422)
    draft = check(query(fx, key, "preview_trade", **args))
    path = f"/mcp/drafts/{draft['id']}"
    assert not check(fx.call("GET", "/mcp/drafts", user=viewer))
    for action in ("/confirm", "/reject"):
        check(fx.call("POST", path + action, user=viewer, json={}), 404)
    for _ in range(2):
        assert check(fx.call("POST", path + "/reject", json={}))["status"] == "rejected"
    check(fx.call("POST", path + "/confirm", json={}), 409)
    assert check(query(fx, key, "preview_trade", **args))["status"] == "rejected"


def test_draft_oversell_stale_expired_and_revoked(fx):
    key, token_id = issue(fx, SCOPES)
    args = payload(fx)
    product = args["trade"]["product_id"]
    fx.add(product, "buy", 0, quantity="2", price="4")
    fx.add(product, "sell", 3, quantity="2", price="5")
    args["trade"] = fx.payload(product, "sell", 1, quantity="1", price="6")
    check(query(fx, key, "preview_trade", **args), 422)
    args["trade"]["kind"] = "buy"
    for case in ("stale", "expired", "revoked"):
        args["request_id"] = str(uuid4())
        draft = check(query(fx, key, "preview_trade", **args))
        if case == "stale":
            fx.add_account("changed")
        elif case == "expired":
            with fx.app.state.sessions() as db, write(db):
                db.get(McpDraft, draft["id"]).expires_at = now() - timedelta(seconds=1)
        else:
            check(fx.call("DELETE", f"/mcp/tokens/{token_id}"), 204)
        check(fx.call("POST", f"/mcp/drafts/{draft['id']}/confirm", json={}),
              403 if case == "revoked" else 409)
    with fx.app.state.sessions() as db:
        assert len(db.scalars(select(Trade.id)).all()) == 2
