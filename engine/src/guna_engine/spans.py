"""Span-day values: turn span entries into day values, never events (ADR-008 §4-5).

Standard library only.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import UTC, date, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from .coverage import InputReport, coverage, entry_count
from .kinds import _catalogue
from .store import StoreView

#: Fixed weight for span-based evidence (ADR-008 §5).
SPAN_WEIGHT = 0.5


def _span_amount_field(kind: str) -> str | None:
    """Return the ``span_amount_field`` for *kind*, or None."""
    cat = _catalogue().get(kind)
    if cat is None:
        return None
    return cat.get("span_amount_field")


def _span_date_range(entry) -> tuple[date, date]:
    """First and last local date (inclusive) covered by a day_span entry."""
    zone = ZoneInfo(entry.tz)
    start_local = entry.occurred_start.astimezone(zone)
    end_local = entry.occurred_end.astimezone(zone)
    return start_local.date(), end_local.date() - timedelta(days=1)


@dataclass(frozen=True)
class DayValue:
    """One day's derived value from entries or a span."""

    date: date
    kind: str
    basis: str  # "entries" or "span"

    # For basis "entries"
    entry_ids: list[str] | None = None
    total: float | int | None = None

    # For basis "span"
    entry_id: str | None = None
    version: int | None = None
    mode: str | None = None
    fields: dict[str, Any] | None = None  # holds
    p_on: float | None = None
    low: float | None = None
    high: float | None = None


@dataclass(frozen=True)
class SpanDays:
    """Day values extracted from entries and spans over a date range."""

    days: list[DayValue]
    input_report: InputReport


def span_days(
    view: StoreView,
    kind: str,
    first_day: date,
    last_day: date,
    tz: str,
) -> SpanDays:
    """Return day values for each local day in [first_day, last_day] (in *tz*).

    Single confirmed entries override spans for their day. A ``date_only`` meal does so on
    the calendar date he chose, whatever its zone or rollover (ADR-008 §4, ADR-014).
    """
    if last_day < first_day:
        raise ValueError("last_day is before first_day")
    zone = ZoneInfo(tz)
    start_utc = datetime.combine(first_day, time.min, tzinfo=zone).astimezone(UTC)
    end_utc = datetime.combine(last_day + timedelta(days=1), time.min, tzinfo=zone).astimezone(UTC)

    # Single entries (non-span)
    entries = view.current(kind, start_utc, end_utc, include_spans=False)
    entries_by_day: dict[date, list] = {}
    for e in entries:
        local_start = e.occurred_start.astimezone(zone)
        day = local_start.date()
        if first_day <= day <= last_day:
            entries_by_day.setdefault(day, []).append(e)
    # A day of slack: the envelope sits in the entry's own zone, the date is what counts.
    slack = timedelta(days=1)
    for e in view.current(kind, start_utc - slack, end_utc + slack, include_date_only=True):
        if e.local_date is not None and first_day <= e.local_date <= last_day:
            entries_by_day.setdefault(e.local_date, []).append(e)
            entries.append(e)

    # Day-span entries of this kind overlapping the range
    day_spans_all = view.current(kind, start_utc, end_utc, include_spans=True)
    day_spans = [e for e in day_spans_all if e.precision == "day_span"]

    amount_field = _span_amount_field(kind)

    result_days: list[DayValue] = []
    d = first_day
    while d <= last_day:
        dv = None
        if d in entries_by_day:
            day_entries = entries_by_day[d]
            ids = [e.entry_id for e in day_entries]
            total = None
            if amount_field is not None:
                amounts = [
                    e.payload[amount_field] for e in day_entries if amount_field in e.payload
                ]
                if amounts:  # entries without the field add nothing; none at all is unknown
                    total = sum(amounts)
            dv = DayValue(date=d, kind=kind, basis="entries", entry_ids=ids, total=total)
        else:
            covering = []
            for span_entry in day_spans:
                span_obj = span_entry.payload.get("span")
                if span_obj is None:
                    continue
                first_s, last_s = _span_date_range(span_entry)
                if first_s <= d <= last_s:
                    except_days = span_obj.get("except_days", [])
                    if d.isoformat() not in except_days:
                        covering.append(span_entry)
            if covering:
                best = max(covering, key=lambda e: e.occurred_start)
                span_obj = best.payload["span"]
                mode = span_obj["mode"]
                if mode == "holds":
                    fields = {k: v for k, v in best.payload.items() if k != "span"}
                    dv = DayValue(
                        date=d,
                        kind=kind,
                        basis="span",
                        entry_id=best.entry_id,
                        version=best.version,
                        mode=mode,
                        fields=fields,
                    )
                else:  # typical
                    p_on = None
                    if "days_off" in span_obj:
                        best_first, best_last = _span_date_range(best)
                        days_span = (best_last - best_first).days + 1
                        p_on = 1.0 - span_obj["days_off"] / days_span
                    low = span_obj.get("low")
                    high = span_obj.get("high")
                    fields = {k: v for k, v in best.payload.items() if k != "span"}
                    dv = DayValue(
                        date=d,
                        kind=kind,
                        basis="span",
                        entry_id=best.entry_id,
                        version=best.version,
                        mode=mode,
                        fields=fields,
                        p_on=p_on,
                        low=low,
                        high=high,
                    )
        if dv is not None:
            result_days.append(dv)
        d += timedelta(days=1)

    # Input report using coverage with include_spans=True
    intervals = coverage(view, kind, start_utc, end_utc, [], include_spans=True)
    entry_cnt = entry_count(view, kind, start_utc, end_utc)
    # ADR-008 §5: a span day counts at most half as much as a day of single entries, and
    # the report names its source "span", not the span entry's own source.
    entry_days = [dv for dv in result_days if dv.basis == "entries"]
    span_day_count = len(result_days) - len(entry_days)
    total_days = (last_day - first_day).days + 1
    confidence = (len(entry_days) + SPAN_WEIGHT * span_day_count) / total_days
    used_ids = {i for dv in entry_days for i in dv.entry_ids or []}
    sources_list = sorted({e.source for e in entries if e.entry_id in used_ids})
    if span_day_count:
        sources_list.append("span")
    input_report = InputReport.build(
        {kind: intervals},
        {kind: sources_list},
        confidence,
        entries={kind: entry_cnt},
    )
    return SpanDays(days=result_days, input_report=input_report)
