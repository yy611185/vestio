import csv
import hashlib
import hmac
import io
import math
import os
import secrets
from datetime import date, timedelta
from threading import Thread
from urllib.parse import quote

from fastapi import APIRouter, Depends, FastAPI, Form, HTTPException, Request, Response, UploadFile
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from openpyxl import Workbook
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse
from sqlalchemy import delete, or_, select
from sqlalchemy.exc import IntegrityError, SQLAlchemyError

from .imports import ImportPlan
from .workbook import read_upload, template
from .calc import fx, portfolio, rebuild, replay, today, trades_for, wire
from .db import Account, AuthWindow, initialize, Grant, Invite, Ledger, Login, Product, Snapshot, Trade, User, ValuationJob, database, now, utc, write
from .schema import AccountInput, Credentials, InviteCode, NameInput, ProductInput, Register, TradeInput, validated_trade

router = APIRouter(prefix="/api/v1")
bearer = HTTPBearer(auto_error=False)


def db_session(request: Request):
    with request.app.state.sessions() as db:
        yield db


DB = Depends(db_session)


def fail(status, message):
    raise HTTPException(status, message)


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def password_hash(password, salt):
    return hashlib.scrypt(password.encode(), salt=bytes.fromhex(salt), n=2**15, r=8, p=1, maxmem=64 * 1024**2).hex()


def authenticate(token: HTTPAuthorizationCredentials | None = Depends(bearer), db=DB):
    login = db.get(Login, digest(token.credentials)) if token else None
    if not login or utc(login.expires) <= now():
        fail(401, "请登录")
    return login.user_id


UID = Depends(authenticate)


def session_token(db, user):
    token = secrets.token_urlsafe(32)
    db.add(Login(digest=digest(token), user_id=user.id, expires=now() + timedelta(days=30)))
    return dict(access_token=token, token_type="bearer", user_id=user.id, username=user.username)


def ledger_access(db, ledger_id, uid, *, owner=False):
    query = select(Ledger).where(Ledger.id == ledger_id)
    ledger = db.scalar(query.with_for_update() if owner else query)
    if ledger is None:
        fail(404, "账本不存在")
    if ledger.owner_id != uid and (owner or db.get(Grant, (ledger_id, uid)) is None):
        fail(403, "没有账本操作权限")
    return ledger


def model_data(row):
    return {column.name: getattr(row, column.name) for column in row.__table__.columns}


def response(value):
    return wire(value)


def issue(db, ledger_id):
    code = secrets.token_urlsafe(24)
    expires = now() + timedelta(days=7)
    db.add(Invite(digest=digest(code), ledger_id=ledger_id, expires=expires))
    return dict(invite=code, expires=expires)


def consume(db, code):
    invite = db.scalar(select(Invite).where(Invite.digest == digest(code)).with_for_update())
    if not invite or utc(invite.expires) <= now():
        fail(422, "邀请码无效或已过期")
    db.delete(invite)
    return invite.ledger_id


def throttle(db, action, username):
    # Commit before password verification so failed attempts also count across workers.
    if db.bind.dialect.name == "postgresql":
        from sqlalchemy.dialects.postgresql import insert
    else:
        from sqlalchemy.dialects.sqlite import insert
    stamp = now()
    minute = stamp.replace(second=0, microsecond=0)
    key = digest(f"{action}:{minute.isoformat()}:{username}")
    with write(db):
        stmt = insert(AuthWindow).values(key=key, attempts=1, expires=minute + timedelta(minutes=1))
        count = db.scalar(stmt.on_conflict_do_update(
            index_elements=[AuthWindow.key], set_={"attempts": AuthWindow.attempts + 1}
        ).returning(AuthWindow.attempts))
    if count > 10:
        fail(429, "请求过于频繁，请一分钟后重试")


@router.post("/auth/logout", status_code=204)
def logout(token: HTTPAuthorizationCredentials = Depends(bearer), uid=UID, db=DB):
    with write(db):
        db.execute(delete(Login).where(Login.digest == digest(token.credentials), Login.user_id == uid))
    return Response(status_code=204)


@router.post("/auth/register", status_code=201)
def register(data: Register, db=DB):
    throttle(db, "register", data.username)
    salt = secrets.token_hex(16)
    stored = salt + ":" + password_hash(data.password, salt)
    with write(db):
        if db.scalar(select(User.id).where(User.username == data.username)):
            fail(409, "用户名已存在")
        ledger_id = consume(db, data.invite)
        user = User(username=data.username, password=stored)
        db.add(user)
        db.flush()
        db.add(Ledger(owner_id=user.id, name="我的账本"))
        if ledger_id is not None:
            db.add(Grant(ledger_id=ledger_id, user_id=user.id))
        return session_token(db, user)


@router.post("/auth/login")
def login(data: Credentials, db=DB):
    throttle(db, "login", data.username)
    user = db.scalar(select(User).where(User.username == data.username))
    salt, expected = user.password.split(":") if user else ("00" * 16, "0" * 128)
    if not hmac.compare_digest(password_hash(data.password, salt), expected):
        fail(401, "用户名或密码错误")
    with write(db):
        return session_token(db, user)


@router.get("/ledgers")
def ledgers(uid=UID, db=DB):
    rows = accessible(db, uid)
    return [dict(id=row.id, name=row.name, owner_id=row.owner_id,
                 role="owner" if row.owner_id == uid else "viewer") for row in rows]


def accessible(db, uid):
    granted = select(Grant.ledger_id).where(Grant.user_id == uid)
    return db.scalars(select(Ledger).where(or_(Ledger.owner_id == uid, Ledger.id.in_(granted)))
                      .order_by(Ledger.id)).all()


@router.post("/ledgers", status_code=201)
def create_ledger(data: NameInput, uid=UID, db=DB):
    with write(db):
        row = Ledger(owner_id=uid, name=data.name)
        db.add(row)
        db.flush()
        return dict(**model_data(row), role="owner")


@router.get("/ledgers/{ledger_id}/grants")
def grants(ledger_id: int, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid, owner=True)
    return [dict(user_id=user.id, username=user.username, role="viewer")
            for user in db.scalars(select(User).join(Grant).where(Grant.ledger_id == ledger_id))]


@router.post("/ledgers/{ledger_id}/invites", status_code=201)
def invite(ledger_id: int, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        return response(issue(db, ledger_id))


@router.post("/auth/redeem")
def redeem(data: InviteCode, uid=UID, db=DB):
    with write(db):
        ledger_id = consume(db, data.invite)
        if ledger_id is None:
            fail(422, "邀请码只用于注册")
        ledger = db.scalar(select(Ledger).where(Ledger.id == ledger_id).with_for_update())
        if ledger.owner_id == uid:
            fail(422, "不能兑换自己账本的邀请码")
        role = "viewer"
        if db.get(Grant, (ledger_id, uid)) is None:
            db.add(Grant(ledger_id=ledger_id, user_id=uid))
        return dict(ledger_id=ledger_id, role=role)


@router.delete("/ledgers/{ledger_id}/grants/{user_id}", status_code=204)
def revoke(ledger_id: int, user_id: int, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = db.get(Grant, (ledger_id, user_id))
        if row:
            db.delete(row)
    return Response(status_code=204)


@router.get("/ledgers/{ledger_id}/accounts")
def accounts(ledger_id: int, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid)
    return [model_data(row) for row in db.scalars(select(Account).where(Account.ledger_id == ledger_id)
                                                  .order_by(Account.id))]


@router.post("/ledgers/{ledger_id}/accounts", status_code=201)
def create_account(ledger_id: int, data: AccountInput, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = Account(ledger_id=ledger_id, **data.model_dump())
        db.add(row)
        db.flush()
        return model_data(row)


@router.get("/fx")
def reference_fx(currency: str, day: date, uid=UID, db=DB):
    if currency not in {"USD", "HKD", "CNY"} or day > today():
        fail(422, "请检查币种和业务日期")
    return response(fx(db, currency, day, live=day == today()))


@router.get("/products")
def products(uid=UID, db=DB):
    return [model_data(row) for row in db.scalars(select(Product).order_by(Product.id))]


@router.post("/ledgers/{ledger_id}/products", status_code=201)
def create_product(ledger_id: int, data: ProductInput, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = db.scalar(select(Product).where(Product.market == data.market, Product.code == data.code))
        if row:
            if (row.kind, row.currency) != (data.kind, data.currency):
                fail(409, "标的类别或币种与已有记录不同")
        else:
            row = Product(**data.model_dump())
            db.add(row)
            db.flush()
        return model_data(row)


def account_in(db, ledger_id, account_id):
    row = db.get(Account, account_id)
    if not row or row.ledger_id != ledger_id:
        fail(404, "该账本下没有此投资账户")
    return row


def lookup_trade(db, ledger_id, trade_id):
    row = db.get(Trade, trade_id)
    if not row:
        fail(404, "交易不存在")
    account_in(db, ledger_id, row.account_id)
    return row


def trade_values(db, ledger_id, data):
    account_in(db, ledger_id, data.account_id)
    product = db.get(Product, data.product_id)
    if product is None:
        fail(404, "标的不存在")
    try:
        return validated_trade(data, product)
    except ValueError as exc:
        fail(422, str(exc))


def rebuild_positions(db, affected):
    db.flush()
    try:
        for (account_id, product_id), day in affected.items():
            rebuild(db, account_id, product_id, day)
    except ValueError as exc:
        fail(422, str(exc))


def trade_detail(db, row):
    product = db.get(Product, row.product_id)
    _, rows = replay(db, product, trades_for(db, row.account_id, row.product_id), row.date)
    return response(model_data(row) | next(item for item in rows if item["id"] == row.id))


@router.post("/ledgers/{ledger_id}/trades", status_code=201)
def create_trade(ledger_id: int, data: TradeInput, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = Trade(**trade_values(db, ledger_id, data))
        db.add(row)
        rebuild_positions(db, {(row.account_id, row.product_id): row.date})
        return trade_detail(db, row)


@router.put("/ledgers/{ledger_id}/trades/{trade_id}")
def correct_trade(ledger_id: int, trade_id: int, data: TradeInput, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = lookup_trade(db, ledger_id, trade_id)
        affected = {(row.account_id, row.product_id): row.date}
        for key, value in trade_values(db, ledger_id, data).items():
            setattr(row, key, value)
        row.recorded_at = now()
        key = row.account_id, row.product_id
        affected[key] = min(affected.get(key, row.date), row.date)
        rebuild_positions(db, affected)
        return trade_detail(db, row)


@router.delete("/ledgers/{ledger_id}/trades/{trade_id}", status_code=204)
def delete_trade(ledger_id: int, trade_id: int, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = lookup_trade(db, ledger_id, trade_id)
        db.delete(row)
        rebuild_positions(db, {(row.account_id, row.product_id): row.date})
    return Response(status_code=204)


def trade_rows(db, ledger_id, account_id=None, start=None, end=None, kind=None, product_id=None):
    if start and end and start > end:
        fail(422, "起始日期晚于结束日期")
    if account_id is not None:
        account_in(db, ledger_id, account_id)
    query = select(Trade).join(Account).where(Account.ledger_id == ledger_id)
    for value, condition in ((account_id, Trade.account_id == account_id),
                             (product_id, Trade.product_id == product_id),
                             (start, Trade.date >= start if start else None),
                             (end, Trade.date <= end if end else None), (kind, Trade.kind == kind)):
        if value is not None:
            query = query.where(condition)
    computed = {}
    result = []
    for row in db.scalars(query.order_by(Trade.date.desc(), Trade.id.desc())):
        key = row.account_id, row.product_id
        if key not in computed:
            _, entries = replay(db, db.get(Product, row.product_id), trades_for(db, *key), today())
            computed[key] = {entry["id"]: entry for entry in entries}
        result.append(model_data(row) | computed[key][row.id])
    return response(result)


@router.get("/ledgers/{ledger_id}/trades")
def list_trades(ledger_id: int, account_id: int | None = None, start: date | None = None,
                end: date | None = None, kind: str | None = None,
                product_id: int | None = None, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid)
    return trade_rows(db, ledger_id, account_id, start, end, kind, product_id)


@router.get("/ledgers/{ledger_id}/portfolio")
def holdings(ledger_id: int, account_id: int | None = None, product_id: int | None = None, uid=UID, db=DB):
    ledger = ledger_access(db, ledger_id, uid)
    if account_id is not None:
        account_in(db, ledger_id, account_id)
    return response(portfolio(db, [ledger_id], account_id, product_id) |
                    {"role": "owner" if ledger.owner_id == uid else "viewer"})


@router.get("/family/portfolio")
def family(uid=UID, db=DB):
    return response(portfolio(db, [row.id for row in accessible(db, uid)]) | {"role": "viewer"})


@router.get("/ledgers/{ledger_id}/snapshots")
def snapshots(ledger_id: int, date: date, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid)
    return [response(model_data(row)) for row in db.scalars(
        select(Snapshot).join(Account).where(Account.ledger_id == ledger_id, Snapshot.date == date)
        .order_by(Snapshot.account_id, Snapshot.product_id))]


TRADE_COLUMNS = ("id", "date", "account_id", "product_id", "kind", "currency", "quantity", "price",
                 "amount", "fee", "ratio", "balance", "income", "income_mode", "fx_rate", "cash", "cash_cny",
                 "realized", "realized_cny", "note")
POSITION_COLUMNS = ("account_id", "account_name", "product_id", "code", "currency", "quantity",
                    "cost", "cost_cny", "market_value", "market_value_cny", "realized", "realized_cny",
                    "unrealized", "unrealized_cny", "dividends", "dividends_cny", "total_pnl", "total_pnl_cny")


def attachment(filename, label):
    return {"Content-Disposition": f"""attachment; filename="{filename}"; filename*=UTF-8''{quote(label)}"""}


def spreadsheet_text(value):
    if isinstance(value, str) and value.lstrip().lstrip("\ufeff").lstrip().startswith(("=", "+", "-", "@", "＝", "＋", "－", "＠")):
        from decimal import Decimal, InvalidOperation
        try:
            if Decimal(value).is_finite():
                return value
        except InvalidOperation:
            pass
        return "'" + value
    return value


@router.get("/ledgers/{ledger_id}/export/{format}")
def export(ledger_id: int, format: str, account_id: int | None = None, start: date | None = None,
           end: date | None = None, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid, owner=True)
    trades = trade_rows(db, ledger_id, account_id, start, end)
    if format == "csv":
        output = io.StringIO(newline="")
        writer = csv.writer(output)
        writer.writerow(TRADE_COLUMNS)
        writer.writerows([spreadsheet_text(row[key]) for key in TRADE_COLUMNS] for row in trades)
        return Response(output.getvalue().encode("utf-8-sig"), media_type="text/csv",
                        headers=attachment("trades.csv", "交易.csv"))
    if format != "xlsx":
        fail(404, "支持 csv 和 xlsx")
    report = response(portfolio(db, [ledger_id], account_id))
    book = Workbook()
    sheet = book.active
    sheet.title = "持仓"
    sheet.append(POSITION_COLUMNS)
    for product in report["positions"]:
        for account in product["accounts"]:
            row = product | account
            sheet.append([spreadsheet_text(row[key]) for key in POSITION_COLUMNS])
    sheet = book.create_sheet("交易")
    sheet.append(TRADE_COLUMNS)
    for row in trades:
        sheet.append([spreadsheet_text(row[key]) for key in TRADE_COLUMNS])
    output = io.BytesIO()
    book.save(output)
    return Response(output.getvalue(), media_type="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    headers=attachment("ledger.xlsx", "维序 Vestio.xlsx"))


def owner_ledger(ledger_id: str, uid=UID, db=DB):
    if ledger_id in {"family", "0", "-1"}:
        fail(403, "家庭总览仅支持只读访问")
    if not ledger_id.isascii() or not ledger_id.isdigit() or len(ledger_id) > 18:
        fail(404, "账本不存在")
    ledger_id = int(ledger_id)
    ledger_access(db, ledger_id, uid, owner=True)
    return ledger_id


@router.post("/family/valuations")
@router.get("/family/valuations/{job_id}")
def family_valuation(job_id: int | None = None, uid=UID):
    fail(403, "家庭总览仅支持只读访问")


@router.post("/ledgers/{ledger_id}/valuations", status_code=202)
def request_valuation(ledger_id: str, request: Request, uid=UID, db=DB):
    with write(db):
        ledger_id = owner_ledger(ledger_id, uid, db)
        stamp = now()
        jobs = select(ValuationJob).where(ValuationJob.ledger_id == ledger_id)
        active = db.scalar(jobs.where(ValuationJob.status.in_(("queued", "running"))).with_for_update())
        if active:
            if active.created_at > stamp - timedelta(minutes=5):
                return response(model_data(active))
            active.status, active.finished_at, active.message = "failed", stamp, "任务超时，请重新估值"
        cooldown = int(os.getenv("MANUAL_VALUATION_COOLDOWN_SECONDS", "30"))
        if cooldown > 0:
            last = db.scalar(jobs.where(ValuationJob.status == "completed")
                             .order_by(ValuationJob.finished_at.desc()).limit(1))
            if last:
                wait = math.ceil(cooldown - (stamp - last.finished_at).total_seconds())
                if wait > 0:
                    fail(429, f"估值过于频繁，请 {wait} 秒后重试")
        job = ValuationJob(ledger_id=ledger_id, requested_by=uid)
        db.add(job)
        db.flush()
        result = response(model_data(job))
    default_mode = "inline" if db.bind.dialect.name == "sqlite" else "worker"
    if os.getenv("MANUAL_VALUATION_MODE", default_mode) == "inline":
        from .worker import run_job
        state = request.app.state
        Thread(target=run_job, args=(state.sessions, job.id, getattr(state, "valuation_runner", None)),
               daemon=True).start()
    return result


@router.get("/ledgers/{ledger_id}/valuations/{job_id}")
def valuation_status(ledger_id: str, job_id: int, uid=UID, db=DB):
    ledger_id = owner_ledger(ledger_id, uid, db)
    job = db.get(ValuationJob, job_id)
    if not job or job.ledger_id != ledger_id:
        fail(404, "估值任务不存在")
    return response(model_data(job))


@router.get("/ledgers/{ledger_id}/import/template")
def import_template(ledger=Depends(owner_ledger), db=DB):
    return Response(template(db, ledger),
                    media_type="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    headers=attachment("vestio-import.xlsx", "维序Vestio_批量导入模板.xlsx"))


@router.post("/ledgers/{ledger_id}/import/preview")
def import_preview(file: UploadFile, skip_duplicates: bool = Form(False), ledger=Depends(owner_ledger), db=DB):
    return ImportPlan(db, ledger, read_upload(file), skip_duplicates).preview()


@router.post("/ledgers/{ledger_id}/import/commit")
def import_commit(file: UploadFile, skip_duplicates: bool = Form(False), ledger=Depends(owner_ledger), uid=UID, db=DB):
    source = read_upload(file)
    with write(db):
        ledger_access(db, ledger, uid, owner=True)
        plan = ImportPlan(db, ledger, source, skip_duplicates)
        preview = plan.preview()
        if not preview["can_commit"]:
            fail(422, preview)
        rebuild_positions(db, plan.persist(db))
        return plan.result()


@router.get("/family/import/template")
@router.post("/family/import/preview")
@router.post("/family/import/commit")
def family_import(uid=UID):
    fail(403, "家庭总览不支持导入")


def create_app(url=None):
    engine, sessions = database(url)
    if engine.dialect.name == "sqlite" or os.getenv("LEDGER_AUTO_CREATE") == "1":
        initialize(engine)
    app = FastAPI(title="维序 Vestio", version="1")
    app.state.engine, app.state.sessions = engine, sessions
    origins = [s.strip() for s in os.getenv("CORS_ORIGINS", "").split(",") if s.strip()]
    if "*" in origins:
        raise ValueError("CORS_ORIGINS 请填写明确来源")
    if origins:
        app.add_middleware(CORSMiddleware, allow_origins=origins,
                           allow_methods=["GET", "POST", "PUT", "DELETE"],
                           allow_headers=["Authorization", "Content-Type"],
                           expose_headers=["Content-Disposition"])

    @app.middleware("http")
    async def headers(request, call_next):
        result = await call_next(request)
        result.headers["Cache-Control"] = "no-store"
        result.headers["X-Content-Type-Options"] = "nosniff"
        result.headers["X-Frame-Options"] = "DENY"
        result.headers["Referrer-Policy"] = "no-referrer"
        return result

    @app.get("/api/v1/health")
    def health(db=DB):
        try:
            db.execute(select(AuthWindow.key).limit(1))
        except SQLAlchemyError:
            fail(503, "数据库不可用或尚未初始化")
        return {"status": "ok"}

    @app.exception_handler(RequestValidationError)
    async def validation_error(request, exc):
        # Never echo credentials, invite codes or the raw input in a validation error.
        issues = [{"loc": e["loc"], "msg": e["msg"] if e["type"] == "value_error" else "字段缺失、格式或长度不正确"}
                  for e in exc.errors()]
        return JSONResponse({"detail": issues}, status_code=422)

    app.include_router(router)

    @app.exception_handler(IntegrityError)
    async def constraint_error(request, exc):
        return JSONResponse({"detail": "记录冲突，请刷新后重试"}, status_code=409)

    return app



