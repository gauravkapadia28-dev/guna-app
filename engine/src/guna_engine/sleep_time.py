"""Pure time-precision predicate for sleep entries (PRD §3.1, H02a).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from datetime import UTC, datetime

from .store.store import Entry


def _as_utc(moment: datetime, field: str) -> datetime:
    if moment.tzinfo is None or moment.utcoffset() is None:
        raise ValueError(f"{field} must be timezone-aware")
    return moment.astimezone(UTC)


def has_precise_sleep_interval(entry: Entry) -> bool:
    """Return whether ``entry`` is a sleep with exact, positive UTC bounds.

    Checks only ``entry.kind == "sleep"``, ``entry.precision == "exact"``, and
    ``entry.occurred_end > entry.occurred_start`` compared as UTC instants.

    Does not inspect ``payload`` (including ``nap``), ``source``, ``entry_id``,
    ``logged_at``, or interval width alone. Confirmation (``confirmed`` /
    ``retracted``) and ``nap`` selection stay in callers, because a detail preview
    may inspect an unconfirmed source.

    Entries from ``Store`` always carry UTC-aware datetimes. If a directly
    constructed exact sleep ``Entry`` has a naive ``occurred_start`` or
    ``occurred_end``, raises ``ValueError`` rather than silently miscomparing.
    """
    if entry.kind != "sleep" or entry.precision != "exact":
        return False
    start = _as_utc(entry.occurred_start, "occurred_start")
    end = _as_utc(entry.occurred_end, "occurred_end")
    return end > start
