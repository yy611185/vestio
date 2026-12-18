"""Cash and custody movements on the same owner lock and decimal ledger as trades."""
import csv
import io
import json
from collections import defaultdict
from datetime import date
from decimal import localcontext
from typing import Literal
from uuid import UUID

from fastapi import APIRouter, Response
from pydantic import Field, field_validator
from sqlalchemy import delete, func, or_, select, update

from .api import (DB, UID, accessible, account_in, attachment, audit, digest, fail, ledger_access,
                  model_data, rebuild_positions, spreadsheet_text)
from .calc import ZERO, add, convert, fx, replay, today, trades_for, wire
from .db import (Account, Grant, Invite, Ledger, Movement, Product, Receipt, Reconciliation,
                 Snapshot, Trade, ValuationJob, now, write)
from .schema import Exact, Input, Name, TradeInput

funds_router = APIRouter(prefix="/api/v1")
Currency = Literal["CNY", "USD", "HKD"]


class Entry(Input):
    account_id: int = Field(gt=0)
    date: date
    currency: Currency
    product_id: int | None = Field(None, gt=0)
    note: str = Field("", max_length=500)

    @field_validator("date", mode="before")
    @classmethod
    def iso_date(cls, value):
        return TradeInput.iso_date(value)

    @field_validator("date")
    @classmethod
    def business_date(cls, value):
        if value.year < 1900 or value > today():
            raise ValueError("业务日期应在 1900 年至今天之间")
        return value


class MovementInput(Entry):
    kind: Literal["opening", "deposit", "withdrawal", "transfer", "exchange", "interest",
                  "fee", "tax", "stock_transfer"]
    target_id: int | None = Field(None, gt=0)
    target_currency: Currency | None = None
    amount: Exact | None = None
    received: Exact | None = None
    quantity: Exact | None = None


class CheckInput(Entry):
    metric: Literal["cash", "quantity", "cost", "market_value", "dividends", "net_assets_cny"]
    actual: Exact


def include_transfers(db, affected):
    if not affected:
        return {}
    expanded = dict(affected)
    for account, product in affected:
        day = affected[account, product]
        # An earlier correction can affect the FIFO costs of all downstream accounts.
        links = select(Movement.account_id, Movement.target_id).join(
            Account, Account.id == Movement.account_id).where(
            Movement.product_id == product, Movement.date >= day,
            Account.ledger_id == db.get(Account, account).ledger_id)
        for pair in db.execute(links):
            for key in pair:
                expanded[key, product] = min(day, expanded.get((key, product), day))
    return expanded


def movements(db, ids, day):
    return db.scalars(select(Movement).join(Account, Account.id == Movement.account_id).where(
        Account.ledger_id.in_(ids), Movement.date <= day).order_by(Movement.date, Movement.id)).all()


def cash_summary(db, ids, day, account_id=None, *, history=False):
    with localcontext() as context:
        context.prec = 180
        return compute_cash(db, ids, day, account_id, history)


def compute_cash(db, ids, day, account_id, history):
    # Only explicitly activated cash pockets participate. Legacy positions never
    # imply a negative balance. Opening is the start-of-day balance.
    started, balances, records, rates = {}, defaultdict(lambda: ZERO), [], {}
    income = ZERO

    def apply(account, currency, amount, when):
        if account_id is None or account == account_id:
            key = account, currency
            started.setdefault(key, when)
            balances[key] += amount

    for row in movements(db, ids, day):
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
            key = row.currency, row.date
            if key not in rates:
                rates[key] = fx(db, *key)["value"]
            income = add(income, convert(amount, rates[key]))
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


def report(db, ids):
    result = cash_summary(db, ids, today(), history=True)
    checks = db.scalars(select(Reconciliation).join(Account).where(Account.ledger_id.in_(ids))
                        .order_by(Reconciliation.id.desc()))
    result["checks"] = [model_data(item) for item in checks]
    return wire(result)


@funds_router.get("/family/funds")
def family_funds(uid=UID, db=DB):
    return report(db, [l.id for l in accessible(db, uid)])


@funds_router.get("/ledgers/{ledger_id}/funds")
def funds(ledger_id: int, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid)
    return report(db, [ledger_id])


def validate_movement(db, ledger, data):
    account = account_in(db, ledger, data.account_id)
    if account.archived:
        fail(409, "请先恢复已归档账户")
    paired = data.kind in ("stock_transfer", "transfer")
    if paired != bool(data.target_id) or data.target_id == account.id:
        fail(422, "请选择不同的转出和转入账户")
    if paired and account_in(db, ledger, data.target_id).archived:
        fail(409, "目标账户已归档")
    if data.kind == "exchange":
        if (not data.target_currency or data.target_currency == data.currency or
                data.received is None or data.received <= ZERO):
            fail(422, "换汇需填写不同币种及实际到账金额")
    elif data.received is not None or data.target_currency:
        fail(422, "仅换汇可填写到账币种和金额")
    if data.kind == "stock_transfer":
        product = db.get(Product, data.product_id) if data.product_id else None
        if (not product or product.kind not in ("us_stock", "hk_stock") or product.currency != data.currency or
                data.quantity is None or data.quantity <= ZERO or data.amount is not None):
            fail(422, "请选择股票并填写正数股数，币种须与标的一致")
    elif (data.product_id or data.quantity is not None or data.amount is None or data.amount < ZERO
          or (data.kind != "opening" and not data.amount)):
        fail(422, "现金流水只填写金额，除期初外须大于零")
    if data.kind == "opening":
        for row in movements(db, [ledger], today()):
            related = ((row.account_id == account.id and data.currency in (row.currency, row.target_currency))
                       or (row.target_id == account.id and row.currency == data.currency))
            if related and row.kind != "stock_transfer" and (row.kind == "opening" or row.date < data.date):
                fail(409, "每个账户每种币种仅能有一笔期初，日期不能晚于已有资金流水")
    elif data.kind != "stock_transfer":
        for a, c in ((data.account_id, data.currency), (data.target_id or data.account_id, data.target_currency or data.currency)):
            if db.scalar(select(Movement.id).where(Movement.account_id == a, Movement.kind == "opening",
                                                    Movement.currency == c, Movement.date > data.date)):
                fail(409, "流水日期早于该币种期初，请先核对期初")


def add_movement(db, ledger_id, data):
    validate_movement(db, ledger_id, data)
    row = Movement(**data.model_dump())
    if data.kind == "exchange":
        with localcontext() as context:
            context.prec = 180
            row.rate = data.received / data.amount
    if data.kind == "stock_transfer":
        affected = {}
        for account, kind in ((data.account_id, "transfer_out"), (data.target_id, "transfer_in")):
            leg = Trade(account_id=account, date=data.date, kind=kind, quantity=data.quantity,
                        currency=data.currency, product_id=data.product_id, fee=ZERO, note=data.note)
            db.add(leg)
            db.flush()
            if kind == "transfer_out":
                row.out_id = leg.id
            else:
                row.in_id = leg.id
            affected[account, data.product_id] = data.date
    db.add(row)
    db.flush()
    if row.out_id:
        rebuild_positions(db, affected)
    return row


def reconcile(db, ledger_id, data):
    account_in(db, ledger_id, data.account_id)
    sources = {}

    def source(label, observation):
        if observation.get("source") != "CNY":
            sources[label] = wire(dict(label=label, **observation))

    def holding(product):
        state, _ = replay(db, product, trades_for(db, data.account_id, product.id), data.date,
                          live=data.date == today())
        if state["market_value"] or state["quantity"]:
            source(product.market + " " + product.code, state["valuation"])
            if data.metric == "net_assets_cny" and state["market_value"]:
                source(product.currency + "/CNY", state["fx"])
        return state

    with localcontext() as context:
        context.prec = 180
        if data.metric in ("cash", "net_assets_cny"):
            if data.product_id or (data.metric == "net_assets_cny" and data.currency != "CNY"):
                fail(422, "现金按原币对账，总资产按人民币对账")
            summary = cash_summary(db, [ledger_id], data.date, data.account_id)
            if data.metric == "cash":
                value = next((r["amount"] for r in summary["balances"] if r["currency"] == data.currency), None)
            else:
                value = summary["totals"]["cash_cny"]
                for balance in summary["balances"]:
                    if balance["amount"]:
                        source(balance["currency"] + "/CNY", balance["fx"])
                products = db.scalars(select(Product).join(Trade).where(
                    Trade.account_id == data.account_id, Trade.date <= data.date).distinct())
                for product in products:
                    value = add(value, holding(product)["market_value_cny"])
        else:
            product = db.get(Product, data.product_id) if data.product_id else None
            if not product or product.currency != data.currency:
                fail(422, "请选择正确的标的及原币")
            if product.kind == "money" and data.metric == "quantity":
                fail(422, "货币基金请按余额市值核对")
            if data.metric == "market_value":
                value = holding(product)["market_value"]
            else:
                state, _ = replay(db, product, trades_for(db, data.account_id, product.id), data.date)
                value = state[data.metric]
        if value is None:
            fail(422, "现金尚未启用或估值、汇率缺失，无法计算差额")
        row = Reconciliation(**data.model_dump(), sources=list(sources.values()),
                             expected=value, difference=data.actual - value)
        db.add(row)
        db.flush()
        return row


@funds_router.post("/ledgers/{ledger_id}/funds", status_code=201)
def create_movement(ledger_id: int, data: MovementInput, request_id: UUID | None = None, uid=UID, db=DB):
    if request_id is None:
        fail(428, "缺少请求编号，请更新客户端后重试")
    return record(db, ledger_id, uid, request_id, data, "movement", add_movement)


@funds_router.post("/ledgers/{ledger_id}/checks", status_code=201)
def check_balance(ledger_id: int, data: CheckInput, request_id: UUID | None = None, uid=UID, db=DB):
    if request_id is None:
        fail(428, "缺少请求编号，请更新客户端后重试")
    return record(db, ledger_id, uid, request_id, data, "check", reconcile)


def record(db, ledger, uid, request_id, data, category, create):
    with write(db):
        ledger_access(db, ledger, uid, owner=True)
        key = category + ":" + str(request_id)
        fingerprint = digest(data.model_dump_json())
        previous = db.get(Receipt, (ledger, key))
        if previous:
            if previous.fingerprint != fingerprint:
                fail(409, "该请求已处理，请刷新后核对")
            return previous.result
        row = create(db, ledger, data)
        result = wire(model_data(row))
        db.add(Receipt(ledger_id=ledger, key=key, fingerprint=fingerprint, result=result))
        audit(db, uid, category + ".create", ledger, account=data.account_id, record=row.id, date=row.date)
        return result


@funds_router.delete("/ledgers/{ledger_id}/funds/{entry_id}", status_code=204)
def remove_movement(ledger_id: int, entry_id: int, revision: str | None = None, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = db.get(Movement, entry_id)
        if not row:
            fail(404, "流水不存在")
        source_account = account_in(db, ledger_id, row.account_id)
        if source_account.archived:
            fail(409, "投资账户已归档，请先恢复后再操作")
        if row.target_id and account_in(db, ledger_id, row.target_id).archived:
            fail(409, "对方投资账户已归档，请先恢复后再操作")
        if revision is None:
            fail(428, "缺少记录版本，请更新客户端并刷新流水")
        if row.recorded_at.isoformat() != revision:
            fail(409, "记录已变更，请刷新")
        db.delete(row)
        db.flush()
        if row.out_id:
            db.execute(delete(Trade).where(Trade.id.in_((row.out_id, row.in_id))))
            rebuild_positions(db, {(a, row.product_id): row.date for a in (row.account_id, row.target_id)})
        audit(db, uid, "movement.delete", ledger_id, account=row.account_id, record=row.id)
    return Response(status_code=204)


@funds_router.get("/ledgers/{ledger_id}/funds.csv")
def export_funds(ledger_id: int, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid, owner=True)
    result = report(db, [ledger_id])
    output = io.StringIO(newline="")
    writer = csv.writer(output)
    keys = ("origin", "id", "date", "account_id", "target_id", "kind", "currency", "amount",
            "target_currency", "received", "rate", "product_id", "quantity", "note",
            "metric", "actual", "expected", "difference", "recorded_at", "sources")
    writer.writerow(keys)
    for row in result["entries"] + [dict(origin="check", **r) for r in result["checks"]]:
        if row.get("sources") is not None:
            row["sources"] = json.dumps(row["sources"], ensure_ascii=False, separators=(",", ":"))
        writer.writerow([spreadsheet_text(row.get(k)) for k in keys])
    audit(db, uid, "export.funds", ledger_id)
    db.commit()
    return Response(output.getvalue().encode("utf-8-sig"), media_type="text/csv",
                    headers=attachment("funds.csv", "资金与对账.csv"))


class Manage(Input):
    action: Literal["rename", "archive", "restore", "merge", "delete"]
    target_id: int | None = Field(None, gt=0)
    name: Name | None = None


@funds_router.get("/archived-ledgers")
def archived(uid=UID, db=DB):
    return [dict(id=l.id, name=l.name) for l in db.scalars(select(Ledger).where(
        Ledger.owner_id == uid, Ledger.archived == 1).order_by(Ledger.id))]


@funds_router.post("/ledgers/{ledger_id}/manage")
def manage_ledger(ledger_id: int, data: Manage, uid=UID, db=DB):
    from .db import User
    with write(db):
        db.scalar(select(User.id).where(User.id == uid).with_for_update())
        owned = {l.id: l for l in db.scalars(select(Ledger).where(Ledger.owner_id == uid)
                 .order_by(Ledger.id).with_for_update())}
        row = owned.get(ledger_id)
        if not row or row.archived == 2:
            fail(403, "仅所有者可以管理此账本")
        target = owned.get(data.target_id)
        if data.action == "restore":
            if row.archived != 1:
                fail(409, "该账本未归档")
            row.archived = 0
        elif row.archived:
            fail(409, "请先恢复该账本")
        elif data.action == "rename" and data.name:
            row.name = data.name
        elif data.action in ("archive", "merge", "delete"):
            if sum(not l.archived for l in owned.values()) < 2:
                fail(409, "请至少保留一个可用账本")
            checked_ledgers = [ledger_id]
            if data.action == "merge":
                if not target or target == row or target.archived:
                    fail(422, "请选择本人的另一个可用账本")
                checked_ledgers.append(target.id)
            if db.scalar(select(ValuationJob.id).where(ValuationJob.ledger_id.in_(checked_ledgers),
                         ValuationJob.status.in_(("running", "queued")))):
                fail(409, "估值任务结束后才能操作")
            if data.action == "delete" and db.scalar(select(Account.id).where(Account.ledger_id == ledger_id)):
                fail(409, "请先删除该账本下的投资账户，或改为归档")
            if data.action == "merge":
                if db.scalar(select(Grant.user_id).where(Grant.ledger_id == target.id)) or db.scalar(
                        select(Invite.digest).where(Invite.ledger_id == target.id, Invite.expires > now())):
                    fail(409, "请先撤销目标账本的共享及有效邀请，避免意外共享")
                source_accounts = list(db.scalars(select(Account).where(Account.ledger_id == ledger_id).order_by(Account.id)))
                target_keys = {(a.platform.strip(), a.name.strip())
                               for a in db.scalars(select(Account).where(Account.ledger_id == target.id))}
                conflicts = []
                seen = set(target_keys)
                for acc in source_accounts:
                    key = (acc.platform.strip(), acc.name.strip())
                    if key in seen:
                        label = f"{key[0]} · {key[1]}"
                        if label not in conflicts:
                            conflicts.append(label)
                    else:
                        seen.add(key)
                if conflicts:
                    fail(409, f"合并后将出现同平台同名账户（{'、'.join(conflicts[:3])}），请先改名后再合并")
                db.execute(update(Account).where(Account.ledger_id == ledger_id).values(ledger_id=target.id))
                audit(db, uid, "ledger.manage", target.id, operation="receive", source=ledger_id)
            db.execute(delete(Grant).where(Grant.ledger_id == ledger_id))
            db.execute(delete(Invite).where(Invite.ledger_id == ledger_id))
            row.archived = 1 if data.action == "archive" else 2
        else:
            fail(422, "请核对操作和账本名称")
        audit(db, uid, "ledger.manage", ledger_id, operation=data.action, target=data.target_id)
        return dict(id=ledger_id, name=row.name, archived=row.archived)


@funds_router.post("/ledgers/{ledger_id}/accounts/{account_id}/manage")
def manage_account(ledger_id: int, account_id: int, data: Manage, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = account_in(db, ledger_id, account_id)
        if data.action in ("archive", "restore"):
            row.archived = int(data.action == "archive")
        elif data.action in ("merge", "delete"):
            source = select(Trade).where(Trade.account_id == account_id)
            related = or_(Movement.account_id == account_id, Movement.target_id == account_id)
            if data.action == "delete":
                if db.scalar(source) or db.scalar(select(Movement.id).where(related)) or db.scalar(
                        select(Reconciliation.id).where(Reconciliation.account_id == account_id)):
                    fail(409, "有历史数据的账户只能归档或合并")
                db.execute(delete(Snapshot).where(Snapshot.account_id == account_id))
            else:
                if not data.target_id:
                    fail(422, "请选择不同的可用账户")
                target = account_in(db, ledger_id, data.target_id)
                if target.id == row.id or target.archived:
                    fail(422, "请选择不同的可用账户")
                # Different cash anchors would change which historical trades are settled.
                if db.scalar(select(Movement.id).where(or_(related, Movement.account_id == target.id,
                             Movement.target_id == target.id))):
                    fail(409, "已有资金或转仓流水，合并会改变结算范围，请保留账户并使用转账或转仓")
                products = set(db.scalars(select(Trade.product_id).where(Trade.account_id == target.id)))
                affected = {}
                for t in db.scalars(source.order_by(Trade.date, Trade.id)):
                    if t.product_id in products and (t.kind in ("money_update", "split") or db.scalar(
                            select(Trade.id).where(Trade.account_id == target.id,
                                Trade.product_id == t.product_id, Trade.kind == "split"))):
                        fail(409, "重叠的货基余额或拆股不能直接合并")
                    affected.setdefault((target.id, t.product_id), t.date)
                    t.account_id = target.id
                    t.recorded_at = now()
                db.execute(update(Reconciliation).where(Reconciliation.account_id == account_id)
                           .values(account_id=target.id))
                db.execute(delete(Snapshot).where(Snapshot.account_id == account_id))
                rebuild_positions(db, affected)
            db.delete(row)
        else:
            fail(422, "请使用编辑账户修改资料")
        audit(db, uid, "account.manage", ledger_id, account=account_id, operation=data.action, target=data.target_id)
        return dict(id=account_id, action=data.action)
