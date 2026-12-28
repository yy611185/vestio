from test_ledger import check, fx
from test_mcp import issue, query


def test_authorization_for_drafts_and_catalog(fx):
    scopes = ["trades:write", "portfolio:read", "trades:read"]
    params = dict(name="Hermes", ledger_ids=[fx.ledger], scopes=scopes, expires_days=1)
    for missing in ("portfolio:read", "trades:read"):
        data = params | {"scopes": [s for s in scopes if s != missing]}
        assert fx.call("POST", "/mcp/tokens", json=data).status_code == 422
    viewer = fx.register("viewer", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    assert fx.call("POST", "/mcp/tokens", user=viewer, json=params).status_code == 403
    product = fx.product("us_stock", "AAPL")
    read, _ = issue(fx, ["portfolio:read", "trades:read"])
    assert query(fx, read, "preview_trade").status_code == 403
    assert query(fx, read, "list_products", query="AAPL").status_code == 403
    writer, _ = issue(fx, scopes)
    assert check(query(fx, writer, "search_products", query="AAPL")) == []
    assert check(query(fx, writer, "list_products", query="AAPL"))[0]["id"] == product
    assert query(fx, writer, "confirm_trade").status_code == 404


def test_report_requires_both_scopes_and_limits_family(fx):
    other = check(fx.call("POST", "/ledgers", json={"name": "other"}), 201)["id"]
    for tool in ("get_advanced_analysis", "get_investment_report"):
        for scope in ("portfolio:read", "analysis:read"):
            key, _ = issue(fx, [scope])
            assert query(fx, key, tool, ledger_id=fx.ledger).status_code == 403
        scopes = ["portfolio:read", "analysis:read"]
        key, _ = issue(fx, scopes)
        assert query(fx, key, tool).status_code == 403
        assert query(fx, key, tool, ledger_id=other).status_code == 403
        assert query(fx, key, tool, ledger_id=fx.ledger, benchmark=101).status_code == 422
        key, _ = issue(fx, scopes + ["family:read"])
        result = check(query(fx, key, tool))
        assert result["ledger_ids"] == [fx.ledger]
        if tool == "get_investment_report":
            assert result["report"]
