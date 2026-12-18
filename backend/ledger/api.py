import csv
import hashlib
import hmac
import io
import json
import math
import os
import secrets
import re
from pathlib import Path
from datetime import date, timedelta
from threading import Thread
from urllib.parse import quote
from uuid import UUID

from fastapi import APIRouter, Depends, FastAPI, Form, HTTPException, Request, Response, UploadFile
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from openpyxl import Workbook
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse, FileResponse
from sqlalchemy import func, delete, or_, select
from sqlalchemy.exc import IntegrityError, SQLAlchemyError

from .imports import ImportPlan
from .workbook import read_upload, template
from .calc import fx, portfolio, rebuild, replay, today, trades_for, wire
from .db import Audit, Heartbeat, Receipt, Account, AuthWindow, initialize, Grant, Invite, Ledger, Login, Product, Snapshot, Trade, User, ValuationJob, database, now, utc, write
from .schema import PasswordChange, AccountInput, Credentials, InviteCode, NameInput, ProductInput, Register, TradeInput, validated_trade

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


VERSION = re.compile(r"v[0-9]+\.[0-9]+\.[0-9]+")


def apk_path(root, item):
    if not isinstance(item, dict):
        return None
    name = item.get("apk_filename")
    sha = item.get("apk_sha256")
    if not (item.get("apk_available") and isinstance(name, str) and isinstance(sha, str)
            and re.fullmatch(r"[A-Za-z0-9_-][A-Za-z0-9._-]*\.apk", name)
            and ".." not in name and re.fullmatch(r"[0-9a-fA-F]{64}", sha)):
        return None
    path = root / name
    return path if not path.is_symlink() and path.is_file() and path.resolve().parent == root else None


def valid_release_item(item):
    if not isinstance(item, dict) or not isinstance(item.get("version"), str):
        return False
    match = re.fullmatch(r"v([0-9]{1,6})\.([0-9]{1,2})\.([0-9]{1,2})", item["version"])
    if not match:
        return False
    major, minor, patch = map(int, match.groups())
    code = item.get("version_code")
    minimum = item.get("min_supported_version_code")
    return (type(code) is int and code == major * 10000 + minor * 100 + patch <= 2100000000
            and (minimum is None or type(minimum) is int and 0 <= minimum <= code))


def release_manifest():
    root = Path(os.getenv("RELEASES_DIR", "/releases")).resolve()
    try:
        data = json.loads((root / "manifest.json").read_text(encoding="utf8"))
        if not isinstance(data, dict):
            data = {}
    except (FileNotFoundError, json.JSONDecodeError, OSError, UnicodeDecodeError):
        data = {}
    latest = data.get("latest") if valid_release_item(data.get("latest")) else None
    raw_history = data.get("history") if isinstance(data.get("history"), list) else []
    history = sorted(
        [item for item in raw_history if valid_release_item(item)],
        key=lambda x: x["version_code"],
        reverse=True,
    )
    for item in history + ([latest] if latest else []):
        item["apk_available"] = apk_path(root, item) is not None
        if not isinstance(item.get("notes"), str):
            item["notes"] = ""
        if not isinstance(item.get("released_at"), str):
            item["released_at"] = ""
    return root, latest, history


@router.get("/app/releases")
def app_releases(uid=UID):
    _, latest, history = release_manifest()
    return {"server_version": os.getenv("APP_VERSION") or (latest or {}).get("version", "dev"),
            "latest": latest, "history": history}


@router.get("/app/releases/{version}/apk")
def download_apk(version: str, uid=UID):
    if version != "latest" and not VERSION.fullmatch(version):
        fail(404, "版本不存在")
    root, latest, history = release_manifest()
    item = latest if version == "latest" else next((x for x in history if x.get("version") == version), None)
    path = apk_path(root, item) if item else None
    if not path:
        fail(404, "安装包不存在或已清理")
    return FileResponse(path, filename=path.name, media_type="application/vnd.android.package-archive",
                        headers={"X-Content-SHA256": item["apk_sha256"], "Cache-Control": "no-store"})


def audit(db, uid, action, ledger_id=None, **details):
    db.add(Audit(user_id=uid, action=action, ledger_id=ledger_id, details=wire(details)))


def session_token(db, user, request):
    token = secrets.token_urlsafe(32)
    device = request.headers.get("user-agent", "")[:240].replace(chr(0), "")
    audit(db, user.id, "login")
    db.add(Login(device=device, digest=digest(token), user_id=user.id, expires=now() + timedelta(days=30)))
    return dict(access_token=token, token_type="bearer", user_id=user.id, username=user.username)


def ledger_access(db, ledger_id, uid, *, owner=False):
    query = select(Ledger).where(Ledger.id == ledger_id)
    ledger = db.scalar(query.with_for_update() if owner else query)
    if ledger is None or ledger.archived:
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
    lid = db.scalar(select(Invite.ledger_id).where(Invite.digest == digest(code)))
    if lid:
        db.scalar(select(Ledger.id).where(Ledger.id == lid).with_for_update())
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
        audit(db, uid, "logout")
        db.execute(delete(Login).where(Login.digest == digest(token.credentials), Login.user_id == uid))
    return Response(status_code=204)


@router.post("/auth/register", status_code=201)
def register(data: Register, request: Request, db=DB):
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
            audit(db, user.id, "grant.accept", ledger_id)
        return session_token(db, user, request)


@router.post("/auth/login")
def login(data: Credentials, request: Request, db=DB):
    throttle(db, "login", data.username)
    candidate = db.scalar(select(User.password).where(User.username == data.username))
    salt, expected = candidate.split(":") if candidate else ("00" * 16, "0" * 128)
    if not hmac.compare_digest(password_hash(data.password, salt), expected):
        fail(401, "用户名或密码错误")
    with write(db):
        user = db.scalar(select(User).where(User.username == data.username).with_for_update())
        if not user or user.password != candidate:
            fail(401, "密码已更新，请重新登录")
        return session_token(db, user, request)


def replace_password(db, user, new_password, action):
    salt = secrets.token_hex(16)
    user.password = salt + ":" + password_hash(new_password, salt)
    db.execute(delete(Login).where(Login.user_id == user.id))
    audit(db, user.id, action)


@router.post("/auth/password", status_code=204)
def change_password(data: PasswordChange, uid=UID, db=DB):
    throttle(db, "password", uid)
    with write(db):
        user = db.scalar(select(User).where(User.id == uid).with_for_update())
        salt, expected = user.password.split(":")
        if not hmac.compare_digest(password_hash(data.current_password, salt), expected):
            fail(403, "当前密码不正确")
        if data.new_password == data.current_password:
            fail(422, "新密码不能与当前密码相同")
        replace_password(db, user, data.new_password, "password.change")
    return Response(status_code=204)


@router.get("/auth/sessions")
def sessions(token: HTTPAuthorizationCredentials = Depends(bearer), uid=UID, db=DB):
    return [dict(id=digest(row.digest), current=row.digest == digest(token.credentials),
                 device=row.device or "旧版客户端", expires=row.expires,
                 created_at=row.expires - timedelta(days=30))
            for row in db.scalars(select(Login).where(Login.user_id == uid, Login.expires > now())
                                  .order_by(Login.expires.desc()))]


@router.delete("/auth/sessions", status_code=204)
def logout_all(uid=UID, db=DB):
    with write(db):
        db.scalar(select(User.id).where(User.id == uid).with_for_update())
        db.execute(delete(Login).where(Login.user_id == uid))
        audit(db, uid, "logout.all")
    return Response(status_code=204)


@router.delete("/auth/sessions/{session_id}", status_code=204)
def end_session(session_id: str, uid=UID, db=DB):
    with write(db):
        for row in db.scalars(select(Login).where(Login.user_id == uid)):
            if digest(row.digest) == session_id:
                db.delete(row)
                audit(db, uid, "logout.device")
                break
    return Response(status_code=204)


def events(db, condition):
    return [response(model_data(row)) for row in db.scalars(
        select(Audit).where(condition).order_by(Audit.id.desc()).limit(100))]


@router.get("/auth/events")
def personal_events(uid=UID, db=DB):
    return events(db, (Audit.user_id == uid) & Audit.ledger_id.is_(None))


@router.get("/ledgers/{ledger_id}/events")
def ledger_events(ledger_id: int, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid, owner=True)
    return events(db, Audit.ledger_id == ledger_id)


@router.get("/ledgers/{ledger_id}/invites")
def list_invites(ledger_id: int, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid, owner=True)
    return [dict(id=digest(row.digest), expires=row.expires) for row in db.scalars(
        select(Invite).where(Invite.ledger_id == ledger_id, Invite.expires > now()).order_by(Invite.expires))]


@router.delete("/ledgers/{ledger_id}/invites/{invite_id}", status_code=204)
def cancel_invite(ledger_id: int, invite_id: str, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        for row in db.scalars(select(Invite).where(Invite.ledger_id == ledger_id)):
            if digest(row.digest) == invite_id:
                removed = db.execute(delete(Invite).where(Invite.digest == row.digest))
                if removed.rowcount:
                    audit(db, uid, "invite.cancel", ledger_id)
                    return Response(status_code=204)
        fail(409, "邀请已使用或已撤销，请核对共享成员")


@router.get("/status")
def service_status(uid=UID, db=DB):
    from .migrations import CURRENT
    rows = {h.service: h.completed_at for h in db.scalars(select(Heartbeat))}
    limits = {"market": max(180, int(os.getenv("MARKET_INTERVAL_SECONDS", "900")) * 2 + 120),
              "backup": 93600, "offsite": 93600, "drill": 93600}
    return dict(schema_version=CURRENT, services={
        key: dict(last_success=rows.get(key), ok=bool(key in rows and
                  rows[key] >= now() - timedelta(seconds=seconds))) for key, seconds in limits.items()})


@router.get("/ledgers")
def ledgers(uid=UID, db=DB):
    rows = accessible(db, uid)
    return [dict(id=row.id, name=row.name, owner_id=row.owner_id,
                 role="owner" if row.owner_id == uid else "viewer") for row in rows]


def accessible(db, uid):
    granted = select(Grant.ledger_id).where(Grant.user_id == uid)
    return db.scalars(select(Ledger).where(Ledger.archived == 0, or_(Ledger.owner_id == uid, Ledger.id.in_(granted)))
                      .order_by(Ledger.id)).all()


@router.post("/ledgers", status_code=201)
def create_ledger(data: NameInput, uid=UID, db=DB):
    with write(db):
        row = Ledger(owner_id=uid, name=data.name)
        db.add(row)
        db.flush()
        audit(db, uid, "ledger.create", row.id)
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
        audit(db, uid, "invite.create", ledger_id)
        return response(issue(db, ledger_id))


@router.post("/auth/redeem")
def redeem(data: InviteCode, uid=UID, db=DB):
    with write(db):
        invitation = db.get(Invite, digest(data.invite))
        if not invitation or invitation.expires <= now():
            fail(422, "邀请码无效或已过期")
        ledger_id = invitation.ledger_id
        if ledger_id is None:
            fail(422, "邀请码只用于注册")
        ledger = db.scalar(select(Ledger).where(Ledger.id == ledger_id).with_for_update())
        consume(db, data.invite)
        if ledger.owner_id == uid:
            fail(422, "不能兑换自己账本的邀请码")
        role = "viewer"
        if db.get(Grant, (ledger_id, uid)) is None:
            db.add(Grant(ledger_id=ledger_id, user_id=uid))
            audit(db, uid, "grant.accept", ledger_id)
        return dict(ledger_id=ledger_id, role=role)


@router.delete("/ledgers/{ledger_id}/grants/{user_id}", status_code=204)
def revoke(ledger_id: int, user_id: int, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = db.get(Grant, (ledger_id, user_id))
        if row:
            audit(db, uid, "grant.revoke", ledger_id, viewer=user_id)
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
        unique_account(db, ledger_id, data)
        row = Account(ledger_id=ledger_id, **data.model_dump())
        db.add(row)
        db.flush()
        audit(db, uid, "account.create", ledger_id, account=row.id)
        return model_data(row)


def unique_account(db, ledger_id, data, exclude=None):
    conflict = db.scalar(select(Account.id).where(Account.ledger_id == ledger_id,
        Account.platform == data.platform, Account.name == data.name, Account.id != exclude))
    if conflict:
        fail(409, "该平台下已有同名账户，请更换账户名称")


@router.put("/ledgers/{ledger_id}/accounts/{account_id}")
def edit_account(ledger_id: int, account_id: int, data: AccountInput, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = account_in(db, ledger_id, account_id)
        unique_account(db, ledger_id, data, account_id)
        audit(db, uid, "account.edit", ledger_id, account=account_id)
        row.platform, row.name = data.platform, data.name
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
            audit(db, uid, "product.create", ledger_id, code=data.code)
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
    if not row or row.kind in {"transfer_in", "transfer_out"}:
        fail(404, "交易不存在")
    account_in(db, ledger_id, row.account_id)
    return row


def trade_values(db, ledger_id, data):
    if account_in(db, ledger_id, data.account_id).archived:
        fail(409, "请先恢复已归档的账户")
    product = db.get(Product, data.product_id)
    if product is None:
        fail(404, "标的不存在")
    try:
        return validated_trade(data, product)
    except ValueError as exc:
        fail(422, str(exc))


def rebuild_positions(db, affected):
    db.flush()
    from .funds import include_transfers
    try:
        for (account_id, product_id), day in include_transfers(db, affected).items():
            rebuild(db, account_id, product_id, day)
    except ValueError as exc:
        fail(422, str(exc))


def trade_detail(db, row):
    product = db.get(Product, row.product_id)
    _, rows = replay(db, product, trades_for(db, row.account_id, row.product_id), row.date)
    return response(model_data(row) | next(item for item in rows if item["id"] == row.id))


@router.post("/ledgers/{ledger_id}/trades", status_code=201)
def create_trade(ledger_id: int, data: TradeInput, request_id: UUID | None = None, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        if not request_id:
            fail(428, "请更新客户端后重新录入，缺少防重复编号")
        key = "trade:" + str(request_id)
        fingerprint = digest(data.model_dump_json())
        prior = db.get(Receipt, (ledger_id, key))
        if prior:
            if prior.fingerprint != fingerprint:
                fail(409, "该笔交易已入账，内容与本次不同，请刷新后核对")
            return prior.result
        row = Trade(**trade_values(db, ledger_id, data))
        db.add(row)
        rebuild_positions(db, {(row.account_id, row.product_id): row.date})
        result = trade_detail(db, row)
        db.add(Receipt(ledger_id=ledger_id, key=key, fingerprint=fingerprint, result=result))
        audit(db, uid, "trade.create", ledger_id, trade=row.id)
        return result


def verify_revision(row, revision):
    if revision is None:
        fail(428, "缺少交易版本，请更新客户端并刷新流水")
    if revision != row.recorded_at.isoformat():
        fail(409, "交易已在其他设备修改，请刷新流水后重新核对")


@router.put("/ledgers/{ledger_id}/trades/{trade_id}")
def correct_trade(ledger_id: int, trade_id: int, data: TradeInput, revision: str | None = None, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = lookup_trade(db, ledger_id, trade_id)
        if account_in(db, ledger_id, row.account_id).archived:
            fail(409, "投资账户已归档，请先恢复后再操作")
        verify_revision(row, revision)
        audit(db, uid, "trade.edit", ledger_id, trade=row.id, previous=row.recorded_at)
        affected = {(row.account_id, row.product_id): row.date}
        for key, value in trade_values(db, ledger_id, data).items():
            setattr(row, key, value)
        row.recorded_at = max(now(), row.recorded_at + timedelta(microseconds=1))
        key = row.account_id, row.product_id
        affected[key] = min(affected.get(key, row.date), row.date)
        rebuild_positions(db, affected)
        return trade_detail(db, row)


@router.delete("/ledgers/{ledger_id}/trades/{trade_id}", status_code=204)
def delete_trade(ledger_id: int, trade_id: int, revision: str | None = None, uid=UID, db=DB):
    with write(db):
        ledger_access(db, ledger_id, uid, owner=True)
        row = lookup_trade(db, ledger_id, trade_id)
        if account_in(db, ledger_id, row.account_id).archived:
            fail(409, "投资账户已归档，请先恢复后再操作")
        verify_revision(row, revision)
        audit(db, uid, "trade.delete", ledger_id, trade=row.id, previous=row.recorded_at)
        db.delete(row)
        rebuild_positions(db, {(row.account_id, row.product_id): row.date})
    return Response(status_code=204)


def trade_rows(db, ledger_id, account_id=None, start=None, end=None, kind=None, product_id=None):
    if start and end and start > end:
        fail(422, "起始日期晚于结束日期")
    if account_id is not None:
        account_in(db, ledger_id, account_id)
    query = select(Trade).join(Account).where(Account.ledger_id == ledger_id,
        Trade.kind.not_in(("transfer_out", "transfer_in")))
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


def chart_response(db, ids, product_id, account_id):
    from .product_chart import product_chart
    product = db.get(Product, product_id)
    if product is None:
        fail(404, "标的不存在")
    if product.kind == "money":
        fail(422, "货币基金无净值走势，不支持走势图")
    return response(product_chart(db, ids, product, account_id))


@router.get("/ledgers/{ledger_id}/products/{product_id}/chart")
def ledger_chart(ledger_id: int, product_id: int, account_id: int | None = None, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid)
    if account_id is not None:
        account_in(db, ledger_id, account_id)
    return chart_response(db, [ledger_id], product_id, account_id)


@router.get("/family/products/{product_id}/chart")
def family_chart(product_id: int, account_id: int | None = None, uid=UID, db=DB):
    ids = list(dict.fromkeys(row.id for row in accessible(db, uid)))
    if account_id is not None:
        account = db.get(Account, account_id)
        if account is None or account.ledger_id not in ids:
            fail(404, "没有可访问的投资账户")
    return chart_response(db, ids, product_id, account_id)


def analysis_response(db, ids, benchmark):
    from .analysis import analysis
    if not 0 <= benchmark <= 100:
        fail(422, "年化基准应在 0 至 100 之间")
    return response(analysis(db, ids, benchmark))


@router.get("/ledgers/{ledger_id}/analysis")
def ledger_analysis(ledger_id: int, benchmark: int = 3, uid=UID, db=DB):
    ledger_access(db, ledger_id, uid)
    return analysis_response(db, [ledger_id], benchmark)


@router.get("/family/analysis")
def family_analysis(benchmark: int = 3, uid=UID, db=DB):
    return analysis_response(db, [row.id for row in accessible(db, uid)], benchmark)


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
    if format not in {"csv", "xlsx"}:
        fail(404, "支持 csv 和 xlsx")
    trades = trade_rows(db, ledger_id, account_id, start, end)
    audit(db, uid, "export." + format, ledger_id, account=account_id, start=start, end=end, rows=len(trades))
    if format == "csv":
        output = io.StringIO(newline="")
        writer = csv.writer(output)
        writer.writerow(TRADE_COLUMNS)
        writer.writerows([spreadsheet_text(row[key]) for key in TRADE_COLUMNS] for row in trades)
        db.commit()
        return Response(output.getvalue().encode("utf-8-sig"), media_type="text/csv",
                        headers=attachment("trades.csv", "交易.csv"))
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
    db.commit()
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


def last_change(db, ledger):
    return db.scalar(select(func.max(Audit.id)).where(
        Audit.ledger_id == ledger, Audit.action.in_(("account.create", "account.edit", "account.manage", "ledger.manage", "movement.create", "movement.delete", "trade.create",
            "trade.edit", "trade.delete", "import.commit", "product.create")))) or 0


def import_source(file, skip):
    source = read_upload(file)
    file.file.seek(0)
    fingerprint = hashlib.sha256(bytes([skip]) + file.file.read()).hexdigest()
    return source, fingerprint


@router.post("/ledgers/{ledger_id}/import/preview")
def import_preview(file: UploadFile, skip_duplicates: bool = Form(False), ledger=Depends(owner_ledger), db=DB):
    source, fingerprint = import_source(file, skip_duplicates)
    with write(db):
        preview = ImportPlan(db, ledger, source, skip_duplicates).preview()
        if preview["can_commit"]:
            token = secrets.token_hex(24)
            checksum = digest(fingerprint + json.dumps(preview, sort_keys=True))
            db.add(Receipt(ledger_id=ledger, key="import:" + token, fingerprint=checksum,
                           revision=last_change(db, ledger)))
            preview["preview_id"] = token
        return preview


@router.post("/ledgers/{ledger_id}/import/commit")
def import_commit(file: UploadFile, skip_duplicates: bool = Form(False), preview_id: str = Form("", max_length=48),
                  ledger=Depends(owner_ledger), uid=UID, db=DB):
    source, fingerprint = import_source(file, skip_duplicates)
    with write(db):
        receipt = db.get(Receipt, (ledger, "import:" + preview_id))
        if receipt and receipt.result is not None:
            if receipt.fingerprint != fingerprint:
                fail(409, "文件或选项与已提交的批次不同")
            return receipt.result
        plan = ImportPlan(db, ledger, source, skip_duplicates)
        preview = plan.preview()
        if not preview["can_commit"]:
            fail(422, preview)
        if (not receipt or receipt.created_at < now() - timedelta(hours=1)
                or receipt.revision != last_change(db, ledger)
                or receipt.fingerprint != digest(fingerprint + json.dumps(preview, sort_keys=True))):
            fail(409, "预览已过期或账本、文件、选项发生变化，请重新预览确认")
        rebuild_positions(db, plan.persist(db))
        receipt.fingerprint = fingerprint
        receipt.result = plan.result()
        audit(db, uid, "import.commit", ledger, batch=preview_id, **receipt.result)
        return receipt.result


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
            from .migrations import CURRENT
            from .db import SchemaVersion
            if db.scalar(select(func.max(SchemaVersion.version))) != CURRENT:
                fail(503, "数据库版本不匹配，请检查升级状态")
        except SQLAlchemyError:
            fail(503, "数据库不可用或尚未初始化")
        return {"status": "ok"}

    @app.exception_handler(RequestValidationError)
    async def validation_error(request, exc):
        # Never echo credentials, invite codes or the raw input in a validation error.
        issues = [{
            "loc": e["loc"],
            "msg": e["msg"].removeprefix("Value error, ") if e["type"] == "value_error" else "字段缺失、格式或长度不正确",
        } for e in exc.errors()]
        return JSONResponse({"detail": issues}, status_code=422)

    from .funds import funds_router
    app.include_router(funds_router)
    app.include_router(router)

    @app.exception_handler(IntegrityError)
    async def constraint_error(request, exc):
        return JSONResponse({"detail": "记录冲突，请刷新后重试"}, status_code=409)

    return app
