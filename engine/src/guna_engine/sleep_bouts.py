"""Wake bouts inside a sleep (ADR-009 §3).

A ``sleep`` version can carry ``wake_bouts``: sorted, non-overlapping ``{start, end, from}``
items inside the sleep's own time. ``awakenings`` stays as he entered it; this module reads
the count from the bouts only when he gave none.

``phone_bouts`` derives bouts from screen sessions and unlocks by set rules (ADR-009 §2).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from typing import Any

from .coverage import HEARTBEAT_SPAN, InputReport, Interval, coverage, covered_fraction, entry_count
from .store.store import Heartbeat, StoreView

SIGNAL = "screen_session"
SOURCES = {SIGNAL: ["phone"]}


def sleep_awakenings(entry: Any) -> int | None:
    """``awakenings`` if he gave it, else the number of ``wake_bouts``, else ``None`` (unknown).

    ``entry`` is a store ``Entry`` or anything with a ``payload`` mapping. An empty bout list
    counts as 0: the bouts were looked for and none were found.
    """
    payload = entry.payload
    if payload.get("awakenings") is not None:
        return int(payload["awakenings"])
    if payload.get("wake_bouts") is not None:
        return len(payload["wake_bouts"])
    return None


def _z(moment: datetime) -> str:
    return moment.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


@dataclass(frozen=True)
class PhoneBouts:
    """Wake bouts derived from the phone (ADR-009 §2). ``awakenings`` is None when unknown."""

    status: str
    reason: str | None
    bouts: list[tuple[datetime, datetime]]
    awakenings: int | None
    unknown_minutes: float
    input_report: InputReport = field(repr=False)

    def to_json(self) -> dict[str, Any]:
        """The bridge shape: UTC ISO strings ending in Z, each bout ``from: phone``."""
        return {
            "status": self.status,
            "reason": self.reason,
            "bouts": [{"start": _z(a), "end": _z(b), "from": "phone"} for a, b in self.bouts],
            "awakenings": self.awakenings,
            "unknown_minutes": self.unknown_minutes,
            "input_report": self.input_report.to_json(),
        }


def _signals(view: StoreView, start: datetime, end: datetime) -> list[tuple[datetime, datetime]]:
    """Awake signals inside ``[start, end)``: clipped screen sessions and unlock instants."""
    found: list[tuple[datetime, datetime]] = []
    for entry in view.current("screen_session", start, end):
        a, b = max(entry.occurred_start, start), min(entry.occurred_end, end)
        if a < b:
            found.append((a, b))
    for entry in view.current("unlock", start - timedelta(seconds=1), end):
        t = entry.occurred_start
        if start <= t < end:
            found.append((t, t))
    return sorted(found)


def _merge(
    signals: Sequence[tuple[datetime, datetime]],
    merge: timedelta,
    margin: timedelta,
    end: datetime,
) -> list[tuple[datetime, datetime]]:
    """Group signals into bouts; each ends at its latest end plus ``margin``, clipped."""
    groups: list[list[datetime]] = []
    for a, b in signals:
        if groups and a - groups[-1][1] <= merge:
            groups[-1][1] = max(groups[-1][1], b)
        else:
            groups.append([a, b])
    return [(a, min(b + margin, end)) for a, b in groups]


def _collector_ran(
    unknown: Sequence[Interval], heartbeats: Sequence[Heartbeat], start: datetime, end: datetime
) -> bool:
    """True when the collector ran with the source on and just found nothing.

    Coverage calls that ``no_data`` (running, nothing arrived). It is ``no_events`` only when
    every gap is ``no_data`` and the heartbeats in the interval report the signal ``ok``.
    """
    if any(i.reason != "no_data" for i in unknown):
        return False
    reports = [
        b.signals[SIGNAL]
        for b in heartbeats
        if start - HEARTBEAT_SPAN <= b.at < end and b.signals and SIGNAL in b.signals
    ]
    return bool(reports) and all(r == "ok" for r in reports)


def phone_bouts(
    view: StoreView,
    start: datetime,
    end: datetime,
    heartbeats: Sequence[Heartbeat],
    merge_minutes: int = 5,
    margin_minutes: int = 2,
) -> PhoneBouts:
    """Wake bouts inside the sleep ``[start, end)`` from screen sessions and unlocks.

    Phone activity proves awake, never asleep: with no signals the result is
    ``no_phone_data`` and ``awakenings`` is None, never 0 (ADR-009 §2).
    """
    if not 1 <= merge_minutes <= 30:
        raise ValueError("merge_minutes must be from 1 to 30")
    if not 0 <= margin_minutes <= 10:
        raise ValueError("margin_minutes must be from 0 to 10")
    start, end = start.astimezone(UTC), end.astimezone(UTC)
    bouts = _merge(
        _signals(view, start, end),
        timedelta(minutes=merge_minutes),
        timedelta(minutes=margin_minutes),
        end,
    )
    intervals = coverage(view, "screen_session", start, end, heartbeats)
    unknown = [i for i in intervals if i.status == "unknown"]
    unknown_minutes = sum((i.end - i.start for i in unknown), timedelta()) / timedelta(minutes=1)
    counts = {"screen_session": entry_count(view, "screen_session", start, end)}
    report = InputReport.build(
        {"screen_session": intervals}, SOURCES, covered_fraction(intervals), counts
    )
    if bouts:
        return PhoneBouts("bouts", None, bouts, len(bouts), unknown_minutes, report)
    if not unknown or _collector_ran(unknown, heartbeats, start, end):
        reason: str | None = "no_events"
    else:
        reason = max(unknown, key=lambda i: i.end - i.start).reason
    return PhoneBouts("no_phone_data", reason, [], None, unknown_minutes, report)
