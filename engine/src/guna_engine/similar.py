"""The past-exposure view: earlier times he did the same thing (#337, ADR-010 §3).

"This used to work differently": for one exposure, the earlier exposures to the same item,
the amount compared at a glance, and what followed each. It is read-only. It returns no
menu, score or recommendation (hard rule 5), and nothing is stored: every row is read from
the entries as they now stand, so an edit to the past changes it (hard rule 4).

The rules for "same item", "similar amount" and the 48-hour window are ours (ADR-010 §3),
not classical. A missing value is unknown, never zero (ADR-003): a row with no amount is
listed with ``amount_match: "unknown"`` and never dropped or counted as a match.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Sequence
from datetime import UTC, datetime, timedelta
from typing import Any

from .coverage import InputReport, MissingInput, UsedInput
from .effect_checks import elapsed_minutes
from .exposures import alcohol_grams, stomach_reading
from .medicine import medicine_state
from .store import Entry, NotFoundError, StoreView

#: The kinds an exposure can be (ADR-010 §3).
KINDS = ("substance", "food", "measure_log", "exercise")
#: Amounts within this share of the current amount read as similar (ours, ADR-010 §3).
TOLERANCE = 0.25
#: The nearest phase rating must be at most this long before the exposure (ours).
PHASE_WINDOW = timedelta(days=3)
#: The signs logged this long after an exposure are shown with it (ours).
AFTER_WINDOW = timedelta(hours=48)
#: The first sleep starting within this long after an exposure is shown with it (ours).
SLEEP_WINDOW = timedelta(hours=24)
#: The unit of an exercise's ``minutes`` and of alcohol's computed amount.
MINUTES = "minutes"
ETHANOL_GRAMS = "g_ethanol"
#: The kinds of sign shown in ``after_48h``.
SIGN_KINDS = ("body_signs", "mood_moment", "low_signs")
#: ``amount_match`` values in listing order.
MATCH_ORDER = ("similar", "unknown", "different")

DEFAULT_LIMIT = 20
MIN_LIMIT = 1
MAX_LIMIT = 50


def _iso(moment: datetime) -> str:
    return moment.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%S.%f") + "Z"


def _text(value: Any) -> str | None:
    """A trimmed, case-folded string, or None when absent or blank."""
    if not isinstance(value, str):
        return None
    folded = value.strip().casefold()
    return folded or None


def _food_items(entry: Entry) -> set[str]:
    items = entry.payload.get("items") or []
    return {t for t in (_text(i) for i in items) if t}


def same_item(current: Entry, other: Entry) -> bool:
    """Whether ``other`` is an exposure to the same item as ``current`` (ADR-010 §3)."""
    if current.kind != other.kind:
        return False
    a, b = current.payload, other.payload
    if current.kind == "substance":
        if a.get("substance") != b.get("substance"):
            return False
        return a["substance"] != "other" or _text(a.get("unit")) == _text(b.get("unit"))
    if current.kind == "food":
        return bool(_food_items(current) & _food_items(other))
    if current.kind == "measure_log":
        return a.get("measure_id") == b.get("measure_id") and b.get("status") == "done"
    return a.get("type") == b.get("type")


def amount_of(entry: Entry) -> dict[str, Any] | None:
    """The entry's amount as ``{value, unit}``, or None when unknown.

    Alcohol is grams of ethanol from ``volume_ml`` and ``abv_percent``; a substance or a
    measure log is its ``amount`` and ``unit``; an exercise is its ``minutes``. A food's
    ``amount`` is his own words, so it has no comparable amount (unknown).
    """
    payload = entry.payload
    if entry.kind == "substance" and payload.get("substance") == "alcohol":
        grams = alcohol_grams(payload)
        return None if grams is None else {"value": grams, "unit": ETHANOL_GRAMS}
    if entry.kind == "exercise":
        minutes = payload.get("minutes")
        return None if minutes is None else {"value": minutes, "unit": MINUTES}
    if entry.kind in ("substance", "measure_log"):
        value = payload.get("amount")
        if value is None:
            return None
        return {"value": value, "unit": payload.get("unit")}
    return None


def amount_match(current: dict[str, Any] | None, other: dict[str, Any] | None) -> str:
    """``similar`` within +/-25% of the current amount, ``different`` outside it.

    ``unknown`` when either amount is missing, or when the units differ so the two can't
    be compared (ADR-003).
    """
    if current is None or other is None:
        return "unknown"
    if _text(current["unit"]) != _text(other["unit"]):
        return "unknown"
    base, value = current["value"], other["value"]
    return "similar" if abs(value - base) <= TOLERANCE * abs(base) + 1e-9 else "different"


def _occurred(entry: Entry) -> dict[str, str]:
    return {
        "start": _iso(entry.occurred_start),
        "end": _iso(entry.occurred_end),
        "precision": entry.precision,
    }


def _stomach(view: StoreView, entry: Entry) -> tuple[str, str | None]:
    """The stomach state and where it came from (``logged``, ``inferred``, or None)."""
    logged = entry.payload.get("stomach")
    if logged is not None:
        return logged, "logged"
    window = entry.occurred_start - timedelta(hours=3)
    food = [
        e
        for e in view.current("food", window, entry.occurred_start)
        if e.entry_id != entry.entry_id
    ]
    value, inferred = stomach_reading(entry.occurred_start, food)
    if value is None:
        return "unknown", None
    return value, "inferred" if inferred else "logged"


def _phase(view: StoreView, entry: Entry) -> dict[str, Any] | None:
    """The nearest phase rating before the exposure, within 3 days, else None."""
    start = entry.occurred_start
    ratings = [
        e
        for e in view.current("phase_rating", start - PHASE_WINDOW, start)
        if start - PHASE_WINDOW <= e.occurred_start <= start
    ]
    if not ratings:
        return None
    nearest = max(ratings, key=lambda e: (e.occurred_start, e.entry_id))
    return {
        "entry_id": nearest.entry_id,
        "occurred": _occurred(nearest),
        "phase": nearest.payload["phase"],
    }


def _medicine_levels(view: StoreView, entry: Entry) -> list[dict[str, Any]]:
    """Each active medicine's curve level when it happened (an input only, G3)."""
    state = medicine_state(view, entry.occurred_start)
    return [
        {"medicine_id": e.medicine_id, "level": e.level, "status": e.status}
        for e in state.exposures
    ]


def _effect_checks(view: StoreView, entry: Entry) -> list[dict[str, Any]]:
    start = entry.occurred_start
    found = [
        c
        for c in view.current("effect_check", start)
        if c.payload.get("exposure") == entry.entry_id
    ]
    return [
        {
            "entry_id": c.entry_id,
            "occurred": _occurred(c),
            "mind": c.payload.get("mind"),
            "body": c.payload.get("body"),
            "wearing_off": c.payload.get("wearing_off"),
            "elapsed_minutes": elapsed_minutes(c, entry),
        }
        for c in found
    ]


def _sign(entry: Entry) -> dict[str, Any]:
    return {"entry_id": entry.entry_id, "occurred": _occurred(entry), "values": entry.payload}


def _after(view: StoreView, entry: Entry) -> dict[str, Any]:
    """Signs in the next 48 hours, and the first sleep starting within 24 hours."""
    start = entry.occurred_start
    signs: dict[str, list[dict[str, Any]]] = {}
    for kind in SIGN_KINDS:
        signs[kind] = [
            _sign(e)
            for e in view.current(kind, start, start + AFTER_WINDOW)
            if start <= e.occurred_start <= start + AFTER_WINDOW
        ]
    sleeps = [
        e
        for e in view.current("sleep", start, start + SLEEP_WINDOW)
        if start <= e.occurred_start <= start + SLEEP_WINDOW
    ]
    first = min(sleeps, key=lambda e: (e.occurred_start, e.entry_id), default=None)
    return {**signs, "sleep": None if first is None else _sign(first)}


def _row_report(row: dict[str, Any], source: str) -> InputReport:
    """What the row rested on and what was unknown (ADR-003 §4)."""
    after = row["after_48h"]
    has_after = any(after[k] for k in SIGN_KINDS) or after["sleep"] is not None
    parts = [
        ("amount", row["amount"] is not None, "not_logged"),
        ("stomach", row["stomach"] != "unknown", "not_logged"),
        ("phase", row["phase"] is not None, "no_data"),
        ("medicine_levels", bool(row["medicine_levels"]), "no_data"),
        ("after_48h", has_after, "not_logged"),
    ]
    used = [UsedInput(name, [source], 0.0) for name, known, _ in parts if known]
    missing = [MissingInput(name, reason, 0.0) for name, known, reason in parts if not known]
    confidence = sum(known for _, known, _ in parts) / len(parts)
    return InputReport(used, missing, confidence, "data" if used else "prior")


def _row(
    view: StoreView, entry: Entry, current_amount: dict[str, Any] | None, previous: Entry | None
) -> dict[str, Any]:
    amount = amount_of(entry)
    stomach, stomach_source = _stomach(view, entry)
    days = None
    if previous is not None:
        days = round((entry.occurred_start - previous.occurred_start).total_seconds() / 86400, 3)
    row: dict[str, Any] = {
        "entry_id": entry.entry_id,
        "kind": entry.kind,
        "occurred": _occurred(entry),
        "amount": amount,
        "amount_match": amount_match(current_amount, amount),
        "stomach": stomach,
        "stomach_source": stomach_source,
        "phase": _phase(view, entry),
        "medicine_levels": _medicine_levels(view, entry),
        "days_since_previous": days,
        "effect_checks": _effect_checks(view, entry),
        "after_48h": _after(view, entry),
    }
    row["input_report"] = _row_report(row, entry.source).to_json()
    return row


def _order(entry: Entry) -> tuple[datetime, str]:
    return entry.occurred_start, entry.entry_id


def similar_exposures(view: StoreView, entry_id: str, limit: int = DEFAULT_LIMIT) -> dict[str, Any]:
    """The exposure itself and its earlier same-item exposures, similar amounts first.

    ``current`` has the same fields as a row (``amount_match`` is None). ``rows``
    holds every earlier live exposure of the same item, ordered ``similar``, ``unknown``,
    ``different``, each newest first, cut to ``limit``; ``total`` is the count before the
    cut. Raises ``NotFoundError`` for an unknown or retracted entry and ``ValueError``
    for a kind that is not an exposure, a span of days, or a ``limit`` outside 1 to 50.
    """
    if not MIN_LIMIT <= limit <= MAX_LIMIT:
        raise ValueError(f"limit is a whole number from {MIN_LIMIT} to {MAX_LIMIT}")
    latest = view.history(entry_id)[-1]
    live = {e.entry_id: e for e in view.current(latest.kind)}
    if latest.kind not in KINDS:
        raise ValueError(f"{latest.kind} is not an exposure kind: use one of {', '.join(KINDS)}")
    if latest.precision == "day_span":
        raise ValueError("a span of days is not one exposure")
    if latest.time_shape != "instant":
        raise ValueError("an entry without a time can't be compared by time")
    if entry_id not in live:
        raise NotFoundError(entry_id)
    current = live[entry_id]
    chain = sorted([e for e in live.values() if e is current or same_item(current, e)], key=_order)
    previous_of: dict[str, Entry | None] = {
        e.entry_id: (chain[i - 1] if i else None) for i, e in enumerate(chain)
    }
    base = amount_of(current)
    earlier = [e for e in chain if e is not current and _order(e) < _order(current)]
    rows = [_row(view, e, base, previous_of[e.entry_id]) for e in earlier]
    rows.sort(key=lambda r: (r["occurred"]["start"], r["entry_id"]), reverse=True)
    rows.sort(key=lambda r: MATCH_ORDER.index(r["amount_match"]))
    shown = rows[:limit]
    head = _row(view, current, base, previous_of[current.entry_id])
    head["amount_match"] = None
    return {
        "current": head,
        "rows": shown,
        "total": len(rows),
        "input_report": _report(earlier, rows).to_json(),
    }


def _report(earlier: Sequence[Entry], rows: Sequence[dict[str, Any]]) -> InputReport:
    """Used: the earlier entries read. Missing: rows whose amount can't be compared."""
    if not rows:
        return InputReport([], [], 1.0, "prior")
    used = [UsedInput("exposures", sorted({e.source for e in earlier}), 0.0)]
    unknown = sum(r["amount_match"] == "unknown" for r in rows)
    missing = [MissingInput("amount", "not_logged", 0.0)] if unknown else []
    return InputReport(used, missing, 1 - unknown / len(rows), "data")
