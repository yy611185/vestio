import argparse
import json
import logging
import os
import time
from datetime import date, timedelta
from zoneinfo import ZoneInfo

import httpx
from sqlalchemy import delete, func, select, text

from .calc import rebuild, today
from .db import Account, AuthWindow, initialize, Invite, Ledger, Login, Probe, Product, Quote, Snapshot, Trade, database, now, write
from .market import CN, TARGETS, collect_targets, daily, decimal_json, number, record

logger = logging.getLogger(__name__)


def historical_usd(start, end):
    if start > end:
        return []
    with httpx.Client(timeout=15, transport=httpx.HTTPTransport(retries=1)) as client:
        data = decimal_json(client.get(
            f"https://api.frankfurter.dev/v1/{start}..{end}", params={"base": "USD", "symbols": "CNY"}
        ))
    fetched = now()
    result = []
    for label, rates in data["rates"].items():
        if "CNY" in rates:
            timestamp = daily(label, ZoneInfo("Europe/Brussels"))
            if not start <= timestamp.date() <= min(end, today()) or timestamp > fetched:
                continue
            result.append(dict(market="FX", code="USD", kind="fx", currency="CNY",
                               value=number(rates["CNY"]), as_of=timestamp, business_date=timestamp.date(),
                               session="daily_reference", source="Frankfurter ECB", fetched_at=fetched,
                               status="fresh"))
    return result


def run_cycle(sessions):
    with sessions() as db:
        cycle_start = now()
        products = db.scalars(select(Product)).all()
        history_key = ("FX", "USD", "fx_history")
        last_check = db.get(Probe, history_key)
        exact_rate = select(Quote.id).where(
            Quote.market == "FX", Quote.code == "USD", Quote.kind == "fx", Quote.business_date == Trade.date
        ).exists()
        missing_dates = select(func.min(Trade.date), func.max(Trade.date)).where(Trade.currency == "USD", ~exact_rate)
        if last_check and not last_check.failed and last_check.attempted_at.astimezone(CN).date() == today():
            missing_dates = missing_dates.where(Trade.recorded_at > last_check.attempted_at)
        first_missing, last_missing = db.execute(missing_dates).one()
    targets = set(TARGETS)
    targets.update(("US" if product.kind == "stock" else product.market, product.code,
                    {"stock": "price", "fund": "nav", "qdii": "nav", "money": "money_yield"}[product.kind],
                    product.currency) for product in products)
    targets = sorted(targets)
    observations = collect_targets(targets)
    history = []
    history_check = None
    if first_missing:
        history_check = cycle_start
        first_day = date.fromordinal(max(1, first_missing.toordinal() - 7))
        try:
            cursor = first_day
            while cursor <= last_missing:
                end = min(last_missing, cursor + timedelta(days=365))
                history.extend(historical_usd(cursor, end))
                cursor = end + timedelta(days=1)
        except (httpx.HTTPError, ValueError, KeyError, TypeError, ArithmeticError, AttributeError, OSError) as exc:
            history = []
            logger.warning("历史汇率补录失败 %s", type(exc).__name__)
    with sessions() as db, write(db):
        if db.bind.dialect.name == "postgresql":
            db.execute(text("SELECT pg_advisory_xact_lock(987410632)"))
        for table in (Login, Invite, AuthWindow):
            db.execute(delete(table).where(table.expires <= now()))
        # Use the same ledger locks as API mutations before replacing snapshots.
        locked = db.scalars(select(Ledger.id).where(Ledger.id.in_(select(Account.ledger_id)))
                            .order_by(Ledger.id).with_for_update()).all()
        if history_check:
            db.merge(Probe(market="FX", code="USD", kind="fx_history", attempted_at=history_check,
                           failed=int(not history)))
        changed = {}
        for observation in history:
            if record(db, ("FX", "USD", "fx", "CNY"), observation, probe=False):
                changed["USD"] = min(changed.get("USD", today()), observation["business_date"])
        for target, (observation, errors, _) in zip(targets, observations):
            if errors:
                logger.info("%s %s", target, errors)
            if record(db, target, observation):
                key = target[1] if target[0] == "FX" else target[:3]
                day = observation["business_date"]
                changed[key] = min(changed.get(key, day), day)
        last_snapshot = (select(func.max(Snapshot.date))
                         .where(Snapshot.account_id == Trade.account_id, Snapshot.product_id == Trade.product_id)
                         .correlate(Trade).scalar_subquery())
        positions = (select(Trade.account_id, Product, func.min(Trade.date), last_snapshot)
                     .join(Product, Product.id == Trade.product_id)
                     .join(Account, Account.id == Trade.account_id)
                     .where(Account.ledger_id.in_(locked))
                     .group_by(Trade.account_id, Trade.product_id, Product.id))
        for account_id, product, first_trade, last in db.execute(positions):
            market = "US" if product.kind == "stock" else product.market
            kind = {"stock": "price", "fund": "nav", "qdii": "nav", "money": "money_yield"}[product.kind]
            day = min(today(), last + timedelta(days=1) if last else first_trade,
                      changed.get((market, product.code, kind), today()),
                      changed.get(product.currency, today()))
            rebuild(db, account_id, product.id, max(first_trade, day))


    logger.info("行情完成 目标=%d 缺值=%d 历史汇率=%d 变更=%d", len(targets),
                sum(obs is None for obs, _, _ in observations), len(history), len(changed))


def main():
    from .api import issue, response
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=("init", "invite", "once", "poll"))
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    logging.getLogger("httpx").setLevel(logging.WARNING)
    engine, sessions = database()
    if args.command == "init":
        initialize(engine)
    elif args.command == "invite":
        with sessions() as db, write(db):
            value = response(issue(db, None))
        print(json.dumps(value))
    elif args.command == "once":
        run_cycle(sessions)
    else:
        interval = max(60, int(os.getenv("MARKET_INTERVAL_SECONDS", "900")))
        while True:
            try:
                run_cycle(sessions)
            except Exception:
                logger.exception("行情任务失败，将在下一周期重试")
            local = now().astimezone(CN)
            delay = min(interval, 300) if local.hour >= 19 or local.hour < 1 else interval
            logger.info("下一轮将在 %d 秒后开始", delay)
            time.sleep(delay)


if __name__ == "__main__":
    main()




