"""Night heart rate from heart-rate buckets inside confirmed sleep (stage 3).

Some sources (Samsung Health among them) write heart rate and sleep to Health Connect but
no HRV and no resting heart rate, so the engine would otherwise have no night body signal
from them. The lowest heart rate of the night is a standard resting-heart-rate proxy, so
this reading derives one from the ``heart_rate`` buckets tagged ``asleep`` inside a
confirmed sleep (ADR-009 §5), leaving out the wake bouts inside it. It is a derived signal
for later estimation; nothing consumes it yet.

The rule is ours, not classical. A night with too little heart-rate coverage, or no sleep
and heart rate at all, reads as unknown, never zero (ADR-003).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import statistics
from dataclasses import asdict, dataclass
from datetime import UTC, date, datetime, timedelta, tzinfo
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .coverage import InputReport, MissingInput, UsedInput
from .hr_tags import ASLEEP, HrTags, hr_tags
from .kinds import parse_utc
from .logical_day import logical_day
from .sleep_time import has_precise_sleep_interval
from .store.store import Entry, StoreView

SLEEP_KIND = "sleep"
HEART_RATE_KIND = "heart_rate"
#: Accepted ``days`` range, and its default.
MIN_DAYS = 3
MAX_DAYS = 60
DEFAULT_DAYS = 14
#: Length of one heart-rate bucket, in minutes.
BUCKET_MIN = 15
#: Share of a night's sleep that must hold buckets before a value is given.
MIN_COVERED = 0.5

_DAY = timedelta(days=1)


@dataclass(frozen=True)
class NightHr:
    """One night's heart rate. ``bpm_low`` and ``bpm_mean`` are ``None`` when unknown.

    ``mean_basis`` is ``"sample_weighted"`` when every usable bucket carries a positive
    integer sample count, ``"equal_buckets"`` when any usable bucket lacks one, and
    ``None`` when the night's heart rate is unknown (E3-2).
    """

    date: str
    bpm_low: float | None
    bpm_mean: float | None
    covered: float
    mean_basis: str | None = None


@dataclass(frozen=True)
class NightHrReading:
    """Night heart rate over the last ``days`` local nights."""

    days: int
    #: One entry per local day with a main sleep, oldest first.
    nights: list[NightHr]
    #: Nights whose ``bpm_low`` and ``bpm_mean`` are known.
    nights_known: int
    text: str
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        return asdict(self)


def _zone(view: StoreView, now: datetime) -> tzinfo:
    """The zone of his latest sleep entry before ``now``; UTC if none or unreadable."""
    recent = [
        e
        for e in view.current(SLEEP_KIND, now - timedelta(days=MAX_DAYS + 2), now)
        if e.occurred_start <= now
    ]
    if not recent:
        return UTC
    try:
        return ZoneInfo(recent[-1].tz)
    except (ZoneInfoNotFoundError, ValueError, OSError):
        return UTC


def _midnight(day: date, zone: tzinfo) -> datetime:
    return datetime(day.year, day.month, day.day, tzinfo=zone).astimezone(UTC)


def _main_sleeps(
    sleeps: list[Entry], zone: tzinfo, window: set[date], rollover_hour: int = 0
) -> dict[date, Entry]:
    """The longest sleep ending each window day, so a nap loses to the night."""
    longest: dict[date, Entry] = {}
    tz_name = getattr(zone, "key", None) or "UTC"
    for entry in sleeps:
        day = (
            logical_day(entry.occurred_end, tz_name, rollover_hour)
            if rollover_hour > 0
            else entry.occurred_end.astimezone(zone).date()
        )
        if day not in window:
            continue
        best = longest.get(day)
        if best is None or (
            entry.occurred_end - entry.occurred_start > best.occurred_end - best.occurred_start
        ):
            longest[day] = entry
    return longest


def _bpm(bucket: Entry) -> float | None:
    """The bucket's ``bpm_avg``, or ``None`` when it holds no usable number."""
    value = bucket.payload.get("bpm_avg")
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    return value


def _inside(buckets: list[Entry], sleep: Entry) -> list[Entry]:
    """The buckets whose whole interval lies inside ``sleep``."""
    return [
        bucket
        for bucket in buckets
        if bucket.occurred_start >= sleep.occurred_start
        and bucket.occurred_end <= sleep.occurred_end
    ]


def _z(moment: datetime) -> str:
    """``moment`` as the UTC ISO string ``hr_tags`` uses to name a bucket."""
    return moment.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def _asleep_buckets(buckets: list[Entry], tags: HrTags) -> list[Entry]:
    """The buckets ``hr_tags`` tagged ``asleep`` (ADR-009 §5)."""
    asleep = {(tag.start, tag.end) for tag in tags.tags if tag.tag == ASLEEP}
    return [b for b in buckets if (_z(b.occurred_start), _z(b.occurred_end)) in asleep]


def _wake_minutes(sleep: Entry) -> float:
    """The confirmed ``wake_bouts`` of ``sleep`` in minutes, skipping unreadable items."""
    total = timedelta()
    for item in sleep.payload.get("wake_bouts") or []:
        start, end = parse_utc(item.get("start")), parse_utc(item.get("end"))
        if start is not None and end is not None:
            total += end - start
    return total.total_seconds() / 60


def _samples(bucket: Entry) -> int | None:
    """The bucket's sample count when the source supplied one, else ``None`` (unknown)."""
    value = bucket.payload.get("samples")
    if isinstance(value, bool) or not isinstance(value, int) or value <= 0:
        return None
    return value


def _night(sleep: Entry, day: date, buckets: list[Entry]) -> NightHr:
    """One night's lowest and mean from deduplicated, whole buckets inside the sleep.

    Overlapping buckets from two sources resolve per 15-minute window: the bucket with more
    samples wins (ties keep the first). After deduplication, the mean is weighted by sample
    counts only if every usable bucket has a valid positive count; otherwise it uses the
    equal-bucket mean for that night and labels ``mean_basis = "equal_buckets"`` (E3-2).
    """
    inside = _inside(buckets, sleep)
    by_window: dict[tuple[datetime, datetime], Entry] = {}
    for bucket in inside:
        window = (bucket.occurred_start, bucket.occurred_end)
        kept = by_window.get(window)
        if kept is None or (_samples(bucket) or 0) > (_samples(kept) or 0):
            by_window[window] = bucket
    chosen = list(by_window.values())
    usable = [(value, _samples(bucket)) for bucket in chosen if (value := _bpm(bucket)) is not None]
    values = [value for value, _ in usable]
    length = (sleep.occurred_end - sleep.occurred_start).total_seconds() / 60
    asleep = length - _wake_minutes(sleep)
    covered = min(1.0, len(by_window) * BUCKET_MIN / asleep) if asleep > 0 else 0.0
    if covered < MIN_COVERED or not values:
        return NightHr(day.isoformat(), None, None, covered, None)
    counts = [samples for _, samples in usable if samples is not None]
    if len(counts) == len(usable):
        mean = sum(value * count for value, count in zip(values, counts, strict=True)) / sum(counts)
        mean_basis = "sample_weighted"
    else:
        mean = statistics.fmean(values)
        mean_basis = "equal_buckets"
    return NightHr(day.isoformat(), min(values), mean, covered, mean_basis)


def _report(
    days: int,
    mains: dict[date, Entry],
    nights: list[NightHr],
    buckets: list[Entry],
    known: int,
) -> InputReport:
    """``sleep`` and ``heart_rate`` as used or missing (ADR-003 §4)."""
    inputs: list[UsedInput] = []
    missing: list[MissingInput] = []
    if mains:
        sources = sorted({e.source for e in mains.values()})
        inputs.append(UsedInput(SLEEP_KIND, sources, len(mains) / days))
    if len(mains) < days:
        missing.append(MissingInput(SLEEP_KIND, "not_logged", (days - len(mains)) * 24.0))
    if buckets:
        sources = sorted({e.source for e in buckets})
        inputs.append(UsedInput(HEART_RATE_KIND, sources, known / days))
    # Missing heart-rate hours: the uncovered share of each known night, never a whole
    # day per night (ADR-003). With no sleep and no heart rate at all, the window is
    # wholly unknown.
    by_day = {night.date: night for night in nights}
    uncovered = 0.0
    for day, sleep in mains.items():
        night = by_day.get(day.isoformat())
        if night is None:
            continue
        hours = (sleep.occurred_end - sleep.occurred_start).total_seconds() / 3600
        uncovered += hours * (1.0 - night.covered)
    if not buckets and not mains:
        uncovered = days * 24.0
    if uncovered > 0:
        missing.append(MissingInput(HEART_RATE_KIND, "no_data", uncovered))
    return InputReport(inputs, missing, known / days, "data" if mains and buckets else "prior")


def _text(days: int, nights: list[NightHr], known: int) -> str:
    if not nights:
        return f"No sleep logged in the last {days} days, so night heart rate is unknown."
    if known == 0:
        return (
            f"Sleep is logged on {len(nights)} of the last {days} nights but no heart rate "
            "covered it, so night heart rate is unknown."
        )
    known_nights = [n for n in nights if n.bpm_low is not None]
    latest = known_nights[-1]
    low = latest.bpm_low
    assert low is not None  # the list holds only nights with a value
    where = "last night" if latest is nights[-1] else "the most recent night with data"
    return (
        f"Night heart rate known for {known} of {days} nights; "
        f"lowest about {round(low)} bpm {where}."
    )


def night_heart_rate(
    view: StoreView,
    now: datetime,
    days: int = DEFAULT_DAYS,
    *,
    tz: str | None = None,
    rollover_hour: int = 0,
) -> NightHrReading:
    """Night heart rate over the last ``days`` local nights ending today (``now``).

    Per local day the main sleep is the longest sleep ending that day; a nap is ignored.
    A night's ``bpm_low`` and ``bpm_mean`` come from the ``heart_rate`` buckets tagged
    ``asleep`` inside that sleep (ADR-009 §5), so buckets overlapping a wake bout are left
    out, and are ``null`` when those buckets cover under half of the sleep that is not a
    confirmed wake bout. No sleep, or no such heart rate, reads as unknown, never zero.
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    if not MIN_DAYS <= days <= MAX_DAYS:
        raise ValueError(f"days must be from {MIN_DAYS} to {MAX_DAYS}")
    now = now.astimezone(UTC)
    if tz is not None:
        try:
            zone: tzinfo = ZoneInfo(tz)
        except (ZoneInfoNotFoundError, ValueError, OSError):
            zone = UTC
    else:
        zone = _zone(view, now)
    tz_name = getattr(zone, "key", None) or "UTC"
    today = (
        logical_day(now, tz_name, rollover_hour)
        if rollover_hour > 0
        else now.astimezone(zone).date()
    )
    window = [today - timedelta(days=days - 1 - n) for n in range(days)]
    start = _midnight(window[0], zone)
    sleeps = [
        e
        for e in view.current(SLEEP_KIND, start - _DAY, now)
        if e.occurred_start < now
        and has_precise_sleep_interval(e)
        and e.payload.get("nap") is not True
    ]
    mains = _main_sleeps(sleeps, zone, set(window), rollover_hour=rollover_hour)
    buckets = list(view.current(HEART_RATE_KIND, start - _DAY, now))
    asleep = _asleep_buckets(buckets, hr_tags(view, start - _DAY, now))

    nights = [_night(mains[day], day, asleep) for day in window if day in mains]
    known = sum(1 for n in nights if n.bpm_low is not None)
    return NightHrReading(
        days=days,
        nights=nights,
        nights_known=known,
        text=_text(days, nights, known),
        input_report=_report(days, mains, nights, buckets, known),
    )
