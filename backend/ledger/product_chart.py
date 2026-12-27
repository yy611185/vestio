"""Build aligned price and profit series from the portfolio replay."""
from collections import Counter, defaultdict
from datetime import timedelta
from decimal import localcontext
from math import prod

from sqlalchemy import select

from . import calc
from .db import Account, Movement, Quote, Trade
from .market import product_target


def factor(splits, day):
    return prod((ratio for when, ratio in splits if when > day), start=calc.ONE)


def display(value):
    with localcontext() as ctx:
        ctx.prec = 32
        return +value


def event(t, account, splits):
    price = None
    if t.kind in ("buy", "sell"):
        price = t.price
    elif t.kind == "opening":
        price = t.price if t.price is not None else calc.acquisition_cost(t) / t.quantity
    elif t.kind == "reinvest":
        price = (t.amount - t.fee) / t.quantity
    if price is not None:
        price = display(price / factor(splits, t.date))
    return dict(trade_id=t.id, kind=t.kind, account_id=account.id, account_name=account.name,
                quantity=t.quantity, price=price, amount=t.amount, fee=t.fee, ratio=t.ratio)


def product_chart(db, ledger_ids, product, account_id=None, *, compact=False):
    with localcontext() as ctx:
        ctx.prec = 180
        return build_chart(db, ledger_ids, product, account_id, compact)


def build_chart(db, ledger_ids, product, account_id, compact=False):
    end = calc.today()
    groups = defaultdict(list)
    query = select(Trade, Account).join(Account).where(
        Account.ledger_id.in_(ledger_ids), Trade.product_id == product.id,
        Trade.date <= end).order_by(Trade.date, Trade.id)
    for trade, account in db.execute(query):
        groups[account].append(trade)

    accounts = {}
    selected = {}
    for account, trades in groups.items():
        info = dict(account_id=account.id, ledger_id=account.ledger_id,
                    account_name=account.name, platform=account.platform)
        accounts[account.id] = info
        if account_id is None or account.id == account_id:
            selected[account] = trades
        elif not compact:
            result, _ = calc.replay(db, product, trades, end)
            info["closed"] = result["quantity"] == 0

    meta = dict(product_id=product.id, market=product.market, code=product.code,
                name=product.name, kind=product.kind, currency=product.currency,
                closed=False, first_trade_date=None, closed_date=None, last_quote_date=None,
                split_adjusted=False, post_close_tracking=False)
    points = []
    chart = dict(product=meta, accounts=[accounts[i] for i in sorted(accounts)], points=points)
    if not selected:
        return {"points": []} if compact else chart

    start = min(ts[0].date for ts in selected.values())
    target = product_target(product)[:3]
    observed = set(db.scalars(select(Quote.business_date).distinct().where(
        Quote.market == target[0], Quote.code == target[1], Quote.kind == target[2],
        Quote.business_date.between(start, end))))

    internal = set()
    if len(selected) > 1:
        ids = [a.id for a in selected]
        links = select(Movement.out_id, Movement.in_id).where(
            Movement.kind == "stock_transfer", Movement.product_id == product.id,
            Movement.account_id.in_(ids), Movement.target_id.in_(ids))
        for pair in db.execute(links):
            internal.update(pair)

    if compact:
        return price_preview(db, product, selected, internal, observed, target, end)

    days = [start + timedelta(days=i) for i in range((end - start).days + 1)]
    prices = calc.daily_quotes(db, target, days, end)
    rates = ({d: calc.fx(db, "CNY", d) for d in days} if product.currency == "CNY"
             else calc.daily_quotes(db, ("FX", product.currency, "fx"), days, end))
    totals = {d: dict(quantity=calc.ZERO, cost=calc.ZERO, adjusted=calc.ZERO,
                      total_pnl=calc.ZERO, total_pnl_cny=calc.ZERO) for d in days}
    events = defaultdict(list)
    product_splits = Counter()
    for account, trades in selected.items():
        splits = []
        span = days[(trades[0].date - start).days:]
        quantities = []
        last_quantity = calc.ZERO
        for day, (result, _) in zip(span, calc.calculate(db, product, trades, span, False, rates, None, prices, splits_out=splits)):
            total = totals[day]
            for key in ("quantity", "cost", "total_pnl", "total_pnl_cny"):
                total[key] = calc.add(total[key], result[key])
            last_quantity = result["quantity"]
            quantities.append((day, last_quantity))
        # Counter union keeps repetitions within an account without counting shared splits twice.
        product_splits |= Counter(splits)
        for day, qty in quantities:
            totals[day]["adjusted"] += qty * factor(splits, day)
        for trade in trades:
            if trade.id not in internal:
                events[trade.date].append(event(trade, account, splits))
        accounts[account.id]["closed"] = last_quantity == 0

    closed = totals[end]["quantity"] == 0
    closed_date = None
    if closed:
        # A same-day round trip can leave both adjacent closing balances at zero.
        exits = {t.date for trades in selected.values() for t in trades
                 if t.kind in ("sell", "transfer_out")}
        previous = calc.ZERO
        for day in days:
            quantity = totals[day]["quantity"]
            if quantity == 0 and (previous > 0 or day in exits):
                closed_date = day
            previous = quantity
        if closed_date is None:
            closed_date = max(ts[-1].date for ts in selected.values())
    last_quote = max(observed, default=None)
    tracking = bool(closed_date and last_quote and last_quote > closed_date)
    meta.update(first_trade_date=start, closed=closed, closed_date=closed_date,
                last_quote_date=last_quote, post_close_tracking=tracking,
                split_adjusted=bool(product_splits))

    splits = list(product_splits.elements())
    boundaries = {start, closed_date, end if not closed else last_quote}
    for day in days:
        if day not in observed and day not in events and day not in boundaries:
            continue
        row = totals[day]
        quote = prices[day]
        price = quote["value"]
        if price is not None:
            price = display(price / factor(splits, quote["business_date"]))
        avg = display(row["cost"] / row["adjusted"]) if row["adjusted"] > 0 else None
        pnl = row["total_pnl_cny"]
        gain = pnl
        if points:
            previous = points[-1]["pnl_cny"]
            gain = pnl - previous if pnl is not None and previous is not None else None
        stale = row["quantity"] > 0 and "stale_fallback" in (quote["status"], rates[day]["status"])
        points.append(dict(date=day, price=price, avg_cost=avg, pnl_cny=pnl, gain_cny=gain,
                           pnl=row["total_pnl"], quantity=row["quantity"], stale=stale,
                           events=sorted(events[day], key=lambda item: item["trade_id"])))
    return chart


def price_preview(db, product, selected, internal, observed, target, end):
    """Use the full chart's observation and event dates, without a daily P&L replay."""
    dates = set(observed)
    quantities = calc.ZERO
    all_splits = Counter()
    for trades in selected.values():
        splits = []
        rates = calc.historical_rates(db, product.currency, (t.date for t in trades))
        result, _ = next(calc.calculate(db, product, trades, [end], True, rates, None, splits_out=splits))
        quantities += result["quantity"]
        all_splits |= Counter(splits)
        dates.update(t.date for t in trades if t.id not in internal)
    dates.add(min(ts[0].date for ts in selected.values()))
    if quantities:
        dates.add(end)
    else:
        exits = (t.date for ts in selected.values() for t in ts if t.kind in ("sell", "transfer_out"))
        dates.add(max(exits, default=max(ts[-1].date for ts in selected.values())))
    days = sorted(dates)[-90:]
    prices = calc.daily_quotes(db, target, days, end)
    splits = list(all_splits.elements())
    points = []
    for day in days:
        quote = prices[day]
        price = quote["value"]
        if price is not None:
            price = display(price / factor(splits, quote["business_date"]))
        points.append({"price": price})
    return {"points": points}
