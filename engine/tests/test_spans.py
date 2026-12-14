"""Span-day values (ADR-008 §4-5). Synthetic data only."""

from __future__ import annotations

from datetime import UTC, date, datetime, time, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

import pytest

from guna_engine.spans import SpanDays, span_days
from guna_engine.store import Store

TZ = "Etc/UTC"
ZONE = ZoneInfo(TZ)


@pytest.fixture
def store(tmp_path: Path):
    opened = Store(str(tmp_path / "t.db"))
    yield opened
    opened.close()


def _midnight(day: date) -> datetime:
    return datetime.combine(day, time.min, tzinfo=ZONE)


def _span(store, payload, span_obj, first: date, days: int):
    start = _midnight(first)
    end = start + timedelta(days=days)
    return store.record(
        "fresh_air", {**payload, "span": span_obj}, (start, end), "day_span", "manual", TZ
    )


def test_basic_typical_span_with_single_override(store):
    """5-day typical fresh_air span (20-30 min, days_off 1, except_days [day 3])
    with one single entry on day 2."""
    span_obj = {
        "mode": "typical",
        "low": 20,
        "high": 30,
        "days_off": 1,
        "except_days": ["2025-03-03"],
    }
    first = date(2025, 3, 1)
    _span(store, {"source": "window"}, span_obj, first, 5)
    # single entry on day 2
    day2 = date(2025, 3, 2)
    store.record(
        "fresh_air",
        {"source": "window", "minutes": 45},
        _midnight(day2) + timedelta(hours=10),
        "exact",
        "manual",
        TZ,
    )

    result = span_days(store, "fresh_air", first, first + timedelta(days=4), TZ)
    assert isinstance(result, SpanDays)
    assert len(result.days) == 4  # day 3 excluded
    days = {(dv.date, dv.basis): dv for dv in result.days}

    # day 1 span, p_on 0.8
    d1 = days[(date(2025, 3, 1), "span")]
    assert d1.p_on == 0.8
    assert d1.low == 20 and d1.high == 30

    # day 2 entries, total from the single entry's minutes
    d2 = days[(date(2025, 3, 2), "entries")]
    assert d2.entry_ids
    assert d2.total == 45

    # day 3 missing
    assert (date(2025, 3, 3), "span") not in days and (date(2025, 3, 3), "entries") not in days

    # days 4-5 span
    for day in (date(2025, 3, 4), date(2025, 3, 5)):
        dv = days[(day, "span")]
        assert dv.p_on == 0.8

    # input report
    assert result.input_report.basis == "data"


def test_two_overlapping_spans_newest_wins(store):
    first = date(2025, 3, 1)
    # span A: days 1-3, low 10 high 15
    obj_a = {"mode": "typical", "low": 10, "high": 15}
    _span(store, {"source": "window"}, obj_a, first, 3)
    # span B: days 2-4, low 50 high 60: it starts later, so it wins where they overlap
    obj_b = {"mode": "typical", "low": 50, "high": 60}
    _span(store, {"source": "window"}, obj_b, date(2025, 3, 2), 3)

    result = span_days(store, "fresh_air", first, first + timedelta(days=3), TZ)
    days = {(dv.date): dv for dv in result.days}

    # day 1: span A
    assert days[date(2025, 3, 1)].low == 10
    # day 2: span B (newer start)
    assert days[date(2025, 3, 2)].low == 50
    # day 3: span B
    assert days[date(2025, 3, 3)].low == 50
    # day 4: span B
    assert days[date(2025, 3, 4)].low == 50


def test_holds_span_returns_fields(store):
    first = date(2025, 4, 1)
    start = _midnight(first)
    end = start + timedelta(days=2)
    store.record(
        "ac_fan",
        {"device": "fan", "span": {"mode": "holds"}},
        (start, end),
        "day_span",
        "manual",
        TZ,
    )
    result = span_days(store, "ac_fan", first, first + timedelta(days=1), TZ)
    for dv in result.days:
        assert dv.basis == "span"
        assert dv.mode == "holds"
        assert dv.fields == {"device": "fan"}


def test_p_on_null_when_days_off_missing(store):
    span_obj = {"mode": "typical", "low": 5, "high": 10}
    first = date(2025, 5, 1)
    _span(store, {"source": "window"}, span_obj, first, 3)
    result = span_days(store, "fresh_air", first, first + timedelta(days=2), TZ)
    for dv in result.days:
        assert dv.p_on is None


def test_total_null_when_no_entry_has_amount_field(store):
    # single entry of fresh_air without the minutes field
    day = date(2025, 6, 1)
    store.record(
        "fresh_air",
        {"source": "window"},
        _midnight(day) + timedelta(hours=8),
        "exact",
        "manual",
        TZ,
    )
    result = span_days(store, "fresh_air", day, day, TZ)
    assert result.days[0].total is None


def test_coverage_with_spans_is_accurate(store):
    """Test that coverage includes span days."""
    from guna_engine.coverage import coverage

    first = date(2025, 7, 1)
    span_obj = {"mode": "holds"}
    store.record(
        "ac_fan",
        {"device": "fan", "span": span_obj},
        (_midnight(first), _midnight(first) + timedelta(days=3)),
        "day_span",
        "manual",
        TZ,
    )
    start_utc = _midnight(first).astimezone(UTC)
    end_utc = (_midnight(first) + timedelta(days=3)).astimezone(UTC)
    intervals = coverage(store, "ac_fan", start_utc, end_utc, [], include_spans=True)
    assert all(i.status == "known" for i in intervals)
    assert all(i.precision == "day_span" for i in intervals)


def test_total_sums_only_entries_that_have_the_amount(store):
    day = date(2025, 5, 1)
    for payload in ({"source": "window", "minutes": 15}, {"source": "walk"}):
        store.record(
            "fresh_air", payload, _midnight(day) + timedelta(hours=9), "exact", "manual", TZ
        )
    result = span_days(store, "fresh_air", day, day, TZ)
    assert [(dv.basis, dv.total, len(dv.entry_ids)) for dv in result.days] == [("entries", 15, 2)]


def test_the_report_names_span_days_span_and_weighs_them_half(store):
    first = date(2025, 6, 1)
    _span(store, {"source": "window"}, {"mode": "typical"}, first, 4)
    store.record(
        "fresh_air",
        {"source": "walk"},
        _midnight(first) + timedelta(hours=9),
        "exact",
        "manual",
        TZ,
    )
    result = span_days(store, "fresh_air", first, first + timedelta(days=3), TZ)
    used = result.input_report.to_json()["used"]
    assert [u["sources"] for u in used] == [["manual", "span"]]
    assert result.input_report.confidence == pytest.approx((1 + 0.5 * 3) / 4)
    with pytest.raises(ValueError):
        span_days(store, "fresh_air", first, first - timedelta(days=1), TZ)
