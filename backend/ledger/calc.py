from collections import defaultdict
from dataclasses import dataclass
from datetime import date, timedelta
from decimal import Decimal, localcontext

from sqlalchemy import delete, select

from .db import Account, Product, Snapshot, Trade, now
from .market import CN, latest, product_target

ZERO = Decimal(0)
ONE = Decimal(1)
FIELDS = ("quantity", "cost", "cost_cny", "market_value", "market_value_cny",
          "realized", "realized_cny", "unrealized", "unrealized_cny",
          "dividends", "dividends_cny", "total_pnl", "total_pnl_cny")


def today():
    return now().astimezone(CN).date()


def fx(db, currency, day, live=False):
    if currency == "CNY":
        return {"value": ONE, "status": "fresh", "source": "CNY", "currency": "CNY"}
    return latest(db, "FX", currency, "fx", day, live=live)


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


def replay(db, product, trades, day, live=False, *, rates=None, on_oversell=None):
    with localcontext() as context:
        context.prec = 180
        return calculate(db, product, trades, day, live, rates, on_oversell)


def calculate(db, product, trades, day, live, rates, on_oversell):
    lots = []
    realized = realized_cny = dividends = dividends_cny = balance = income = ZERO
    last_money = None
    rows = []
    reinvestments = []
    for trade in trades:
        if trade.date > day:
            break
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
        elif kind == "split":
            for lot in lots:
                lot.quantity *= trade.ratio
        elif kind in {"opening", "buy", "reinvest", "dividend"}:
            if kind in {"reinvest", "dividend"}:
                cash = trade.amount - trade.fee
                dividends += cash
                dividends_cny = add(dividends_cny, convert(cash, rate))
            if kind != "dividend":
                cost = cash if kind == "reinvest" else (
                    trade.amount if trade.amount is not None else trade.price * trade.quantity
                ) + trade.fee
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
        elif kind == "sell":
            remaining = sum((lot.quantity for lot in lots), ZERO)
            if trade.quantity > remaining:
                if on_oversell is not None:
                    on_oversell(trade)
                    continue
                raise ValueError(f"卖出份额超过可用持仓（交易 {trade.id}）")
            sold = trade.quantity
            costs, converted_costs = [], []
            for lot in lots:
                quantity = min(sold, lot.quantity)
                if quantity:
                    cost = lot.cost if quantity == lot.quantity else (lot.cost * quantity) / lot.quantity
                    lot.quantity -= quantity
                    lot.cost -= cost
                    costs.append(cost)
                    converted_costs.append(convert(cost, lot.fx_rate))
                sold -= quantity
                if not sold:
                    break
            lots = [lot for lot in lots if lot.quantity]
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
    rate = fx(db, product.currency, day, live)
    public_yield = None
    if product.kind == "money":
        valuation = dict(value=balance if last_money else None, source="manual",
                         business_date=last_money.date if last_money else None,
                         as_of=last_money.date if last_money else None, session="manual",
                         fetched_at=last_money.recorded_at if last_money else None,
                         status=("fresh" if last_money.date == day else "stale_fallback") if last_money else "pending_valuation", currency=product.currency)
        public_yield = latest(db, product.market, product.code, "money_yield", day, live=live)
        value = balance
        cost = cost_cny = balance
    else:
        valuation = latest(db, *product_target(product)[:3], day, live=live)
        value = convert(quantity, valuation["value"])
    value_cny = convert(value, rate["value"]) if value is not None else None
    unrealized = value - cost if value is not None else None
    unrealized_cny = value_cny - cost_cny if value_cny is not None and cost_cny is not None else None
    return dict(quantity=quantity, cost=cost, cost_cny=cost_cny, market_value=value,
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


def rebuild(db, account_id, product_id, start, end=None):
    end = end or today()
    trades = trades_for(db, account_id, product_id)
    product = db.get(Product, product_id)
    rates = {d: fx(db, product.currency, d) for d in {t.date for t in trades if t.date <= end}}
    replay(db, product, trades, end, rates=rates)
    db.execute(delete(Snapshot).where(Snapshot.account_id == account_id, Snapshot.product_id == product_id,
                                     Snapshot.date >= start, Snapshot.date <= end))
    if not trades:
        return
    day = max(start, trades[0].date)
    while day <= end:
        result, _ = replay(db, product, trades, day, live=day == today(), rates=rates)
        db.add(Snapshot(account_id=account_id, product_id=product_id, date=day, data=wire(result)))
        if len(db.new) >= 128:
            db.flush()
        day += timedelta(days=1)


def is_active(kind, result):
    if kind == "money":
        return result["market_value"] is not None and result["market_value"] > ZERO
    return result["quantity"] > ZERO


def portfolio(db, ledger_ids, account_id=None, product_id=None):
    query = (select(Trade, Account, Product).join(Account, Account.id == Trade.account_id)
             .join(Product, Product.id == Trade.product_id).where(Account.ledger_id.in_(ledger_ids))
             .order_by(Trade.date, Trade.id))
    if account_id is not None:
        query = query.where(Account.id == account_id)
    if product_id is not None:
        query = query.where(Product.id == product_id)
    groups = defaultdict(list)
    for trade, account, product in db.execute(query):
        groups[account, product].append(trade)
    products = defaultdict(list)
    slices = []
    day = today()
    with localcontext() as context:
        context.prec = 180
        for (account, product), trades in groups.items():
            result, _ = replay(db, product, trades, day, live=True)
            result.update(account_id=account.id, ledger_id=account.ledger_id,
                          account_name=account.name, platform=account.platform,
                          trade_count=len(trades), last_trade_date=trades[-1].date,
                          snapshot_ready=db.get(Snapshot, (account.id, product.id, day)) is not None)
            slices.append(result)
            products[product, is_active(product.kind, result)].append(result)
        positions, closed = [], []
        for (product, active), accounts in products.items():
            target = positions if active else closed
            target.append(dict(
                product_id=product.id, market=product.market, code=product.code, name=product.name,
                kind=product.kind, currency=product.currency, accounts=accounts,
                trade_count=sum(a["trade_count"] for a in accounts),
                last_trade_date=max(a["last_trade_date"] for a in accounts),
                **{field: add(*(a[field] for a in accounts)) for field in FIELDS}))
        closed.sort(key=lambda p: (p["last_trade_date"], p["product_id"]), reverse=True)
        totals = {field: add(*(a[field] for a in slices)) for field in FIELDS if field.endswith("_cny")}
        totals["known_market_value_cny"] = add(*(a["market_value_cny"] or ZERO for a in slices))
        return dict(ledger_ids=ledger_ids, positions=positions, closed_positions=closed,
                    totals=totals, usd_cny=fx(db, "USD", day, True),
                    hkd_cny=fx(db, "HKD", day, True))




