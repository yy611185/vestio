"""Exercise both connector protocols against a disposable Vestio database."""
import asyncio
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
from contextlib import contextmanager
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[1]
SPEC = ROOT / "web/public/vestio-muse.json"


def serve_fixture(path, port):
    sys.path[:0] = [str(ROOT / "backend"), str(ROOT / "backend/tests")]
    import uvicorn
    from test_ledger import Fixture

    fx = Fixture("sqlite:///" + Path(path).as_posix())
    product = fx.product("fund", "123456")
    fx.add(product, "buy", 0, price="10.1234", quantity="12.3456")
    fx.product("fund", "654321")
    print(fx.owner["access_token"], flush=True)
    uvicorn.run(fx.app, host="127.0.0.1", port=int(port), log_level="warning", access_log=False)


@contextmanager
def service(command, health, **env):
    import httpx

    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = str(sock.getsockname()[1])
    url = "http://127.0.0.1:" + port
    with subprocess.Popen([*command, port], cwd=ROOT / "mcp-server", stdout=subprocess.PIPE,
                          text=True, env={**os.environ, **env}) as process:
        try:
            with httpx.Client(trust_env=False) as client:
                for _ in range(200):
                    if process.poll() is not None:
                        raise RuntimeError("service terminated during startup")
                    try:
                        if client.get(url + health).is_success:
                            break
                    except httpx.ConnectError:
                        pass
                    time.sleep(.1)
                else:
                    raise RuntimeError("service startup timeout")
            yield url, process
        finally:
            process.terminate()
            process.wait(timeout=10)


def muse_spec(tools):
    paths = {}
    for tool in sorted(tools, key=lambda t: t.name):
        path = "/api/v1/mcp/query/" + tool.name.removeprefix("vestio_")
        schema = tool.inputSchema
        if tool.name == "vestio_preview_trade":
            # MCP refs are local to the tool. Inline Trade in the OpenAPI document.
            schema = dict(schema)
            trade = schema.pop("$defs")["Trade"]
            schema["properties"] = {**schema["properties"], "trade": trade}
        paths[path] = {"post": {
            "operationId": tool.name, "description": tool.description,
            "requestBody": {"required": True, "content": {
                "application/json": {"schema": schema}}},
            "responses": {"200": {"description": "Vestio JSON. Decimal values are strings. Null means unavailable."},
                          "401": {"description": "Invalid, revoked or expired token"},
                          "403": {"description": "Insufficient scope or ledger access"},
                          "422": {"description": "Invalid query parameters"}}
        }}
    return {"openapi": "3.1.0", "info": {"title": "Vestio connector", "version": "1.2.0"},
            "servers": [{"url": "/"}], "security": [{"vestioToken": []}],
            "components": {"securitySchemes": {"vestioToken": {"type": "http", "scheme": "bearer"}}},
            "paths": paths}


async def check(api, url, session_token):
    import httpx
    from mcp import ClientSession
    from mcp.client.streamable_http import streamablehttp_client

    with httpx.Client(base_url=api, headers={"Authorization": "Bearer " + session_token},
                      trust_env=False) as client:
        issued = client.post("/mcp/tokens", json=dict(name="Hermes", ledger_ids=[1], expires_days=1,
            scopes=["portfolio:read", "analysis:read", "trades:read", "family:read", "trades:write"])).raise_for_status().json()
        headers = {"Authorization": "Bearer " + issued["token"]}
        async with streamablehttp_client(url + "/mcp", headers=headers) as (read, write, _):
            async with ClientSession(read, write) as session:
                await session.initialize()
                tools = (await session.list_tools()).tools
                spec = muse_spec(tools)
                if "--generate" in sys.argv:
                    SPEC.write_text(json.dumps(spec, ensure_ascii=False, indent=2) + "\n", encoding="utf8")
                assert spec == json.loads(SPEC.read_text(encoding="utf8")), "regenerate with --generate"
                ledger = {"ledger_id": 1}
                preview = {**ledger, "request_id": str(uuid4()), "trade": {
                    "account_id": 1, "product_id": 2, "kind": "buy", "date": "2024-01-01",
                    "price": "1.12345678", "quantity": "10.1234",
                }}
                examples = {
                    "list_ledgers": {}, "list_accounts": ledger, "get_portfolio": ledger,
                    "get_family_portfolio": {}, "get_analysis": ledger,
                    "get_product_performance": {**ledger, "product_id": 1},
                    "list_trades": ledger, "get_snapshot": {**ledger, "date": "2024-01-01"},
                    "get_exchange_rate": {"currency": "CNY", "day": "2024-01-01"},
                    "search_products": {"query": "123456"},
                    "list_products": {"query": "654321"},
                    "get_advanced_analysis": ledger, "get_investment_report": {},
                    "preview_trade": preview,
                }
                assert {t.name for t in tools} == {"vestio_" + name for name in examples}
                for name, params in examples.items():
                    result = await session.call_tool("vestio_" + name, params)
                    assert not result.isError, (name, result.content)
                    if name == "list_trades":
                        assert "12.3456" in str(result.content)
                    if name == "list_products":
                        assert result.structuredContent["items"][0]["id"] == 2
                    if name == "get_investment_report":
                        assert result.structuredContent["report"]
                    if name == "preview_trade":
                        draft = result.structuredContent
                        assert draft["status"] == "pending" and draft["trade_id"] is None
                assert (await session.call_tool("vestio_get_portfolio", {"ledger_id": 2})).isError
        def retry():
            value = client.post("/mcp/query/preview_trade", headers=headers, json=preview).raise_for_status().json()
            assert value["id"] == draft["id"]
            return value

        assert retry()["status"] == "pending"
        confirm = f"/mcp/drafts/{draft['id']}/confirm"
        assert client.post(confirm, headers=headers, json={}).status_code in (401, 403)
        assert client.post("/mcp/query/list_trades", headers=headers, json=ledger).raise_for_status().json()["total"] == 1
        client.post(confirm, json={}).raise_for_status()
        confirmed = retry()
        assert confirmed["status"] == "confirmed" and confirmed["trade_id"]
        assert client.post(confirm, json={}).status_code in (200, 409)
        data = client.post("/mcp/query/list_trades", headers=headers, json={"ledger_id": 1})
        assert data.raise_for_status().json()["total"] == 2 and "1.12345678" in data.text
        assert len(client.get("/mcp/logs").raise_for_status().json()) >= 3
        client.delete("/mcp/tokens/" + str(issued["grant"]["id"])).raise_for_status()
        assert client.post("/mcp/query/list_ledgers", headers=headers, json={}).status_code == 401
        assert client.post(url + "/mcp", headers=headers, json={}).status_code == 401


if __name__ == "__main__":
    if sys.argv[1:2] == ["--fixture"]:
        serve_fixture(*sys.argv[2:])
    else:
        python = ROOT / "backend/.venv" / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
        with tempfile.TemporaryDirectory() as temp, service(
            [python, __file__, "--fixture", str(Path(temp) / "test.db")], "/api/v1/health"
        ) as (origin, backend), service(
            [sys.executable, "server.py", "--transport", "http", "--host", "127.0.0.1", "--port"],
            "/health", VESTIO_API_URL=origin + "/api/v1"
        ) as (mcp_url, _):
            asyncio.run(check(origin + "/api/v1", mcp_url, backend.stdout.readline().strip()))
            print("MCP HTTP and Muse REST integration passed")
