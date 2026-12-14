"""Hunches: his dated guesses, scored later beside the engine (#339, ADR-010 §4).

A ``hunch`` says what he expects by ``check_by`` and how sure he is. This module reads
the entries as they now stand and works out each hunch's outcome and score on read;
nothing is stored, so an edit to the past flows through (hard rule 4). Nothing notifies
him when ``check_by`` arrives (hard rule 3): a result just shows up in the list.

The outcome rules and the references are ours (engine/docs/hunches.md). A hunch whose
outcome can't be judged stays unscored and is never read as "didn't happen" (ADR-003).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import math
from collections.abc import Sequence
from dataclasses import dataclass
from datetime import UTC, date, datetime, time, timedelta, tzinfo
from itertools import pairwise
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .analysis.changepoint import change_points
from .coverage import InputReport, MissingInput, UsedInput
from .kinds import parse_date
from .store import Entry, StoreView

HUNCH = "hunch"
OUTCOME = "hunch_outcome"
PHASE = "phase_rating"
PHASE_TARGET = "phase.next_day"
ENSEMBLE = "ensemble"
OTHER_SIGN = "other_sign"
#: Phase hunches: the direction of the turn each one expects.
DIRECTIONS = {"phase_turn_down": -1, "phase_turn_up": 1}
#: A turn is a rating at least this many steps from the last rating before the hunch.
TURN_STEP = 1
#: Fewer past windows than this and climatology is unknown.
MIN_WINDOWS = 5
#: Past windows are read this far back, and at most this many of the latest (ours).
CLIMATOLOGY_DAYS = 365
MAX_WINDOWS = 20
#: Days of ratings before a change day that its direction is judged against (ours).
BEFORE_DAYS = 14
#: ``p`` is clamped to this range before taking a log (ADR-010 §4).
P_MIN, P_MAX = 0.01, 0.99
#: How many of the latest scored hunches the rolling summary covers.
ROLLING = 10
#: Calibration bands, in points of confidence.
BANDS = ((0, 20), (20, 40), (40, 60), (60, 80), (80, 100))

#: ``status`` of a hunch in the results.
SCORED, PENDING, UNKNOWN, AWAITING = "scored", "pending", "unknown", "awaiting_outcome"
NO_VERSION = "logged_after_outcome"


@dataclass(frozen=True)
class HunchResult:
    """One hunch as scored now. ``outcome`` is ``happened``, ``did_not_happen`` or ``None``."""

    entry_id: str
    target: str
    confidence: int
    check_by: str
    status: str
    outcome: str | None
    outcome_at: datetime | None
    version: int | None
    brier: float | None
    log: float | None
    climatology: float | None
    ensemble: float | None

    def to_json(self) -> dict[str, Any]:
        """The bridge shape."""
        return {
            "entry_id": self.entry_id,
            "target": self.target,
            "confidence": self.confidence,
            "check_by": self.check_by,
            "status": self.status,
            "outcome": self.outcome,
            "outcome_at": None if self.outcome_at is None else _iso(self.outcome_at),
            "version": self.version,
            "brier": self.brier,
            "log": self.log,
            "climatology": self.climatology,
            "ensemble": self.ensemble,
        }


@dataclass(frozen=True)
class HunchResults:
    """Every hunch's result, the summaries and the input report."""

    hunches: list[HunchResult]
    last_10: dict[str, Any]
    all: dict[str, Any]
    calibration: list[dict[str, Any]]
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """The bridge shape."""
        return {
            "hunches": [h.to_json() for h in self.hunches],
            "last_10": self.last_10,
            "all": self.all,
            "calibration": self.calibration,
            "input_report": self.input_report.to_json(),
        }


def _iso(moment: datetime) -> str:
    return moment.astimezone(UTC).isoformat().replace("+00:00", "Z")


def brier(confidence: int, happened: bool) -> float:
    """``(p - y)²`` with ``p = confidence / 100``."""
    return (confidence / 100 - (1.0 if happened else 0.0)) ** 2


def log_score(confidence: int, happened: bool) -> float:
    """``ln(p)`` if it happened, else ``ln(1 - p)``, with ``p`` clamped to [0.01, 0.99]."""
    p = min(max(confidence / 100, P_MIN), P_MAX)
    return math.log(p if happened else 1 - p)


def _middle(entry: Entry) -> datetime:
    return entry.occurred_start + (entry.occurred_end - entry.occurred_start) / 2


def _ratings(view: StoreView, lo: datetime, hi: datetime) -> list[tuple[datetime, int, str]]:
    """Numeric phase ratings as ``(middle, value, source)``, in time order."""
    found = []
    for entry in view.current(PHASE, lo, hi):
        value = entry.payload.get("phase")
        if isinstance(value, bool) or not isinstance(value, int):
            continue
        found.append((_middle(entry), value, entry.source))
    return sorted(found)


def _zone(name: str) -> ZoneInfo:
    try:
        return ZoneInfo(name)
    except (ZoneInfoNotFoundError, ValueError, OSError) as err:
        raise ValueError(f"unknown time zone {name!r}") from err


def _day_start(day: date, zone: tzinfo) -> datetime:
    return datetime.combine(day, time(0), zone).astimezone(UTC)


@dataclass(frozen=True)
class _Turn:
    """What the rule found in one window: ``happened`` True/False, or ``None`` if unknown."""

    happened: bool | None
    at: datetime | None


def _change_turn(
    view: StoreView,
    ratings: Sequence[tuple[datetime, int, str]],
    direction: int,
    start: datetime,
    end: datetime,
    until: datetime,
    zone: tzinfo,
) -> datetime | None:
    """When a change point in the right direction, dated inside the window, is read.

    Its direction is the sign of the mean rating from the change day to ``until`` minus
    the mean of the ratings in the ``BEFORE_DAYS`` days before it (ours). The time is
    that of the first rating on or after the change day, else the window's end.
    """
    changes = change_points(view, until, "phase")["changes"]
    first_day, last_day = (
        start.astimezone(zone).date(),
        (end - timedelta(seconds=1)).astimezone(zone).date(),
    )
    for change in changes:
        day = date.fromisoformat(change["day"])
        if not first_day <= day <= last_day:
            continue
        cut = _day_start(day, zone)
        after = [v for t, v, _ in ratings if cut <= t <= until]
        before = [v for t, v, _ in ratings if cut - timedelta(days=BEFORE_DAYS) <= t < cut]
        if not after or not before:
            continue
        shift = sum(after) / len(after) - sum(before) / len(before)
        if shift * direction > 0:
            return next(t for t, _, _ in ratings if t >= cut)
    return None


def _phase_turn(
    view: StoreView,
    ratings: Sequence[tuple[datetime, int, str]],
    direction: int,
    start: datetime,
    end: datetime,
    now: datetime,
    zone: tzinfo,
) -> _Turn:
    """The outcome of a phase hunch over ``[start, end)`` as read at ``now`` (ADR-010 §4).

    Happened at the first rating at least one step from the last rating before ``start``
    in the hunch's direction, or when a change point dated in the window goes that way.
    Didn't happen once the window has ended with at least one rating in it and neither
    found. With no rating before ``start`` the rating rule can't be read, so only a
    change point can make it happen and the rest is unknown (ADR-003).
    """
    base = next((v for t, v, _ in reversed(ratings) if t < start), None)
    inside = [(t, v) for t, v, _ in ratings if start <= t < end and t <= now]
    if base is not None:
        for t, v in inside:
            if (v - base) * direction >= TURN_STEP:
                return _Turn(True, t)
    until = min(now, end)
    seen = [r for r in ratings if r[0] <= until]
    at = _change_turn(view, seen, direction, start, end, until, zone)
    if at is not None:
        return _Turn(True, at)
    if base is not None and now >= end and inside:
        return _Turn(False, end)
    return _Turn(None, None)


def _climatology(
    view: StoreView,
    ratings: Sequence[tuple[datetime, int, str]],
    direction: int,
    start: datetime,
    length: int,
    zone: tzinfo,
) -> float | None:
    """The share of past windows of ``length`` days with a turn, from data before ``start``.

    Windows are consecutive blocks of local days ending where the hunch's day starts,
    the latest ``MAX_WINDOWS`` within ``CLIMATOLOGY_DAYS``. A window the rule can't judge
    is left out. Fewer than ``MIN_WINDOWS`` judged windows give ``None``.
    """
    first = start.astimezone(zone).date()
    found: list[bool] = []
    for k in range(1, MAX_WINDOWS + 1):
        lo_day = first - timedelta(days=k * length)
        if (first - lo_day).days > CLIMATOLOGY_DAYS:
            break
        lo, hi = _day_start(lo_day, zone), _day_start(lo_day + timedelta(days=length), zone)
        turn = _phase_turn(view, ratings, direction, lo, hi, hi, zone)
        if turn.happened is not None:
            found.append(turn.happened)
    return None if len(found) < MIN_WINDOWS else sum(found) / len(found)


def _turn_probability(dist: dict[str, Any], base: int, direction: int) -> float | None:
    probs = dist.get("probs")
    if dist.get("type") != "categorical" or not isinstance(probs, dict):
        return None
    total = 0.0
    for label, p in probs.items():
        try:
            if (int(label) - base) * direction >= TURN_STEP:
                total += float(p)
        except (TypeError, ValueError):
            return None
    return min(total, 1.0)


def _ensemble(
    view: StoreView, base: int | None, direction: int, start: datetime, end: datetime
) -> float | None:
    """The ensemble's chance of a turn in the window, if its stored forecasts cover it.

    The forecasts are one day ahead, so each day uses its own earliest prospective
    ensemble forecast. The chance of at least one turn is ``1 - Π(1 - pᵢ)``, treating the
    days as independent (ours). Any gap in the window gives ``None``.
    """
    if base is None:
        return None
    earliest: dict[datetime, Any] = {}
    for f in view.forecasts(target=PHASE_TARGET, method=ENSEMBLE, mode="prospective"):
        if f.window_end > start and f.window_start < end:
            earliest.setdefault(f.window_start, f)
    days = [earliest[k] for k in sorted(earliest)]
    if not days or days[0].window_start > start or days[-1].window_end < end:
        return None
    if any(a.window_end < b.window_start for a, b in pairwise(days)):
        return None
    none_of_them = 1.0
    for f in days:
        p = _turn_probability(f.distribution, base, direction)
        if p is None:
            return None
        none_of_them *= 1 - p
    return 1 - none_of_them


def _outcome_entry(outcomes: Sequence[Entry], hunch_id: str) -> Entry | None:
    """The latest live ``hunch_outcome`` naming ``hunch_id``."""
    named = [o for o in outcomes if o.payload.get("hunch") == hunch_id]
    return max(named, key=lambda o: (o.logged_at, o.entry_id), default=None)


def _window(
    version: Entry, zone_name: str | None
) -> tuple[datetime, datetime, tzinfo, date] | None:
    """The window ``[occurred start, end of the check_by local day)`` of one version."""
    check_by = parse_date(version.payload.get("check_by"))
    if check_by is None:
        return None
    zone = _zone(zone_name or version.tz)
    end = _day_start(check_by + timedelta(days=1), zone)
    if end <= version.occurred_start:
        return None
    return version.occurred_start, end, zone, check_by


def _latest_before(versions: Sequence[Entry], moment: datetime) -> Entry | None:
    """The hunch's latest version logged before ``moment``."""
    before = [v for v in versions if v.logged_at < moment]
    return max(before, key=lambda v: v.version, default=None)


def _judge_phase(
    view: StoreView, versions: Sequence[Entry], now: datetime, zone_name: str | None
) -> tuple[Entry, _Turn, str | None]:
    """The version that scores, its turn, and why there is none (``None`` if there is).

    The window comes from a version, and the outcome time decides which version scores.
    So start with the latest version and step back to the one logged before the outcome
    time of the version under test, until the two agree (ADR-010 §4).
    """
    candidate = versions[-1]
    turn = _Turn(None, None)
    for _ in range(len(versions) + 1):
        win = _window(candidate, zone_name)
        direction = DIRECTIONS[candidate.payload["target"]]
        if win is None:
            return candidate, _Turn(None, None), None
        start, end, zone, _ = win
        ratings = _ratings(view, start - timedelta(days=CLIMATOLOGY_DAYS), min(now, end))
        turn = _phase_turn(view, ratings, direction, start, end, now, zone)
        if turn.at is None:
            return candidate, _Turn(None, None), None
        chosen = _latest_before(versions, turn.at)
        if chosen is None:
            return candidate, turn, NO_VERSION
        if chosen.version == candidate.version:
            return candidate, turn, None
        candidate = chosen
    return candidate, turn, None


def _result(
    hunch: Entry, version: Entry, status: str, turn: _Turn, refs: tuple[float | None, ...]
) -> HunchResult:
    confidence = int(version.payload["confidence"])
    happened = turn.happened
    scored = status == SCORED and happened is not None
    return HunchResult(
        entry_id=hunch.entry_id,
        target=str(version.payload["target"]),
        confidence=confidence,
        check_by=str(version.payload["check_by"]),
        status=status,
        outcome=None if happened is None else ("happened" if happened else "did_not_happen"),
        outcome_at=turn.at,
        version=version.version if scored else None,
        brier=brier(confidence, happened) if scored and happened is not None else None,
        log=log_score(confidence, happened) if scored and happened is not None else None,
        climatology=refs[0] if scored else None,
        ensemble=refs[1] if scored else None,
    )


def _score_one(
    view: StoreView,
    hunch: Entry,
    outcomes: Sequence[Entry],
    now: datetime,
    zone_name: str | None,
) -> tuple[HunchResult, int]:
    """One hunch's result, and the number of its window's days with no rating (unknown)."""
    versions = view.history(hunch.entry_id)
    if hunch.payload.get("target") == OTHER_SIGN:
        said = _outcome_entry(outcomes, hunch.entry_id)
        if said is None:
            return _result(hunch, hunch, AWAITING, _Turn(None, None), (None, None)), 0
        at = said.occurred_start
        chosen = _latest_before(versions, at)
        turn = _Turn(bool(said.payload.get("happened")), at)
        if chosen is None:
            return _result(hunch, hunch, NO_VERSION, turn, (None, None)), 0
        return _result(hunch, chosen, SCORED, turn, (None, None)), 0
    version, turn, why = _judge_phase(view, versions, now, zone_name)
    win = _window(version, zone_name)
    if win is None:
        return _result(hunch, version, UNKNOWN, _Turn(None, None), (None, None)), 0
    start, end, zone, check_by = win
    if turn.at is None:
        known = {t.astimezone(zone).date() for t, _, _ in _ratings(view, start, min(now, end))}
        days = (min(now, end) - start).days + 1
        status = PENDING if now < end else UNKNOWN
        return _result(hunch, version, status, turn, (None, None)), max(0, days - len(known))
    if why is not None:
        return _result(hunch, version, why, turn, (None, None)), 0
    direction = DIRECTIONS[str(version.payload["target"])]
    length = (check_by - start.astimezone(zone).date()).days + 1
    ratings = _ratings(view, start - timedelta(days=CLIMATOLOGY_DAYS), start)
    base = next((v for t, v, _ in reversed(ratings) if t < start), None)
    refs = (
        _climatology(view, ratings, direction, start, length, zone),
        _ensemble(view, base, direction, start, end),
    )
    return _result(hunch, version, SCORED, turn, refs), 0


def _mean(values: Sequence[float]) -> float | None:
    return sum(values) / len(values) if values else None


def _summary(scored: Sequence[HunchResult]) -> dict[str, Any]:
    """Mean Brier for him, climatology and the ensemble over ``scored``.

    Each reference is averaged over the hunches it exists for, beside his own mean on
    those same hunches, so the two can be compared fairly.
    """

    def outcome(h: HunchResult) -> bool:
        return h.outcome == "happened"

    summary: dict[str, Any] = {
        "n": len(scored),
        "brier": _mean([h.brier for h in scored if h.brier is not None]),
    }
    for name in ("climatology", "ensemble"):
        have = [h for h in scored if getattr(h, name) is not None]
        summary[name] = {
            "n": len(have),
            "brier": _mean([(getattr(h, name) - outcome(h)) ** 2 for h in have]),
            "him_on_same": _mean([h.brier for h in have if h.brier is not None]),
        }
    return summary


def _calibration(scored: Sequence[HunchResult]) -> list[dict[str, Any]]:
    """Five 20-point bands of confidence: how many, mean confidence, share that happened."""
    bands = []
    for index, (lo, hi) in enumerate(BANDS):
        last = index == len(BANDS) - 1
        inside = [h for h in scored if lo <= h.confidence < hi or (last and h.confidence == hi)]
        bands.append(
            {
                "low": lo,
                "high": hi,
                "n": len(inside),
                "mean_confidence": _mean([float(h.confidence) for h in inside]),
                "share_happened": _mean([float(h.outcome == "happened") for h in inside]),
            }
        )
    return bands


def _report(results: Sequence[HunchResult], unknown_days: int, sources: set[str]) -> InputReport:
    """What the results rested on: his ratings, his outcomes, and unrated days."""
    used: list[UsedInput] = []
    phase = [h for h in results if h.target in DIRECTIONS and h.status == SCORED]
    if phase:
        used.append(UsedInput(PHASE, sorted(sources), 1.0))
    said = [h for h in results if h.target == OTHER_SIGN and h.status == SCORED]
    if said:
        used.append(UsedInput(OUTCOME, ["manual"], 1.0))
    missing = [MissingInput(PHASE, "not_logged", unknown_days * 24.0)] if unknown_days else []
    scored = sum(1 for h in results if h.status == SCORED)
    share = scored / len(results) if results else 0.0
    return InputReport(used, missing, share, "data" if scored else "prior")


def score_hunches(view: StoreView, now: datetime, tz: str | None = None) -> HunchResults:
    """Every live hunch with its outcome, scores and references, as read at ``now``.

    ``tz`` names the zone whose local day ends a hunch's ``check_by``; by default each
    hunch uses the zone it was logged in. An unknown zone raises ``ValueError``. A hunch
    whose outcome can't be judged is listed with ``status`` ``pending``, ``unknown`` or
    ``awaiting_outcome`` and no score. Nothing is stored and nothing is notified.
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    if tz is not None:
        _zone(tz)
    outcomes = view.current(OUTCOME, None, now)
    results: list[HunchResult] = []
    unknown_days = 0
    for hunch in view.current(HUNCH, None, None):
        result, gap = _score_one(view, hunch, outcomes, now, tz)
        results.append(result)
        unknown_days += gap
    scored = sorted(
        (h for h in results if h.status == SCORED),
        key=lambda h: (h.outcome_at or now, h.entry_id),
    )
    sources = {e.source for e in view.current(PHASE, None, now)} if scored else set()
    return HunchResults(
        hunches=results,
        last_10=_summary(scored[-ROLLING:]),
        all=_summary(scored),
        calibration=_calibration(scored),
        input_report=_report(results, unknown_days, sources),
    )
