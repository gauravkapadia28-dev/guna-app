"""How strongly an exposure was felt, and how long after it (#334, ADR-010 §1).

An effect check records how strongly he feels an exposure, on a mind scale and a body
scale, and whether it is wearing off. ``elapsed_minutes`` reads the time between the
exposure and the check, but only when both times are real instants: a part-of-day or
day-span time is unknown, never zero (ADR-003).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime

from .store import Entry, NotFoundError, StoreView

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


#: The two rating scales of an effect check (ADR-010 §1).
SCALES = ("mind", "body")
#: Exposure kinds an effect check may rate (ADR-010 §1).
EXPOSURE_KINDS = ("substance", "measure_log", "food", "exercise", "medicine_dose")
_ITEM_FIELD = {
    "substance": "substance",
    "measure_log": "measure_id",
    "exercise": "type",
    "medicine_dose": "medicine_id",
}


def item_key(exposure: Entry) -> str | None:
    """The item an exposure stands for, or None when it names none (ADR-010 §2).

    The substance value, the ``measure_id``, the first food item (trimmed, case-folded), the
    exercise type or the ``medicine_id``. Unknown is None, never an empty key (ADR-003).
    """
    if exposure.kind == "food":
        items = exposure.payload.get("items")
        first = items[0] if isinstance(items, list) and items else None
        text = first.strip().casefold() if isinstance(first, str) else ""
        return text or None
    field = _ITEM_FIELD.get(exposure.kind)
    value = exposure.payload.get(field) if field else None
    return value.strip() if isinstance(value, str) and value.strip() else None


@dataclass(frozen=True)
class CheckRow:
    """One effect check with the exposure it rates, the item and the elapsed time (or None)."""

    check: Entry
    exposure: Entry
    item: str
    elapsed: float | None

    def reading(self, scale: str) -> float | None:
        """His rating on ``scale`` (0-3), or None when he gave none: unknown, never 0."""
        value = self.check.payload.get(scale)
        if isinstance(value, bool) or not isinstance(value, int):
            return None
        return float(value)


def check_rows(
    view: StoreView, start: datetime | None = None, end: datetime | None = None
) -> list[CheckRow]:
    """The live effect checks overlapping ``[start, end]`` whose exposure and item are known.

    A check whose exposure is gone (retracted, unconfirmed, not found, of a kind that can't be
    rated) or names no item is left out. A coarse time keeps the row with ``elapsed`` None, so a
    reader can skip it with reason ``coarse_time`` (ADR-010 §1).
    """
    rows: list[CheckRow] = []
    for check in view.current("effect_check", start, end):
        try:
            exposure = view.history(str(check.payload.get("exposure")))[-1]
        except NotFoundError:
            continue
        if exposure.retracted or not exposure.confirmed or exposure.kind not in EXPOSURE_KINDS:
            continue
        item = item_key(exposure)
        if item is not None:
            rows.append(CheckRow(check, exposure, item, elapsed_minutes(check, exposure)))
    return rows
