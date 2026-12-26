"""Heart-rate buckets tagged by sleep (ADR-009 §5).

Each ``heart_rate`` bucket in a range is labelled ``asleep``, ``awake_in_sleep``,
``awake`` or left untagged (``None``). Phone activity proves awake, never asleep, and a
bucket that straddles a sleep's start or end is unknown, never assumed (ADR-009 §5).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from dataclasses import asdict, dataclass
from datetime import UTC, datetime
from typing import Any

from .coverage import InputReport, MissingInput, UsedInput
from .kinds import parse_utc
from .sleep_time import has_precise_sleep_interval
from .store.store import Entry, StoreView

HEART_RATE_KIND = "heart_rate"
SLEEP_KIND = "sleep"
SCREEN_KIND = "screen_session"
UNLOCK_KIND = "unlock"

ASLEEP = "asleep"
AWAKE_IN_SLEEP = "awake_in_sleep"
AWAKE = "awake"


def _z(moment: datetime) -> str:
    return moment.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def _bpm(bucket: Entry) -> float | None:
    """The bucket's ``bpm_avg``, or ``None`` when it holds no usable number."""
    value = bucket.payload.get("bpm_avg")
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    return value


def _bouts(sleep: Entry) -> list[tuple[datetime, datetime]]:
    """The sleep's ``wake_bouts`` as UTC pairs, skipping any unreadable item."""
    found: list[tuple[datetime, datetime]] = []
    for item in sleep.payload.get("wake_bouts") or []:
        start, end = parse_utc(item.get("start")), parse_utc(item.get("end"))
        if start is not None and end is not None:
            found.append((start, end))
    return found


def _overlaps(a_start: datetime, a_end: datetime, b_start: datetime, b_end: datetime) -> bool:
    """True when the two half-open intervals share any time."""
    return a_start < b_end and b_start < a_end


def _inside(bucket: Entry, sleep: Entry) -> str:
    """``awake_in_sleep`` when the bucket touches a bout, else ``asleep``."""
    for start, end in _bouts(sleep):
        if _overlaps(bucket.occurred_start, bucket.occurred_end, start, end):
            return AWAKE_IN_SLEEP
    return ASLEEP


def _tag(
    bucket: Entry, sleeps: list[Entry], screens: list[Entry], unlocks: list[Entry]
) -> str | None:
    """The bucket's tag by ADR-009 §5, or ``None`` when it is unknown."""
    start, end = bucket.occurred_start, bucket.occurred_end
    for sleep in sleeps:
        if start >= sleep.occurred_start and end <= sleep.occurred_end:
            return _inside(bucket, sleep)
    for sleep in sleeps:
        if _overlaps(start, end, sleep.occurred_start, sleep.occurred_end):
            return None
    for screen in screens:
        if _overlaps(start, end, screen.occurred_start, screen.occurred_end):
            return AWAKE
    for unlock in unlocks:
        if start <= unlock.occurred_start < end:
            return AWAKE
    return None


@dataclass(frozen=True)
class HrTag:
    """One tagged heart-rate bucket. ``tag`` is ``None`` when unknown."""

    start: str
    end: str
    bpm_avg: float | None
    tag: str | None


@dataclass(frozen=True)
class HrTags:
    """Every heart-rate bucket in a range, tagged by sleep (ADR-009 §5)."""

    tags: list[HrTag]
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """The bridge shape: UTC ISO strings ending in Z, plus the input report."""
        return {
            "tags": [asdict(tag) for tag in self.tags],
            "input_report": self.input_report.to_json(),
        }


def _report(
    start: datetime, end: datetime, buckets: list[Entry], sleeps: list[Entry]
) -> InputReport:
    """``heart_rate`` and ``sleep`` as used or missing (ADR-003 §4)."""
    hours = (end - start).total_seconds() / 3600
    used: list[UsedInput] = []
    missing: list[MissingInput] = []
    if buckets:
        used.append(UsedInput(HEART_RATE_KIND, sorted({e.source for e in buckets}), 1.0))
    else:
        missing.append(MissingInput(HEART_RATE_KIND, "no_data", hours))
    if sleeps:
        used.append(UsedInput(SLEEP_KIND, sorted({e.source for e in sleeps}), 1.0))
    else:
        missing.append(MissingInput(SLEEP_KIND, "not_logged", hours))
    return InputReport(used, missing, 1.0 if buckets else 0.0, "data" if buckets else "prior")


def hr_tags(view: StoreView, start: datetime, end: datetime) -> HrTags:
    """Tag every ``heart_rate`` bucket in ``[start, end)`` by sleep (ADR-009 §5).

    A bucket wholly inside a confirmed, exact-interval sleep overlapping ``[start, end)``
    is ``awake_in_sleep`` when it overlaps one of that sleep's ``wake_bouts``, else
    ``asleep``. A bucket that straddles a sleep's start or end is untagged. Outside every
    eligible sleep a bucket is ``awake`` when it overlaps a ``screen_session`` or contains
    an ``unlock``, else untagged. Unconfirmed sleep drafts, non-exact or zero-length sleep
    entries, and boundary-only sleeps (ending at ``start`` or starting at ``end``) count
    for nothing in both tags and ``input_report``. Exact naps remain eligible.
    """
    start, end = start.astimezone(UTC), end.astimezone(UTC)
    buckets = view.current(HEART_RATE_KIND, start, end)
    sleeps = [
        e
        for e in view.current(SLEEP_KIND, start, end)
        if has_precise_sleep_interval(e)
        and _overlaps(
            e.occurred_start.astimezone(UTC),
            e.occurred_end.astimezone(UTC),
            start,
            end,
        )
    ]
    screens = view.current(SCREEN_KIND, start, end)
    unlocks = view.current(UNLOCK_KIND, start, end)
    tags = [
        HrTag(
            start=_z(bucket.occurred_start),
            end=_z(bucket.occurred_end),
            bpm_avg=_bpm(bucket),
            tag=_tag(bucket, sleeps, screens, unlocks),
        )
        for bucket in buckets
    ]
    return HrTags(tags=tags, input_report=_report(start, end, buckets, sleeps))
