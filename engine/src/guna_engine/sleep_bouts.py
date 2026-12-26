"""Wake bouts inside a sleep (ADR-009 §3).

A ``sleep`` version can carry ``wake_bouts``: sorted, non-overlapping ``{start, end, from}``
items inside the sleep's own time. ``awakenings`` stays as he entered it; this module reads
the count from the bouts only when he gave none.

``phone_bouts`` derives bouts from screen sessions and unlocks by set rules (ADR-009 §2).
``sleep_night`` shows his entry, the phone's bouts and Health Connect's side by side, never
averaged (ADR-009 §4).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from typing import Any

from .coverage import (
    HEARTBEAT_SPAN,
    InputReport,
    Interval,
    MissingInput,
    UsedInput,
    coverage,
    covered_fraction,
    entry_count,
)
from .kinds import parse_utc
from .sleep_time import has_precise_sleep_interval
from .store.store import Entry, Heartbeat, NotFoundError, StoreView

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


def _validate_window(merge_minutes: int, margin_minutes: int) -> None:
    if not 1 <= merge_minutes <= 30:
        raise ValueError("merge_minutes must be from 1 to 30")
    if not 0 <= margin_minutes <= 10:
        raise ValueError("margin_minutes must be from 0 to 10")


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
    _validate_window(merge_minutes, margin_minutes)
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


HC_PREFIX = "hc:sleep:"
Bouts = list[tuple[datetime, datetime]]


def _parsed_bouts(entry: Entry) -> list[tuple[datetime, datetime, Any]]:
    """The readable ``wake_bouts`` of a sleep version, each with its ``from``."""
    found: list[tuple[datetime, datetime, Any]] = []
    for item in entry.payload.get("wake_bouts") or []:
        a, b = parse_utc(item["start"]), parse_utc(item["end"])
        if a is not None and b is not None:
            found.append((a, b, item.get("from")))
    return found


def _bouts_of(entry: Entry) -> Bouts:
    """The ``wake_bouts`` of a sleep version as (start, end) pairs; ``[]`` when it has none."""
    return [(a, b) for a, b, _ in _parsed_bouts(entry)]


def _bouts_json(entry: Entry) -> list[dict[str, Any]]:
    """The entry's ``wake_bouts`` for the bridge, times as UTC text ending in Z."""
    return [{"start": _z(a), "end": _z(b), "from": src} for a, b, src in _parsed_bouts(entry)]


def _overlap(
    a: Sequence[tuple[datetime, datetime]], b: Sequence[tuple[datetime, datetime]]
) -> float:
    """Minutes inside a bout of ``a`` and a bout of ``b`` (each list non-overlapping)."""
    total = timedelta()
    for a0, a1 in a:
        for b0, b1 in b:
            total += max(timedelta(), min(a1, b1) - max(a0, b0))
    return total / timedelta(minutes=1)


def _minutes(bouts: Sequence[tuple[datetime, datetime]]) -> float:
    return sum((b - a for a, b in bouts), timedelta()) / timedelta(minutes=1)


def _agreement(sources: dict[str, Bouts]) -> list[dict[str, Any]]:
    """One item per pair of sources that both have a bout; never an average (ADR-009 §4)."""
    names = [n for n in ("entry", "phone", "health_connect") if sources.get(n)]
    items: list[dict[str, Any]] = []
    for i, first in enumerate(names):
        for second in names[i + 1 :]:
            a, b = sources[first], sources[second]
            minutes_a, minutes_b = _minutes(a), _minutes(b)
            both = _overlap(a, b)
            union = minutes_a + minutes_b - both
            # Zero-length bouts only: there is no time to share, so the share is unknown.
            share = both / union if union > 0 else None
            items.append(
                {
                    "pair": [first, second],
                    "counts": [len(a), len(b)],
                    "wake_minutes": [minutes_a, minutes_b],
                    "overlap_share": None if share is None else round(share, 2),
                    "disagree": abs(len(a) - len(b)) > 1 or (share is not None and share < 0.5),
                }
            )
    return items


def _hc_record(view: StoreView, entry: Entry) -> Entry | None:
    """The Health Connect sleep (draft or confirmed) overlapping ``entry`` most, if any."""
    start, end = entry.occurred_start, entry.occurred_end
    best: tuple[float, Entry] | None = None
    for other in [*view.current("sleep", start, end), *view.drafts()]:
        if other.kind != "sleep" or other.entry_id == entry.entry_id:
            continue
        if not (other.external_ref or "").startswith(HC_PREFIX):
            continue
        if not has_precise_sleep_interval(other):
            continue
        minutes = (min(end, other.occurred_end) - max(start, other.occurred_start)) / timedelta(
            minutes=1
        )
        if minutes > 0 and (best is None or minutes > best[0]):
            best = (minutes, other)
    return None if best is None else best[1]


def sleep_night(
    view: StoreView,
    entry_id: str,
    heartbeats: Sequence[Heartbeat],
    merge_minutes: int = 5,
    margin_minutes: int = 2,
) -> dict[str, Any]:
    """His sleep, the phone's bouts and Health Connect's, side by side (ADR-009 §4).

    Raises ``NotFoundError`` when ``entry_id`` is unknown, retracted or not a sleep. The
    sources are never merged or averaged; ``agreement`` only compares each pair that has bouts.
    """
    _validate_window(merge_minutes, margin_minutes)
    entry = view.history(entry_id)[-1]
    if entry.kind != "sleep" or entry.retracted:
        raise NotFoundError(entry_id)
    entry_json = {
        "entry_id": entry.entry_id,
        "version": entry.version,
        "start": _z(entry.occurred_start),
        "end": _z(entry.occurred_end),
        "awakenings": sleep_awakenings(entry),
        "wake_bouts": _bouts_json(entry),
        "confirmed": entry.confirmed,
        "source": entry.source,
    }
    if not has_precise_sleep_interval(entry):
        report = InputReport(
            used=[UsedInput("sleep", [entry.source], 0.0)],
            missing=[MissingInput("sleep_interval", "interval_unknown", 0.0)],
            confidence=0.0,
            basis="data",
        )
        return {
            "entry": entry_json,
            "interval_available": False,
            "phone": {
                "status": "no_phone_data",
                "reason": "interval_unknown",
                "bouts": [],
                "awakenings": None,
                "unknown_minutes": None,
            },
            "health_connect": None,
            "agreement": [],
            "input_report": report.to_json(),
        }
    phone = phone_bouts(
        view, entry.occurred_start, entry.occurred_end, heartbeats, merge_minutes, margin_minutes
    )
    hc = _hc_record(view, entry)
    phone_json = phone.to_json()
    phone_json.pop("input_report")  # the night's report below carries it
    used = list(phone.input_report.used)
    used.append(UsedInput("sleep", [entry.source], 1.0))
    missing = list(phone.input_report.missing)
    hours = (entry.occurred_end - entry.occurred_start) / timedelta(hours=1)
    if hc is None:
        missing.append(MissingInput("health_connect_sleep", "no_data", hours))
    else:
        used.append(UsedInput("health_connect_sleep", ["health_connect"], 1.0))
    report = InputReport(used, missing, phone.input_report.confidence, "data")
    return {
        "entry": entry_json,
        "interval_available": True,
        "phone": phone_json,
        "health_connect": None
        if hc is None
        else {
            "entry_id": hc.entry_id,
            "start": _z(hc.occurred_start),
            "end": _z(hc.occurred_end),
            "awakenings": sleep_awakenings(hc),
            "wake_bouts": _bouts_json(hc),
            "confirmed": hc.confirmed,
        },
        "agreement": _agreement(
            {
                "entry": _bouts_of(entry),
                "phone": phone.bouts,
                "health_connect": [] if hc is None else _bouts_of(hc),
            }
        ),
        "input_report": report.to_json(),
    }
