"""The season of a day: a default calendar that his ``season_mark`` entries move (#166).

ADR-007 §1. Six seasons in two halves (Caraka, Sūtrasthāna 6.4); the transition between
two of them (ṛtusandhi) is the last seven days of one and the first seven of the next
(Aṣṭāṅga Hṛdaya, Sūtrasthāna 3.58). The values are read from ``seasons.json``. The default
start dates, the 45 days after which a mark counts as unusual and the handling of marks
that cross each other are **ours**.

A season-year runs from śiśira's start. A mark belongs to the season-year whose default
start for that season is nearest to the day he marked. Marked starts stand; a season left
without days by them is ``skipped``.

Everything is read from the entries as they now stand (hard rule 4). No mark is not
missing data: the default calendar is a stated prior. Standard library only (ADR-001 §3).
"""

from __future__ import annotations

import json
from collections.abc import Mapping
from dataclasses import dataclass
from datetime import date, datetime
from functools import cache
from importlib import resources
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .coverage import InputReport, UsedInput
from .store import Entry, StoreView

MARK_KIND = "season_mark"
#: A mark further than this from the default start is shown as unusual (ours).
UNUSUAL_DAYS = 45


@dataclass(frozen=True)
class Sandhi:
    """Where a day stands in a ṛtusandhi: days 1-7 end ``outgoing``, 8-14 open ``incoming``."""

    outgoing: str
    incoming: str
    day: int


@dataclass(frozen=True)
class SeasonDay:
    """The season of one day, and where its start came from."""

    season: str
    half: str
    day_in_season: int
    sandhi: Sandhi | None
    #: "calendar" or "mark": where this season's start came from.
    source: str
    unusual: bool
    #: Seasons that have no days in this season-year because of marks.
    skipped: tuple[str, ...]
    input_report: InputReport


@dataclass(frozen=True)
class _Start:
    year: int
    season: str
    start: date
    mark: Entry | None
    default: date


@cache
def _calendar() -> Mapping[str, Any]:
    source = resources.files("guna_engine.data").joinpath("seasons.json")
    return json.loads(source.read_text(encoding="utf-8"))


def _default(season: Mapping[str, Any], year: int) -> date:
    month, day = (int(part) for part in season["default_start"].split("-"))
    return date(year, month, day)


def _marked_day(entry: Entry) -> date:
    try:
        return entry.occurred_start.astimezone(ZoneInfo(entry.tz)).date()
    except (ZoneInfoNotFoundError, ValueError, OSError):
        return entry.occurred_start.date()


def _marks(view: StoreView) -> dict[tuple[int, str], Entry]:
    """The newest current mark for each (season-year, season)."""
    seasons = {s["id"]: s for s in _calendar()["seasons"]}
    found: dict[tuple[int, str], Entry] = {}
    for entry in sorted(view.current(MARK_KIND), key=lambda e: (e.logged_at, e.entry_id)):
        season = seasons[entry.payload["season"]]
        day = _marked_day(entry)
        year = min(
            (day.year - 1, day.year, day.year + 1),
            key=lambda y: abs((day - _default(season, y)).days),
        )
        found[(year, season["id"])] = entry
    return found


def _starts(view: StoreView, day: date) -> list[_Start]:
    """Season starts around ``day``, in calendar order, with marks applied."""
    marks = _marks(view)
    starts = []
    for year in range(day.year - 2, day.year + 2):
        for season in _calendar()["seasons"]:
            default = _default(season, year)
            mark = marks.get((year, season["id"]))
            start = default if mark is None else _marked_day(mark)
            starts.append(_Start(year, season["id"], start, mark, default))
    return starts


def _with_days(starts: list[_Start]) -> list[_Start]:
    """The seasons that keep some days; their starts rise strictly.

    A mark on or before an earlier season's start leaves that season none. A default that
    falls on or before an earlier season's standing mark gives way to the mark.
    """
    standing = [
        i
        for i, s in enumerate(starts)
        if s.mark is not None
        and not any(later.mark and later.start <= s.start for later in starts[i + 1 :])
    ]
    kept = []
    for i, s in enumerate(starts):
        if s.mark is not None:
            if i in standing:
                kept.append(s)
        elif not any(
            (j > i and starts[j].start <= s.start) or (j < i and starts[j].start >= s.start)
            for j in standing
        ):
            kept.append(s)
    return kept


def season_on(view: StoreView, day: date) -> SeasonDay:
    """The season of ``day`` (ADR-007 §1).

    Key signal: ``season_mark``. ``basis`` is ``data`` when this season's start came from a
    mark and ``prior`` when it came from the default calendar, which is ours.
    """
    starts = _starts(view, day)
    kept = _with_days(starts)
    index = max(i for i, s in enumerate(kept) if s.start <= day)
    current, previous, following = kept[index], kept[index - 1], kept[index + 1]
    halves = {s["id"]: s["half"] for s in _calendar()["seasons"]}
    span = _calendar()["sandhi_days"]
    since, until = (day - current.start).days, (following.start - day).days
    sandhi = None
    if since < span:
        sandhi = Sandhi(previous.season, current.season, span + since + 1)
    elif until <= span:
        sandhi = Sandhi(current.season, following.season, span - until + 1)
    marked = current.mark
    have_days = {(s.year, s.season) for s in kept}
    skipped = tuple(
        s.season for s in starts if s.year == current.year and (s.year, s.season) not in have_days
    )
    used = [] if marked is None else [UsedInput(MARK_KIND, [marked.source], 0.0)]
    return SeasonDay(
        season=current.season,
        half=halves[current.season],
        day_in_season=since + 1,
        sandhi=sandhi,
        source="calendar" if marked is None else "mark",
        unusual=marked is not None and abs((current.start - current.default).days) > UNUSUAL_DAYS,
        skipped=skipped,
        input_report=InputReport(used, [], 1.0, "prior" if marked is None else "data"),
    )


def season_for(view: StoreView, now: datetime, tz: str) -> str:
    """The season id at ``now`` in ``tz``, for ``build_set`` and ``find_compensator``."""
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    return season_on(view, now.astimezone(ZoneInfo(tz)).date()).season
