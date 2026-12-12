"""Ordered, transactional upgrades. Never rename existing user accounts implicitly."""
from sqlalchemy import func, inspect, select, text
from sqlalchemy.orm import Session

from .db import Account, SchemaVersion, Trade

CURRENT = 2


def check_version(conn):
    if inspect(conn).has_table("schema_versions"):
        version = conn.scalar(select(func.max(SchemaVersion.version))) or 0
        if version > CURRENT:
            raise RuntimeError("数据库版本高于服务端，停止升级")


def upgrade(conn):
    version = conn.scalar(select(func.max(SchemaVersion.version))) or 0
    if version < 1:
        if "device" not in {c["name"] for c in inspect(conn).get_columns("login_sessions")}:
            conn.execute(text("ALTER TABLE login_sessions ADD COLUMN device VARCHAR(240)"))
        from .calc import rebuild
        with Session(bind=conn) as db:
            splits = select(Trade.account_id, Trade.product_id, func.min(Trade.date)).where(
                Trade.kind == "split").group_by(Trade.account_id, Trade.product_id)
            for account, product, day in db.execute(splits).all():
                rebuild(db, account, product, day)
            db.flush()
            db.commit()
        conn.execute(SchemaVersion.__table__.insert().values(version=1))
    if version < 2:
        for table in ("ledgers", "accounts"):
            if "archived" not in {c["name"] for c in inspect(conn).get_columns(table)}:
                conn.execute(text(f"ALTER TABLE {table} ADD COLUMN archived INTEGER NOT NULL DEFAULT 0"))
        conn.execute(SchemaVersion.__table__.insert().values(version=2))
    # Existing collisions stay visible and editable. The API serializes account
    # writes on the owner ledger until the next init after manual cleanup.
    duplicates = select(Account.ledger_id).group_by(
        Account.ledger_id, Account.platform, Account.name).having(func.count() > 1).limit(1)
    if conn.scalar(duplicates) is None:
        conn.execute(text("CREATE UNIQUE INDEX IF NOT EXISTS uq_account_identity "
                          "ON accounts (ledger_id, platform, name)"))
