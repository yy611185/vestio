from uuid import uuid4
import os
import csv
import io
from datetime import timedelta
from decimal import Decimal

import pytest
from fastapi.testclient import TestClient
from openpyxl import load_workbook

from ledger.api import create_app, issue
from ledger.calc import today
from ledger.db import write
from ledger.market import daily, latest, record
from ledger.worker import run_cycle

ROOT = "/api/v1"


def check(result, status=200):
    assert result.status_code == status, result.text
    if result.content:
        return result.json()


class Fixture:
    def __init__(self, url):
        self.app = create_app(url)
        self.client = TestClient(self.app)
        self.days = [today() - timedelta(days=offset) for offset in range(5, -1, -1)]
        with self.app.state.sessions() as db, write(db):
            code = issue(db, None)["invite"]
        self.owner = self.register("owner", code)
        self.ledger = check(self.call("GET", "/ledgers"))[0]["id"]
        self.account = self.add_account("IBKR")

    @staticmethod
    def auth(user):
        return {"Authorization": "Bearer " + user["access_token"]}

    def register(self, username, code):
        return check(self.client.post(ROOT + "/auth/register", json={
            "username": username, "password": "pass1234", "invite": code
        }), 201)

    def call(self, method, path, user=None, **kwargs):
        return self.client.request(method, ROOT + path, headers=self.auth(user or self.owner), **kwargs)

    def ledger_call(self, method, suffix, **kwargs):
        return self.call(method, f"/ledgers/{self.ledger}{suffix}", **kwargs)

    def add_account(self, name):
        return check(self.ledger_call("POST", "/accounts", json={"name": name, "platform": name}), 201)["id"]

    def product(self, kind, code):
        return check(self.ledger_call("POST", "/products", json=dict(
            kind=kind, code=code, name=code, currency="USD" if kind == "us_stock" else "CNY",
            market="NASDAQ" if kind == "us_stock" else "FUND"
        )), 201)["id"]

    def add(self, product, kind, index, account_id=None, **values):
        data = self.payload(product, kind, index, account_id, **values)
        return check(self.ledger_call("POST", "/trades", json=data, params={"request_id": str(uuid4())}), 201)

    def payload(self, product, kind, index, account_id=None, **values):
        return dict(account_id=account_id or self.account, product_id=product, kind=kind,
                    date=str(self.days[index]), **values)

    def quote(self, market, code, kind, index, value, annualized=None):
        day = self.days[index]
        target = market, code, kind, "HKD" if market == "HK" else "USD" if kind == "price" else "CNY"
        data = dict(market=market, code=code, kind=kind, currency=target[3], value=Decimal(value),
                    annualized=Decimal(annualized) if annualized else None, as_of=daily(str(day)),
                    session=kind, fetched_at=daily(str(today())), business_date=day,
                    source="fixture", status="fresh")
        with self.app.state.sessions() as db, write(db):
            record(db, target, data)

    def report(self):
        return check(self.ledger_call("GET", "/portfolio"))


@pytest.fixture
def fx(tmp_path):
    url = os.getenv("VESTIO_TEST_POSTGRES")
    if not url:
        yield Fixture("sqlite:///" + (tmp_path / "ledger.db").as_posix())
        return
    from sqlalchemy import create_engine, text
    from sqlalchemy.engine import make_url
    from ledger.db import initialize
    schema = "test_" + uuid4().hex
    admin = create_engine(url)
    with admin.begin() as conn:
        conn.execute(text("CREATE SCHEMA " + schema))
    scoped = make_url(url).update_query_dict({"options": "-csearch_path=" + schema})
    engine = create_engine(scoped)
    try:
        initialize(engine)
        fixture = Fixture(scoped)
        try:
            yield fixture
        finally:
            fixture.app.state.engine.dispose()
    finally:
        engine.dispose()
        with admin.begin() as conn:
            conn.execute(text("DROP SCHEMA " + schema + " CASCADE"))
        admin.dispose()


def amounts(row, **expected):
    for name, value in expected.items():
        assert isinstance(row[name], str)
        assert Decimal(row[name]) == Decimal(value), (name, row[name], value)


def test_fifo_fx_dividend_split_and_correction(fx):
    stock = fx.product("us_stock", "AAPL")
    for i, rate in enumerate(["6", "7", "8", "9", "10", "11"]):
        fx.quote("FX", "USD", "fx", i, rate)
    fx.quote("US", "AAPL", "price", 5, "40")
    opening = fx.add(stock, "opening", 0, quantity="10", amount="100")
    fx.add(stock, "buy", 1, quantity="5", price="20", fee="5")
    sale = fx.add(stock, "sell", 2, quantity="12", price="30", fee="10")
    amounts(sale, cash=350, realized=208, realized_cny=1906, fx_rate=8)
    fx.add(stock, "dividend", 3, amount="10", fee="2")
    fx.add(stock, "reinvest", 4, amount="30", quantity="1")
    fx.add(stock, "split", 5, ratio="2")
    pos = fx.report()["positions"][0]
    amounts(pos, quantity=8, cost=93, cost_cny=741, market_value=320,
            market_value_cny=3520, dividends=38, dividends_cny=372, unrealized=227,
            unrealized_cny=2779, total_pnl=473, total_pnl_cny=5057)
    lots = pos["accounts"][0]["lots"]
    assert [lot["kind"] for lot in lots] == ["buy", "reinvest"]
    amounts(lots[0], quantity=6, unit_cost="10.5", fx_rate=7)
    history_date = str(fx.days[2])
    before = check(fx.ledger_call("GET", "/snapshots", params={"date": history_date}))[0]
    amounts(before["data"], realized=208, quantity=3)
    corrected = fx.payload(stock, "opening", 0, quantity="10", amount="200")
    opening = check(fx.ledger_call("PUT", f"/trades/{opening['id']}", params={"revision": opening["recorded_at"]}, json=corrected))
    after = check(fx.ledger_call("GET", "/snapshots", params={"date": history_date}))[0]
    amounts(after["data"], realized=108, realized_cny=1306)
    assert fx.ledger_call("DELETE", f"/trades/{opening['id']}", params={"revision": opening["recorded_at"]}).status_code == 422
    amounts(fx.report()["positions"][0], realized=108)


@pytest.mark.parametrize(("kind", "code"), [("fund", "270002"), ("qdii", "000179")])
def test_weighted_funds_pending_and_stale(fx, kind, code):
    fund = fx.product(kind, code)
    fx.add(fund, "opening", 0, quantity="10", amount="10")
    fx.add(fund, "buy", 1, quantity="10", price="3")
    sale = fx.add(fund, "sell", 2, quantity="5", price="4")
    amounts(sale, realized=10)
    pos = fx.report()["positions"][0]
    amounts(pos, quantity=15, cost=30)
    assert pos["market_value"] is pos["unrealized"] is None
    assert pos["accounts"][0]["valuation"]["status"] == "pending_valuation"
    fx.quote("FUND", code, "nav", 3, "2.5")
    pos = fx.report()["positions"][0]
    amounts(pos, market_value="37.5", unrealized="7.5")
    val = pos["accounts"][0]["valuation"]
    assert val["status"] == "stale_fallback"
    assert val["business_date"] == str(fx.days[3])
    assert val["as_of"].endswith("16:00:00+00:00")
    assert val["source"] == "fixture"


def test_money_balance_income_and_public_rates(fx):
    product = fx.product("money", "000198")
    fx.quote("FUND", "000198", "money_yield", 4, "0.2046", "0.7720")
    fx.add(product, "money_update", 1, balance="1100", income="100", income_mode="cumulative")
    fx.add(product, "money_update", 2, balance="1200", income="25", income_mode="incremental")
    fx.add(product, "money_update", 3, balance="1230", income="140", income_mode="cumulative")
    fx.add(product, "money_update", 4, balance="1240", income="10", income_mode="incremental")
    row = fx.report()["positions"][0]["accounts"][0]
    amounts(row, market_value=1240, realized=150, total_pnl=150, money_income=150)
    amounts(row["public_yield"], value="0.2046", annualized="0.7720")
    assert row["valuation"]["source"] == "manual"
    assert row["valuation"]["fetched_at"]


def test_account_rollup_grants_export_and_family(fx):
    fund = fx.product("fund", "270048")
    account2 = fx.add_account("广发基金")
    fx.quote("FUND", "270048", "nav", 5, "2")
    first = fx.add(fund, "opening", 0, quantity="100", amount="100")
    fx.add(fund, "buy", 2, account_id=account2, quantity="20", price="1", note="=formula")
    fx.add(fund, "dividend", 3, account_id=account2, amount="10")
    pos = fx.report()["positions"][0]
    amounts(pos, market_value=240, quantity=120, dividends=10)
    assert len(pos["accounts"]) == 2 and all(account["lots"] for account in pos["accounts"])

    invite = check(fx.ledger_call("POST", "/invites"), 201)["invite"]
    viewer = fx.register("viewer", invite)
    duplicate = check(fx.ledger_call("POST", "/invites"), 201)["invite"]
    check(fx.call("POST", "/auth/redeem", user=viewer, json={"invite": duplicate}))
    assert fx.call("POST", "/auth/redeem", user=viewer, json={"invite": duplicate}).status_code == 422
    family = check(fx.call("GET", "/family/portfolio", user=viewer))
    assert len(family["ledger_ids"]) == len(set(family["ledger_ids"])) == 2
    amounts(family["totals"], market_value_cny=240)
    assert check(fx.ledger_call("GET", "/portfolio", user=viewer))["role"] == "viewer"
    assert len(check(fx.ledger_call("GET", "/trades", user=viewer))) == 3
    valid = fx.payload(fund, "buy", 0, quantity="1", price="1")
    for method, path, data in [
        ("POST", "/trades", valid), ("PUT", f"/trades/{first['id']}", valid),
        ("DELETE", f"/trades/{first['id']}", None), ("POST", "/invites", None),
        ("GET", "/grants", None), ("DELETE", f"/grants/{viewer['user_id']}", None),
        ("POST", "/accounts", {"name": "new", "platform": "new"}),
        ("GET", "/export/csv", None), ("GET", "/export/xlsx", None),
    ]:
        assert fx.ledger_call(method, path, user=viewer, json=data).status_code == 403

    params = dict(account_id=account2, start=str(fx.days[2]), end=str(fx.days[2]))
    result = fx.ledger_call("GET", "/export/csv", params=params)
    assert result.status_code == 200
    rows = list(csv.DictReader(io.StringIO(result.content.decode("utf-8-sig"))))
    assert len(rows) == 1 and rows[0]["note"] == "'=formula"
    result = fx.ledger_call("GET", "/export/xlsx", params=params)
    assert result.status_code == 200
    book = load_workbook(io.BytesIO(result.content), read_only=True)
    assert book.sheetnames == ["持仓", "交易"]
    for sheet in book:
        headers, row = list(sheet.values)
        assert row[headers.index("account_id")] == account2
    assert fx.ledger_call("DELETE", f"/grants/{viewer['user_id']}").status_code == 204
    assert fx.ledger_call("GET", "/portfolio", user=viewer).status_code == 403


def test_exact_sqlite_and_wire_validation(fx):
    fund = fx.product("fund", "270002")
    value = "12345678901234567890.123456789012345678901234"
    result = fx.add(fund, "opening", 0, quantity=value, amount=value)
    assert result["quantity"] == value
    assert check(fx.ledger_call("GET", "/trades"))[0]["amount"] == value
    invalid = fx.payload(fund, "buy", 1, quantity=0.1, price="1")
    assert fx.ledger_call("POST", "/trades", json=invalid).status_code == 422


def test_empty_quote_and_worker_daily_gap(fx, monkeypatch):
    fund = fx.product("fund", "270002")
    fx.add(fund, "opening", 3, quantity="1", amount="1")
    from sqlalchemy import delete
    from ledger.db import Snapshot
    with fx.app.state.sessions() as db, write(db):
        db.execute(delete(Snapshot).where(Snapshot.date >= fx.days[4]))
    monkeypatch.setattr("ledger.worker.historical_quotes", lambda *args: [])
    monkeypatch.setattr("ledger.worker.collect_targets", lambda targets: [(None, [], []) for _ in targets])
    run_cycle(fx.app.state.sessions)
    run_cycle(fx.app.state.sessions)
    for day in fx.days[4:]:
        rows = check(fx.ledger_call("GET", "/snapshots", params={"date": str(day)}))
        assert len(rows) == 1
        assert rows[0]["data"]["valuation"]["status"] == "pending_valuation"
    fx.quote("FUND", "270002", "nav", 5, "2.5")
    with fx.app.state.sessions() as db, write(db):
        assert latest(db, "FUND", "270002", "nav", today(), live=True)["status"] == "fresh"
        record(db, ("FUND", "270002", "nav", "CNY"), None)
        stale = latest(db, "FUND", "270002", "nav", today(), live=True)
        assert stale["status"] == "stale_fallback"
        assert stale["value"] == Decimal("2.5")



def test_current_fx_and_historical_cost_are_independent(fx):
    stock = fx.product("us_stock", "AAPL")
    account2 = fx.add_account("长桥")
    fx.add(stock, "opening", 0, quantity="2", amount="10")
    fx.add(stock, "opening", 1, account_id=account2, quantity="1", amount="10")
    fx.quote("US", "AAPL", "price", 5, "20")
    row = fx.report()
    assert row["totals"]["market_value_cny"] is None
    amounts(row["positions"][0], market_value=60)
    fx.quote("FX", "USD", "fx", 1, "6.5")
    row = fx.report()
    amounts(row["totals"], market_value_cny=390)
    assert row["totals"]["cost_cny"] is None
    assert row["totals"]["unrealized_cny"] is None


def test_move_correction_rebuilds_both_accounts_and_rolls_back(fx):
    fund = fx.product("fund", "270002")
    account2 = fx.add_account("支付宝")
    initial = fx.add(fund, "opening", 1, quantity="10", amount="10")
    sale = fx.add(fund, "sell", 2, quantity="10", price="2")

    moved = fx.payload(fund, "opening", 0, account_id=account2, quantity="10", amount="10")
    assert fx.ledger_call("PUT", f"/trades/{initial['id']}", params={"revision": initial["recorded_at"]}, json=moved).status_code == 422
    assert fx.report()["closed_positions"][0]["accounts"][0]["account_id"] == fx.account
    assert fx.ledger_call("DELETE", f"/trades/{sale['id']}", params={"revision": sale["recorded_at"]}).status_code == 204
    check(fx.ledger_call("PUT", f"/trades/{initial['id']}", params={"revision": initial["recorded_at"]}, json=moved))
    rows = check(fx.ledger_call("GET", "/snapshots", params={"date": str(fx.days[2])}))
    assert [row["account_id"] for row in rows] == [account2]
    amounts(rows[0]["data"], quantity=10, cost=10)



def test_health_logout_and_registration_policy(fx):
    health = fx.client.get(ROOT + "/health")
    assert check(health) == {"status": "ok"}
    assert health.headers["cache-control"] == "no-store"
    for bad_password in ("weak-pass", "12345678", "ABCDEF12", "abc1234"):
        invalid = fx.client.post(ROOT + "/auth/register", json={
            "username": "guest", "password": bad_password, "invite": "private-code"
        })
        assert invalid.status_code == 422
        assert bad_password not in invalid.text and "private-code" not in invalid.text
    check(fx.call("POST", "/auth/logout"), 204)
    assert fx.call("GET", "/ledgers").status_code == 401


def test_self_redeem_and_cross_ledger_write(fx):
    invite = check(fx.ledger_call("POST", "/invites"), 201)
    assert fx.call("POST", "/auth/redeem", json={"invite": invite["invite"]}).status_code == 422
    viewer = fx.register("viewer", invite["invite"])
    assert fx.ledger_call("GET", "/portfolio", user=viewer).status_code == 200
    other = check(fx.call("POST", "/ledgers", json={"name": "其他"}), 201)["id"]
    product = fx.product("fund", "270002")
    trade = fx.add(product, "buy", 5, price="2", quantity="1")
    for suffix in ("/trades", "/export/csv", "/export/xlsx", "/portfolio"):
        result = fx.call("GET", f"/ledgers/{other}{suffix}", params={"account_id": fx.account})
        assert result.status_code == 404
    assert fx.call("DELETE", f"/ledgers/{other}/trades/{trade['id']}").status_code == 404
    assert fx.ledger_call("GET", "/export/csv", params={
        "start": str(fx.days[5]), "end": str(fx.days[4])}).status_code == 422
    result = fx.ledger_call("GET", "/export/csv")
    assert "filename*=UTF-8" in result.headers["content-disposition"]
    assert result.content.startswith(b"\xef\xbb\xbf")


def test_auth_window_is_shared_by_sessions(fx, monkeypatch):
    from ledger import access, api
    from ledger.db import now
    stamp = now()
    monkeypatch.setattr(access, "now", lambda: stamp)
    monkeypatch.setattr(api, "password_hash", lambda *args: "invalid")
    for attempt in range(11):
        result = fx.client.post(ROOT + "/auth/login", json={"username": "owner", "password": "incorrect"})
        assert result.status_code == (429 if attempt == 10 else 401)


def test_manual_stale_and_exact_large_product(fx):
    money = fx.product("money", "000198")
    fx.add(money, "money_update", 4, balance="100", income="3", income_mode="cumulative")
    row = fx.report()["positions"][0]["accounts"][0]
    assert row["valuation"]["status"] == "stale_fallback"
    amounts(row, market_value=100, total_pnl=3)
    fund = fx.product("fund", "270002")
    value = "9" * 30 + "." + "9" * 24
    trade = fx.add(fund, "buy", 5, quantity=value, price=value)
    expected = str(int("9" * 54) ** 2)
    amounts(trade, cash="-" + expected[:-48] + "." + expected[-48:])
