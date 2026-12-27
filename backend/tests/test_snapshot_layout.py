"""Isolated storage experiment. No changes to the application's snapshot schema."""
from datetime import timedelta
from decimal import Decimal, localcontext
import json

from sqlalchemy import select

from ledger import calc
from ledger.db import Product, Snapshot, Trade, write
from ledger.market import product_target
from test_funds import post
from test_ledger import fx


def compare_layout(f, account, pid):
    """Compare a fresh replay with persisted daily JSON, storing lots only on trade days."""
    with f.app.state.sessions() as db, localcontext() as context:
        context.prec = 180
        product = db.get(Product, pid)
        trades = calc.trades_for(db, account, pid)
        changes = {t.date for t in trades}
        end = calc.today()
        days = [trades[0].date + timedelta(days=i) for i in range((end-trades[0].date).days + 1)]
        rates = calc.daily_quotes(db, ("FX", product.currency, "fx"), days, end)
        prices = calc.daily_quotes(db, product_target(product)[:3], days, end)
        replay = calc.calculate(db, product, trades, days, False, rates, None, prices)
        summaries, batches = {}, {}
        for day, (state, _) in zip(days, replay, strict=True):
            lots = state.pop("lots")
            if day in changes:
                batches[day] = json.dumps(calc.wire(lots)).encode()
            summaries[day] = json.dumps(calc.wire(state)).encode()
        stored = db.scalars(select(Snapshot).where(Snapshot.account_id == account,
                            Snapshot.product_id == pid).order_by(Snapshot.date))
        full_size = count = 0
        for day, row in zip(days, stored, strict=True):
            assert row.date == day
            full_size += len(json.dumps(row.data).encode())
            count += len(row.data["lots"])
            if day in batches:
                lots = json.loads(batches[day])
            assert json.loads(summaries[day]) | {"lots": lots} == row.data, day
        compact_size = sum(map(len, summaries.values())) + sum(map(len, batches.values()))
        print(f"days={len(days)} lots={count} changed={len(batches)} full={full_size} compact={compact_size}")
        return full_size, compact_size


def test_weekly_lot_storage(fx):
    pid = fx.product("us_stock", "AAPL")
    start = calc.today() - timedelta(days=364)
    timing = calc.SnapshotTiming()
    with fx.app.state.sessions() as db, write(db):
        for i in range(52):
            db.add(Trade(account_id=fx.account, product_id=pid, date=start + timedelta(weeks=i),
                         currency="USD", kind="buy", quantity=Decimal(1), price=Decimal(100),
                         fee=Decimal(0), note=""))
        db.flush()
        calc.rebuild(db, fx.account, pid, start, timing=timing)
    print(timing)
    assert timing.rows == 365
    full, compact = compare_layout(fx, fx.account, pid)
    assert compact < full


def test_lot_reconstruction_after_backfill(fx):
    pid = fx.product("us_stock", "AAPL")
    b = fx.add_account("B")
    fx.days = [calc.today() - timedelta(days=n) for n in (370, 366, 361, 12, 10, 8, 2)]
    fx.quote("US", "AAPL", "price", 0, "100")
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.add(pid, "buy", 0, quantity="10", price="100")
    fx.add(pid, "split", 2, ratio="2")
    post(fx, "stock_transfer", day=3, target_id=b, product_id=pid, currency="USD", quantity="20")
    fx.add(pid, "sell", 4, account_id=b, quantity="20", price="51")
    fx.add(pid, "buy", 5, account_id=b, quantity="3", price="55")
    fx.quote("FX", "USD", "fx", 1, "7.1")
    fx.quote("US", "AAPL", "price", 1, "101")
    # A backfilled observation reprices subsequent days, including a transferred lot.
    with fx.app.state.sessions() as db, write(db):
        for account in (fx.account, b):
            calc.rebuild(db, account, pid, fx.days[1])
    for account in (fx.account, b):
        compare_layout(fx, account, pid)
