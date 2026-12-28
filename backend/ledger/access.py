"""Request transactions, sessions and authorization shared by HTTP endpoints."""
import hashlib
import secrets
from datetime import timedelta

from fastapi import Depends, HTTPException, Request
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import delete, func, or_, select, text, update

from .calc import wire
from .db import Account, Audit, AuthWindow, Grant, Invite, Ledger, Login, McpToken, now, utc, write


bearer = HTTPBearer(auto_error=False)


def read_snapshot(db):
    # Start before authenticate() so grants, trades and cash share one snapshot.
    # SQLite's legacy driver does not start a transaction on SELECT.
    db.info["read_snapshot"] = True
    if db.bind.dialect.name == "sqlite":
        db.execute(text("BEGIN"))
    elif db.bind.dialect.name == "postgresql":
        db.execute(text("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY"))


def db_session(request: Request):
    with request.app.state.sessions() as db:
        if request.method == "GET":
            read_snapshot(db)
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
    lock = owner and not db.info.get("read_snapshot")
    ledger = db.scalar(query.with_for_update() if lock else query)
    if ledger is None or ledger.archived:
        fail(404, "账本不存在")
    if ledger.owner_id != uid and (owner or db.get(Grant, (ledger_id, uid)) is None):
        fail(403, "没有账本操作权限")
    return ledger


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


def replace_password(db, user, new_password, action):
    salt = secrets.token_hex(16)
    user.password = salt + ":" + password_hash(new_password, salt)
    db.execute(delete(Login).where(Login.user_id == user.id))
    db.execute(update(McpToken).where(McpToken.user_id == user.id, McpToken.revoked_at.is_(None))
               .values(revoked_at=now()))
    audit(db, user.id, action)


def accessible(db, uid):
    granted = select(Grant.ledger_id).where(Grant.user_id == uid)
    return db.scalars(select(Ledger).where(Ledger.archived == 0, or_(Ledger.owner_id == uid, Ledger.id.in_(granted)))
                      .order_by(Ledger.id)).all()


def account_in(db, ledger_id, account_id):
    row = db.get(Account, account_id)
    if not row or row.ledger_id != ledger_id:
        fail(404, "该账本下没有此投资账户")
    return row


def owner_ledger(ledger_id: str, uid=UID, db=DB):
    if ledger_id in {"family", "0", "-1"}:
        fail(403, "家庭总览仅支持只读访问")
    if not ledger_id.isascii() or not ledger_id.isdigit() or len(ledger_id) > 18:
        fail(404, "账本不存在")
    ledger_id = int(ledger_id)
    ledger_access(db, ledger_id, uid, owner=True)
    return ledger_id


LEDGER_CHANGES = (
    "account.create", "account.edit", "account.manage", "ledger.manage", "movement.create",
    "movement.delete", "trade.create", "trade.edit", "trade.delete", "import.commit", "product.create",
)


def ledger_versions(db, ids):
    # Independent ledgers can commit out of audit ID order. Keep one revision per ledger.
    rows = db.execute(select(Audit.ledger_id, func.max(Audit.id)).where(
        Audit.ledger_id.in_(ids), Audit.action.in_(LEDGER_CHANGES)).group_by(Audit.ledger_id))
    versions = dict(rows.all())
    return [versions.get(key, 0) for key in ids]


def last_change(db, ledger):
    return ledger_versions(db, [ledger])[0]
