from collections import Counter, defaultdict
from dataclasses import dataclass
from datetime import date, timedelta
from decimal import Decimal, localcontext
from time import perf_counter

from sqlalchemy import delete, select, func

from .db import Movement, Account, Product, Quote, Snapshot, Trade, now
from .market import CN, latest, product_target, quote_data

ZERO = Decimal(0)
ONE = Decimal(1)
TRANSFER_KINDS = ("transfer_out", "transfer_in")
FIELDS = ("quantity", "cost", "cost_cny", "market_value", "market_value_cny",
          "realized", "realized_cny", "unrealized", "unrealized_cny",
          "dividends", "dividends_cny", "total_pnl", "total_pnl_cny")


def today():
    return now().astimezone(CN).date()


def quote_cache(db):
    # Only cache inside the API's immutable read transaction. Writes (including
    # the market worker) must observe their own updates in the same session.
    if not db.info.get("read_snapshot"):
        return {}
    return db.info.setdefault("quotes", {})


def quote_for(db, target, day, live):
    cache = quote_cache(db)
    key = target, day, live
    if key not in cache:
        cache[key] = latest(db, *target, day, live=live)
    return cache[key]


def fx(db, currency, day, live=False):
    if currency == "CNY":
        return {"value": ONE, "status": "fresh", "source": "CNY", "currency": "CNY"}
    return quote_for(db, ("FX", currency, "fx"), day, live)


def historical_rates(db, currency, dates):
    days = sorted(set(dates))
    if currency == "CNY":
        return {day: fx(db, currency, day) for day in days}
    target = "FX", currency, "fx"
    cache = quote_cache(db)
    missing = [day for day in days if (target, day, False) not in cache]
    if missing:
        # A failed live probe must not mark a same-day historical trade stale.
        for day, quote in daily_quotes(db, target, missing, None).items():
            cache[target, day, False] = quote
    return {day: cache[target, day, False] for day in days}


def convert(amount, rate):
    if not amount:
        return ZERO
    return amount * rate if rate is not None else None


def add(*values):
    return sum(values, ZERO) if None not in values else None


@dataclass
class Lot:
    date: date
    trade_id: int
    kind: str
    quantity: Decimal
    cost: Decimal
    fx_rate: Decimal | None

    @property
    def cost_cny(self):
        return convert(self.cost, self.fx_rate)


def take_lots(lots, quantity):
    """Consume FIFO, preserving the original acquisition and FX for every portion."""
    portions = []
    for lot in lots:
        if not quantity:
            break
        units = min(quantity, lot.quantity)
        cost = lot.cost if units == lot.quantity else lot.cost * units / lot.quantity
        lot.quantity -= units
        lot.cost -= cost
        portions.append(Lot(lot.date, lot.trade_id, lot.kind, units, cost, lot.fx_rate))
        quantity -= units
    lots[:] = [lot for lot in lots if lot.quantity]
    return portions


def inherit_splits(splits, prior):
    # A split can be recorded in both accounts or arrive via multiple transfers.
    # Keep repeated events on one day, without applying the same split twice.
    splits.extend((Counter(prior) - Counter(splits)).elements())


def transfer_batches(db, product, account_id):
    # Process the ledger chronologically so chained transfers and backdated edits
    # always derive cost from the original trades, without recursive replays.
    account = db.get(Account, account_id)
    # Each destination needs portions from the same ledger-wide FIFO pass.
    # A write transaction can still change its history before the next replay.
    cache = db.info.setdefault("transfer_batches", {}) if db.info.get("read_snapshot") else None
    key = account.ledger_id, product.id
    if cache is not None and key in cache:
        return cache[key]
    links = dict(db.execute(select(Movement.out_id, Movement.in_id).join(
        Account, Account.id == Movement.account_id).where(Account.ledger_id == account.ledger_id,
        Movement.product_id == product.id, Movement.kind == "stock_transfer")).all())
    history = db.scalars(select(Trade).join(Account).where(Account.ledger_id == account.ledger_id,
        Trade.product_id == product.id).order_by(Trade.date, Trade.id)).all()
    inventories = defaultdict(list)
    adjustments = defaultdict(list)
    moved = {}
    rates = historical_rates(db, product.currency, (t.date for t in history
                             if t.kind in ("opening", "buy", "reinvest")))
    for t in history:
        lots = inventories[t.account_id]
        if t.kind in ("opening", "buy", "reinvest"):
            lots.append(Lot(t.date, t.id, t.kind, t.quantity, acquisition_cost(t), rates[t.date]["value"]))
        elif t.kind == "split":
            adjustments[t.account_id].append((t.date, t.ratio))
            for lot in lots:
                lot.quantity *= t.ratio
        elif t.kind == "transfer_in":
            parts, prior = moved[t.id]
            inherit_splits(adjustments[t.account_id], prior)
            lots.extend(Lot(**vars(part)) for part in parts)
            lots.sort(key=lambda part: (part.date, part.trade_id))
        elif t.kind in ("sell", "transfer_out"):
            if t.quantity > sum((lot.quantity for lot in lots), ZERO):
                raise ValueError(f"交易 {t.id} 或后续转仓超过可用份额")
            parts = take_lots(lots, t.quantity)
            if t.kind == "transfer_out":
                moved[links[t.id]] = parts, adjustments[t.account_id].copy()
    if cache is not None:
        cache[key] = moved
    return moved


def acquisition_cost(trade):
    if trade.kind == "reinvest":
        return trade.amount - trade.fee
    return (trade.amount if trade.amount is not None else trade.price * trade.quantity) + trade.fee


def replay(db, product, trades, day, live=False, *, rates=None, on_oversell=None):
    if rates is None:
        rates = historical_rates(db, product.currency, (t.date for t in trades if t.date <= day))
    with localcontext() as context:
        context.prec = 180
        return next(calculate(db, product, trades, [day], live, rates, on_oversell))


def can_reduce(trade, available, on_oversell):
    if trade.quantity <= available:
        return True
    if on_oversell is None:
        raise ValueError(f"卖出份额超过可用持仓（交易 {trade.id}）")
    on_oversell(trade)
    return False


def check_quantities(trades, on_oversell):
    """Validate an ordered import timeline without pricing or allocating FIFO lots."""
    with localcontext() as context:
        context.prec = 180
        quantity = ZERO
        for trade in trades:
            if trade.kind in ("opening", "buy", "reinvest", "transfer_in"):
                quantity += trade.quantity
            elif trade.kind == "split":
                quantity *= trade.ratio
            elif trade.kind in ("sell", "transfer_out") and can_reduce(trade, quantity, on_oversell):
                quantity -= trade.quantity


def calculate(db, product, trades, days, live, rates, on_oversell, prices=None, splits_out=None):
    lots = []
    realized = realized_cny = dividends = dividends_cny = balance = income = ZERO
    last_money = None
    rows = []
    reinvestments = []
    cursor = 0
    moved = None
    splits = []
    for day in days:
        while cursor < len(trades) and trades[cursor].date <= day:
            trade = trades[cursor]
            cursor += 1
            kind = trade.kind
            business_fx = rates[trade.date] if rates is not None else fx(db, trade.currency, trade.date)
            rate = business_fx["value"]
            cash = profit = cny_profit = None
            if kind == "money_update":
                last_money = trade
                balance = trade.balance
                income = trade.income if trade.income_mode == "cumulative" else income + trade.income
                realized = realized_cny = income
                cash = trade.income
            elif kind == "transfer_in":
                if moved is None:
                    moved = transfer_batches(db, product, trade.account_id)
                parts, prior = moved[trade.id]
                inherit_splits(splits, prior)
                # Subsequent splits and sells mutate only this replay's lots.
                lots.extend(Lot(**vars(part)) for part in parts)
                lots.sort(key=lambda lot: (lot.date, lot.trade_id is None, lot.trade_id))
            elif kind == "split":
                splits.append((trade.date, trade.ratio))
                for lot in lots:
                    lot.quantity *= trade.ratio
            elif kind in {"opening", "buy", "reinvest", "dividend"}:
                if kind in {"reinvest", "dividend"}:
                    cash = trade.amount - trade.fee
                    dividends += cash
                    dividends_cny = add(dividends_cny, convert(cash, rate))
                if kind != "dividend":
                    cost = acquisition_cost(trade)
                    if product.kind in {"fund", "qdii"} and lots:
                        lots[0].quantity += trade.quantity
                        lots[0].cost += cost
                    else:
                        lot_kind = "weighted_average" if product.kind in {"fund", "qdii"} else kind
                        lots.append(Lot(trade.date, trade.id, lot_kind, trade.quantity, cost, rate))
                    if kind == "reinvest":
                        reinvestments.append(dict(trade_id=trade.id, date=trade.date, amount=cash,
                                                  quantity=trade.quantity))
                    if cash is None:
                        cash = -cost
            elif kind in {"sell", "transfer_out"}:
                remaining = sum((lot.quantity for lot in lots), ZERO)
                if not can_reduce(trade, remaining, on_oversell):
                    continue
                parts = take_lots(lots, trade.quantity)
                if kind == "transfer_out":
                    continue
                costs = [part.cost for part in parts]
                converted_costs = [part.cost_cny for part in parts]
                cash = trade.price * trade.quantity - trade.fee
                profit = cash - add(*costs)
                cny_profit = add(convert(cash, rate), *[None if item is None else -item for item in converted_costs])
                realized += profit
                realized_cny = add(realized_cny, cny_profit)
            rows.append(dict(id=trade.id, fx_rate=rate, business_fx=business_fx, cash=cash, cash_cny=convert(cash, rate) if cash is not None else None,
                             realized=profit, realized_cny=cny_profit))

        quantity = add(*(lot.quantity for lot in lots))
        cost = add(*(lot.cost for lot in lots))
        cost_cny = add(*(lot.cost_cny for lot in lots))
        rate = rates[day] if prices is not None else fx(db, product.currency, day, live)
        public_yield = None
        if product.kind == "money":
            valuation = dict(value=balance if last_money else None, source="manual",
                             business_date=last_money.date if last_money else None,
                             as_of=last_money.date if last_money else None, session="manual",
                             fetched_at=last_money.recorded_at if last_money else None,
                             status=("fresh" if last_money.date == day else "stale_fallback") if last_money else "pending_valuation", currency=product.currency)
            public_yield = prices[day] if prices is not None else quote_for(db, product_target(product)[:3], day, live)
            value = balance
            cost = cost_cny = balance
        else:
            valuation = prices[day] if prices is not None else quote_for(db, product_target(product)[:3], day, live)
            price = valuation["value"]
            factor = ONE
            if price is not None:
                for split_day, ratio in splits:
                    if split_day > valuation["business_date"]:
                        factor *= ratio
            if factor != ONE:
                # Keep the source observation intact. Divide after multiplication
                # to avoid rounding a recurring adjusted unit price twice.
                valuation = dict(valuation, raw_value=price, split_factor=factor, value=price / factor)
                value = quantity * price / factor
            else:
                value = convert(quantity, price)
        value_cny = convert(value, rate["value"]) if value is not None else None
        unrealized = value - cost if value is not None else None
        unrealized_cny = value_cny - cost_cny if value_cny is not None and cost_cny is not None else None
        if splits_out is not None:
            splits_out[:] = splits
        yield dict(quantity=quantity, cost=cost, cost_cny=cost_cny, market_value=value,
                    market_value_cny=value_cny, realized=realized, realized_cny=realized_cny,
                    unrealized=unrealized, unrealized_cny=unrealized_cny, dividends=dividends,
                    dividends_cny=dividends_cny, total_pnl=add(realized, unrealized, dividends),
                    total_pnl_cny=add(realized_cny, unrealized_cny, dividends_cny),
                    average_cost=cost / quantity if quantity else None, valuation=valuation,
                    fx=rate, public_yield=public_yield, reinvestments=reinvestments, money_income=income if last_money else None,
                    cost_method={"us_stock": "fifo", "hk_stock": "fifo", "fund": "weighted_average", "qdii": "weighted_average",
                                 "money": "manual_balance"}[product.kind],
                    lots=[dict(**vars(lot), cost_cny=lot.cost_cny, unit_cost=lot.cost / lot.quantity)
                          for lot in lots]), rows


def wire(value):
    if isinstance(value, Decimal):
        return format(value, "f")
    if isinstance(value, dict):
        return {key: wire(item) for key, item in value.items()}
    if isinstance(value, (list, tuple)):
        return [wire(item) for item in value]
    if hasattr(value, "isoformat"):
        return value.isoformat()
    return value


def trades_for(db, account_id, product_id):
    return db.scalars(select(Trade).where(Trade.account_id == account_id, Trade.product_id == product_id)
                      .order_by(Trade.date, Trade.id)).all()


def daily_quotes(db, target, days, current):
    """Pick one close per business date and carry it forward, including gaps."""
    market, code, kind = target
    if len(days) == 1:
        day = days[0]
        return {day: quote_for(db, target, day, day == current)}
    rank = func.row_number().over(partition_by=Quote.business_date, order_by=(
        Quote.as_of.desc(), Quote.fetched_at.desc(), Quote.id.desc()))
    keys = select(Quote.id, rank.label("rn")).where(
        Quote.market == market, Quote.code == code, Quote.kind == kind,
        Quote.business_date <= days[-1]).subquery()
    rows = iter(db.scalars(select(Quote).join(keys, Quote.id == keys.c.id)
                           .where(keys.c.rn == 1).order_by(Quote.business_date)))
    previous, upcoming = None, next(rows, None)
    result = {}
    for day in days:
        while upcoming and upcoming.business_date <= day:
            previous, upcoming = upcoming, next(rows, None)
        result[day] = (quote_for(db, target, day, True) if day == current
                       else quote_data(previous, day))
    return result


@dataclass
class SnapshotTiming:
    replay: float = 0.0
    write: float = 0.0
    rows: int = 0


def rebuild(db, account_id, product_id, start, end=None, *, timing=None):
    current = today()
    end = end or current
    trades = trades_for(db, account_id, product_id)
    if timing is not None:
        started = perf_counter()
    db.execute(delete(Snapshot).where(Snapshot.account_id == account_id, Snapshot.product_id == product_id,
                                     Snapshot.date >= start, Snapshot.date <= end))
    if timing is not None:
        timing.write += perf_counter() - started
    if not trades:
        return
    first = max(start, trades[0].date)
    days = [first + timedelta(days=i) for i in range((end - first).days + 1)]
    if not days:
        return
    product = db.get(Product, product_id)
    currency = product.currency
    rate_days = sorted(set(days).union(t.date for t in trades if t.date <= end))
    rates = ({day: fx(db, currency, day) for day in rate_days} if currency == "CNY"
             else daily_quotes(db, ("FX", currency, "fx"), rate_days, current))
    prices = daily_quotes(db, product_target(product)[:3], days, current)
    with localcontext() as context:
        context.prec = 180
        states = calculate(db, product, trades, days, False, rates, None, prices)
        if timing is not None:
            started = perf_counter()
        for day, (result, _) in zip(days, states, strict=True):
            if timing is not None:
                stamp = perf_counter()
                timing.replay += stamp - started
            db.add(Snapshot(account_id=account_id, product_id=product_id, date=day, data=wire(result)))
            if len(db.new) >= 128 or (timing is not None and day == end):
                db.flush()
            if timing is not None:
                started = perf_counter()
                timing.write += started - stamp
                timing.rows += 1


def is_active(kind, result):
    if kind == "money":
        return result["market_value"] is not None and result["market_value"] > ZERO
    return result["quantity"] > ZERO


def portfolio(db, ledger_ids, account_id=None, product_id=None, *, entries=None):
    # Both legs of an internal transfer share the outgoing trade ID for counting.
    query = (select(Trade, Account, Product, Movement.out_id).join(Account, Account.id == Trade.account_id)
             .join(Product, Product.id == Trade.product_id).where(Account.ledger_id.in_(ledger_ids))
             .outerjoin(Movement, Movement.in_id == Trade.id)
             .order_by(Trade.date, Trade.id))
    if account_id is not None:
        query = query.where(Account.id == account_id)
    if product_id is not None:
        query = query.where(Product.id == product_id)
    groups = defaultdict(list)
    transfer_ids = {}
    for trade, account, product, outgoing in db.execute(query):
        groups[account, product].append(trade)
        if trade.kind in TRANSFER_KINDS:
            transfer_ids[trade.id] = outgoing or trade.id
    products = defaultdict(list)
    slices = []
    transfers = defaultdict(set)
    day = today()
    snapshots = (select(Snapshot.account_id, Snapshot.product_id)
                 .join(Account, Account.id == Snapshot.account_id)
                 .where(Account.ledger_id.in_(ledger_ids), Snapshot.date == day))
    if account_id is not None:
        snapshots = snapshots.where(Snapshot.account_id == account_id)
    if product_id is not None:
        snapshots = snapshots.where(Snapshot.product_id == product_id)
    ready = set(db.execute(snapshots))
    dates = defaultdict(set)
    for (_, product), trades in groups.items():
        dates[product.currency].update(t.date for t in trades)
    rates = {currency: historical_rates(db, currency, days) for currency, days in dates.items()}
    with localcontext() as context:
        context.prec = 180
        for (account, product), trades in groups.items():
            result, rows = replay(db, product, trades, day, live=True, rates=rates[product.currency])
            visible = [t for t in trades if t.kind not in TRANSFER_KINDS]
            if entries is not None:
                computed = {row["id"]: row for row in rows}
                entries.extend((trade, computed[trade.id]) for trade in visible)
            moved = [t for t in trades if t.kind in TRANSFER_KINDS]
            key = product, is_active(product.kind, result)
            transfers[key].update(transfer_ids[t.id] for t in moved)
            result.update(account_id=account.id, ledger_id=account.ledger_id,
                          account_name=account.name, platform=account.platform,
                          trade_count=len(visible), last_trade_date=visible[-1].date if visible else None,
                          transfer_count=len(moved), last_transfer_date=moved[-1].date if moved else None,
                          snapshot_ready=(account.id, product.id) in ready)
            slices.append(result)
            products[key].append(result)
        if entries is not None:
            entries.sort(key=lambda pair: (pair[0].date, pair[0].id), reverse=True)
        positions, closed = [], []
        for (product, active), accounts in products.items():
            target = positions if active else closed
            target.append(dict(
                product_id=product.id, market=product.market, code=product.code, name=product.name,
                kind=product.kind, currency=product.currency, accounts=accounts,
                trade_count=sum(a["trade_count"] for a in accounts),
                last_trade_date=max((a["last_trade_date"] for a in accounts if a["last_trade_date"]), default=None),
                transfer_count=len(transfers[product, active]),
                last_transfer_date=max((a["last_transfer_date"] for a in accounts if a["last_transfer_date"]), default=None),
                **{field: add(*(a[field] for a in accounts)) for field in FIELDS}))
        closed.sort(key=lambda p: (p["last_trade_date"] or date.min, p["product_id"]), reverse=True)
        totals = {field: add(*(a[field] for a in slices)) for field in FIELDS if field.endswith("_cny")}
        totals["known_market_value_cny"] = add(*(a["market_value_cny"] or ZERO for a in slices))
        if product_id is None:
            from .cash import cash_summary
            summary = cash_summary(db, ledger_ids, day, account_id)
            totals.update(summary["totals"])
            totals["net_assets_cny"] = add(totals["market_value_cny"], totals["cash_cny"])
            totals["net_pnl_cny"] = add(totals["total_pnl_cny"], totals["cash_income_cny"])
        return dict(ledger_ids=ledger_ids, positions=positions, closed_positions=closed,
                    totals=totals, usd_cny=fx(db, "USD", day, True),
                    hkd_cny=fx(db, "HKD", day, True))




