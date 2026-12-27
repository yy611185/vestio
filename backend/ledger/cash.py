"""Cash settlement for portfolios, analysis, reconciliation and valuation."""
from collections import defaultdict
from decimal import localcontext

from sqlalchemy import select

from .calc import ZERO, add, convert, fx, historical_rates, today
from .db import Account, Movement, Trade, model_data


def movements(db, ids, day):
    return db.scalars(select(Movement).join(Account, Account.id == Movement.account_id).where(
        Account.ledger_id.in_(ids), Movement.date <= day).order_by(Movement.date, Movement.id)).all()


def cash_summary(db, ids, day, account_id=None, *, history=False, exclude_movement=None):
    with localcontext() as context:
        context.prec = 180
        return compute_cash(db, ids, day, account_id, history, exclude_movement)


def compute_cash(db, ids, day, account_id, history, exclude_movement=None):
    # Only explicitly activated cash pockets participate. Legacy positions never
    # imply a negative balance. Opening is the start-of-day balance.
    started, balances, records = {}, defaultdict(lambda: ZERO), []
    income_dates, income_rows = defaultdict(set), []
    income = ZERO

    def apply(account, currency, amount, when):
        if account_id is None or account == account_id:
            key = account, currency
            started.setdefault(key, when)
            balances[key] += amount

    for row in movements(db, ids, day):
        if row.id == exclude_movement:
            continue
        if account_id and account_id not in (row.account_id, row.target_id):
            continue
        if history:
            records.append(model_data(row) | {"origin": "manual"})
        if row.kind == "stock_transfer":
            continue
        sign = 1 if row.kind in ("deposit", "opening", "interest") else -1
        amount = row.amount * sign
        apply(row.account_id, row.currency, amount, row.date)
        if row.kind == "exchange":
            apply(row.account_id, row.target_currency, row.received, row.date)
        elif row.kind == "transfer":
            apply(row.target_id, row.currency, row.amount, row.date)
        if row.kind in ("interest", "fee", "tax"):
            income_dates[row.currency].add(row.date)
            income_rows.append((row.currency, row.date, amount))
    rates = {c: historical_rates(db, c, dates) for c, dates in income_dates.items()}
    for currency, when, amount in income_rows:
        income = add(income, convert(amount, rates[currency][when]["value"]))
    if started:
        query = select(Trade).where(Trade.account_id.in_({k[0] for k in started}),
            Trade.date.between(min(started.values()), day), Trade.kind.in_(("buy", "sell", "dividend")))
        for t in db.scalars(query):
            key = t.account_id, t.currency
            if key not in started or t.date < started[key]:
                continue
            gross = t.amount if t.kind == "dividend" else t.price * t.quantity
            delta = (gross if t.kind != "buy" else -gross) - t.fee
            balances[key] += delta
            if history:
                records.append(dict(id=t.id, account_id=t.account_id, date=t.date, kind=t.kind,
                    origin="trade", product_id=t.product_id, currency=t.currency, amount=delta,
                    quantity=t.quantity, note=t.note, recorded_at=t.recorded_at))
    pockets = []
    for (account, currency), amount in sorted(balances.items()):
        rate = fx(db, currency, day, day == today())
        pockets.append(dict(account_id=account, currency=currency, amount=amount, fx=rate,
                            start=started[account, currency], amount_cny=convert(amount, rate["value"])))
    records.sort(key=lambda r: (r["date"], r["recorded_at"], r["id"]), reverse=True)
    return dict(balances=pockets, entries=records,
                totals=dict(cash_cny=add(*(b["amount_cny"] for b in pockets)), cash_income_cny=income))
