"""Owner-reviewed trades submitted by scoped MCP clients."""
from datetime import timedelta
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, Path
from pydantic import Field, StrictInt, ValidationError
from sqlalchemy import select

from .access import DB, UID, audit, authenticate, bearer, fail, last_change, ledger_access
from .api import record_trade
from .calc import wire
from .db import Account, Ledger, McpDraft, McpToken, Product, Receipt, Snapshot, now, write
from .schema import Input, TradeInput

router = APIRouter(prefix="/api/v1/mcp/drafts")


DraftId = Annotated[int, Path(gt=0, le=2147483647)]


class DraftTrade(TradeInput):
    account_id: StrictInt = Field(gt=0, le=2147483647)
    product_id: StrictInt = Field(gt=0, le=2147483647)


class PreviewArgs(Input):
    ledger_id: StrictInt = Field(gt=0, le=2147483647)
    request_id: UUID
    trade: DraftTrade


def describe(draft):
    status = draft.status
    if status == "pending" and draft.expires_at <= now():
        status = "expired"
    return wire(dict(id=draft.id, ledger_id=draft.ledger_id, token_id=draft.token_id,
                     request_id=draft.request_id, status=status, trade_id=draft.trade_id,
                     created_at=draft.created_at, expires_at=draft.expires_at, **draft.preview))


def authorize(db, uid, token_id, ledger_id):
    token = db.get(McpToken, token_id, with_for_update=True, populate_existing=True)
    if (not token or token.user_id != uid or token.revoked_at or token.expires_at <= now()
            or "trades:write" not in token.scopes or ledger_id not in token.ledger_ids):
        fail(403, "令牌已失效或没有该账本的交易草稿权限")
    # The gateway previously loaded accessible ledgers without a row lock.
    db.get(Ledger, ledger_id, populate_existing=True, with_for_update=True)
    ledger = ledger_access(db, ledger_id, uid, owner=True)
    return token, ledger


def preview(db, row, ledgers, params):
    try:
        args = PreviewArgs.model_validate(params)
    except ValidationError:
        fail(422, "交易草稿参数无效")
    if args.ledger_id not in {ledger.id for ledger in ledgers}:
        fail(403, "没有该账本的交易草稿权限")
    token, ledger = authorize(db, row.user_id, row.id, args.ledger_id)
    data = args.trade
    request_id = str(args.request_id)
    trade = wire(data.model_dump())
    prior = db.scalar(select(McpDraft).where(
        McpDraft.user_id == token.user_id, McpDraft.request_id == request_id))
    if prior:
        if (prior.token_id != token.id or prior.ledger_id != ledger.id
                or prior.preview["trade"] != trade):
            fail(409, "该请求编号已用于其他交易草稿")
        return describe(prior)
    if db.get(Receipt, (ledger.id, "trade:" + request_id)):
        fail(409, "该请求编号已入账")
    # Run the actual historical replay, including downstream transfers. Nothing
    # from the simulated trade, receipt, audit or snapshots survives the savepoint.
    with db.begin_nested() as simulation:
        result = record_trade(db, ledger.id, data, request_id, token.user_id)
        db.flush()
        quantity = db.get(Snapshot, (data.account_id, data.product_id, data.date)).data["quantity"]
        simulation.rollback()
    account = db.get(Account, data.account_id)
    product = db.get(Product, data.product_id)
    created = now()
    draft = McpDraft(user_id=token.user_id, token_id=token.id, ledger_id=ledger.id,
                     request_id=request_id, revision=last_change(db, ledger.id),
                     created_at=created, expires_at=min(token.expires_at, created + timedelta(minutes=15)),
                     preview=dict(token_name=token.name, ledger_name=ledger.name, trade=trade,
                                  account_name=account.name, platform=account.platform,
                                  product_name=product.name, currency=product.currency,
                                  market=product.market, product_code=product.code, cash=result["cash"],
                                  cash_cny=result["cash_cny"], realized=result["realized"],
                                  quantity_after=None if product.kind == "money" else quantity))
    db.add(draft)
    db.flush()
    audit(db, token.user_id, "mcp.preview", ledger.id, draft_id=draft.id, token_id=token.id)
    return describe(draft)


@router.get("")
def pending(uid=UID, db=DB):
    instant = now()
    rows = db.scalars(select(McpDraft).join(McpToken).join(Ledger, Ledger.id == McpDraft.ledger_id).where(
        McpDraft.user_id == uid, McpDraft.status == "pending", McpDraft.expires_at > instant,
        McpToken.user_id == uid, McpToken.revoked_at.is_(None), McpToken.expires_at > instant,
        Ledger.owner_id == uid, Ledger.archived == 0).order_by(McpDraft.id.desc()))
    return [describe(draft) for draft in rows]


def decide(db, uid, session, draft_id, status):
    with write(db):
        draft = db.scalar(select(McpDraft).where(
            McpDraft.id == draft_id, McpDraft.user_id == uid).with_for_update())
        if not draft:
            fail(404, "交易草稿不存在")
        if draft.status == status:
            return describe(draft)
        if draft.status != "pending":
            fail(409, "交易草稿已处理")
        if status == "confirmed":
            authorize(db, uid, draft.token_id, draft.ledger_id)
            authenticate(session, db)
            if draft.expires_at <= now():
                fail(409, "交易草稿已过期")
            if last_change(db, draft.ledger_id) != draft.revision:
                fail(409, "账本已变更，请重新预览交易")
            data = TradeInput.model_validate(draft.preview["trade"])
            result = record_trade(db, draft.ledger_id, data, draft.request_id, uid)
            draft.trade_id = result["id"]
        draft.status = status
        audit(db, uid, "mcp." + status, draft.ledger_id,
              token_id=draft.token_id, draft_id=draft.id, trade_id=draft.trade_id)
        return describe(draft)


@router.post("/{draft_id}/confirm")
def confirm(draft_id: DraftId, body: Input, uid=UID, db=DB, session=Depends(bearer)):
    return decide(db, uid, session, draft_id, "confirmed")


@router.post("/{draft_id}/reject")
def reject(draft_id: DraftId, body: Input, uid=UID, db=DB, session=Depends(bearer)):
    return decide(db, uid, session, draft_id, "rejected")
