from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta
from uuid import uuid4

from sqlalchemy import event, text

from ledger.db import initialize
from test_import import send, stock, xlsx
from test_ledger import amounts, check, fx


def test_split_fallback_and_fresh_quotes(fx):
    product = fx.product("us_stock", "AAPL")
    fx.quote("US", "AAPL", "price", 0, "100")
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.add(product, "buy", 0, quantity="1", price="100")
    fx.add(product, "split", 1, ratio="2")
    position = fx.report()["positions"][0]
    amounts(position, market_value=100, unrealized_cny=0)
    quote = position["accounts"][0]["valuation"]
    amounts(quote, raw_value=100, split_factor=2, value=50)
    assert quote["status"] == "stale_fallback"
    fx.add(product, "split", 2, ratio="3")
    fx.add(product, "split", 3, ratio="0.25")
    amounts(fx.report()["positions"][0], quantity="1.5", market_value=100)
    for day in fx.days[1:]:
        row = check(fx.ledger_call("GET", "/snapshots", params={"date": str(day)}))[0]
        amounts(row["data"], market_value=100, unrealized=0)
    fx.quote("US", "AAPL", "price", 3, "80")
    amounts(fx.report()["positions"][0], market_value=120, unrealized=20)


def test_concurrent_create_and_revision(fx):
    product = fx.product("fund", "123456")
    data = fx.payload(product, "buy", 5, quantity="1", price="2")
    params = {"request_id": str(uuid4())}
    def submit():
        return fx.ledger_call("POST", "/trades", json=data, params=params)
    with ThreadPoolExecutor(2) as pool:
        rows = list(pool.map(lambda _: check(submit(), 201), range(2)))
    assert rows[0] == rows[1]
    assert len(check(fx.ledger_call("GET", "/trades"))) == 1
    data["price"] = "3"
    assert submit().status_code == 409
    assert fx.ledger_call("POST", "/trades", json=data).status_code == 428
    endpoint = "/trades/" + str(rows[0]["id"])
    version = {"revision": rows[0]["recorded_at"]}
    assert fx.ledger_call("PUT", endpoint, json=data).status_code == 428
    check(fx.ledger_call("PUT", endpoint, json=data, params=version))
    assert fx.ledger_call("DELETE", endpoint, params=version).status_code == 409
    assert fx.ledger_call("PUT", endpoint, json=data, params=version).status_code == 409
    amounts(fx.report()["positions"][0], cost=3)


def test_preview_change_and_retry(fx):
    product = fx.product("us_stock", "AAPL")
    data = xlsx(stock("buy", 1, 2))
    def commit(token, body=data):
        return fx.ledger_call("POST", "/import/commit", files={"file": ("a.xlsx", body)},
                              data={"preview_id": token})
    token = check(send(fx, data))["preview_id"]
    assert commit(token, xlsx(stock("buy", 2, 2))).status_code == 409
    fx.add(product, "buy", 5, quantity="1", price="2")
    assert commit(token).status_code == 409
    preview = check(send(fx, data))
    assert preview["summary"]["duplicate_rows"] == 1
    # Explicit confirmation of a legitimate second fill is still supported.
    first = check(commit(preview["preview_id"]))
    assert first == check(commit(preview["preview_id"]))
    assert len(check(fx.ledger_call("GET", "/trades"))) == 2


def test_session_and_password(fx):
    old = dict(username="owner", password="pass1234")
    other = check(fx.call("POST", "/auth/login", json=old))
    devices = check(fx.call("GET", "/auth/sessions"))
    assert len(devices) == 2 and sum(row["current"] for row in devices) == 1
    second = next(row for row in devices if not row["current"])
    check(fx.call("DELETE", "/auth/sessions/" + second["id"]), 204)
    assert fx.call("GET", "/ledgers", user=other).status_code == 401
    new = {"current_password": "wrong123", "new_password": "another234"}
    assert fx.call("POST", "/auth/password", json=new).status_code == 403
    new["current_password"] = old["password"]
    check(fx.call("POST", "/auth/password", json=new), 204)
    assert fx.call("GET", "/ledgers").status_code == 401
    assert fx.call("POST", "/auth/login", json=old).status_code == 401
    logged = check(fx.call("POST", "/auth/login", json=old | {"password": new["new_password"]}))
    events = check(fx.call("GET", "/auth/events", user=logged))
    assert any(e["action"] == "password.change" for e in events)
    assert new["new_password"] not in str(events) and logged["access_token"] not in str(events)
    check(fx.call("DELETE", "/auth/sessions", user=logged), 204)
    assert fx.call("GET", "/ledgers", user=logged).status_code == 401


def test_account_invites_and_audit(fx):
    viewer = fx.register("v", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    code = check(fx.ledger_call("POST", "/invites"), 201)["invite"]
    pending = check(fx.ledger_call("GET", "/invites"))
    assert len(pending) == 1 and code not in str(pending)
    cancel = "/invites/" + pending[0]["id"]
    account = "/accounts/" + str(fx.account)
    update = {"name": "新名称", "platform": "IBKR"}
    for method, suffix, data in [("GET", "/invites", None), ("DELETE", cancel, None),
                                 ("GET", "/events", None), ("PUT", account, update)]:
        assert fx.ledger_call(method, suffix, user=viewer, json=data).status_code == 403
    check(fx.ledger_call("DELETE", cancel), 204)
    assert fx.call("POST", "/auth/redeem", user=viewer, json={"invite": code}).status_code == 422
    assert check(fx.ledger_call("PUT", account, json=update))["name"] == update["name"]
    assert fx.ledger_call("POST", "/accounts", json=update).status_code == 409
    assert fx.ledger_call("GET", "/export/csv").status_code == 200
    assert fx.ledger_call("GET", "/export/xlsx").status_code == 200
    actions = {e["action"] for e in check(fx.ledger_call("GET", "/events"))}
    assert {"account.edit", "invite.cancel", "export.csv", "export.xlsx"} <= actions
    assert check(fx.call("GET", "/status"))["schema_version"] == 3


def test_history_batched(fx):
    product = fx.product("us_stock", "AAPL")
    fx.days[0] = fx.days[-1] - timedelta(days=365)
    queries = []
    @event.listens_for(fx.app.state.engine, "before_cursor_execute")
    def count(conn, cursor, sql, *args):
        if sql.startswith("SELECT"):
            queries.append(sql)
    fx.add(product, "buy", 0, price="10", quantity="1")
    assert len(queries) < 30, len(queries)
    with fx.app.state.engine.connect() as conn:
        assert conn.scalar(text("SELECT count(*) FROM daily_snapshots")) == 366


def test_migration_from_old_database(fx):
    engine = fx.app.state.engine
    product = fx.product("us_stock", "AAPL")
    fx.quote("US", "AAPL", "price", 0, "100")
    fx.add(product, "buy", 0, quantity="1", price="100")
    fx.add(product, "split", 1, ratio="2")
    with engine.begin() as conn:
        conn.execute(text("DELETE FROM schema_versions"))
        conn.execute(text("ALTER TABLE login_sessions DROP COLUMN device"))
        conn.execute(text("ALTER TABLE accounts DROP COLUMN archived"))
        conn.execute(text("ALTER TABLE ledgers DROP COLUMN archived"))
        conn.execute(text("DELETE FROM daily_snapshots"))
    initialize(engine)
    initialize(engine)
    snap = check(fx.ledger_call("GET", "/snapshots", params={"date": str(fx.days[2])}))[0]
    amounts(snap["data"], market_value=100)
    assert check(fx.call("GET", "/auth/sessions"))[0]["device"] == "旧版客户端"


def test_admin_recovery_and_forward_version(fx, monkeypatch):
    import sys
    import pytest
    from ledger import worker
    from ledger.db import SchemaVersion
    monkeypatch.setattr(worker, "database", lambda: (fx.app.state.engine, fx.app.state.sessions))
    monkeypatch.setattr(sys, "argv", ["worker", "reset-password"])
    monkeypatch.setattr("builtins.input", lambda _: "owner")
    monkeypatch.setattr("getpass.getpass", lambda _: "reset456")
    worker.main()
    assert fx.call("GET", "/ledgers").status_code == 401
    logged = check(fx.call("POST", "/auth/login", json={"username": "owner", "password": "reset456"}))
    assert any(e["action"] == "password.reset" for e in check(fx.call("GET", "/auth/events", user=logged)))
    with fx.app.state.engine.begin() as conn:
        conn.execute(SchemaVersion.__table__.insert().values(version=999))
    with pytest.raises(RuntimeError):
        initialize(fx.app.state.engine)
    assert fx.call("GET", "/health").status_code == 503
