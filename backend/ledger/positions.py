"""Expand changes across custody transfers before replaying affected positions."""
from sqlalchemy import select

from .access import fail
from .calc import rebuild
from .db import Account, Movement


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


def rebuild_positions(db, affected):
    db.flush()
    try:
        for (account_id, product_id), day in include_transfers(db, affected).items():
            rebuild(db, account_id, product_id, day)
    except ValueError as exc:
        fail(422, str(exc))
