"""Sleep regularity scores from logged sleep (stage 3; ``docs/regularity.md``).

Two readings over the last local days:

* the Sleep Regularity Index, SRI = 200 x P(asleep-state agrees 24 h apart) - 100
  (Phillips AJK et al. 2017, "Irregular sleep/wake patterns are associated with poorer
  academic performance and delayed circadian and sleep/wake timing", Sci Rep 7:3216);
* the spread of wake time, bedtime and mid-sleep of the main sleep of each day. Sleep
  regularity predicted mortality better than sleep duration (Windred DP et al. 2024,
  "Sleep regularity is a stronger predictor of mortality risk than sleep duration",
  Sleep 47(1):zsad253, https://pmc.ncbi.nlm.nih.gov/articles/PMC10782501).

Both are ours to read as descriptions of how regular his timing was; neither is a claim
about what regularity does for him. Days with no sleep entry are unknown, never awake
(ADR-003).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import statistics
from bisect import bisect_right
from dataclasses import asdict, dataclass
from datetime import UTC, date, datetime, timedelta, tzinfo
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .coverage import InputReport, MissingInput, UsedInput
from .sleep_time import has_precise_sleep_interval
from .store.store import Entry, StoreView

SLEEP_KIND = "sleep"
#: Accepted ``days`` range, and its default.
MIN_DAYS = 7
MAX_DAYS = 60
DEFAULT_DAYS = 14
#: Epoch length of the SRI grid, in minutes (288 epochs a day).
EPOCH_MIN = 5
#: Known consecutive-day pairs, and main sleeps, needed before a value is given.
MIN_PAIRS = 5
MIN_MAIN_SLEEPS = 5
#: Longest stretch between two logged sleeps that is read as awake. A longer stretch,
#: or the time before the first or after the last logged sleep, is unknown (ADR-003).
MAX_WAKE_H = 24

_EPOCH = timedelta(minutes=EPOCH_MIN)
_DAY = timedelta(days=1)
_MAX_WAKE = timedelta(hours=MAX_WAKE_H)


@dataclass(frozen=True)
class RegularityReading:
    """Regularity of sleep timing over the last ``days`` local days."""

    days: int
    #: Local days with a sleep entry that started, ended or ran through them.
    days_known: int
    #: Consecutive-day pairs where both days are known.
    pairs_n: int
    #: 100 is the same sleep and wake times every day, 0 is chance, below 0 is worse.
    sri: float | None
    wake_sd_min: float | None
    bed_sd_min: float | None
    mid_sd_min: float | None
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


def _entry_days(entry: Entry, zone: tzinfo) -> tuple[date, date]:
    """Local ``(first, last)`` dates overlapped by half-open ``[start, end)``."""
    first = entry.occurred_start.astimezone(zone).date()
    # The end is exclusive: a sleep that ends at midnight does not touch the new day.
    last = (entry.occurred_end - timedelta(microseconds=1)).astimezone(zone).date()
    return first, last


def _known_days(sleeps: list[Entry], zone: tzinfo, window: list[date]) -> set[date]:
    """Days overlapped by a sleep interval ``[start, end)`` (ADR-003)."""
    inside = set(window)
    known: set[date] = set()
    for e in sleeps:
        first, last = _entry_days(e, zone)
        for offset in range((last - first).days + 1):
            known.add(first + timedelta(days=offset))
    return known & inside


def _merged(sleeps: list[Entry]) -> tuple[list[datetime], list[datetime]]:
    """Sleep intervals merged and sorted, as parallel start and end lists."""
    starts: list[datetime] = []
    ends: list[datetime] = []
    for a, b in sorted((e.occurred_start, e.occurred_end) for e in sleeps):
        if ends and a <= ends[-1]:
            ends[-1] = max(ends[-1], b)
        else:
            starts.append(a)
            ends.append(b)
    return starts, ends


def _sri(
    sleeps: list[Entry],
    zone: tzinfo,
    window: list[date],
    known: set[date],
    now: datetime,
) -> tuple[float | None, int]:
    """SRI over the 5-minute grid, and the number of known consecutive-day pairs."""
    pairs = [d for d in window[:-1] if d in known and d + timedelta(days=1) in known]
    if len(pairs) < MIN_PAIRS:
        return None, len(pairs)
    starts, ends = _merged(sleeps)

    def state(at: datetime) -> bool | None:
        """Asleep, awake, or ``None`` when unknown.

        Awake is read only between two logged sleeps at most ``MAX_WAKE_H`` apart, so
        the hours beside a gap in logging stay unknown rather than awake (ADR-003).
        """
        i = bisect_right(starts, at) - 1
        if i >= 0 and at < ends[i]:
            return True
        if i < 0 or i + 1 >= len(starts) or starts[i + 1] - ends[i] > _MAX_WAKE:
            return None
        return False

    agree = total = 0
    for day in pairs:
        # Absolute 24 h apart, as in the paper; a DST day has more or fewer epochs.
        t, stop = _midnight(day, zone), _midnight(day + timedelta(days=1), zone)
        while t < stop:
            later = t + _DAY
            if later + _EPOCH <= now:
                a, b = state(t), state(later)
                if a is not None and b is not None:
                    total += 1
                    agree += a == b
            t += _EPOCH
    if total == 0:
        return None, len(pairs)
    return 200.0 * agree / total - 100.0, len(pairs)


def _after_noon(moment: datetime, zone: tzinfo) -> float:
    """Minutes after 12:00 local, so a night's times do not wrap at midnight."""
    local = moment.astimezone(zone)
    return (local.hour * 60 + local.minute + local.second / 60 - 720) % 1440


def _spreads(
    sleeps: list[Entry], zone: tzinfo, window: list[date]
) -> tuple[int, float | None, float | None, float | None]:
    """Main sleeps (the longest ending each day) and the spread of their timing."""
    inside = set(window)
    longest: dict[date, Entry] = {}
    for e in sleeps:
        if e.payload.get("nap") is True:
            continue
        day = e.occurred_end.astimezone(zone).date()
        if day not in inside:
            continue
        best = longest.get(day)
        if (
            best is None
            or e.occurred_end - e.occurred_start > best.occurred_end - best.occurred_start
        ):
            longest[day] = e
    mains = list(longest.values())
    if len(mains) < MIN_MAIN_SLEEPS:
        return len(mains), None, None, None
    wake = [_after_noon(e.occurred_end, zone) for e in mains]
    bed = [_after_noon(e.occurred_start, zone) for e in mains]
    mid = [
        _after_noon(e.occurred_start + (e.occurred_end - e.occurred_start) / 2, zone) for e in mains
    ]
    sd = statistics.pstdev
    return len(mains), sd(wake), sd(bed), sd(mid)


def _text(
    days: int, n_sleeps: int, pairs: int, mains: int, sri: float | None, wake: float | None
) -> str:
    if n_sleeps == 0:
        return f"No sleep logged in the last {days} days, so regularity is unknown."
    lead = f"Over {days} days, "
    first = (
        f"sleep regularity {round(sri)} (out of 100)"
        if sri is not None
        else (
            f"sleep regularity is unknown (it needs sleep logged on {MIN_PAIRS} pairs of "
            f"consecutive days; there are {pairs})"
        )
    )
    second = (
        f"wake time varies by about {round(wake)} minutes"
        if wake is not None
        else (
            f"wake-time spread is unknown (it needs {MIN_MAIN_SLEEPS} days with a logged "
            f"sleep that ended; there are {mains})"
        )
    )
    return f"{lead}{first}, {second}."


def regularity(view: StoreView, now: datetime, days: int = DEFAULT_DAYS) -> RegularityReading:
    """Regularity of sleep over the last ``days`` local days ending today (``now``).

    Epochs of days with no sleep entry are unknown, not awake (ADR-003), as are waking
    hours not bracketed by two logged sleeps at most ``MAX_WAKE_H`` apart and epochs after
    ``now``. The SRI counts only epoch pairs where both epochs are known. Only sleeps with
    exact, positive bounds are placed on the grid or counted; explicit naps stay on the
    grid but are left out of main-sleep timing spreads.
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    if not MIN_DAYS <= days <= MAX_DAYS:
        raise ValueError(f"days must be from {MIN_DAYS} to {MAX_DAYS}")
    now = now.astimezone(UTC)
    zone = _zone(view, now)
    today = now.astimezone(zone).date()
    window = [today - timedelta(days=days - 1 - n) for n in range(days)]
    start = _midnight(window[0], zone)
    sleeps = [
        e
        for e in view.current(SLEEP_KIND, start - _DAY, now)
        if e.occurred_start < now and has_precise_sleep_interval(e)
    ]
    known = _known_days(sleeps, zone, window)
    sri, pairs = _sri(sleeps, zone, window, known, now)
    mains, wake, bed, mid = _spreads(sleeps, zone, window)

    used = [e for e in sleeps if _touches(e, zone, set(window))]
    n = len(known)
    inputs: list[UsedInput] = []
    missing: list[MissingInput] = []
    if used:
        inputs.append(UsedInput(SLEEP_KIND, sorted({e.source for e in used}), n / days))
    if n < days:
        missing.append(MissingInput(SLEEP_KIND, "not_logged", (days - n) * 24.0))
    report = InputReport(inputs, missing, n / days, "data" if used else "prior")
    text = _text(days, len(used), pairs, mains, sri, wake)
    return RegularityReading(days, n, pairs, sri, wake, bed, mid, text, report)


def _touches(entry: Entry, zone: tzinfo, window: set[date]) -> bool:
    first, last = _entry_days(entry, zone)
    return any(first <= day <= last for day in window)
