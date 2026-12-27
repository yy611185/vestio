"""Daily performance for a whole ledger or the accessible family."""
from collections import defaultdict
from datetime import timedelta
from decimal import Decimal, localcontext
from itertools import groupby

from sqlalchemy import select

from .calc import (ONE, ZERO, acquisition_cost, add, calculate, convert, daily_quotes,
                   fx, product_target, today)
from .db import Account, Product, Trade
from .cash import cash_summary


def difference(a, b):
    return None if a is None or b is None else a - b


def _downward_crossings(terms):
    """Certify that every zero on [0, 1] crosses downwards.

    Bound each monomial and its derivative by their endpoint values. Subdivide
    only intervals that may contain a zero and lack a negative derivative bound.
    Unresolved, repeated or numerically indistinguishable roots fail closed.
    """
    pending = [(ZERO, ONE)]
    # At 60 digits this margin dominates rounding across the daily terms.
    margin = sum(abs(c) * (n + 1) for n, c in terms) * Decimal("1e-50")
    for _ in range(512):
        if not pending:
            return True
        left, right = pending.pop()
        lower = upper = slope = ZERO
        for n, c in terms:
            if not n:
                lower += c
                upper += c
                continue
            low, high = (left, right) if c > ZERO else (right, left)
            lower += c * low ** n
            upper += c * high ** n
            slope += c * n * (high ** (n - 1) if n > 1 else ONE)
        if lower > margin or upper < -margin or slope < -margin:
            continue
        mid = (left + right) / 2
        if mid == left or mid == right:
            return False
        pending.extend(((left, mid), (mid, right)))
    return not pending


def xirr(flows):
    # Solve for a daily accumulation factor, then annualize on ACT/365.
    items = [(i, v) for i, v in enumerate(flows) if v]
    if len(items) < 2 or items[0][1] >= 0 or items[-1][1] <= 0:
        return None
    with localcontext() as ctx:
        ctx.prec = 60
        try:
            # Cover the full positive axis using P(x) and -x^degree P(1/x).
            # Both start positive at zero, and both preserve crossing direction.
            direct = [(items[-1][0] - i, v) for i, v in items]
            inverse = [(i - items[0][0], -v) for i, v in items]
            if any(a > 0 > b for (_, a), (_, b) in zip(items, items[1:])):
                if not _downward_crossings(direct) or not _downward_crossings(inverse):
                    return None
            balance = sum(v for _, v in items)
            if not balance:
                return ZERO
            terms = inverse if balance > 0 else direct

            def residual(x):
                return sum(c * x ** n for n, c in terms)

            # Start with a relative bracket even for very large daily gains.
            hi = ONE
            lo = hi / 2
            while residual(lo) < 0:
                hi, lo = lo, lo / 2
                if not lo:
                    return None
            for _ in range(160):
                mid = (lo + hi) / 2
                value = residual(mid)
                if not value:
                    break
                if value > 0:
                    lo = mid
                else:
                    hi = mid
            root = ONE / mid if balance > 0 else mid
            return root ** 365 - ONE
        except ArithmeticError:
            return None


def periods(points, length):
    for label, rows in groupby(points, lambda p: p['date'][:length]):
        batch = list(rows)
        yield dict(date=label, gain=difference(batch[-1]['pnl'], batch[0]['prior']),
                   **{k: add(*(r[k] for r in batch)) for k in ('dividend', 'fx')})


def analysis(db, ids, benchmark, *, compact=False):
    with localcontext() as ctx:
        ctx.prec = 180
        return build(db, ids, benchmark, compact)


def record_flow(row, amount):
    if amount is None:
        row['inflow'] = row['outflow'] = None
    elif amount > ZERO:
        row['inflow'] = add(row['inflow'], amount)
    elif amount < ZERO:
        row['outflow'] = add(row['outflow'], -amount)


def convert_event(row, amount, quote):
    # A transaction can use stale FX even if the day ends with zero balances.
    if amount and quote['status'] == 'stale_fallback':
        row['stale'] = True
    return convert(amount, quote['value'])


def build(db, ids, benchmark, compact=False):
    end = today()
    groups = defaultdict(list)
    events = defaultdict(list)
    for trade, product in db.execute(select(Trade, Product).join(Product, Trade.product_id == Product.id)
            .join(Account, Account.id == Trade.account_id).where(Account.ledger_id.in_(ids))
            .order_by(Trade.date, Trade.id)):
        groups[trade.account_id, product].append(trade)
        events[trade.date].append(trade)
    cash = cash_summary(db, ids, end, history=True)
    for entry in cash['entries']:
        events[entry['date']].insert(0, entry)
    if not events:
        if compact:
            return {"days": []}
        return dict(days=[], months=[], years=[], allocation={},
                    twr=None, xirr=None, benchmark=None, excess=None, drawdown=None,
                    dividend_total=ZERO, fx_total=ZERO)
    start = min(events)
    days = [start + timedelta(days=i) for i in range((end-start).days+1)]
    currencies = {p.currency for _, p in groups} | {b['currency'] for b in cash['balances']}
    rates = {c: (daily_quotes(db, ('FX', c, 'fx'), days, end) if c != 'CNY'
                 else {d: fx(db, c, d) for d in days}) for c in currencies}
    points = [dict(date=d.isoformat(), assets=ZERO, pnl=ZERO, dividend=ZERO, fx=ZERO,
                   stale=False, inflow=ZERO, outflow=ZERO) for d in days]
    allocation = defaultdict(lambda: ZERO)
    for (_, product), trades in groups.items():
        offset = (trades[0].date-start).days
        span = days[offset:]
        prices = daily_quotes(db, product_target(product)[:3], span, end)
        states = calculate(db, product, trades, span, False, rates[product.currency], None, prices)
        prior_value = prior_rate = ZERO
        for i, (state, _) in enumerate(states, offset):
            row = points[i]
            value = state['market_value_cny']
            row['assets'] = add(row['assets'], value)
            row['pnl'] = add(row['pnl'], state['total_pnl_cny'])
            rate = state['fx']['value']
            if product.currency != 'CNY' and prior_value != ZERO:
                impact = None if prior_value is None else convert(prior_value, difference(rate, prior_rate))
                row['fx'] = add(row['fx'], impact)
                if prior_value and state['fx']['status'] == 'stale_fallback':
                    row['stale'] = True
            prior_value, prior_rate = state['market_value'], rate
            if prior_value and any(state[k]['status'] == 'stale_fallback' for k in ('valuation', 'fx')):
                row['stale'] = True
            if i == len(days)-1 and prior_value != ZERO:
                allocation[product.kind] = add(allocation[product.kind], value)

    # Keep pockets separate until conversion, just like cash_summary. A transfer
    # can leave offsetting balances that both require a missing exchange rate.
    balances = defaultdict(lambda: ZERO)
    starts = {(b['account_id'], b['currency']): b['start'] for b in cash['balances']}
    money = {}
    income = prior = previous_assets = ZERO
    nav = peak = ONE
    drawdown = ZERO
    flows = []
    for day, row in zip(days, points):
        for e in events[day]:
            if isinstance(e, dict):
                kind, c, amount = e['kind'], e['currency'], e['amount']
                if kind == 'stock_transfer':
                    continue
                if kind in ('withdrawal', 'exchange', 'fee', 'tax', 'transfer'):
                    amount = -amount
                balances[e['account_id'], c] += amount
                if kind == 'exchange':
                    balances[e['account_id'], e['target_currency']] += e['received']
                elif kind == 'transfer':
                    balances[e['target_id'], c] -= amount
                if kind in ('opening', 'deposit', 'withdrawal'):
                    record_flow(row, convert_event(row, amount, rates[c][day]))
                if kind in ('interest', 'fee', 'tax'):
                    income = add(income, convert_event(row, amount, rates[c][day]))
                continue
            quote = rates[e.currency][day]
            if e.kind in ('dividend', 'reinvest'):
                row['dividend'] = add(row['dividend'], convert_event(row, e.amount-e.fee, quote))
            if e.kind == 'opening':
                record_flow(row, convert_event(row, acquisition_cost(e), quote))
            elif e.kind == 'money_update':
                key = e.account_id, e.product_id
                balance, earned = money.get(key, (ZERO, ZERO))
                delta = e.income if e.income_mode != 'cumulative' else e.income-earned
                record_flow(row, convert_event(row, e.balance-balance-delta, quote))
                money[key] = e.balance, earned+delta
            elif e.kind in ('buy', 'sell', 'dividend'):
                amount = (acquisition_cost(e) if e.kind == 'buy' else
                          e.fee - (e.amount if e.kind == 'dividend' else e.price*e.quantity))
                converted = convert_event(row, amount, quote)
                start_date = starts.get((e.account_id, e.currency))
                if start_date is None or day < start_date:
                    record_flow(row, converted)
        for (_, c), balance in balances.items():
            quote = rates[c][day]
            value = convert(balance, quote['value'])
            row['assets'] = add(row['assets'], value)
            if balance and quote['status'] == 'stale_fallback':
                row['stale'] = True
            if day == end and balance:
                allocation['cash'] = add(allocation['cash'], value)
        row['pnl'] = add(row['pnl'], income)
        row['prior'] = prior
        row['gain'] = difference(row['pnl'], prior)
        prior = row['pnl']
        if compact:
            continue
        inflow = row.pop('inflow')
        outflow = row.pop('outflow')
        flows.append(difference(outflow, inflow))
        assets = row['assets']
        if None in (nav, assets, inflow, outflow, previous_assets):
            nav = None
        else:
            capital = previous_assets + inflow
            proceeds = assets + outflow
            if capital > ZERO and proceeds >= ZERO:
                nav *= proceeds / capital
                peak = max(peak, nav)
                drawdown = max(drawdown, ONE-nav/peak)
            elif capital or proceeds:
                nav = None
        previous_assets = assets
    if compact:
        return {"days": [{k: row[k] for k in ("date", "assets", "gain", "stale")} for row in points]}
    flows[-1] = add(flows[-1], previous_assets)
    with localcontext() as ctx:
        ctx.prec = 32
        target = (ONE + Decimal(benchmark)/100) ** (Decimal(len(days)-1)/365) - ONE
        twr = None if nav is None else +(nav-ONE)
        result = dict(twr=twr, benchmark=target, excess=difference(twr, target),
                      drawdown=None if nav is None else +drawdown,
                      xirr=None if None in flows else xirr(flows))
    if allocation.get('cash') == ZERO:
        del allocation['cash']
    result.update(days=points, months=list(periods(points, 7)), years=list(periods(points, 4)),
                  dividend_total=add(*(r['dividend'] for r in points)),
                  fx_total=add(*(r['fx'] for r in points)),
                  allocation={k: dict(value=v,
                                      weight=v/previous_assets if previous_assets and previous_assets > ZERO and v is not None else None)
                              for k, v in allocation.items()})
    for row in points:
        del row['prior']
    return result
