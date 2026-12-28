import os
from contextlib import contextmanager
from datetime import datetime, timezone
from decimal import Decimal

from sqlalchemy import (JSON, Date, DateTime, ForeignKey, Index, Integer, Numeric,
                        String, UniqueConstraint, create_engine, event, func, select, text)
from sqlalchemy.engine import URL
from sqlalchemy.orm import DeclarativeBase, mapped_column, sessionmaker
from sqlalchemy.types import TypeDecorator


class Exact(TypeDecorator):
    impl = Numeric
    cache_ok = True

    def load_dialect_impl(self, dialect):
        return dialect.type_descriptor(String() if dialect.name == "sqlite" else Numeric())

    def process_bind_param(self, value, dialect):
        return str(value) if value is not None and dialect.name == "sqlite" else value

    def process_result_value(self, value, dialect):
        return Decimal(value) if value is not None else None


def now():
    return datetime.now(timezone.utc)


def utc(value):
    return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value.astimezone(timezone.utc)


class UTCDateTime(TypeDecorator):
    impl = DateTime(timezone=True)
    cache_ok = True

    def process_bind_param(self, value, dialect):
        return utc(value) if value is not None else None

    def process_result_value(self, value, dialect):
        return utc(value) if value is not None else None


class Base(DeclarativeBase):
    pass


class User(Base):
    __tablename__ = "users"
    id = mapped_column(Integer, primary_key=True)
    username = mapped_column(String(100), unique=True, nullable=False)
    password = mapped_column(String(200), nullable=False)


class Login(Base):
    __tablename__ = "login_sessions"
    digest = mapped_column(String(64), primary_key=True)
    device = mapped_column(String(240))
    user_id = mapped_column(ForeignKey("users.id"), nullable=False)
    expires = mapped_column(UTCDateTime(), nullable=False)


class McpToken(Base):
    __tablename__ = "mcp_tokens"
    id = mapped_column(Integer, primary_key=True)
    user_id = mapped_column(ForeignKey("users.id"), nullable=False, index=True)
    digest = mapped_column(String(64), unique=True, nullable=False)
    name = mapped_column(String(80), nullable=False)
    ledger_ids = mapped_column(JSON, nullable=False)
    scopes = mapped_column(JSON, nullable=False)
    created_at = mapped_column(UTCDateTime(), default=now, nullable=False)
    expires_at = mapped_column(UTCDateTime(), nullable=False)
    last_used_at = mapped_column(UTCDateTime())
    revoked_at = mapped_column(UTCDateTime())


class McpDraft(Base):
    __tablename__ = "mcp_drafts"
    __table_args__ = (UniqueConstraint("user_id", "request_id"),)
    id = mapped_column(Integer, primary_key=True)
    user_id = mapped_column(ForeignKey("users.id"), nullable=False)
    token_id = mapped_column(ForeignKey("mcp_tokens.id"), nullable=False)
    ledger_id = mapped_column(ForeignKey("ledgers.id"), nullable=False)
    request_id = mapped_column(String(36), nullable=False)
    revision = mapped_column(Integer, nullable=False)
    preview = mapped_column(JSON, nullable=False)
    status = mapped_column(String(12), nullable=False, default="pending")
    created_at = mapped_column(UTCDateTime(), default=now, nullable=False)
    expires_at = mapped_column(UTCDateTime(), nullable=False)
    # Keep the original receipt ID even if the owner subsequently deletes the trade.
    trade_id = mapped_column(Integer)


class McpLog(Base):
    __tablename__ = "mcp_logs"
    id = mapped_column(Integer, primary_key=True)
    token_id = mapped_column(ForeignKey("mcp_tokens.id"), nullable=False, index=True)
    tool = mapped_column(String(48), nullable=False)
    status = mapped_column(Integer, nullable=False)
    created_at = mapped_column(UTCDateTime(), default=now, nullable=False)


class SchemaVersion(Base):
    __tablename__ = "schema_versions"
    version = mapped_column(Integer, primary_key=True)
    applied_at = mapped_column(UTCDateTime(), default=now, nullable=False)


class Receipt(Base):
    """Issued preview or committed mutation. Result is persisted in the write transaction."""
    __tablename__ = "write_receipts"
    ledger_id = mapped_column(ForeignKey("ledgers.id"), primary_key=True)
    key = mapped_column(String(80), primary_key=True)
    fingerprint = mapped_column(String(64), nullable=False)
    revision = mapped_column(Integer)
    created_at = mapped_column(UTCDateTime(), default=now, nullable=False, index=True)
    result = mapped_column(JSON(none_as_null=True))


class Audit(Base):
    __tablename__ = "audit_events"
    id = mapped_column(Integer, primary_key=True)
    user_id = mapped_column(ForeignKey("users.id"), nullable=False, index=True)
    ledger_id = mapped_column(ForeignKey("ledgers.id"), index=True)
    action = mapped_column(String(50), nullable=False)
    details = mapped_column(JSON, nullable=False)
    created_at = mapped_column(UTCDateTime(), default=now, nullable=False)


class Heartbeat(Base):
    __tablename__ = "service_heartbeat"
    service = mapped_column(String(32), primary_key=True)
    completed_at = mapped_column(UTCDateTime(), nullable=False)


class AuthWindow(Base):
    __tablename__ = "auth_windows"
    key = mapped_column(String(64), primary_key=True)
    attempts = mapped_column(Integer, nullable=False)
    expires = mapped_column(UTCDateTime(), nullable=False, index=True)


class Ledger(Base):
    __tablename__ = "ledgers"
    archived = mapped_column(Integer, nullable=False, default=0, server_default="0")
    id = mapped_column(Integer, primary_key=True)
    owner_id = mapped_column(ForeignKey("users.id"), nullable=False, index=True)
    name = mapped_column(String(120), nullable=False)


class ValuationJob(Base):
    __tablename__ = "valuation_jobs"
    id = mapped_column(Integer, primary_key=True)
    ledger_id = mapped_column(ForeignKey("ledgers.id"), nullable=False, index=True)
    requested_by = mapped_column(ForeignKey("users.id"), nullable=False)
    status = mapped_column(String(12), nullable=False, default="queued", index=True)
    created_at = mapped_column(UTCDateTime(), nullable=False, default=now)
    started_at = mapped_column(UTCDateTime())
    heartbeat_at = mapped_column(UTCDateTime())
    finished_at = mapped_column(UTCDateTime())
    targets_total = mapped_column(Integer, nullable=False, default=0)
    updated_count = mapped_column(Integer, nullable=False, default=0)
    missing_count = mapped_column(Integer, nullable=False, default=0)
    history_fx_count = mapped_column(Integer, nullable=False, default=0)
    message = mapped_column(String(200), nullable=False, default="等待估值")


class Grant(Base):
    __tablename__ = "grants"
    ledger_id = mapped_column(ForeignKey("ledgers.id"), primary_key=True)
    user_id = mapped_column(ForeignKey("users.id"), primary_key=True)


class Invite(Base):
    __tablename__ = "invites"
    digest = mapped_column(String(64), primary_key=True)
    ledger_id = mapped_column(ForeignKey("ledgers.id"))
    expires = mapped_column(UTCDateTime(), nullable=False)


class Account(Base):
    __tablename__ = "accounts"
    archived = mapped_column(Integer, nullable=False, default=0, server_default="0")
    id = mapped_column(Integer, primary_key=True)
    ledger_id = mapped_column(ForeignKey("ledgers.id"), nullable=False, index=True)
    name = mapped_column(String(120), nullable=False)
    platform = mapped_column(String(120), nullable=False)


class Movement(Base):
    __tablename__ = "movements"
    id = mapped_column(Integer, primary_key=True)
    account_id = mapped_column(ForeignKey("accounts.id"), nullable=False, index=True)
    target_id = mapped_column(ForeignKey("accounts.id"), index=True)
    date = mapped_column(Date, nullable=False)
    kind = mapped_column(String(20), nullable=False)
    currency = mapped_column(String(3), nullable=False)
    amount = mapped_column(Exact)
    received = mapped_column(Exact)
    target_currency = mapped_column(String(3))
    rate = mapped_column(Exact)
    product_id = mapped_column(ForeignKey("products.id"))
    quantity = mapped_column(Exact)
    out_id = mapped_column(ForeignKey("trades.id"), unique=True)
    in_id = mapped_column(ForeignKey("trades.id"), unique=True)
    note = mapped_column(String(500), nullable=False)
    recorded_at = mapped_column(UTCDateTime(), default=now, nullable=False)


class Reconciliation(Base):
    __tablename__ = "reconciliations"
    id = mapped_column(Integer, primary_key=True)
    account_id = mapped_column(ForeignKey("accounts.id"), nullable=False, index=True)
    # Historical IDs must survive deletion of a merged source account.
    original_ledger_id = mapped_column(Integer)
    original_account_id = mapped_column(Integer)
    original_platform = mapped_column(String(120))
    original_account_name = mapped_column(String(120))
    date = mapped_column(Date, nullable=False)
    metric = mapped_column(String(24), nullable=False)
    product_id = mapped_column(ForeignKey("products.id"))
    currency = mapped_column(String(3), nullable=False)
    sources = mapped_column(JSON, nullable=False, default=list)
    actual = mapped_column(Exact, nullable=False)
    expected = mapped_column(Exact, nullable=False)
    difference = mapped_column(Exact, nullable=False)
    note = mapped_column(String(500), nullable=False)
    recorded_at = mapped_column(UTCDateTime(), default=now, nullable=False)


class Product(Base):
    __tablename__ = "products"
    id = mapped_column(Integer, primary_key=True)
    __table_args__ = (UniqueConstraint("market", "code"),)
    market = mapped_column(String(24), nullable=False)
    code = mapped_column(String(40), nullable=False)
    name = mapped_column(String(120), nullable=False)
    kind = mapped_column(String(20), nullable=False)
    currency = mapped_column(String(3), nullable=False)


class Trade(Base):
    __tablename__ = "trades"
    id = mapped_column(Integer, primary_key=True)
    account_id = mapped_column(ForeignKey("accounts.id"), nullable=False, index=True)
    product_id = mapped_column(ForeignKey("products.id"), nullable=False)
    date = mapped_column(Date, nullable=False)
    kind = mapped_column(String(20), nullable=False)
    currency = mapped_column(String(3), nullable=False)
    quantity = mapped_column(Exact)
    price = mapped_column(Exact)
    amount = mapped_column(Exact)
    fee = mapped_column(Exact, nullable=False)
    ratio = mapped_column(Exact)
    balance = mapped_column(Exact)
    income = mapped_column(Exact)
    income_mode = mapped_column(String(12))
    note = mapped_column(String(500), nullable=False)
    recorded_at = mapped_column(UTCDateTime(), nullable=False, default=now)


class Quote(Base):
    __tablename__ = "quotes"
    id = mapped_column(Integer, primary_key=True)
    __table_args__ = (UniqueConstraint("market", "code", "kind", "source", "as_of"),)
    market = mapped_column(String(24), nullable=False)
    code = mapped_column(String(40), nullable=False)
    kind = mapped_column(String(24), nullable=False)
    currency = mapped_column(String(3), nullable=False)
    value = mapped_column(Exact, nullable=False)
    annualized = mapped_column(Exact)
    source = mapped_column(String(100), nullable=False)
    as_of = mapped_column(UTCDateTime(), nullable=False)
    business_date = mapped_column(Date, nullable=False, index=True)
    session = mapped_column(String(24), nullable=False)
    fetched_at = mapped_column(UTCDateTime(), nullable=False)
    status = mapped_column(String(24), nullable=False)


class Probe(Base):
    __tablename__ = "quote_probes"
    market = mapped_column(String(24), primary_key=True)
    code = mapped_column(String(40), primary_key=True)
    kind = mapped_column(String(24), primary_key=True)
    attempted_at = mapped_column(UTCDateTime(), nullable=False)
    failed = mapped_column(Integer, nullable=False)


class Snapshot(Base):
    __tablename__ = "daily_snapshots"
    account_id = mapped_column(ForeignKey("accounts.id"), primary_key=True)
    product_id = mapped_column(ForeignKey("products.id"), primary_key=True)
    date = mapped_column(Date, primary_key=True)
    data = mapped_column(JSON, nullable=False)


Index("ix_trade_replay", Trade.account_id, Trade.product_id, Trade.date, Trade.id)
Index("ix_quote_lookup", Quote.market, Quote.code, Quote.kind, Quote.as_of, Quote.fetched_at)
Index("ix_grant_user", Grant.user_id)
Index("ix_login_expiry", Login.expires)
Index("ix_invite_expiry", Invite.expires)


def initialize(engine):
    with engine.begin() as conn:
        if conn.dialect.name == "postgresql":
            conn.execute(text("SELECT pg_advisory_xact_lock(987410632)"))
        from .migrations import check_version, upgrade
        check_version(conn)
        Base.metadata.create_all(conn)
        # Keep product IDs and all trade, quote and snapshot references intact.
        conn.execute(Product.__table__.update().where(Product.kind == "stock").values(kind="us_stock"))
        upgrade(conn)
        for table in Base.metadata.sorted_tables:
            for index in table.indexes:
                index.create(conn, checkfirst=True)


def database(url=None):
    url = url or os.getenv("DATABASE_URL")
    if url is None and os.getenv("POSTGRES_HOST"):
        url = URL.create("postgresql+psycopg", username=os.environ["POSTGRES_USER"],
                         password=os.environ["POSTGRES_PASSWORD"], host=os.environ["POSTGRES_HOST"],
                         database=os.environ["POSTGRES_DB"])
    url = url or "sqlite:///ledger.db"
    options = {"pool_pre_ping": True}
    if url in {"sqlite://", "sqlite:///:memory:"}:
        from sqlalchemy.pool import StaticPool
        options.update(poolclass=StaticPool, connect_args={"check_same_thread": False})
    engine = create_engine(url, hide_parameters=True, **options)
    if engine.dialect.name == "sqlite":
        @event.listens_for(engine, "connect")
        def foreign_keys(connection, _):
            connection.execute("PRAGMA foreign_keys=ON")
            connection.execute("PRAGMA busy_timeout=30000")

    return engine, sessionmaker(engine, expire_on_commit=False)


@contextmanager
def write(db):
    try:
        if db.bind.dialect.name == "sqlite":
            db.execute(text("BEGIN IMMEDIATE"))
        yield
        db.commit()
    except Exception:
        db.rollback()
        raise


def model_data(row):
    return {column.name: getattr(row, column.name) for column in row.__table__.columns}


def add_accounts(db, accounts):
    """Reserve identities under the existing write lock, including on older SQLite schemas."""
    if accounts and db.bind.dialect.name == "sqlite":
        # SQLite can recycle the largest deleted ROWID. Merged accounts remain
        # referenced by check snapshots, and old clients can still hold their IDs.
        last = max(
            db.scalar(select(func.max(Account.id))) or 0,
            db.scalar(select(func.max(Reconciliation.original_account_id))) or 0,
            db.scalar(select(func.max(Audit.details["account"].as_integer())).where(
                Audit.action == "account.manage")) or 0,
        )
        for offset, row in enumerate(accounts, 1):
            row.id = last + offset
    db.add_all(accounts)
