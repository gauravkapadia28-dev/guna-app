"""What the calendar screen shows for each day (ADR-008 §8, #313).

The calendar only reads. A day with nothing known is ``"unknown"``, never "none" or 0
(ADR-003): there are no streaks and no counts of missing days (hard rule 3).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from calendar import monthrange
from dataclasses import dataclass
from datetime import UTC, date, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from .coverage import InputReport, MissingInput, UsedInput
from .kinds import PASSIVE_KINDS, _catalogue
from .logical_day import logical_day
from .store.store import Entry, StoreView

#: Provenance buckets of single entries (#323).
PROVENANCES = ("manual", "confirmed_draft", "passive", "import")

#: The kind whose entries show as stays rather than single entries (ADR-008 §7).
STAY_KIND = "stay"

DAY_SPAN = "day_span"


@dataclass(frozen=True)
class _Reads:
    """Everything one calendar read needs, fetched once."""

    singles: list[Entry]
    spans: list[Entry]
    drafts: list[Entry]


def _local_date(moment: datetime, zone: ZoneInfo, rollover_hour: int = 0) -> date:
    if rollover_hour == 0:
        return moment.astimezone(zone).date()
    return logical_day(moment, zone.key, rollover_hour)


def _entry_day(entry: Entry, zone: ZoneInfo, rollover_hour: int = 0) -> date:
    """The day an entry belongs to: the date he chose for a date-only meal (ADR-014)."""
    return entry.local_date or _local_date(entry.occurred_start, zone, rollover_hour)


def _last_day(entry: Entry, zone: ZoneInfo, rollover_hour: int = 0) -> date:
    """The logical day an entry ends on; one ending at the rollover ends the day before."""
    end = entry.occurred_end
    if end > entry.occurred_start:
        end -= timedelta(microseconds=1)
    return _local_date(end, zone, rollover_hour)


def _span_days(entry: Entry) -> tuple[date, date]:
    """A ``day_span`` entry's first and last day, in its own zone (ADR-008 §1)."""
    zone = ZoneInfo(entry.tz)
    first = _local_date(entry.occurred_start, zone)
    last = _local_date(entry.occurred_end - timedelta(seconds=1), zone)
    return first, last


def provenance(entry: Entry, catalogue: dict[str, Any]) -> str:
    """Which bucket a confirmed single entry counts in (#323)."""
    if entry.source == "manual":
        return "manual"
    if entry.source == "import":
        return "import"
    if entry.source in ("draft", "passive") and entry.kind in catalogue:
        return "confirmed_draft"
    return "passive"


def _read(
    store: StoreView,
    first: date,
    last: date,
    zone: ZoneInfo,
    rollover_hour: int = 0,
) -> _Reads:
    # A day of slack each side: entries are placed by their local day below.
    start = datetime.combine(first - timedelta(days=1), time(0), UTC)
    end = datetime.combine(last + timedelta(days=2), time(0), UTC)
    current = store.current(start=start, end=end, include_spans=True, include_date_only=True)
    return _Reads(
        singles=[e for e in current if e.precision != DAY_SPAN],
        spans=[e for e in current if e.precision == DAY_SPAN],
        drafts=[
            d
            for d in store.drafts()
            if first <= _local_date(d.occurred_start, zone, rollover_hour) <= last
        ],
    )


def _spans_on(day: date, reads: _Reads, starts: dict[date, set[str]]) -> list[dict[str, Any]]:
    out = []
    for entry in reads.spans:
        first, last = _span_days(entry)
        if not first <= day <= last:
            continue
        span = entry.payload.get("span") or {}
        out.append(
            {
                "entry_id": entry.entry_id,
                "kind": entry.kind,
                "mode": span.get("mode"),
                "first": first.isoformat(),
                "last": last.isoformat(),
                "excepted": day.isoformat() in span.get("except_days", []),
                "overridden": entry.kind in starts.get(day, set()),
            }
        )
    return out


def _stays_on(
    day: date, reads: _Reads, zone: ZoneInfo, rollover_hour: int = 0
) -> list[dict[str, Any]]:
    out = []
    for entry in reads.singles:
        if entry.kind != STAY_KIND:
            continue
        first = _local_date(entry.occurred_start, zone, rollover_hour)
        last = _last_day(entry, zone, rollover_hour)
        if first <= day <= last:
            out.append(
                {
                    "entry_id": entry.entry_id,
                    "land": entry.payload.get("land"),
                    "first": first.isoformat(),
                    "last": last.isoformat(),
                }
            )
    return out


def _is_single(entry: Entry) -> bool:
    """A single entry the calendar marks: not a stay (shown as a bar), not a passive signal."""
    return entry.kind != STAY_KIND and entry.kind not in PASSIVE_KINDS


def _can_continue(entry: Entry) -> bool:
    """True only for confirmed non-stay, non-passive exact positive intervals."""
    return (
        _is_single(entry)
        and entry.time_shape == "instant"
        and entry.precision == "exact"
        and entry.occurred_end > entry.occurred_start
    )


def _continuations_by_day(
    entries: list[Entry],
    first: date,
    last: date,
    zone: ZoneInfo,
    rollover_hour: int = 0,
) -> dict[date, list[tuple[Entry, date]]]:
    """Map days in ``[first, last]`` to exact intervals continuing from an earlier day."""
    by_day: dict[date, list[tuple[Entry, date]]] = {}
    for entry in entries:
        if not _can_continue(entry):
            continue
        start_day = _local_date(entry.occurred_start, zone, rollover_hour)
        last_day = _last_day(entry, zone, rollover_hour)
        span_start = max(start_day + timedelta(days=1), first)
        span_end = min(last_day, last)
        if span_start > span_end:
            continue
        day = span_start
        while day <= span_end:
            by_day.setdefault(day, []).append((entry, start_day))
            day += timedelta(days=1)
    for items in by_day.values():
        items.sort(key=lambda pair: (pair[0].occurred_start, pair[0].entry_id))
    return by_day


def _by_day(
    entries: list[Entry], zone: ZoneInfo, rollover_hour: int = 0
) -> dict[date, list[Entry]]:
    days: dict[date, list[Entry]] = {}
    for entry in entries:
        days.setdefault(_entry_day(entry, zone, rollover_hour), []).append(entry)
    return days


def _day_item(
    day: date,
    reads: _Reads,
    zone: ZoneInfo,
    singles: dict[date, list[Entry]],
    continuations: dict[date, list[tuple[Entry, date]]],
    drafts: dict[date, list[Entry]],
    catalogue: dict[str, Any],
    rollover_hour: int = 0,
) -> dict[str, Any]:
    starting = singles.get(day, [])
    entries: dict[str, dict[str, int]] = {}
    passive_signals = 0
    for entry in starting:
        if entry.kind in PASSIVE_KINDS:
            passive_signals += 1
        elif entry.kind != STAY_KIND:
            counts = entries.setdefault(entry.kind, dict.fromkeys(PROVENANCES, 0))
            counts[provenance(entry, catalogue)] += 1
    starts = {day: {e.kind for e in starting if _is_single(e)}}
    spans = _spans_on(day, reads, starts)
    stays = _stays_on(day, reads, zone, rollover_hour)
    logged = bool(entries) or bool(stays) or any(not s["excepted"] for s in spans)
    return {
        "date": day.isoformat(),
        "entries": entries,
        "continuations": [
            _continuation_item(e, start_day) for e, start_day in continuations.get(day, [])
        ],
        "passive_signals": passive_signals,
        "drafts": len(drafts.get(day, [])),
        "spans": spans,
        "stays": stays,
        "state": "logged" if logged else "unknown",
    }


def _report(days: list[dict[str, Any]]) -> dict[str, Any]:
    logged = sum(1 for d in days if d["state"] == "logged")
    sources = sorted(
        {p for d in days for counts in d["entries"].values() for p, n in counts.items() if n}
    )
    unknown = len(days) - logged
    share = logged / len(days) if days else 0.0
    used = [UsedInput("entries", sources, share)] if logged else []
    missing = [MissingInput("entries", "not_logged", 24.0 * unknown)] if unknown else []
    return InputReport(used, missing, share, "data" if used else "prior").to_json()


def month(
    store: StoreView,
    year: int,
    month_number: int,
    tz: str,
    rollover_hour: int = 0,
) -> dict[str, Any]:
    """``calendar.month``: one item per local day of the month in ``tz`` (#323)."""
    zone = ZoneInfo(tz)
    first = date(year, month_number, 1)
    last = date(year, month_number, monthrange(year, month_number)[1])
    reads = _read(store, first, last, zone, rollover_hour)
    singles = _by_day(reads.singles, zone, rollover_hour)
    continuations = _continuations_by_day(reads.singles, first, last, zone, rollover_hour)
    drafts = _by_day(reads.drafts, zone, rollover_hour)
    catalogue = _catalogue()
    days = [
        _day_item(
            first + timedelta(days=i),
            reads,
            zone,
            singles,
            continuations,
            drafts,
            catalogue,
            rollover_hour,
        )
        for i in range((last - first).days + 1)
    ]
    return {"days": days, "input_report": _report(days)}


def _entry_item(entry: Entry) -> dict[str, Any]:
    # Only a date-only meal carries these: its "occurred" is a lookup envelope, not a time.
    dated = (
        {}
        if entry.local_date is None
        else {"time_shape": entry.time_shape, "local_date": entry.local_date.isoformat()}
    )
    return {
        **dated,
        "entry_id": entry.entry_id,
        "kind": entry.kind,
        "source": entry.source,
        "confirmed": entry.confirmed,
        "occurred": {
            "start": entry.occurred_start.isoformat().replace("+00:00", "Z"),
            "end": entry.occurred_end.isoformat().replace("+00:00", "Z"),
            "tz": entry.tz,
        },
        "precision": entry.precision,
    }


def _continuation_item(entry: Entry, continued_from: date) -> dict[str, Any]:
    item = _entry_item(entry)
    item["continued_from"] = continued_from.isoformat()
    return item


def day_view(store: StoreView, day: date, tz: str, rollover_hour: int = 0) -> dict[str, Any]:
    """``calendar.day``: the entries, drafts, spans and stays of one local day (#323)."""
    zone = ZoneInfo(tz)
    reads = _read(store, day, day, zone, rollover_hour)
    by_day = _by_day(reads.singles, zone, rollover_hour)
    continuations = _continuations_by_day(reads.singles, day, day, zone, rollover_hour)
    starting = by_day.get(day, [])
    singles = [e for e in starting if _is_single(e)]
    starts = {day: {e.kind for e in singles}}
    spans = _spans_on(day, reads, starts)
    stays = _stays_on(day, reads, zone, rollover_hour)
    passive = sum(1 for e in starting if e.kind in PASSIVE_KINDS)
    item = _day_item(day, reads, zone, by_day, continuations, {}, _catalogue(), rollover_hour)
    return {
        "date": day.isoformat(),
        # Meals with only a date come last: their place within the day is unknown.
        "entries": [
            _entry_item(e) for e in sorted(singles, key=lambda e: e.local_date is not None)
        ],
        "continuations": item["continuations"],
        "drafts": [_entry_item(d) for d in reads.drafts],
        "passive_signals": passive,
        "spans": spans,
        "stays": stays,
        "state": item["state"],
        "input_report": _report([item]),
    }
