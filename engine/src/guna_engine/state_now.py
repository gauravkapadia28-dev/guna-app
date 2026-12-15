"""One reading of the current state, so menus know which measures fit (stage 3).

The rule is ours, not classical: bands and a short slope over his own phase ratings, with
the two-lows reading (``two_lows``, a classical prior under test) naming the kind of low.
See ``docs/state.md``.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import statistics
from dataclasses import asdict, dataclass, field
from datetime import UTC, date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .coverage import InputReport, MissingInput, UsedInput
from .gunas import CHANNELS, guna_reading
from .store.store import Entry, StoreView
from .two_lows import LowReading, classify_low

PHASE_KIND = "phase_rating"
#: Local days, ending today, that are read.
WINDOW_DAYS = 7
#: The latest rating must be at most this many local days before today.
LATEST_MAX_AGE = 2
#: Earlier daily values the slope compares the latest one with.
SLOPE_DAYS = 3
#: A slope at least this large, either way, reads as rising or sliding.
SLOPE_STEP = 1.0
#: A latest value from this up is in the high band; below 0 is the low band.
HIGH_FROM = 2

#: The body doṣas a high or rising state may rest on, vāta before pitta (ours, ADR-012 §5).
HIGH_CHANNELS = ("vata", "pitta")

#: Two-lows label -> menu state. Other labels leave the state unknown.
LOW_STATES = {"depletion": "low_depletion", "obstruction": "low_obstruction"}
_LOW_TEXT = {
    "depletion": "Low, and the signs lean to depletion",
    "obstruction": "Low, and the signs lean to obstruction",
    "mixed": "Low, and the signs point both ways",
    "neither": "Low, with few signs of either depletion or obstruction",
    "unclear": "Low, and the signs don't say which kind",
}
_UNKNOWN_TEXT = "Not enough recent phase ratings to read a state."


@dataclass(frozen=True)
class StateReading:
    """The state read at one moment, and what it rested on."""

    #: One of ``measures.STATES``, or None: offer only what suits every state.
    state: str | None
    #: ``low``, ``rising``, ``sliding``, ``steady``, ``high`` or ``unknown``.
    band: str
    latest_phase: int | None
    latest_day: str | None
    slope: float | None
    #: The two-lows label, only when the band is low.
    low_kind: str | None
    text: str
    input_report: InputReport
    #: ``gunas.guna_reading(...).to_json()``: the mind's gunas and the body channels (ADR-012).
    guna: dict[str, Any] = field(default_factory=dict)
    #: Body doṣas the state may rest on, most likely first (ours; ADR-012 §5). Never one fixed.
    candidate_doshas: list[str] = field(default_factory=list)

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        return asdict(self)


def _zone(tz: str) -> ZoneInfo:
    try:
        return ZoneInfo(tz)
    except (ZoneInfoNotFoundError, ValueError, OSError):
        return ZoneInfo("UTC")


def _age(entry: Entry, now: datetime) -> int:
    """Local days from the entry's day to today, both in the entry's zone."""
    zone = _zone(entry.tz)
    return (now.astimezone(zone).date() - entry.occurred_start.astimezone(zone).date()).days


def _daily(view: StoreView, now: datetime) -> dict[date, Entry]:
    """The rating that counts for each local day of the window.

    Back-filled rows are left out: back-filled phase history trains state models only
    (ADR-001 §6).
    """
    days: dict[date, Entry] = {}
    # Two days of slack covers any zone; ``_age`` decides what is inside the window.
    rows = view.current(PHASE_KIND, now - timedelta(days=WINDOW_DAYS + 2), now)
    for entry in sorted(rows, key=lambda e: (e.occurred_start, e.logged_at, e.entry_id)):
        if entry.backfilled or entry.occurred_start > now:
            continue
        if 0 <= _age(entry, now) < WINDOW_DAYS:
            days[entry.occurred_start.astimezone(_zone(entry.tz)).date()] = entry
    return days


def _band(latest: int, slope: float) -> str:
    if latest < 0:
        return "low"
    if slope <= -SLOPE_STEP:
        return "sliding"
    if latest >= HIGH_FROM:
        return "high"
    return "rising" if slope >= SLOPE_STEP else "steady"


def _text(band: str, low_kind: str | None, slope: float | None, span: int) -> str:
    if band == "low":
        lead = _LOW_TEXT[low_kind or "unclear"]
    elif band == "steady":
        lead = (
            "Near the middle, with no earlier rating to compare"
            if slope is None
            else "Near the middle, without a clear rise or slide"
        )
    else:
        lead = band.capitalize()
    if span == 1:
        basis = "from today's phase rating"
    else:
        basis = f"from your phase ratings over the last {span} days"
    return f"{lead} ({basis})."


def candidate_doshas(band: str, guna_candidates: list[str]) -> list[str]:
    """Body doṣas a band may rest on (ours, ADR-012 §5): high or rising is not fixed to pitta.

    High or rising: vāta and pitta both (kapha is not a candidate there), those the guṇa
    reading names first. Low: vāta (the two-lows reading's lows), then any other named
    channel. Other bands: as named.
    """
    named = [c for c in guna_candidates if c in CHANNELS]
    if band in ("high", "rising"):
        first = [c for c in named if c in HIGH_CHANNELS]
        return first + [c for c in HIGH_CHANNELS if c not in first]
    if band == "low":
        return ["vata"] + [c for c in named if c != "vata"]
    return named


def _merge(report: InputReport, other: InputReport) -> InputReport:
    """``report`` with the used and missing inputs of ``other`` added, once per signal."""
    used, missing = list(report.used), list(report.missing)
    seen_used = {u.signal for u in used}
    seen_missing = {m.signal for m in missing}
    used += [u for u in other.used if u.signal not in seen_used]
    missing += [m for m in other.missing if m.signal not in seen_missing]
    return InputReport(used, missing, report.confidence, report.basis)


def _report(days: dict[date, Entry], used: bool, low: LowReading | None) -> InputReport:
    """``phase_rating`` as used or missing, with the two-lows report merged in (ADR-003 §4).

    ``confidence`` is the share of the window's days that have a rating.
    """
    known = min(len(days), WINDOW_DAYS)
    used_inputs: list[UsedInput] = []
    missing: list[MissingInput] = []
    if used:
        sources = sorted({e.source for e in days.values()})
        used_inputs.append(UsedInput(PHASE_KIND, sources, known / WINDOW_DAYS))
    if known < WINDOW_DAYS:
        missing.append(MissingInput(PHASE_KIND, "not_logged", (WINDOW_DAYS - known) * 24.0))
    if low is not None:
        used_inputs += low.input_report.used
        missing += low.input_report.missing
    return InputReport(used_inputs, missing, known / WINDOW_DAYS, "data" if used else "prior")


def state_now(view: StoreView, now: datetime) -> StateReading:
    """Read the current state from the last week's phase ratings (our rule, not classical).

    Missing ratings give an unknown state, never an error and never a default (ADR-003).
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    now = now.astimezone(UTC)
    days = _daily(view, now)
    guna = guna_reading(view, now)
    ordered = sorted(days, reverse=True)
    if not ordered or _age(days[ordered[0]], now) > LATEST_MAX_AGE:
        # The guna report is not merged here: with no state read, the report names only
        # the missing phase ratings.
        return StateReading(
            None,
            "unknown",
            None,
            None,
            None,
            None,
            _UNKNOWN_TEXT,
            _report(days, False, None),
            guna.to_json(),
            candidate_doshas("unknown", guna.candidates),
        )

    latest = int(days[ordered[0]].payload["phase"])
    earlier = ordered[1 : 1 + SLOPE_DAYS]
    slope = (
        latest - statistics.fmean(days[d].payload["phase"] for d in earlier) if earlier else None
    )
    band = _band(latest, slope or 0.0)
    low = classify_low(view, now) if band == "low" else None
    if low is not None:
        state = LOW_STATES.get(low.label)
    else:
        state = None if band == "steady" else band
    span = _age(days[earlier[-1] if earlier else ordered[0]], now) + 1
    low_kind = None if low is None else low.label
    return StateReading(
        state=state,
        band=band,
        latest_phase=latest,
        latest_day=ordered[0].isoformat(),
        slope=slope,
        low_kind=low_kind,
        text=_text(band, low_kind, slope, span),
        input_report=_merge(_report(days, True, low), guna.input_report),
        guna=guna.to_json(),
        candidate_doshas=candidate_doshas(band, guna.candidates),
    )
