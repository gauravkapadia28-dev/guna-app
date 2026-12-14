"""How strongly an exposure was felt, and how long after it (#334, ADR-010 §1).

An effect check records how strongly he feels an exposure, on a mind scale and a body
scale, and whether it is wearing off. ``elapsed_minutes`` reads the time between the
exposure and the check, but only when both times are real instants: a part-of-day or
day-span time is unknown, never zero (ADR-003).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from .store import Entry

#: Precisions whose ``occurred_start`` is a real instant, so an elapsed time can be read.
TIMED_PRECISIONS = ("exact", "within_30min")


def elapsed_minutes(check: Entry, exposure: Entry) -> float | None:
    """Minutes from ``exposure`` to ``check``, or None when that cannot be known.

    None unless both entries carry an ``exact`` or ``within_30min`` time (ADR-010 §1),
    and None when the check is before the exposure: a negative elapsed time is unknown,
    never zero (ADR-003).
    """
    if check.precision not in TIMED_PRECISIONS or exposure.precision not in TIMED_PRECISIONS:
        return None
    minutes = (check.occurred_start - exposure.occurred_start).total_seconds() / 60
    return minutes if minutes >= 0 else None
