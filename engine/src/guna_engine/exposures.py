"""Exposures: what he did each local day, item by item (#169, ADR-006 §5).

One ``Exposure`` per (local day, item), read from the entries as they now stand, so an
edit to the past or a retracted log changes the answer (hard rule 4). Nothing is stored.

A day with no log for an item gives no row: it is unknown, never a zero dose (ADR-003). A
``not_done`` log is a known 0.0. Season and place context are added by the regression, not
here. Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .coverage import InputReport, MissingInput, UsedInput
from .habituation import counts_as_done, current_step, habit
from .kinds import PayloadError, validate_sparse_food
from .quality_ledger import (
    FOOD_PORTIONS,
    _eaten,
    _is_exact_food,
    _is_valid_food_payload,
    _portion_weight,
)
from .spans import SPAN_WEIGHT, span_days
from .store import Entry, OfferedSet, StoreView

#: A measure done within this long after an offered set that holds it came from the set
#: (ours; the same 24 hours ``residual`` reads).
SET_WINDOW = timedelta(hours=24)
MEASURE = "measure"
FOOD = "food"
SUBSTANCE = "substance"
OFFERED = "offered_set"
SELF_STARTED = "self_started"

#: Density of ethanol, g/mL (ours; the standard figure at room temperature).
ETHANOL_DENSITY = 0.789

#: How long before a substance a meal still counts as filling the stomach (ours).
STOMACH_WINDOW = timedelta(hours=3)

#: Portions that read as a light stomach; the rest read as full (ours).
LIGHT_PORTIONS = frozenset({"small"})

#: The stomach reading when food is seen but its size is not known (ours).
FED = "fed"


def alcohol_grams(payload: Mapping[str, Any]) -> float | None:
    """Grams of ethanol in a drink: ``volume_ml × abv_percent / 100 × 0.789``.

    None when either ``volume_ml`` or ``abv_percent`` is missing: unknown, never zero
    (ADR-003). A zero ABV is a known 0.0.
    """
    volume = payload.get("volume_ml")
    abv = payload.get("abv_percent")
    if volume is None or abv is None:
        return None
    return volume * abv / 100 * ETHANOL_DENSITY


def _is_valid_stomach_payload(payload: Any) -> bool:
    """Whether a food payload is usable for stomach inference (items and/or valid portion)."""
    if not isinstance(payload, Mapping):
        return False
    has_items = "items" in payload
    has_portion = "portion" in payload
    if not has_items and not has_portion:
        return False
    if has_items:
        items = payload["items"]
        if not isinstance(items, list) or not items:
            return False
        if not all(isinstance(item, str) and item.strip() for item in items):
            return False
    if has_portion:
        portion = payload["portion"]
        if not isinstance(portion, str) or portion not in FOOD_PORTIONS:
            return False
    return True


def _is_eligible_for_stomach(entry: Any) -> bool:
    """Check Decision 1 eligibility for inferring eating from a food entry (ADR-014).

    Real ``Entry`` objects must be confirmed, non-retracted, ``time_shape='instant'``,
    ``precision='exact'``, and non-``passive``. Manual sparse meals (``{}`` or valid
    items without portion) qualify as eating evidence without supplying a dose.
    Legacy direct ``SimpleNamespace`` callers only carry ``occurred_start`` and
    ``payload`` and remain validated with ``_is_valid_stomach_payload``.
    """
    if not isinstance(entry, Entry):
        return _is_valid_stomach_payload(entry.payload)
    if (
        entry.kind != "food"
        or not entry.confirmed
        or entry.retracted
        or entry.time_shape != "instant"
        or entry.precision != "exact"
        or entry.source == "passive"
    ):
        return False
    if _is_valid_food_payload(entry.payload):
        return True
    if entry.source == "manual":
        if not isinstance(entry.payload, Mapping):
            return False
        try:
            validate_sparse_food(dict(entry.payload))
        except PayloadError:
            return False
        return True
    return False


def stomach_reading(occurred_at: datetime, food: Sequence[Entry]) -> tuple[str | None, bool]:
    """The stomach state read from food in the 3 hours before ``occurred_at``.

    Returns ``(value, inferred)``. ``value`` is ``"light"`` or ``"full"`` when the
    nearest eligible food entry has a portion, ``"fed"`` when it has none (he ate, the
    degree is unknown — "Eating recorded · amount unknown"), and None when no eligible
    food is found: unknown, never empty (ADR-003, ADR-014 Decision 1).
    """
    window = [
        e
        for e in food
        if _is_eligible_for_stomach(e)
        and occurred_at - STOMACH_WINDOW <= e.occurred_start <= occurred_at
    ]
    if not window:
        return None, False
    nearest = max(window, key=lambda e: e.occurred_start)
    portion = nearest.payload.get("portion")
    if portion is None:
        return FED, True
    return ("light" if portion in LIGHT_PORTIONS else "full"), True


@dataclass(frozen=True)
class Exposure:
    """One item on one local day."""

    day: date
    #: None for a food name that is not in the catalogue (then ``name`` is set).
    item_id: str | None
    kind: str
    #: ``float`` or None when the amount is unknown.
    dose: float | None
    source: str
    set_id: str | None = None
    state_at_offer: str | None = None
    #: Ids of the other members of the same set done that day.
    others_done: tuple[str, ...] = ()
    habit_level: float | None = None
    paced_share: float | None = None
    name: str | None = None
    from_span: bool = False
    weight: float = 1.0
    #: How full the stomach was: "empty", "light", "full", "fed" (food seen, size
    #: unknown), or None when nothing is known (ADR-003).
    stomach: str | None = None
    #: True when ``stomach`` was read from food rather than logged.
    stomach_inferred: bool = False


@dataclass(frozen=True)
class Exposures:
    """The rows and what they rested on."""

    rows: list[Exposure]
    input_report: InputReport


def _zone(tz: str) -> ZoneInfo:
    try:
        return ZoneInfo(tz)
    except (ZoneInfoNotFoundError, ValueError, OSError):
        return ZoneInfo("UTC")


def _local_day(moment: datetime, zone: ZoneInfo) -> date:
    return moment.astimezone(zone).date()


def _day_start(day: date, zone: ZoneInfo) -> datetime:
    return datetime(day.year, day.month, day.day, tzinfo=zone)


def _source_set(log: Entry, sets: Sequence[OfferedSet]) -> OfferedSet | None:
    """The newest set holding this measure offered up to 24 hours before the log ended."""
    item = log.payload["measure_id"]
    found = [
        s
        for s in sets
        if s.offered_at <= log.occurred_end
        and log.occurred_end - s.offered_at <= SET_WINDOW
        and any(m["id"] == item for m in s.record["members"])
    ]
    return max(found, key=lambda s: s.offered_at, default=None)


def _measure_rows(
    view: StoreView, logs: Sequence[Entry], sets: Sequence[OfferedSet], zone: ZoneInfo, tz: str
) -> list[Exposure]:
    latest: dict[tuple[date, str], Entry] = {}
    for e in sorted(logs, key=lambda e: (e.occurred_start, e.logged_at)):
        latest[(_local_day(e.occurred_start, zone), e.payload["measure_id"])] = e
    sourced = {key: _source_set(e, sets) for key, e in latest.items()}
    rows = []
    for (day, item), entry in latest.items():
        if entry.payload.get("status") == "skipped":
            # Explicit rest/travel/context skip is unknown dose, never 0.0 (ADR-003).
            continue
        done = counts_as_done(entry)
        step = current_step(view, item, entry.occurred_start, tz) if done else None
        share = step.fraction if step is not None and step.paced else None
        dose = (1.0 if share is None else share) if done else 0.0
        offered = sourced[(day, item)]
        others = ()
        if offered is not None:
            members = {m["id"] for m in offered.record["members"]}
            others = tuple(
                sorted(
                    o
                    for (d, o), e in latest.items()
                    if d == day and o != item and o in members and counts_as_done(e)
                )
            )
        rows.append(
            Exposure(
                day=day,
                item_id=item,
                kind=MEASURE,
                dose=dose,
                source=OFFERED if offered else SELF_STARTED,
                set_id=offered.set_id if offered else None,
                state_at_offer=offered.record["state"] if offered else None,
                others_done=others,
                habit_level=habit(view, item, _day_start(day, zone)).level,
                paced_share=share,
            )
        )
    return rows


def _food_rows(view: StoreView, meals: Sequence[Entry], zone: ZoneInfo) -> list[Exposure]:
    dishes = view.profile_items("dishes")
    doses: dict[tuple[date, str | None, str | None], float] = {}
    for meal in meals:
        if not _is_valid_food_payload(meal.payload):
            continue
        day = _local_day(meal.occurred_start, zone)
        weight = _portion_weight(meal.payload)
        for name in meal.payload["items"]:
            eaten = _eaten(name, dishes)
            if not eaten:
                key: tuple[date, str | None, str | None] = (day, None, name.strip())
                doses[key] = doses.get(key, 0.0) + weight
            for _, share, food_id in eaten:
                key = (day, food_id, None)
                doses[key] = doses.get(key, 0.0) + weight * share
    return [
        Exposure(
            day=day,
            item_id=item,
            kind=FOOD,
            dose=dose,
            source=SELF_STARTED,
            habit_level=habit(view, item, _day_start(day, zone)).level if item else None,
            name=name,
        )
        for (day, item, name), dose in doses.items()
    ]


def _substance_rows(logs: Sequence[Entry], food: Sequence[Entry], zone: ZoneInfo) -> list[Exposure]:
    """One row per substance log; alcohol's dose is grams of ethanol, not the raw unit.

    The stomach state is the logged ``stomach`` when present, else read from food in the
    3 hours before (``stomach_reading``); a missing reading stays None (ADR-003).
    """
    rows = []
    for entry in logs:
        payload = entry.payload
        name = payload["substance"]
        dose = alcohol_grams(payload) if name == "alcohol" else payload.get("amount")
        logged = payload.get("stomach")
        if logged is not None:
            stomach, inferred = logged, False
        else:
            stomach, inferred = stomach_reading(entry.occurred_start, food)
        rows.append(
            Exposure(
                day=_local_day(entry.occurred_start, zone),
                item_id=name,
                kind=SUBSTANCE,
                dose=dose,
                source=SELF_STARTED,
                stomach=stomach,
                stomach_inferred=inferred,
            )
        )
    return rows


def _span_rows(
    view: StoreView, kind: str, first: date, last: date, tz: str
) -> tuple[list[Exposure], bool]:
    """Exposures from day_span entries with mode ``typical`` (ADR-008 §5).

    One weighted row per span day for measure_log (the span's measure_id) and food
    (each item in the span's items). A missing ``p_on`` gives no rows and is reported as
    ``span_p_on_unknown`` by the caller.
    """
    rows: list[Exposure] = []
    unknown = False
    dishes = view.profile_items("dishes")
    for day in span_days(view, kind, first, last, tz).days:
        if day.basis != "span" or day.mode != "typical":
            continue  # only typical spans state a daily amount (ADR-008 §5)
        if day.p_on is None:
            unknown = True
            continue
        fields = day.fields or {}
        if kind == "measure_log":
            if fields.get("status") != "done":
                continue
            item = fields.get("measure_id")
            if item is None:
                unknown = True
                continue
            rows.append(
                Exposure(
                    day=day.date,
                    item_id=item,
                    kind=MEASURE,
                    dose=day.p_on,
                    source=SELF_STARTED,
                    from_span=True,
                    weight=SPAN_WEIGHT,
                )
            )
        elif kind == "food":
            if not _is_valid_food_payload(fields):
                continue
            for text in fields["items"]:
                eaten = _eaten(text, dishes)
                if not eaten:
                    rows.append(
                        Exposure(
                            day=day.date,
                            item_id=None,
                            kind=FOOD,
                            dose=day.p_on,
                            source=SELF_STARTED,
                            from_span=True,
                            weight=SPAN_WEIGHT,
                            name=text.strip(),
                        )
                    )
                for _, share, food_id in eaten:
                    rows.append(
                        Exposure(
                            day=day.date,
                            item_id=food_id,
                            kind=FOOD,
                            dose=day.p_on * share,
                            source=SELF_STARTED,
                            from_span=True,
                            weight=SPAN_WEIGHT,
                        )
                    )
    return rows, unknown


def exposures(view: StoreView, start: datetime, end: datetime, tz: str = "UTC") -> Exposures:
    """The exposures of the local days from ``start`` to ``end``, with an input report.

    A measure done within 24 hours after an offered set that holds it is ``offered_set``
    (its id and state are kept); otherwise ``self_started``. A paced change gives the day's
    share as the dose. A substance's stomach state is the logged ``stomach``, else read
    from food in the 3 hours before it. Key signals: ``measure_log`` and ``food``; the
    report lists measures offered in the range and never logged.
    """
    zone = _zone(tz)
    first, last = _local_day(start, zone), _local_day(end, zone)
    lo, hi = _day_start(first, zone), _day_start(last + timedelta(days=1), zone)
    logs = [e for e in view.current("measure_log", lo, hi) if lo <= e.occurred_start < hi]
    # Food from a little before the range, so a substance at its start can still be read.
    food_window = [
        e
        for e in view.current("food", lo - STOMACH_WINDOW, hi)
        if lo - STOMACH_WINDOW <= e.occurred_start < hi
    ]
    food = [e for e in food_window if _is_exact_food(e) and _is_valid_food_payload(e.payload)]
    stomach_food = [e for e in food_window if _is_eligible_for_stomach(e)]
    meals = [e for e in food if lo <= e.occurred_start < hi]
    substances = [e for e in view.current("substance", lo, hi) if lo <= e.occurred_start < hi]
    sets = [s for s in view.offered_sets() if s.offered_at < hi]
    span_measure_rows, span_measure_unknown = _span_rows(view, "measure_log", first, last, tz)
    span_food_rows, span_food_unknown = _span_rows(view, "food", first, last, tz)
    rows = (
        _measure_rows(view, logs, sets, zone, tz)
        + _food_rows(view, meals, zone)
        + _substance_rows(substances, stomach_food, zone)
        + span_measure_rows
        + span_food_rows
    )
    rows.sort(key=lambda r: (r.day, r.kind, r.item_id or "", r.name or ""))

    logged = {e.payload["measure_id"] for e in logs}
    offered_here = [s for s in sets if lo <= s.offered_at < hi]
    offered_ids = {m["id"] for s in offered_here for m in s.record["members"]}
    unlogged = sorted(offered_ids - logged)
    used = []
    if logs:
        used.append(UsedInput("measure_log", sorted({e.source for e in logs}), 0.0))
    if meals:
        used.append(UsedInput("food", sorted({e.source for e in meals}), 0.0))
    if substances:
        used.append(UsedInput("substance", sorted({e.source for e in substances}), 0.0))
    missing = [MissingInput(f"measure_log:{i}", "not_logged", 0.0) for i in unlogged]
    if not logs:
        missing.append(MissingInput("measure_log", "not_logged", 0.0))
    if not meals:
        missing.append(MissingInput("food", "not_logged", 0.0))
    if span_measure_unknown:
        missing.append(MissingInput("measure_log", "span_p_on_unknown", 0.0))
    if span_food_unknown:
        missing.append(MissingInput("food", "span_p_on_unknown", 0.0))
    substance_rows = [r for r in rows if r.kind == SUBSTANCE]
    if any(r.stomach_inferred for r in substance_rows):
        used.append(UsedInput("stomach", ["inferred"], 0.0))
    if any(r.stomach is None and not r.stomach_inferred for r in substance_rows):
        missing.append(MissingInput("stomach", "not_logged", 0.0))
    confidence = 1 - len(unlogged) / len(offered_ids) if offered_ids else float(bool(rows))
    return Exposures(rows, InputReport(used, missing, confidence, "data" if used else "prior"))
