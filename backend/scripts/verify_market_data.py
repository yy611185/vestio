import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from ledger.db import Base, database, now, write
from ledger.market import CN, TARGETS, collect_targets, latest, record


def emit(data):
    print(json.dumps(data, default=lambda value: value.isoformat() if hasattr(value, "isoformat")
                     else str(value), ensure_ascii=True))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--database", default="sqlite://")
    args = parser.parse_args()
    engine, sessions = database(args.database)
    Base.metadata.create_all(engine)
    day = now().astimezone(CN).date()
    with sessions() as db:
        emit({"empty_cache": {target[1]: latest(db, *target[:3], day, live=True)["status"] for target in TARGETS}})
        for target, (observation, errors, coverage) in zip(TARGETS, collect_targets(TARGETS)):
            with write(db):
                record(db, target, observation)
            emit(dict(target=target, observation=observation, errors=errors,
                      extended_session_coverage=coverage,
                      selected=latest(db, *target[:3], day, live=True)))
        with db.begin_nested() as simulation:
            for target in TARGETS:
                record(db, target, None)
            emit({"simulated_interruption": {
                target[1]: latest(db, *target[:3], day, live=True) for target in TARGETS
            }})
            simulation.rollback()


if __name__ == "__main__":
    main()

