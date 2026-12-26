"""Which data exists, and what a result rested on (ADR-003 §3-4; engine/docs/coverage.md).

With ``include_spans``, days covered by day-span entries are known, with ``precision``
``"day_span"`` (ADR-008 §5).
Absence is derived when read; nothing here writes to the store.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from bisect import bisect_left, bisect_right
from collections.abc import Mapping, Sequence
from dataclasses import asdict, dataclass
from datetime import UTC, datetime, time, timedelta
from itertools import pairwise
from typing import Any
from zoneinfo import ZoneInfo

from .kinds import PASSIVE_KINDS
from .store.store import Heartbeat, StoreView

#: How long after a heartbeat the app counts as running.
HEARTBEAT_SPAN = timedelta(minutes=20)

#: Why a stretch is unknown. The order breaks ties in ``InputReport.build``.
REASONS = ("app_not_running", "source_off", "no_data", "not_logged")


@dataclass(frozen=True)
class Interval:
    """A half-open stretch ``[start, end)`` in UTC. ``reason`` is None when known.
    ``precision`` is ``"day_span"`` when the interval comes from a day-span entry."""

    start: datetime
    end: datetime
    status: str
    reason: str | None = None
    precision: str | None = None


def _utc(moment: datetime) -> datetime:
    if moment.tzinfo is None or moment.utcoffset() is None:
        raise ValueError("datetimes must be timezone-aware")
    return moment.astimezone(UTC)


class _Beats:
    """Heartbeats sorted by time, with lookups that bisect instead of scanning."""

    def __init__(self, signal: str, beats: Sequence[Heartbeat]) -> None:
        self.times = [b.at for b in beats]
        self.reports = [b for b in beats if b.signals and signal in b.signals]
        self.report_times = [b.at for b in self.reports]
        self.signal = signal

    def running(self, at: datetime) -> bool:
        """A beat at or before ``at`` within ``HEARTBEAT_SPAN``; the latest one decides."""
        i = bisect_right(self.times, at)
        return i > 0 and at < self.times[i - 1] + HEARTBEAT_SPAN

    def nearest_report(self, at: datetime) -> Heartbeat | None:
        """The report nearest ``at``; on a tie, the earliest (as ``min`` would pick)."""
        times = self.report_times
        if not times:
            return None
        i = bisect_left(times, at)
        candidates = []
        if i > 0:
            candidates.append(bisect_left(times, times[i - 1]))
        if i < len(times):
            candidates.append(i)
        best = min(candidates, key=lambda k: (abs(times[k] - at), k))
        return self.reports[best]


def _reason(at: datetime, beats: _Beats) -> str:
    """Why a passive signal has nothing from ``at``."""
    if not beats.running(at):
        return "app_not_running"
    nearest = beats.nearest_report(at)
    if nearest is not None and nearest.signals[beats.signal] != "ok":
        return "source_off"
    return "no_data"


def coverage(
    view: StoreView,
    signal: str,
    start: datetime,
    end: datetime,
    heartbeats: Sequence[Heartbeat],
    *,
    include_spans: bool = False,
) -> list[Interval]:
    """Tile ``[start, end)`` with known and unknown intervals for one entry kind.

    Known means inside the occurred range of a live, confirmed entry of that kind.
    When ``include_spans`` is true, days covered by ``day_span`` entries (and not in
    their ``except_days``) are also known and carry ``precision == "day_span"``.
    ``heartbeats`` only matter for passive kinds; include those from at least
    ``HEARTBEAT_SPAN`` before ``start``.
    """
    start, end = _utc(start), _utc(end)
    if end < start:
        raise ValueError("end is before start")
    if end == start:
        return []
    spans = [
        (max(e.occurred_start, start), min(e.occurred_end, end))
        for e in view.current(signal, start, end)
    ]
    spans = [(a, b) for a, b in spans if a < b]
    passive = signal in PASSIVE_KINDS
    beats = sorted(heartbeats, key=lambda b: b.at) if passive else []
    lookup = _Beats(signal, beats)

    if include_spans:
        span_day_entries = view.current(signal, start, end, include_spans=True)
        span_intervals: list[tuple[datetime, datetime]] = []
        for e in span_day_entries:
            if e.precision != "day_span":
                continue
            span_obj = e.payload.get("span")
            if not span_obj:
                continue
            zone = ZoneInfo(e.tz)
            first_local = e.occurred_start.astimezone(zone).date()
            last_local = e.occurred_end.astimezone(zone).date() - timedelta(days=1)
            except_set = set(span_obj.get("except_days", []))
            d = first_local
            while d <= last_local:
                if d.isoformat() not in except_set:
                    day_start = datetime.combine(d, time.min, tzinfo=zone).astimezone(UTC)
                    day_end = (day_start + timedelta(days=1)).astimezone(UTC)
                    a = max(day_start, start)
                    b = min(day_end, end)
                    if a < b:
                        span_intervals.append((a, b))
                d += timedelta(days=1)

        def _covered_ranges(spans_list, start, end):
            if not spans_list:
                return []
            cuts = {start, end}
            for s in spans_list:
                cuts.update((s[0], s[1]))
            edges = sorted(cuts)
            by_start = sorted(spans_list)
            reach = start
            nxt = 0
            found = []
            for a, b in pairwise(edges):
                while nxt < len(by_start) and by_start[nxt][0] <= a:
                    reach = max(reach, by_start[nxt][1])
                    nxt += 1
                if reach > a:
                    found.append((a, b))
            return found

        entry_covered = _covered_ranges(spans, start, end)
        span_covered = _covered_ranges(span_intervals, start, end)
        all_cuts = {start, end}
        for iv in entry_covered + span_covered:
            all_cuts.update((iv[0], iv[1]))
        for beat in beats:
            all_cuts.update(m for m in (beat.at, beat.at + HEARTBEAT_SPAN) if start < m < end)
        edges = sorted(all_cuts)
        entry_list = sorted(entry_covered, key=lambda x: x[0])
        span_list = sorted(span_covered, key=lambda x: x[0])
        entry_reach = start
        span_reach = start
        ei = 0
        si = 0
        found: list[Interval] = []
        for a, b in pairwise(edges):
            while ei < len(entry_list) and entry_list[ei][0] <= a:
                entry_reach = max(entry_reach, entry_list[ei][1])
                ei += 1
            while si < len(span_list) and span_list[si][0] <= a:
                span_reach = max(span_reach, span_list[si][1])
                si += 1
            if entry_reach > a:
                status, reason, precision = "known", None, None
            elif span_reach > a:
                status, reason, precision = "known", None, "day_span"
            else:
                status = "unknown"
                reason = _reason(a, lookup) if passive else "not_logged"
                precision = None
            if found and (found[-1].status, found[-1].reason, found[-1].precision) == (
                status,
                reason,
                precision,
            ):
                found[-1] = Interval(found[-1].start, b, status, reason, precision)
            else:
                found.append(Interval(a, b, status, reason, precision))
        return found

    # -- original logic when include_spans is False -----------------------------------
    cuts = {start, end}
    cuts.update(moment for span in spans for moment in span)
    for beat in beats:
        cuts.update(m for m in (beat.at, beat.at + HEARTBEAT_SPAN) if start < m < end)
    edges = sorted(cuts)

    # Every span end is an edge, so [a, b) lies in a span exactly when one covers a:
    # sweep the spans by start and keep the furthest end reached.
    by_start = sorted(spans)
    reach, nxt = start, 0
    found: list[Interval] = []
    for a, b in pairwise(edges):
        while nxt < len(by_start) and by_start[nxt][0] <= a:
            reach = max(reach, by_start[nxt][1])
            nxt += 1
        if reach > a:
            status, reason, precision = "known", None, None
        else:
            status = "unknown"
            reason = _reason(a, lookup) if passive else "not_logged"
            precision = None
        if found and (found[-1].status, found[-1].reason) == (status, reason):
            found[-1] = Interval(found[-1].start, b, status, reason, precision)
        else:
            found.append(Interval(a, b, status, reason, precision))
    return found


def entry_count(view: StoreView, signal: str, start: datetime, end: datetime) -> int:
    """Live, confirmed entries of a kind that fall in ``[start, end)``.

    Counts point readings too (an ``exact`` mood rating, an HRV sample), which
    cover no length in ``coverage``. Pass the result to ``InputReport.build`` so a
    signal made only of points still counts as used (ADR-003 §4).
    """
    start, end = _utc(start), _utc(end)
    return sum(
        1
        for e in view.current(signal, start, end)
        if e.occurred_start < end and (e.occurred_end > start or e.occurred_start >= start)
    )


def covered_fraction(intervals: Sequence[Interval]) -> float:
    """The known share of the intervals' total length, 0 if they have none."""
    total = sum((i.end - i.start for i in intervals), timedelta())
    if not total:
        return 0.0
    known = sum((i.end - i.start for i in intervals if i.status == "known"), timedelta())
    return known / total


def unknown_hours(intervals: Sequence[Interval]) -> float:
    """Total length of the unknown intervals, in hours."""
    gaps = sum((i.end - i.start for i in intervals if i.status == "unknown"), timedelta())
    return gaps / timedelta(hours=1)


@dataclass(frozen=True)
class UsedInput:
    """A signal a result used, and the share of the range it covered."""

    signal: str
    sources: list[str]
    coverage: float


@dataclass(frozen=True)
class MissingInput:
    """A signal with gaps: the main reason and the total unknown hours."""

    signal: str
    reason: str
    unknown_hours: float


@dataclass(frozen=True)
class InputReport:
    """The input report every derived result carries (ADR-003 §4)."""

    used: list[UsedInput]
    missing: list[MissingInput]
    confidence: float
    basis: str

    def __post_init__(self) -> None:
        if not 0 <= self.confidence <= 1:
            raise ValueError("confidence must be between 0 and 1")
        if self.basis not in ("data", "prior"):
            raise ValueError("basis must be data or prior")

    def to_json(self) -> dict[str, Any]:
        """The JSON shape of ADR-003 §4."""
        return asdict(self)

    @classmethod
    def build(
        cls,
        per_signal: Mapping[str, Sequence[Interval]],
        sources: Mapping[str, list[str]],
        confidence: float,
        entries: Mapping[str, int] | None = None,
    ) -> InputReport:
        """Report from each signal's coverage. A partly covered signal is in both lists.

        A signal counts as used when it has a known interval or, per ``entries``
        (from ``entry_count``), at least one entry. Point readings cover no length,
        so a signal made only of them is used with coverage 0 and still listed
        in ``missing``.
        """
        counts = entries or {}
        used: list[UsedInput] = []
        missing: list[MissingInput] = []
        for signal, intervals in per_signal.items():
            if counts.get(signal, 0) > 0 or any(i.status == "known" for i in intervals):
                used.append(
                    UsedInput(signal, list(sources.get(signal, [])), covered_fraction(intervals))
                )
            hours = {
                reason: unknown_hours([i for i in intervals if i.reason == reason])
                for reason in REASONS
            }
            if any(hours.values()):
                main = max(REASONS, key=hours.__getitem__)
                missing.append(MissingInput(signal, main, unknown_hours(intervals)))
        return cls(used, missing, confidence, "data" if used else "prior")
