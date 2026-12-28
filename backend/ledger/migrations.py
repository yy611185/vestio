"""Ordered, transactional upgrades. Never rename existing user accounts implicitly."""
from sqlalchemy import func, inspect, select, text
from sqlalchemy.orm import Session

from .db import Account, Receipt, Reconciliation, SchemaVersion, Trade

CURRENT = 5


def add_reconciliation_identity(conn):
    columns = {c["name"] for c in inspect(conn).get_columns("reconciliations")}
    for name, kind in (("original_ledger_id", "INTEGER"), ("original_account_id", "INTEGER"),
                       ("original_platform", "VARCHAR(120)"), ("original_account_name", "VARCHAR(120)")):
        if name not in columns:
            conn.execute(text(f"ALTER TABLE reconciliations ADD COLUMN {name} {kind}"))

    # Only the immutable success receipt can establish the original IDs. It
    # contains neither name nor platform, which may both have changed since.
    originals = {}
    for ledger, result in conn.execute(select(Receipt.ledger_id, Receipt.result)
                                       .where(Receipt.key.like("check:%"))):
        if not isinstance(result, dict) or type(result.get("account_id")) is not int:
            continue
        key = result.get("id"), result.get("recorded_at")
        if type(key[0]) is int and isinstance(key[1], str):
            identity = ledger, result["account_id"]
            if originals.setdefault(key, identity) != identity:
                originals[key] = None
    table = Reconciliation.__table__
    for row_id, recorded in conn.execute(select(table.c.id, table.c.recorded_at).where(
            table.c.original_account_id.is_(None), table.c.original_ledger_id.is_(None))):
        identity = originals.get((row_id, recorded.isoformat()))
        if identity:
            conn.execute(table.update().where(table.c.id == row_id).values(
                original_ledger_id=identity[0], original_account_id=identity[1]))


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
    if version < 3:
        if "heartbeat_at" not in {c["name"] for c in inspect(conn).get_columns("valuation_jobs")}:
            kind = "TIMESTAMP WITH TIME ZONE" if conn.dialect.name == "postgresql" else "DATETIME"
            conn.execute(text(f"ALTER TABLE valuation_jobs ADD COLUMN heartbeat_at {kind}"))
        add_reconciliation_identity(conn)
        conn.execute(SchemaVersion.__table__.insert().values(version=3))
    if version < 4:
        # initialize() creates mcp_tokens and mcp_logs via metadata before upgrade().
        conn.execute(SchemaVersion.__table__.insert().values(version=4))
    if version < 5:
        # initialize() creates mcp_drafts before upgrade().
        conn.execute(SchemaVersion.__table__.insert().values(version=5))
    # Existing collisions stay visible and editable. The API serializes account
    # writes on the owner ledger until the next init after manual cleanup.
    duplicates = select(Account.ledger_id).group_by(
        Account.ledger_id, Account.platform, Account.name).having(func.count() > 1).limit(1)
    if conn.scalar(duplicates) is None:
        conn.execute(text("CREATE UNIQUE INDEX IF NOT EXISTS uq_account_identity "
                          "ON accounts (ledger_id, platform, name)"))
