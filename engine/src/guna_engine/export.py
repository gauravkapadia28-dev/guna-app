"""Everything in the store as one JSON object (ADR-001 §2 and §6, ``export.dump``).

The app encrypts it before it touches a file (ADR-001 §4); nothing here writes
anything. Every table is read whole, retracted versions and unconfirmed drafts
included, so a table added by a later stage (safety events, frozen menus) is
exported without a change here.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Mapping
from datetime import UTC, datetime
from typing import Any

from .store import Store

FORMAT = "guna-export"
FORMAT_VERSION = 1


def dump(store: Store, engine: Mapping[str, Any], now: datetime | None = None) -> dict[str, Any]:
    """The export document: ``tables`` maps each table name to its rows as stored.

    ``engine`` is what ``engine.info`` answers. Rows keep their column names and
    stored values (JSON columns stay JSON text), so nothing is lost or rewritten.
    """
    moment = (now or datetime.now(UTC)).astimezone(UTC)
    return {
        "format": FORMAT,
        "format_version": FORMAT_VERSION,
        "exported_at": moment.strftime("%Y-%m-%dT%H:%M:%S.%f") + "Z",
        "engine": dict(engine),
        "tables": store.dump_tables(),
    }
