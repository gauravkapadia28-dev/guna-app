"""What the method portfolio forecasts: one outcome over one window (ADR-004 §3, "Targets").

A target's value over a window is the mean of the known values inside it, or the modal
label for a categorical target. The sign targets read the ``body_signs`` fields that
``kriyakala`` maps to a doṣa (the mapping is ours, not classical); the meal target reads
``food_after`` ratings at the time of the meal they refer to. Nothing known means ``None``, never zero (ADR-003 §3).

Windows are in the phone's local time, taken from the ``tz`` of his latest entry:

- ``next_day``: 04:00 on D+1 to 04:00 on D+2, for an origin on day D;
- ``coming_night``: 18:00 on D to 12:00 on D+1.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from collections import Counter
from collections.abc import Sequence
from dataclasses import dataclass, replace
from datetime import UTC, date, datetime, time, timedelta, tzinfo
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from ..coverage import InputReport, MissingInput, UsedInput, coverage, entry_count
from ..effect_checks import SCALES, check_rows
from ..kriyakala import body_sign_fields
from ..store import Entry, StoreView
from .outcomes import meal_heavy

#: The cut between one forecasting day and the next, in local time.
DAY_START = time(4, 0)
NIGHT_START, NIGHT_END = time(18, 0), time(12, 0)
#: Days of history the baselines read before an origin.
HISTORY_DAYS = 28


@dataclass(frozen=True)
class Target:
    """One outcome over one window.

    ``field`` is a payload field, or ``duration_hours`` for the length of a measured
    interval (an ``exact`` range). ``lo`` and ``hi`` bound a gaussian target's values (the catalogue
    range), for priors and the sigma floor.
    """

    id: str
    kind: str
    field: str
    agg: str
    window: str
    dist: str
    labels: tuple[str, ...] = ()
    lo: float = 0.0
    hi: float = 1.0
    #: Entry payload fields that must be false for the entry to count (naps, say).
    exclude_if: tuple[str, ...] = ()
    #: A sign target: the doṣa whose ``kriyakala`` body-sign fields are read (``field`` is a label).
    dosha: str = ""

    @property
    def span(self) -> float:
        """The width of the value range."""
        return self.hi - self.lo


PHASE_LABELS = tuple(str(n) for n in range(-4, 5))

TARGETS: tuple[Target, ...] = (
    Target("mood.next_day", "mood_moment", "mood", "mean", "next_day", "gaussian", lo=-3, hi=3),
    Target("energy.next_day", "mood_moment", "energy", "mean", "next_day", "gaussian", lo=-3, hi=3),
    Target(
        "phase.next_day", "phase_rating", "phase", "mode", "next_day", "categorical", PHASE_LABELS
    ),
    Target(
        "sleep_quality.night",
        "sleep",
        "quality",
        "mean",
        "coming_night",
        "gaussian",
        lo=1,
        hi=5,
        exclude_if=("nap",),
    ),
    Target(
        "sleep_hours.night",
        "sleep",
        "duration_hours",
        "sum",
        "coming_night",
        "gaussian",
        lo=0,
        hi=14,
        exclude_if=("nap",),
    ),
    *(
        Target(
            f"signs.{dosha}.next_day",
            "body_signs",
            f"signs.{dosha}",
            "mean",
            "next_day",
            "gaussian",
            lo=0,
            hi=3,
            dosha=dosha,
        )
        for dosha in ("vata", "pitta", "kapha")
    ),
    Target(
        "meal_after.heavy.next_day",
        "food_after",
        "effects",
        "share",
        "next_day",
        "gaussian",
        lo=0,
        hi=1,
    ),
    Target("bowel.next_day", "bowel", "bristol", "mean", "next_day", "gaussian", lo=1, hi=7),
)

#: The effect-check targets (ADR-010 §2): the felt level at a check, 0-3, one observation per
#: effect check with a known elapsed time. They are not daily, so the daily methods, the
#: ensemble and backtests never run on them; ``methods.effect`` and ``ledger`` do.
EFFECT_TARGETS: tuple[Target, ...] = tuple(
    Target(
        f"effect.{scale}.at_check",
        "effect_check",
        scale,
        "mean",
        "at_check",
        "gaussian",
        lo=0,
        hi=3,
    )
    for scale in SCALES
)
#: Every target the rotation judges methods on.
ALL_TARGETS: tuple[Target, ...] = (*TARGETS, *EFFECT_TARGETS)

_BY_ID = {t.id: t for t in ALL_TARGETS}


def is_effect(tgt: Target | str) -> bool:
    """Whether a target (or its id) is an effect-check target."""
    return (tgt if isinstance(tgt, str) else tgt.id) in {t.id for t in EFFECT_TARGETS}


def target(target_id: str) -> Target:
    """The target with this id. Raises ``KeyError`` for an unknown one."""
    return _BY_ID[target_id]


def _aware(moment: datetime) -> datetime:
    if moment.tzinfo is None or moment.utcoffset() is None:
        raise ValueError("datetimes must be timezone-aware")
    return moment


def local_zone(view: StoreView, before: datetime, kind: str | None = None) -> tzinfo:
    """The zone of his latest entry that occurred before ``before``; UTC if none.

    ``kind`` limits the search to one entry kind, which is much cheaper than reading
    every passive sample. A zone the phone can't load (no tz database yet) falls back
    to UTC.
    """
    _aware(before)
    recent = view.current(kind, before - timedelta(days=HISTORY_DAYS), before)
    recent = [e for e in recent if e.occurred_start <= before]
    if not recent:
        return UTC
    try:
        return ZoneInfo(recent[-1].tz)
    except (ZoneInfoNotFoundError, ValueError, OSError):
        return UTC


def day_window(tgt: Target, day: date, zone: tzinfo) -> tuple[datetime, datetime]:
    """The window that belongs to local ``day`` (its day, or the night that starts on it)."""
    nxt = day + timedelta(days=1)
    if tgt.window == "next_day":
        start, end = datetime.combine(day, DAY_START), datetime.combine(nxt, DAY_START)
    elif tgt.window == "coming_night":
        start, end = datetime.combine(day, NIGHT_START), datetime.combine(nxt, NIGHT_END)
    else:
        raise ValueError(f"unknown window {tgt.window!r}")
    return start.replace(tzinfo=zone).astimezone(UTC), end.replace(tzinfo=zone).astimezone(UTC)


def origin_day(origin: datetime, zone: tzinfo) -> date:
    """The local forecasting day an origin belongs to (days turn at 04:00)."""
    local = _aware(origin).astimezone(zone)
    return (local - timedelta(hours=DAY_START.hour, minutes=DAY_START.minute)).date()


def window_for(tgt: Target, origin: datetime, zone: tzinfo) -> tuple[datetime, datetime]:
    """The window a forecast made at ``origin`` is about."""
    day = origin_day(origin, zone)
    if tgt.window == "next_day":
        day += timedelta(days=1)
    return day_window(tgt, day, zone)


def _midpoint(entry: Entry) -> datetime:
    return entry.occurred_start + (entry.occurred_end - entry.occurred_start) / 2


def _sign_reading(tgt: Target, entry: Entry) -> float | None:
    """Mean over the entry's mapped fields, each read on the side ``kriyakala`` counts (0-3).

    ``thermal`` counts on its low side (``low_warmth``), so a warm reading is 0.
    """
    values = [
        max(0.0, float(value * side))
        for name, side in body_sign_fields(tgt.dosha)
        if isinstance(value := entry.payload.get(name), int) and not isinstance(value, bool)
    ]
    return sum(values) / len(values) if values else None


def _reading(tgt: Target, entry: Entry) -> float | str | None:
    if tgt.dosha:
        return _sign_reading(tgt, entry)
    if tgt.kind == "food_after":
        try:
            return _heavy(entry)
        except ValueError:
            return None
    if any(entry.payload.get(name) for name in tgt.exclude_if):
        return None
    if tgt.field == "duration_hours":
        # Any other range is the precision window, not a duration (ADR-003: unknown, never
        # invented). Passive and draft intervals are stored as ``exact``.
        if entry.precision != "exact":
            return None
        hours = (entry.occurred_end - entry.occurred_start) / timedelta(hours=1)
        return hours if hours > 0 else None
    value = entry.payload.get(tgt.field)
    if value is None or isinstance(value, bool):
        return None
    if tgt.dist == "categorical":
        label = str(value)
        return label if label in tgt.labels else None
    return float(value)


def _heavy(entry: Entry) -> float | None:
    """1 or 0 for a rating that says something about heaviness (``outcomes.meal_heavy``)."""
    effects = entry.payload.get("effects")
    rating = meal_heavy(effects) if isinstance(effects, list) else None
    return None if rating is None else float(rating)


def _entries(view: StoreView, tgt: Target, start: datetime, end: datetime) -> list[Entry]:
    """The live entries that can fall in ``[start, end)`` for ``tgt``.

    A ``food_after`` rating is placed at the time of the meal it refers to, whenever it
    was logged; a meal with several readable ratings counts once, by its latest. A rating
    whose meal is gone, or outside the span, is dropped.
    """
    if tgt.kind != "food_after":
        return view.current(tgt.kind, start, end)
    meals = {e.entry_id: e for e in view.current("food", start, end)}
    latest: dict[str, Entry] = {}
    for rating in view.current("food_after", start, None):
        meal = meals.get(str(rating.payload.get("meal")))
        try:
            known = meal is not None and _heavy(rating) is not None
        except ValueError:
            known = False
        if meal is not None and known:
            latest[meal.entry_id] = replace(
                rating, occurred_start=meal.occurred_start, occurred_end=meal.occurred_end
            )
    return list(latest.values())


def value_in(
    tgt: Target, entries: Sequence[Entry], start: datetime, end: datetime
) -> float | str | None:
    """The target's value from ``entries`` whose midpoint falls in ``[start, end)``.

    Mean for ``mean``, total for ``sum``, the most frequent label for ``mode`` (a tie
    goes to the latest of the tied labels). ``None`` when nothing is known.
    """
    found = [
        (entry, reading)
        for entry in entries
        if start <= _midpoint(entry) < end and (reading := _reading(tgt, entry)) is not None
    ]
    if not found:
        return None
    if tgt.dist == "categorical":
        counts = Counter(str(r) for _, r in found)
        top = max(counts.values())
        tied = [str(r) for _, r in found if counts[str(r)] == top]
        return tied[-1]
    numbers = [float(r) for _, r in found]
    return sum(numbers) if tgt.agg == "sum" else sum(numbers) / len(numbers)


def input_report(
    view: StoreView,
    tgt: Target,
    start: datetime,
    end: datetime,
    entries: Sequence[Entry],
    confidence: float,
    basis: str | None = None,
) -> InputReport:
    """The ADR-003 §4 report for reading ``tgt`` over ``[start, end)``.

    ``basis`` forces ``prior`` when a result fell back to it even though some data was used.
    """
    report = InputReport.build(
        {tgt.kind: coverage(view, tgt.kind, start, end, [])},
        {tgt.kind: sorted({e.source for e in entries})},
        confidence=confidence,
        entries={tgt.kind: entry_count(view, tgt.kind, start, end)},
    )
    return report if basis is None else replace(report, basis=basis)


def observe(
    view: StoreView, tgt: Target, window: tuple[datetime, datetime]
) -> tuple[float | str | None, InputReport]:
    """The target's value over ``window`` and the report of what it rested on."""
    start, end = (_aware(w) for w in window)
    if is_effect(tgt):
        return _observe_effect(view, tgt, start, end)
    entries = _entries(view, tgt, start, end)
    value = value_in(tgt, entries, start, end)
    return value, input_report(view, tgt, start, end, entries, 1.0 if value is not None else 0.0)


def _observe_effect(
    view: StoreView, tgt: Target, start: datetime, end: datetime
) -> tuple[float | None, InputReport]:
    """The rating of the effect check that began in ``[start, end)``, with its input report.

    Only a check with a known elapsed time counts; one without is left out and reported as
    ``coarse_time`` (ADR-010 §1). Several checks at one instant are averaged.
    """
    rows = [
        r
        for r in check_rows(view, start, end)
        if start <= r.check.occurred_start < end and r.reading(tgt.field) is not None
    ]
    timed = [r for r in rows if r.elapsed is not None]
    values = [float(r.reading(tgt.field) or 0.0) for r in timed]
    value = sum(values) / len(values) if values else None
    used = (
        [UsedInput("effect_check", sorted({r.check.source for r in timed}), 1.0)] if timed else []
    )
    missing = [MissingInput("effect_check", "coarse_time", 0.0)] if len(timed) < len(rows) else []
    report = InputReport(used, missing, 1.0 if value is not None else 0.0, "data")
    return value, report


@dataclass(frozen=True)
class History:
    """A target's known daily values before an origin, oldest first, and the report."""

    days: list[tuple[date, float | str]]
    input_report: InputReport


def history(view: StoreView, tgt: Target, origin: datetime, days: int = HISTORY_DAYS) -> History:
    """Daily values over the ``days`` before ``origin`` whose windows had ended by it.

    ``view`` should already be frozen at the origin (``store.as_of(origin)``), so only
    what had been logged by then is read.
    """
    zone = local_zone(view, origin, tgt.kind)
    first = origin_day(origin, zone) - timedelta(days=days)
    span_start = day_window(tgt, first, zone)[0]
    entries = _entries(view, tgt, span_start, origin)
    known: list[tuple[date, float | str]] = []
    for offset in range(days):
        day = first + timedelta(days=offset)
        start, end = day_window(tgt, day, zone)
        if end > origin:
            continue
        value = value_in(tgt, entries, start, end)
        if value is not None:
            known.append((day, value))
    report = input_report(view, tgt, span_start, origin, entries, min(len(known) / days, 1.0))
    return History(known, report)
