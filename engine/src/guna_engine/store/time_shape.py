"""The ``date_only`` time shape: a chosen calendar date with no clock time (ADR-014 §D, v15).

A date-only row keeps what he stated in ``time_meta``: the date itself, whether it is a
logical or a civil day, and the zone (and rollover hour) that applied when he chose it.
``occurred_start``/``occurred_end`` hold only a half-open lookup envelope,
``[day start, next day start)``. The envelope is never a time of eating: readers that ask
"when" read ``local_date``.

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

import json
from collections.abc import Mapping
from dataclasses import dataclass
from datetime import date, datetime
from typing import Any

from ..kinds import PayloadError
from ..logical_day import logical_day_bounds, validate_rollover_hour

INSTANT = "instant"
DATE_ONLY = "date_only"
LOGICAL_DAY = "logical_day"
CIVIL_DAY = "civil_day"
#: Stored precision of a date-only row. It never means a part of the day was stated.
ENVELOPE_PRECISION = "part_of_day"

_KEYS = {
    LOGICAL_DAY: {"local_date", "basis", "rollover_hour", "tz"},
    CIVIL_DAY: {"local_date", "basis", "tz"},
}


@dataclass(frozen=True)
class DateOnly:
    """One stated calendar date. ``rollover_hour`` is None for a civil day."""

    local_date: date
    basis: str
    tz: str
    rollover_hour: int | None = None

    def envelope(self) -> tuple[datetime, datetime]:
        """The half-open UTC lookup range ``[day start, next day start)``."""
        return logical_day_bounds(self.local_date, self.tz, self.rollover_hour or 0)

    def meta(self) -> str:
        """The canonical ``time_meta`` JSON."""
        out: dict[str, Any] = {
            "local_date": self.local_date.isoformat(),
            "basis": self.basis,
            "tz": self.tz,
        }
        if self.basis == LOGICAL_DAY:
            out["rollover_hour"] = self.rollover_hour
        return json.dumps(out, sort_keys=True, separators=(",", ":"))


def parse_date_only(raw: Mapping[str, Any]) -> DateOnly:
    """Validate ``{local_date, basis, rollover_hour?, tz}``. Raises ``PayloadError``."""
    if not isinstance(raw, Mapping):
        raise PayloadError("time", "time must be an object")
    basis = raw.get("basis")
    if not isinstance(basis, str) or basis not in _KEYS:
        raise PayloadError("time.basis", "time.basis must be 'logical_day' or 'civil_day'")
    if set(raw) != _KEYS[basis]:
        raise PayloadError("time", f"a {basis} date needs exactly {sorted(_KEYS[basis])}")
    text = raw["local_date"]
    try:
        day = date.fromisoformat(text) if isinstance(text, str) and len(text) == 10 else None
    except ValueError:
        day = None
    if day is None or day.isoformat() != text:
        raise PayloadError("time.local_date", "time.local_date must be a YYYY-MM-DD date")
    if not isinstance(raw["tz"], str) or not raw["tz"]:
        raise PayloadError("time.tz", "time.tz must be a non-empty IANA zone name")
    try:
        hour = validate_rollover_hour(raw["rollover_hour"]) if basis == LOGICAL_DAY else None
    except ValueError as err:
        raise PayloadError("time.rollover_hour", str(err)) from err
    found = DateOnly(day, basis, raw["tz"], hour)
    try:
        found.envelope()
    except (ValueError, OverflowError) as err:
        raise PayloadError("time", str(err)) from err
    return found


def read_date_only(time_meta: str | None) -> DateOnly | None:
    """The date in stored ``time_meta``, or None when it can't be read (fails closed)."""
    if time_meta is None:
        return None
    try:
        return parse_date_only(json.loads(time_meta))
    except (ValueError, PayloadError):
        return None
