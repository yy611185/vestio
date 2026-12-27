"""Read models for transactions, charts and performance."""
from datetime import date

from sqlalchemy import func, select, tuple_

from .access import digest, fail, ledger_versions
from .calc import TRANSFER_KINDS, replay, today, trades_for, wire
from .db import Account, Product, Trade, model_data


def trade_detail(db, row):
    product = db.get(Product, row.product_id)
    _, rows = replay(db, product, trades_for(db, row.account_id, row.product_id), row.date)
    return wire(model_data(row) | next(item for item in rows if item["id"] == row.id))


def validate_range(start, end):
    if start and end and start > end:
        fail(422, "起始日期晚于结束日期")


def trade_rows(db, ids, account_id=None, start=None, end=None, kind=None, product_id=None,
               *, limit=None, cursor=None, family=False):
    validate_range(start, end)
    if account_id is not None:
        account = db.get(Account, account_id)
        if account is None or account.ledger_id not in ids:
            fail(404, "该账本下没有此投资账户")
    query = select(Trade, Account.ledger_id).join(Account).where(
        Account.ledger_id.in_(ids), Trade.kind.not_in(TRANSFER_KINDS))
    if account_id is not None:
        query = query.where(Trade.account_id == account_id)
    if product_id is not None:
        query = query.where(Trade.product_id == product_id)
    if start:
        query = query.where(Trade.date >= start)
    if end:
        query = query.where(Trade.date <= end)
    if kind is not None:
        query = query.where(Trade.kind == kind)

    page = {"ledger_ids": ids} if family else {}
    if limit is not None:
        # Bind the continuation to the filters, readable ledgers and trade history.
        version = ledger_versions(db, ids)
        scope = digest(str((ids, family, account_id, start, end, kind, product_id, version)))[:24]
        if cursor is None:
            page["total"] = db.scalar(select(func.count()).select_from(query.subquery()))
        else:
            try:
                stamp, key, previous = cursor.split(":")
                day, key = date.fromisoformat(stamp), int(key)
                if not 0 < key <= 2**63 - 1:
                    raise ValueError
            except ValueError:
                fail(422, "流水游标无效")
            if previous != scope:
                fail(409, "流水范围已变更，请刷新后重新查看")
            query = query.where(tuple_(Trade.date, Trade.id) < (day, key))
        query = query.limit(limit + 1)
    elif cursor is not None:
        fail(422, "使用游标时请指定每页笔数")

    rows = db.execute(query.order_by(Trade.date.desc(), Trade.id.desc())).all()
    if limit is not None:
        page["next_cursor"] = None
        if len(rows) > limit:
            rows.pop()
            last = rows[-1][0]
            page["next_cursor"] = f"{last.date}:{last.id}:{scope}"
    computed = {}
    result = []
    for row, ledger_id in rows:
        key = row.account_id, row.product_id
        if key not in computed:
            _, entries = replay(db, db.get(Product, row.product_id), trades_for(db, *key), today())
            computed[key] = {entry["id"]: entry for entry in entries}
        item = model_data(row) | computed[key][row.id]
        if family or limit is not None:
            item["ledger_id"] = ledger_id
        result.append(item)
    return wire(dict(page, items=result) if limit is not None else result)


def chart_response(db, ids, product_id, account_id, compact):
    from .product_chart import product_chart
    product = db.get(Product, product_id)
    if product is None:
        fail(404, "标的不存在")
    if product.kind == "money":
        fail(422, "货币基金无净值走势，不支持走势图")
    return wire(product_chart(db, ids, product, account_id, compact=compact))


def analysis_response(db, ids, benchmark, compact):
    from .analysis import analysis
    if not 0 <= benchmark <= 100:
        fail(422, "年化基准应在 0 至 100 之间")
    return wire(analysis(db, ids, benchmark, compact=compact))
