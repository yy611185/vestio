"""Run with pytest -s to print the repeatable in-memory SQLite query sample."""
from datetime import datetime, time, timezone
from decimal import Decimal
from io import BytesIO
from time import perf_counter
from zoneinfo import ZoneInfo

from openpyxl import load_workbook
from sqlalchemy import event

from ledger.calc import portfolio
from ledger.db import Probe, Quote, now, write
from ledger.market import daily
from test_funds import post
from test_import import send, stock, xlsx
from test_ledger import Fixture, check, fx


def measure(count, mixed=False):
    f = Fixture("sqlite://")
    f.quote("FX", "USD", "fx", 0, "7.001")
    f.quote("FX", "USD", "fx", 5, "7.002")
    f.quote("US", "AAPL", "price", 5, "10")
    with f.app.state.sessions() as db, write(db):
        db.merge(Probe(market="FX", code="USD", kind="fx", attempted_at=now(), failed=1))
    rows = [stock("buy", i + 1, "1.01") for i in range(count)]
    if mixed:
        # HK has no price or FX. USD spans both a gap and a same-day failed probe.
        for i, row in enumerate(rows):
            row[7] = f.days[(i // 2) % len(f.days)]
            if i % 2:
                row[2:7] = ["港股", "HK", "00700", "腾讯", "HKD"]
    data = xlsx(*rows)
    statements = []

    @event.listens_for(f.app.state.engine, "before_cursor_execute")
    def capture(conn, cursor, statement, parameters, context, many):
        if statement.lstrip().upper().startswith("SELECT"):
            statements.append(statement)

    counts = {}

    def sample(name, request):
        statements.clear()
        start = perf_counter()
        response = request()
        elapsed = (perf_counter() - start) * 1000
        assert response.is_success, response.text[:500]
        counts[name] = sum("FROM quotes" in sql for sql in statements)
        print(f"{count} {name}: selects={len(statements)} quotes={counts[name]} "
              f"bytes={len(response.content)} ms={elapsed:.1f}")
        return response

    try:
        preview = sample("preview", lambda: send(f, data)).json()
        assert preview["summary"]["importable_rows"] == count and preview["can_commit"]
        assert counts["preview"] == 0
        result = check(f.ledger_call("POST", "/import/commit", files={"file": ("a.xlsx", data)},
                                    data={"preview_id": preview["preview_id"]}))
        assert result["imported_trades"] == count
        report = sample("portfolio", lambda: f.ledger_call("GET", "/portfolio")).json()
        assert not any("daily_snapshots.data" in sql for sql in statements)
        assert sum("FROM daily_snapshots" in sql for sql in statements) == 1
        by_code = {p["code"]: p for p in report["positions"]}
        usd = by_code["AAPL"]["accounts"][0]
        assert usd["snapshot_ready"] and usd["fx"]["status"] == "stale_fallback"
        assert len(usd["lots"]) == (count // 2 if mixed else count)
        assert Decimal(usd["cost"]) == Decimal("1.01") * sum(range(1, count + 1, 2 if mixed else 1))
        if mixed:
            hk = by_code["00700"]
            assert hk["market_value"] is None and hk["cost_cny"] is None
            assert report["totals"]["market_value_cny"] is None
        trades = sample("trades", lambda: f.ledger_call("GET", "/trades")).json()
        assert len(trades) == count
        for t in trades:
            if t["currency"] == "USD":
                current = t["date"] == str(f.days[-1])
                assert t["fx_rate"] == ("7.002" if current else "7.001")
                assert t["business_fx"]["source"] == "fixture"
                assert not current or t["business_fx"]["status"] == "fresh"
            else:
                assert t["fx_rate"] is None and t["cash_cny"] is None
        export = sample("xlsx", lambda: f.ledger_call("GET", "/export/xlsx"))
        book = load_workbook(BytesIO(export.content), read_only=True)
        lines = iter(book["交易"].values)
        headers = next(lines)
        for line, trade in zip(lines, trades, strict=True):
            values = dict(zip(headers, line))
            for field in ("quantity", "price", "cash", "cash_cny", "fx_rate"):
                assert values[field] == trade[field]
        book.close()
        return counts
    finally:
        f.client.close()
        f.app.state.engine.dispose()


def test_bounded_quotes_and_export_consistency():
    single = measure(1)
    normal = measure(200)
    for name in single:
        assert normal[name] <= single[name] + 5


def test_full_import_multiple_currencies_and_dates():
    counts = measure(2000, mixed=True)
    assert max(counts.values()) <= 12


def test_transfer_replay_is_shared_but_lots_are_independent(fx):
    p = fx.product("us_stock", "AAPL")
    fx.quote("FX", "USD", "fx", 0, "7.1")
    fx.add(p, "buy", 0, quantity="10", price="20")
    b, c = fx.add_account("B"), fx.add_account("C")
    post(fx, "stock_transfer", day=1, quantity="8", currency="USD", product_id=p, target_id=b)
    fx.add(p, "split", 2, account_id=b, ratio="2")
    post(fx, "stock_transfer", day=3, quantity="5", currency="USD", account=b, product_id=p, target_id=c)
    fx.add(p, "sell", 4, account_id=c, quantity="3", price="11")
    calls = []

    def capture(conn, cursor, statement, parameters, context, many):
        if "SELECT movements.out_id, movements.in_id" in statement:
            calls.append(statement)

    with fx.app.state.sessions() as db:
        db.info["read_snapshot"] = True
        event.listen(db.connection(), "before_cursor_execute", capture)
        report = portfolio(db, [fx.ledger])
        assert len(calls) == 1
        assert portfolio(db, [fx.ledger]) == report
        assert len(calls) == 1
        position, = report["positions"]
        assert position["transfer_count"] == 2
        assert position["cost"] == Decimal("170")
        assert position["realized_cny"] == Decimal("21.3")


def test_fx_business_day_is_independent_of_batch_size(fx):
    older, current = fx.days[:2]
    observations = [
        (older, datetime.combine(older, time(23, 30), timezone.utc), "7", "UTC"),
        (current, daily(str(current), ZoneInfo("Europe/Brussels")), "7.100001", "ECB"),
    ]
    with fx.app.state.sessions() as db, write(db):
        for day, stamp, rate, source in observations:
            db.add(Quote(market="FX", code="USD", currency="CNY", kind="fx", value=Decimal(rate),
                         business_date=day, as_of=stamp, fetched_at=now(), source=source,
                         session="daily_reference", status="fresh"))
    p = fx.product("us_stock", "AAPL")
    initial = fx.add(p, "buy", 1, quantity="1", price="20")
    quote = check(fx.call("GET", "/fx", params={"currency": "USD", "day": str(current)}))
    assert quote["source"] == "ECB" and quote["status"] == "fresh"
    assert initial["business_fx"] == quote
    assert initial["cash_cny"] == "-142.000020"
    fx.add(p, "buy", 2, quantity="1", price="20")
    carried, original = check(fx.ledger_call("GET", "/trades"))
    assert carried["business_fx"] == quote | {"status": "stale_fallback"}
    assert original == initial


def test_preview_checks_both_transfer_legs_after_split_and_skip(fx):
    product = fx.product("us_stock", "AAPL")
    target = fx.add_account("Other")
    fx.add(product, "buy", 0, price="10", quantity="5")
    fx.add(product, "split", 1, ratio="2")
    post(fx, "stock_transfer", day=3, currency="USD", quantity="8",
         product_id=product, target_id=target)
    duplicate = stock("buy", 5, 10, day=fx.days[0])
    sale = stock("sell", 3, 10, day=fx.days[2])
    # Without the duplicate the later transfer would have only seven shares.
    result = check(send(fx, xlsx(duplicate, sale), skip=True))
    assert not result["can_commit"] and "已有交易" in result["rows"][1]["errors"][0]
    target_sale = stock("sell", 8, 10, day=fx.days[3])
    target_sale[:2] = ["Other", "Other"]
    data = xlsx(duplicate, stock("sell", 2, 10, day=fx.days[2]), target_sale)
    assert check(send(fx, data, "commit", skip=True))["imported_trades"] == 2
    closed, = fx.report()["closed_positions"]
    assert closed["quantity"] == "0" and Decimal(closed["realized"]) == 50
