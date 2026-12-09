"""Monthly schedule for the claim check (ADR-006 §7).

The check runs at the first analysis run in a new local calendar month, and not again
that month. Standard library only (ADR-001 §3). Callers convert to local dates first.
"""

from __future__ import annotations

from datetime import date, datetime


def _reject_datetime(value: object, name: str) -> None:
    """Raise ``TypeError`` if ``value`` is a ``datetime`` (a subclass of ``date``)."""
    if isinstance(value, datetime):
        raise TypeError(f"{name} must be a date, not a datetime")


def month_key(day: date) -> str:
    """Return the 'YYYY-MM' key for a local date, zero-padded (ADR-006 §7).

    Example: ``date(2027, 3, 9)`` gives ``'2027-03'``.

    Raises:
        TypeError: If ``day`` is a ``datetime``.
    """
    _reject_datetime(day, "day")
    return f"{day.year:04d}-{day.month:02d}"


def monthly_due(last_check: date | None, today: date) -> bool:
    """Return whether the monthly claim check is due on ``today`` (ADR-006 §7).

    Rules, in order:
        1. Never run (``last_check is None``): due.
        2. ``today`` before ``last_check`` (clock moved back, or a stored future date):
           not due.
        3. ``today`` in a later calendar month than ``last_check``: due.
        4. Otherwise: not due.

    Args:
        last_check: Local date of the last check, or ``None``.
        today: Local date of this run.

    Returns:
        True when the check is due.

    Raises:
        TypeError: If either argument is a ``datetime`` rather than a ``date``.
    """
    _reject_datetime(today, "today")
    if last_check is None:
        return True
    _reject_datetime(last_check, "last_check")
    if today < last_check:
        return False
    return (today.year, today.month) > (last_check.year, last_check.month)
