"""HRV (RMSSD) and resting heart rate from a night of inter-beat intervals.

A night of inter-beat intervals (IBI, the milliseconds between two heartbeats) gives a
short-term heart-rate variability and a resting heart rate with no vendor SDK and no
network. The two measures are the standard ones: RMSSD, the root mean square of the
successive differences between adjacent intervals, and the lowest five-minute mean heart
rate of the night.

RMSSD, the artefact rules and the 30-interval floor follow the Task Force of the European
Society of Cardiology and the North American Society of Pacing and Electrophysiology
(1996), *Heart rate variability: standards of measurement, physiological interpretation,
and clinical use*, Circulation 93:1043-1065. The windowing and the resting-rate proxy are
ours.

Nothing here reads the store: the caller passes the beats, so where IBI rows live is
decided elsewhere (#291). No beats, or too few usable windows, reads as unknown, never
zero (ADR-003). Standard library only (ADR-001 §3).
"""

from __future__ import annotations

import math
import statistics
from collections.abc import Sequence
from dataclasses import asdict, dataclass
from datetime import datetime
from itertools import pairwise
from typing import Any

from .coverage import InputReport, MissingInput, UsedInput

#: One inter-beat interval: when the beat was recorded, and the interval in milliseconds.
Beat = tuple[datetime, int]

#: Plausible inter-beat intervals, in milliseconds (ESC/NASPE 1996 artefact rule).
MIN_IBI_MS = 300
MAX_IBI_MS = 2000
#: A beat further than this share from the last accepted one is an artefact.
MAX_SUCCESSIVE_DIFF = 0.20
#: Shortest series RMSSD is read from.
MIN_INTERVALS = 30
#: Share of a window's own beats that must survive cleaning for it to count.
MIN_WINDOW_KEPT = 0.8
#: Usable windows a night needs before a value is given.
MIN_WINDOWS = 6
#: Default window length, in minutes.
DEFAULT_WINDOW_MIN = 5
#: The signal named in the input report, and the source the raw intervals arrive as.
IBI_SIGNAL = "ibi"
IBI_SOURCE = "passive"
#: Milliseconds in a minute, for the beats-per-minute conversion.
MS_PER_MIN = 60_000.0


@dataclass(frozen=True)
class CleanResult:
    """Beats kept by :func:`clean_ibis`, with the counts of what was dropped."""

    beats: list[Beat]
    kept: int
    dropped_out_of_range: int
    dropped_artefact: int

    @property
    def dropped(self) -> int:
        """Beats dropped in total."""
        return self.dropped_out_of_range + self.dropped_artefact


@dataclass(frozen=True)
class NightHrv:
    """One night's HRV and resting heart rate. Values are ``None`` when unknown."""

    rmssd_ms: float | None
    windows_used: int
    windows_total: int
    resting_bpm: float | None
    dropped_share: float
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        return asdict(self)


def clean_ibis(beats: Sequence[Beat]) -> CleanResult:
    """Drop implausible and artefact inter-beat intervals.

    A beat goes when its ``ibi_ms`` lies outside 300-2000 ms, or when it differs by more
    than 20% from the last accepted beat (the successive-difference artefact rule; Task
    Force of the ESC and NASPE, 1996, Circulation 93:1043-1065). A dropped beat never
    becomes the reference for the next one, so one artefact cannot drag the rule along.
    Beats are read in the order given, which the caller keeps in time order.
    """
    kept: list[Beat] = []
    dropped_out_of_range = 0
    dropped_artefact = 0
    previous: int | None = None
    for beat in beats:
        ibi_ms = beat[1]
        if not MIN_IBI_MS <= ibi_ms <= MAX_IBI_MS:
            dropped_out_of_range += 1
            continue
        if previous is not None and abs(ibi_ms - previous) > MAX_SUCCESSIVE_DIFF * previous:
            dropped_artefact += 1
            continue
        kept.append(beat)
        previous = ibi_ms
    return CleanResult(kept, len(kept), dropped_out_of_range, dropped_artefact)


def rmssd(ibis_ms: Sequence[int]) -> float | None:
    """RMSSD of a series of inter-beat intervals, or ``None`` under 30 intervals.

    The root mean square of the successive differences,
    ``sqrt(mean((ibi[i+1] - ibi[i]) ** 2))``. A series shorter than 30 intervals is too
    short for the measure to mean anything, so the answer is unknown, never zero
    (ADR-003). Definition and floor: Task Force of the ESC and NASPE (1996), *Heart rate
    variability: standards of measurement*, Circulation 93:1043-1065.
    """
    if len(ibis_ms) < MIN_INTERVALS:
        return None
    squares = [(b - a) ** 2 for a, b in pairwise(ibis_ms)]
    return math.sqrt(statistics.fmean(squares))


def _window_index(at: datetime, start: datetime, seconds: float) -> int:
    """Which window of the night ``at`` falls in."""
    return int((at - start).total_seconds() // seconds)


def _window_count(start: datetime, end: datetime, seconds: float) -> int:
    """Windows the span ``[start, end)`` holds, counting a part window as one."""
    span = (end - start).total_seconds()
    return math.ceil(span / seconds - 1e-9) if span > 0 else 0


def _by_window(beats: Sequence[Beat], start: datetime, seconds: float) -> dict[int, list[Beat]]:
    """The beats grouped by window index, each list in the order given."""
    windows: dict[int, list[Beat]] = {}
    for beat in beats:
        windows.setdefault(_window_index(beat[0], start, seconds), []).append(beat)
    return windows


def _report(
    inside: list[Beat],
    used_windows: int,
    total: int,
    hours: float,
    known: bool,
) -> InputReport:
    """``ibi`` as used or missing, with coverage and basis (ADR-003 §4)."""
    inputs: list[UsedInput] = []
    missing: list[MissingInput] = []
    confidence = used_windows / total if total else 0.0
    if inside:
        inputs.append(UsedInput(IBI_SIGNAL, [IBI_SOURCE], confidence))
    if not used_windows:
        missing.append(MissingInput(IBI_SIGNAL, "no_data", hours))
    return InputReport(inputs, missing, confidence, "data" if known else "prior")


def night_hrv(
    beats: Sequence[Beat],
    start: datetime,
    end: datetime,
    window_min: int = DEFAULT_WINDOW_MIN,
) -> NightHrv:
    """HRV and resting heart rate for one night of inter-beat intervals.

    The beats inside ``[start, end)`` are cleaned with :func:`clean_ibis`, then split
    into ``window_min`` windows by ``at``. A window is usable when it holds at least 30
    clean intervals and kept at least 80% of its own beats. Windows with no beats are
    skipped, never filled (ADR-003); ``windows_total`` still counts them.

    ``rmssd_ms`` is the median of the usable windows' RMSSD, and ``resting_bpm`` the
    lowest usable-window mean of ``60000 / ibi_ms`` rounded to 0.1. Both are ``None``,
    and ``basis`` is ``prior``, under ``MIN_WINDOWS`` usable windows: never zero and
    never an error (ADR-003).
    """
    if start.tzinfo is None or start.utcoffset() is None:
        raise ValueError("start must be timezone-aware")
    if end.tzinfo is None or end.utcoffset() is None:
        raise ValueError("end must be timezone-aware")
    if end <= start:
        raise ValueError("end must be after start")
    if window_min < 1:
        raise ValueError("window_min must be at least 1")

    seconds = float(window_min) * 60.0
    total = _window_count(start, end, seconds)
    inside = [beat for beat in beats if start <= beat[0] < end]
    cleaned = clean_ibis(inside)
    raw = _by_window(inside, start, seconds)
    kept = _by_window(cleaned.beats, start, seconds)
    usable = [
        [ibi_ms for _, ibi_ms in kept[index]]
        for index in sorted(kept)
        if len(kept[index]) >= MIN_INTERVALS
        and len(kept[index]) >= MIN_WINDOW_KEPT * len(raw[index])
    ]
    values: list[float] = []
    means: list[float] = []
    for window in usable:
        value = rmssd(window)
        assert value is not None  # a usable window holds at least MIN_INTERVALS beats
        values.append(value)
        means.append(statistics.fmean([MS_PER_MIN / ibi_ms for ibi_ms in window]))
    known = len(values) >= MIN_WINDOWS
    hours = (end - start).total_seconds() / 3600.0
    return NightHrv(
        rmssd_ms=statistics.median(values) if known else None,
        windows_used=len(usable),
        windows_total=total,
        resting_bpm=round(min(means), 1) if known else None,
        dropped_share=cleaned.dropped / len(inside) if inside else 0.0,
        input_report=_report(inside, len(usable), total, hours, known),
    )
