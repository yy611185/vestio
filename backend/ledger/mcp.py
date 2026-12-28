"""MCP gateway. Only a login session can approve a proposed trade."""
import secrets
from datetime import date as Day, timedelta
from typing import Annotated, Literal

from fastapi import APIRouter, Body, Depends, HTTPException, Response
from pydantic import BaseModel, BeforeValidator, ConfigDict, Field, StrictInt, StringConstraints, ValidationError
from sqlalchemy import or_, select, update

from .access import DB, UID, accessible, account_in, audit, authenticate, bearer, digest, fail, read_snapshot
from .calc import fx, portfolio, today, wire
from .db import Account, McpLog, McpToken, Product, Snapshot, Trade, User, model_data, now, write
from .queries import analysis_response, chart_response, trade_rows

mcp_router = APIRouter(prefix="/api/v1/mcp")
Id = Annotated[StrictInt, Field(gt=0, le=2147483647)]
Limit = Annotated[StrictInt, Field(ge=1, le=100)]
Label = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=80, pattern=r"^[^\x00-\x1f]+$")]
Scope = Literal["portfolio:read", "analysis:read", "trades:read", "family:read", "trades:write"]


def parse_day(value):
    if not isinstance(value, str) or len(value) != 10 or value[4] != "-" or value[7] != "-":
        raise ValueError("请使用 YYYY-MM-DD")
    return Day.fromisoformat(value)


BusinessDay = Annotated[Day, BeforeValidator(parse_day)]


class Args(BaseModel):
    model_config = ConfigDict(extra="forbid")


class CreateToken(Args):
    name: Label
    ledger_ids: list[Id] = Field(min_length=1, max_length=1000)
    scopes: list[Scope] = Field(min_length=1, max_length=5)
    expires_days: StrictInt = Field(ge=1, le=365)


def describe(row):
    return dict(id=row.id, name=row.name, ledger_ids=row.ledger_ids, scopes=row.scopes,
                created_at=row.created_at, expires_at=row.expires_at,
                last_used_at=row.last_used_at, revoked_at=row.revoked_at)


@mcp_router.get("/tokens")
def tokens(uid=UID, db=DB):
    return [describe(row) for row in db.scalars(select(McpToken).where(
        McpToken.user_id == uid).order_by(McpToken.id.desc()))]


@mcp_router.post("/tokens", status_code=201)
def create_token(data: CreateToken, uid=UID, db=DB, session=Depends(bearer)):
    if "family:read" in data.scopes and not {"portfolio:read", "analysis:read"}.intersection(data.scopes):
        fail(422, "家庭汇总需同时选择持仓或分析权限")
    with write(db):
        # Serialize issuance with password changes and recheck the session after the lock.
        db.scalar(select(User.id).where(User.id == uid).with_for_update())
        authenticate(session, db)
        owners = {ledger.id: ledger.owner_id for ledger in accessible(db, uid)}
        if not set(data.ledger_ids) <= owners.keys():
            fail(403, "无权授权该账本")
        if "trades:write" in data.scopes:
            if not {"trades:read", "portfolio:read"} <= set(data.scopes):
                fail(422, "辅助记账需同时授权持仓和交易流水")
            if any(owners[key] != uid for key in data.ledger_ids):
                fail(403, "辅助记账只能选择本人账本")
        token = "vestio_mcp_" + secrets.token_urlsafe(32)
        row = McpToken(user_id=uid, name=data.name, digest=digest(token),
                       ledger_ids=sorted(set(data.ledger_ids)), scopes=sorted(set(data.scopes)),
                       expires_at=now() + timedelta(days=data.expires_days))
        db.add(row)
        db.flush()
        audit(db, uid, "mcp.create", token_id=row.id)
    return dict(token=token, grant=describe(row))


@mcp_router.delete("/tokens/{token_id}", status_code=204)
def revoke_token(token_id: Annotated[int, Field(gt=0, le=2147483647)], uid=UID, db=DB):
    with write(db):
        row = db.scalar(select(McpToken).where(McpToken.id == token_id, McpToken.user_id == uid).with_for_update())
        if row is None:
            fail(404, "令牌不存在")
        if row.revoked_at is None:
            row.revoked_at = now()
            audit(db, uid, "mcp.revoke", token_id=row.id)
    return Response(status_code=204)


@mcp_router.get("/logs")
def logs(uid=UID, db=DB):
    rows = db.execute(select(McpLog, McpToken.name).join(McpToken).where(
        McpToken.user_id == uid).order_by(McpLog.id.desc()).limit(100))
    return [model_data(row) | {"name": name} for row, name in rows]


class LedgerArgs(Args):
    ledger_id: Id


class PortfolioArgs(LedgerArgs):
    account_id: Id | None = None
    product_id: Id | None = None


class PerformanceArgs(PortfolioArgs):
    product_id: Id


class AnalysisArgs(Args):
    ledger_id: Id | None = None
    benchmark: StrictInt = Field(default=3, ge=0, le=100)


class TradesArgs(PortfolioArgs):
    start: BusinessDay | None = None
    end: BusinessDay | None = None
    kind: Label | None = None
    limit: Limit = 30
    cursor: str | None = Field(default=None, max_length=96)


class SnapshotArgs(LedgerArgs):
    date: BusinessDay


class FxArgs(Args):
    currency: Literal["USD", "HKD", "CNY"]
    day: BusinessDay


class SearchArgs(Args):
    query: Label
    limit: Limit = 20


REPORTS = {"get_advanced_analysis", "get_investment_report"}
TOOLS = {
    **{name: (AnalysisArgs, "analysis:read") for name in REPORTS},
    "list_products": (SearchArgs, "trades:write"),
    "list_ledgers": (Args, None),
    "list_accounts": (LedgerArgs, None),
    "get_portfolio": (PortfolioArgs, "portfolio:read"),
    "get_family_portfolio": (Args, "portfolio:read"),
    "get_analysis": (AnalysisArgs, "analysis:read"),
    "get_product_performance": (PerformanceArgs, "analysis:read"),
    "list_trades": (TradesArgs, "trades:read"),
    "get_snapshot": (SnapshotArgs, "portfolio:read"),
    "get_exchange_rate": (FxArgs, "portfolio:read"),
    "search_products": (SearchArgs, "portfolio:read"),
}


def authorized(db, token):
    if not token or not token.credentials.startswith("vestio_mcp_"):
        fail(401, "MCP 令牌无效")
    row = db.scalar(select(McpToken).where(McpToken.digest == digest(token.credentials)))
    if not row or row.revoked_at or row.expires_at <= now():
        fail(401, "MCP 令牌无效")
    allowed = set(row.ledger_ids)
    return row, [ledger for ledger in accessible(db, row.user_id) if ledger.id in allowed]


@mcp_router.get("/verify")
def verify(token=Depends(bearer), db=DB):
    row, ledgers = authorized(db, token)
    return dict(scopes=row.scopes, ledger_ids=[ledger.id for ledger in ledgers])


def dispatch(db, row, ledgers, tool, params):
    if tool not in TOOLS:
        fail(404, "未知工具")
    schema, scope = TOOLS[tool]
    if scope and scope not in row.scopes:
        fail(403, "缺少工具权限")
    try:
        args = schema.model_validate(params)
    except ValidationError:
        fail(422, "工具参数无效")
    ids = [ledger.id for ledger in ledgers]
    if tool == "list_ledgers":
        return [dict(id=x.id, name=x.name, role="owner" if x.owner_id == row.user_id else "viewer")
                for x in ledgers]
    ledger_id = getattr(args, "ledger_id", None)
    if not ids or (ledger_id is not None and ledger_id not in ids):
        fail(403, "无权访问账本")
    if ledger_id is not None:
        ids = [ledger_id]
    elif tool in REPORTS | {"get_analysis", "get_family_portfolio"} and "family:read" not in row.scopes:
        fail(403, "缺少家庭总览权限")
    if getattr(args, "account_id", None) is not None:
        account_in(db, ledger_id, args.account_id)
    if tool in REPORTS:
        if "portfolio:read" not in row.scopes:
            fail(403, "报告需要持仓与分析权限")
        from .mcp_reports import advanced_analysis, build_report
        handler = build_report if tool == "get_investment_report" else advanced_analysis
        return handler(db, ids, args.benchmark)
    if tool == "list_accounts":
        return [model_data(x) for x in db.scalars(select(Account).where(
            Account.ledger_id == ledger_id).order_by(Account.id))]
    if tool == "get_portfolio":
        return portfolio(db, ids, args.account_id, args.product_id)
    if tool == "get_family_portfolio":
        return portfolio(db, ids)
    if tool == "get_analysis":
        return analysis_response(db, ids, args.benchmark, False) | {"ledger_ids": ids}
    if tool == "list_trades":
        return trade_rows(db, ids, **args.model_dump(exclude={"ledger_id"}))
    if tool == "get_snapshot":
        return [model_data(x) for x in db.scalars(select(Snapshot).join(Account).where(
            Account.ledger_id == ledger_id, Snapshot.date == args.date)
            .order_by(Snapshot.account_id, Snapshot.product_id))]
    if tool == "get_exchange_rate":
        if args.day > today():
            fail(422, "请检查业务日期")
        return fx(db, args.currency, args.day, live=args.day == today())
    products = select(Trade.product_id).join(Account).where(Account.ledger_id.in_(ids))
    if tool in {"search_products", "list_products"}:
        catalog = select(Product)
        if tool == "search_products":
            catalog = catalog.where(Product.id.in_(products))
        return [model_data(x) for x in db.scalars(catalog.where(or_(
            Product.code.icontains(args.query, autoescape=True), Product.name.icontains(args.query, autoescape=True)
        )).order_by(Product.id).limit(args.limit))]
    if tool == "get_product_performance":
        if db.scalar(products.where(Trade.product_id == args.product_id).limit(1)) is None:
            fail(404, "标的不存在")
        chart = chart_response(db, ids, args.product_id, args.account_id, False)
        for point in chart["points"]:
            point.pop("events", None)
        return chart
    fail(404, "未知工具")


@mcp_router.post("/query/{tool}")
def query(tool: str, params: dict = Body(...), token=Depends(bearer), db=DB):
    if tool == "preview_trade":
        from .mcp_drafts import preview
        with write(db):
            row, ledgers = authorized(db, token)
            try:
                with db.begin_nested():
                    if "trades:write" not in row.scopes:
                        fail(403, "未授权辅助记账")
                    result = wire(preview(db, row, ledgers, params))
            except HTTPException as error:
                failure = error
            else:
                failure = None
            row.last_used_at = now()
            db.add(McpLog(token_id=row.id, tool=tool, status=failure.status_code if failure else 200))
        if failure:
            raise failure
        return result

    read_snapshot(db)
    row, ledgers = authorized(db, token)
    token_id = row.id
    status = 500
    try:
        result = wire(dispatch(db, row, ledgers, tool, params))
        status = 200
        return result
    except HTTPException as error:
        status = error.status_code
        raise
    finally:
        # End the consistent read before persisting the audit, including failed calls.
        db.rollback()
        with write(db):
            db.execute(update(McpToken).where(McpToken.id == token_id).values(last_used_at=now()))
            db.add(McpLog(token_id=token_id, tool=tool if tool in TOOLS else "unknown", status=status))
