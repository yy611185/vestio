import asyncio
import json

import httpx
import pytest

import server


@pytest.fixture(scope="module")
def anyio_backend():
    return "asyncio"


@pytest.fixture(scope="module")
async def app(anyio_backend):
    app = server.server.streamable_http_app()
    async with app.router.lifespan_context(app):
        yield app


@pytest.fixture
async def client(app, monkeypatch):
    monkeypatch.setenv("VESTIO_MCP_TOKEN", "ambient")
    monkeypatch.setenv("VESTIO_MCP_ALLOWED_ORIGINS", "https://trusted.example")

    async def backend(request):
        token = request.headers["authorization"]
        if request.url.path.endswith("/verify"):
            if token not in ("Bearer Alice", "Bearer Bob"):
                return httpx.Response(401)
            return httpx.Response(200, json={"scopes": ["portfolio:read"], "ledger_ids": [1]})
        assert request.method == "POST"
        assert "/mcp/query/" in request.url.path
        await asyncio.sleep(0.01)
        if request.url.path.endswith("/get_analysis"):
            return httpx.Response(403, text="private details")
        return httpx.Response(200, json={
            "owner": token.split()[1], "args": json.loads(request.content),
            "amount": "1234.567890123456789", "rate": None,
        })

    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app=server.BearerMiddleware(app)),
        base_url="http://test",
        headers={"Accept": "application/json, text/event-stream"},
    ) as client:
        original = httpx.AsyncClient
        monkeypatch.setattr(
            httpx, "AsyncClient", lambda **kw: original(transport=httpx.MockTransport(backend), **kw)
        )
        yield client


def rpc(name, **args):
    return {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
            "params": {"name": "vestio_" + name, "arguments": args}}


@pytest.mark.anyio
async def test_auth(client):
    assert (await client.get("/health")).status_code == 200
    for headers in ({}, {"Authorization": "Bearer revoked"},
                    [("Authorization", "Bearer Alice"), ("Authorization", "Bearer Bob")]):
        res = await client.post("/mcp", headers=headers, json=rpc("list_ledgers"))
        assert res.status_code == 401
        assert res.headers["www-authenticate"].startswith("Bearer")
    headers = {"Authorization": "Bearer Alice", "Origin": "https://trusted.example.evil"}
    assert (await client.post("/mcp", headers=headers, json=rpc("list_ledgers"))).status_code == 403
    headers["Origin"] = "https://trusted.example"
    response = await client.post("/mcp", headers=headers,
                                 json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
    tools = response.json()["result"]["tools"]
    assert len(tools) == 14
    assert [t["name"] for t in tools if not t["annotations"]["readOnlyHint"]] == ["vestio_preview_trade"]
    assert all(t["annotations"]["idempotentHint"] for t in tools)


@pytest.mark.anyio
async def test_preview_and_reports(client):
    async def call(name, **args):
        response = await client.post("/mcp", headers={"Authorization": "Bearer Alice"}, json=rpc(name, **args))
        return response.json()["result"]

    trade = dict(account_id=1, product_id=2, date="2026-01-01", kind="buy",
                 quantity="12.000000000000000001", price="0.12345")
    params = dict(ledger_id=1, request_id="bc041115-dcee-4410-b2c5-303c88031512", trade=trade)
    assert (await call("preview_trade", **params))["structuredContent"]["args"] == params
    for patch in ({"price": 1.23}, {"quantity": "1e3"}, {"kind": "unknown"}, {"confirm": True}):
        assert (await call("preview_trade", **{**params, "trade": trade | patch}))["isError"]
    assert (await call("preview_trade", **{**params, "request_id": "bad"}))["isError"]
    for name in ("get_advanced_analysis", "get_investment_report"):
        assert (await call(name))["structuredContent"]["args"] == {"benchmark": 3}
        assert (await call(name, benchmark=101))["isError"]
    assert (await call("list_products", query="ABC"))["structuredContent"]["args"] == {"query": "ABC", "limit": 20}


@pytest.mark.anyio
async def test_parallel_calls(client):
    async def call(owner):
        response = await client.post(
            "/mcp", headers={"Authorization": f"Bearer {owner}"},
            json=rpc("list_trades", ledger_id=1, start="2026-01-01"),
        )
        assert "mcp-session-id" not in response.headers
        result = response.json()["result"]
        assert result["structuredContent"] == {
            "owner": owner, "args": {"ledger_id": 1, "start": "2026-01-01", "limit": 30},
            "amount": "1234.567890123456789", "rate": None,
        }
    await asyncio.gather(call("Alice"), call("Bob"))


@pytest.mark.anyio
async def test_denied_and_invalid_arguments(client):
    for payload in (rpc("get_analysis"), rpc("list_trades", ledger_id=1, limit=101),
                    rpc("search_products", query=""), rpc("get_snapshot", ledger_id=1, date="bad")):
        response = await client.post("/mcp", headers={"Authorization": "Bearer Alice"}, json=payload)
        assert response.json()["result"]["isError"]
        assert "private details" not in response.text


@pytest.mark.anyio
async def test_stdio_round_trip():
    import sys
    from http.server import BaseHTTPRequestHandler, HTTPServer
    from threading import Thread

    from mcp import ClientSession, StdioServerParameters
    from mcp.client.stdio import stdio_client

    class Backend(BaseHTTPRequestHandler):
        def reply(self, data):
            assert self.headers.get("Authorization") == "Bearer local-token"
            self.send_response(200)
            self.end_headers()
            self.wfile.write(json.dumps(data).encode())

        def do_GET(self):
            assert self.path == "/api/v1/mcp/verify"
            self.reply({"scopes": [], "ledger_ids": [7]})

        def do_POST(self):
            assert self.path == "/api/v1/mcp/query/list_ledgers"
            self.reply([{"id": 7}])

    with HTTPServer(("127.0.0.1", 0), Backend) as backend:
        thread = Thread(target=backend.serve_forever, daemon=True)
        thread.start()
        try:
            params = StdioServerParameters(
                command=sys.executable, args=[server.__file__],
                env={"VESTIO_API_URL": f"http://127.0.0.1:{backend.server_port}/api/v1",
                     "VESTIO_MCP_TOKEN": "local-token"},
            )
            async with stdio_client(params) as streams, ClientSession(*streams) as session:
                await session.initialize()
                result = await session.call_tool("vestio_list_ledgers", {})
                assert result.structuredContent == {"items": [{"id": 7}]}
                assert json.loads(result.content[0].text) == [{"id": 7}]
        finally:
            backend.shutdown()
            thread.join()
