"""Logical day helper for configurable day-rollover hour (standard library only).

Late-night entries (for example 01:30 when ``rollover_hour`` is 3) belong to the
previous logical day, so check-ins logged just after midnight are not treated as
backfilled or split across two calendar days.
"""

from __future__ import annotations

from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

DEFAULT_ROLLOVER_HOUR = 3
MIN_ROLLOVER_HOUR = 0
MAX_ROLLOVER_HOUR = 5


def validate_rollover_hour(hour: int) -> int:
    """Return ``hour`` if it is an integer in ``0..5`` (bools refused)."""
    if isinstance(hour, bool) or not isinstance(hour, int):
        raise ValueError("rollover_hour must be a whole number from 0 to 5")
    if not MIN_ROLLOVER_HOUR <= hour <= MAX_ROLLOVER_HOUR:
        raise ValueError(
            f"rollover_hour must be from {MIN_ROLLOVER_HOUR} to {MAX_ROLLOVER_HOUR}"
        )
    return hour


def _zone(tz: str) -> ZoneInfo:
    try:
        return ZoneInfo(tz)
    except (ZoneInfoNotFoundError, ValueError, OSError) as err:
        raise ValueError(f"unknown time zone {tz!r}") from err


def logical_day(
    moment: datetime,
    tz: str,
    rollover_hour: int = DEFAULT_ROLLOVER_HOUR,
) -> date:
    """The local logical date of timezone-aware ``moment`` in ``tz``.

    Local clock times strictly before ``rollover_hour:00`` belong to the previous date.
    """
    if moment.tzinfo is None or moment.utcoffset() is None:
        raise ValueError("moment must be timezone-aware")
    hour = validate_rollover_hour(rollover_hour)
    local = moment.astimezone(_zone(tz))
    return (local - timedelta(hours=hour)).date()


def logical_day_bounds(
    day: date,
    tz: str,
    rollover_hour: int = DEFAULT_ROLLOVER_HOUR,
) -> tuple[datetime, datetime]:
    """Return the UTC ``[start, end)`` bounds of one logical day in ``tz``."""
    hour = validate_rollover_hour(rollover_hour)
    zone = _zone(tz)
    start = datetime(day.year, day.month, day.day, hour, tzinfo=zone)
    next_day = day + timedelta(days=1)
    end = datetime(next_day.year, next_day.month, next_day.day, hour, tzinfo=zone)
    return start.astimezone(ZoneInfo("UTC")), end.astimezone(ZoneInfo("UTC"))
