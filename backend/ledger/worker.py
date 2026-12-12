import argparse
import json
import logging
import os
import time
from datetime import date, timedelta
from threading import Thread
from zoneinfo import ZoneInfo

import httpx
from sqlalchemy import delete, func, or_, select, text, update

from .calc import portfolio, rebuild, today
from .db import Heartbeat, Receipt, Account, AuthWindow, initialize, Invite, Ledger, Login, Movement, Probe, Product, Quote, Snapshot, Trade, ValuationJob, database, now, write
from .market import CN, TARGETS, collect_targets, daily, decimal_json, number, product_target, record

logger = logging.getLogger(__name__)


def historical_fx(currency, start, end):
    if start > end:
        return []
    with httpx.Client(timeout=15, transport=httpx.HTTPTransport(retries=1)) as client:
        data = decimal_json(client.get(
            f"https://api.frankfurter.dev/v1/{start}..{end}", params={"base": currency, "symbols": "CNY"}
        ))
    fetched = now()
    result = []
    for label, rates in data["rates"].items():
        if "CNY" in rates:
            timestamp = daily(label, ZoneInfo("Europe/Brussels"))
            if not start <= timestamp.date() <= min(end, today()) or timestamp > fetched:
                continue
            result.append(dict(market="FX", code=currency, kind="fx", currency="CNY",
                               value=number(rates["CNY"]), as_of=timestamp, business_date=timestamp.date(),
                               session="daily_reference", source="Frankfurter ECB", fetched_at=fetched,
                               status="fresh"))
    return result


def run_cycle(sessions, ledger_id=None, *, job_id=None):
    with sessions() as db:
        cycle_start = now()
        query = select(Product)
        if ledger_id is not None:
            # Only open holdings need live quotes. Historical FX below covers all trades.
            active = portfolio(db, [ledger_id])["positions"]
            query = query.where(Product.id.in_([p["product_id"] for p in active]))
        products = db.scalars(query).all()
        gaps = {}
        for currency in ("USD", "HKD"):
            history_key = ("FX", currency, "fx_history")
            last_check = db.get(Probe, history_key)
            spans = []
            for model in (Trade, Movement):
                exact_rate = select(Quote.id).where(
                    Quote.market == "FX", Quote.code == currency, Quote.kind == "fx",
                    Quote.business_date == model.date).exists()
                relevant = model.currency == currency
                if model is Movement:
                    relevant = or_(relevant, Movement.target_currency == currency)
                missing = select(func.min(model.date), func.max(model.date)).where(relevant, ~exact_rate)
                if ledger_id is not None:
                    missing = missing.join(Account, Account.id == model.account_id).where(Account.ledger_id == ledger_id)
                elif last_check and not last_check.failed and last_check.attempted_at.astimezone(CN).date() == today():
                    missing = missing.where(model.recorded_at > last_check.attempted_at)
                first, last = db.execute(missing).one()
                if first:
                    spans.append((first, last))
            if spans:
                gaps[currency] = min(s[0] for s in spans), max(s[1] for s in spans)
    targets = {t for t in TARGETS if ledger_id is None or t[0] == "FX"}
    targets.update(product_target(product) for product in products)
    targets = sorted(targets)
    observations = collect_targets(targets)
    history = []
    failed_history = set()
    for currency, (first_missing, last_missing) in gaps.items():
        first_day = date.fromordinal(max(1, first_missing.toordinal() - 7))
        try:
            cursor = first_day
            while cursor <= last_missing:
                end = min(last_missing, cursor + timedelta(days=365))
                history.extend(historical_fx(currency, cursor, end))
                cursor = end + timedelta(days=1)
        except (httpx.HTTPError, ValueError, KeyError, TypeError, ArithmeticError, AttributeError, OSError) as exc:
            failed_history.add(currency)
            logger.warning("%s 历史汇率补录失败 %s", currency, type(exc).__name__)
    with sessions() as db, write(db):
        if db.bind.dialect.name == "postgresql":
            db.execute(text("SELECT pg_advisory_xact_lock(987410632)"))
        if ledger_id is None:
            db.execute(delete(Receipt).where(Receipt.result.is_(None),
                                             Receipt.created_at < now() - timedelta(hours=1)))
            for table in (Login, Invite, AuthWindow):
                db.execute(delete(table).where(table.expires <= now()))
            # Only a full scan can mark the global history check complete.
            for currency in gaps:
                db.merge(Probe(market="FX", code=currency, kind="fx_history", attempted_at=cycle_start,
                               failed=int(currency in failed_history or not any(row["code"] == currency for row in history))))

        # Prices and FX are shared. Lock ledgers with potentially affected trades in stable order.
        scope = select(Account.ledger_id)
        if ledger_id is not None:
            scope = scope.join(Trade).where(or_(Trade.product_id.in_([p.id for p in products]),
                                               Trade.currency.in_(("USD", "HKD"))))
        locks = select(Ledger.id).where(or_(Ledger.id.in_(scope), Ledger.id == ledger_id))
        locked = db.scalars(locks.order_by(Ledger.id).with_for_update()).all()
        if job_id is not None and db.get(ValuationJob, job_id).status != "running":
            # A replacement request timed out this job during the upstream fetch.
            return len(targets), 0, 0, 0
        changed = {}
        updated = history_count = 0
        for observation in history:
            currency = observation["code"]
            if record(db, ("FX", currency, "fx", "CNY"), observation, probe=False):
                history_count += 1
                changed[currency] = min(changed.get(currency, today()), observation["business_date"])
        for target, (observation, errors, _) in zip(targets, observations):
            if errors:
                logger.info("%s %s", target, errors)
            if record(db, target, observation):
                updated += 1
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
        if ledger_id is not None:
            changed_products = [p.id for p in products if product_target(p)[:3] in changed]
            changed_fx = [c for c in ("USD", "HKD") if c in changed]
            positions = positions.where(or_(Account.ledger_id == ledger_id,
                                            Trade.product_id.in_(changed_products), Trade.currency.in_(changed_fx)))
        for account_id, product, first_trade, last in db.execute(positions):
            market, code, kind, _ = product_target(product)
            day = min(today(), last + timedelta(days=1) if last else first_trade,
                      changed.get((market, code, kind), today()),
                      changed.get(product.currency, today()))
            rebuild(db, account_id, product.id, max(first_trade, day))

        if ledger_id is None:
            db.merge(Heartbeat(service="market", completed_at=now()))

    missing = sum(obs is None for obs, _, _ in observations)
    logger.info("行情完成 目标=%d 缺值=%d 历史汇率=%d 变更=%d", len(targets), missing, history_count, updated)
    return len(targets), updated, missing, history_count


def run_job(sessions, job_id=None, runner=None):
    with sessions() as db, write(db):
        if job_id is None:
            job_id = db.scalar(select(ValuationJob.id).where(ValuationJob.status == "queued")
                               .order_by(ValuationJob.id).limit(1).with_for_update(skip_locked=True))
        if job_id is None:
            return False
        claim = db.execute(update(ValuationJob).where(
            ValuationJob.id == job_id, ValuationJob.status == "queued"
        ).values(status="running", started_at=now(), message="正在估值"))
        if not claim.rowcount:
            return False
        ledger_id = db.get(ValuationJob, job_id).ledger_id
    try:
        stats = runner(sessions, ledger_id) if runner else run_cycle(sessions, ledger_id, job_id=job_id)
        total, updated, missing, history = stats
        message = f"估值完成，更新 {updated} 项" if updated or missing or history else "估值完成，当前已是最新"
        if history:
            message += f"，补录历史汇率 {history} 条"
        if missing:
            message += f"，{missing} 项无新数据，沿用有效值或待估值"
        result = dict(status="completed", targets_total=total, updated_count=updated,
                      missing_count=missing, history_fx_count=history, message=message)
    except Exception:
        logger.exception("手动估值失败 %s", job_id)
        result = dict(status="failed", message="估值失败，请稍后重试")
    with sessions() as db, write(db):
        db.execute(update(ValuationJob).where(
            ValuationJob.id == job_id, ValuationJob.status == "running"
        ).values(finished_at=now(), **result))
    return True


def poll_jobs(sessions):
    while True:
        try:
            if run_job(sessions):
                continue
        except Exception:
            logger.exception("读取估值队列失败")
        time.sleep(1.5)


def main():
    from .api import issue, response
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=("init", "invite", "once", "poll", "reset-password"))
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    logging.getLogger("httpx").setLevel(logging.WARNING)
    engine, sessions = database()
    if args.command == "init":
        initialize(engine)
    elif args.command == "reset-password":
        from getpass import getpass
        from .db import User
        from .api import replace_password
        from .schema import NewPassword
        username = input("用户名：").strip()
        value = getpass("输入新密码：")
        if value != getpass("再次输入："):
            parser.error("两次输入不一致")
        try:
            password = NewPassword(new_password=value).new_password
        except ValueError:
            parser.error("密码须为 8–128 位，含小写字母和数字")
        with sessions() as db, write(db):
            user = db.scalar(select(User).where(User.username == username).with_for_update())
            if not user:
                parser.error("用户不存在")
            replace_password(db, user, password, "password.reset")
        print("密码已重置，所有会话已注销")
    elif args.command == "invite":
        with sessions() as db, write(db):
            value = response(issue(db, None))
        print(json.dumps(value))
    elif args.command == "once":
        run_cycle(sessions)
    else:
        Thread(target=poll_jobs, args=(sessions,), daemon=True).start()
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




