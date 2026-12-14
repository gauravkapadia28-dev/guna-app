"""Coverage and input reports (ADR-003 §3-4). Synthetic data only."""

from __future__ import annotations

import random
import subprocess
import sys
from datetime import UTC, datetime, timedelta
from itertools import pairwise

import pytest

from guna_engine.coverage import (
    HEARTBEAT_SPAN,
    InputReport,
    Interval,
    MissingInput,
    UsedInput,
    coverage,
    covered_fraction,
    entry_count,
    unknown_hours,
)
from guna_engine.store import Store

T0 = datetime(2026, 1, 2, tzinfo=UTC)
HOUR = timedelta(hours=1)
END = T0 + 2 * HOUR


@pytest.fixture
def store(tmp_path):
    s = Store(str(tmp_path / "t.db"))
    yield s
    s.close()


def steps(store, start, end, ref="s1"):
    store.record_passive("steps", {"count": 10}, (start, end), ref, end, "Etc/UTC")


def beat(store, status="ok", minutes=range(0, 120, 15)):
    for m in minutes:
        store.heartbeat("collector", T0 + timedelta(minutes=m), {"steps": status})


def run(store, signal="steps", start=T0, end=END):
    beats = store.heartbeats(start - HEARTBEAT_SPAN, end)
    return coverage(store, signal, start, end, beats)


def shape(intervals):
    return [
        ((i.start - T0) / timedelta(minutes=1), (i.end - T0) / timedelta(minutes=1), i.reason)
        for i in intervals
    ]


def test_a_fully_covered_range_is_one_known_interval(store):
    steps(store, T0 - HOUR, T0 + HOUR, "a")
    steps(store, T0 + HOUR, END + HOUR, "b")
    assert run(store) == [Interval(T0, END, "known")]


def test_no_heartbeats_means_the_app_was_not_running(store):
    assert run(store) == [Interval(T0, END, "unknown", "app_not_running")]


def test_a_refused_permission_means_the_source_was_off(store):
    beat(store, "no_permission")
    assert shape(run(store)) == [(0, 120, "source_off")]


def test_a_working_source_with_no_rows_is_no_data(store):
    beat(store)
    assert shape(run(store)) == [(0, 120, "no_data")]


def test_a_heartbeat_covers_only_the_span_after_it(store):
    beat(store, minutes=(30,))
    assert shape(run(store)) == [
        (0, 30, "app_not_running"),
        (30, 50, "no_data"),
        (50, 120, "app_not_running"),
    ]


def test_a_heartbeat_just_before_the_range_carries_in(store):
    beat(store, minutes=(-10,))
    assert shape(run(store))[0] == (0, 10, "no_data")


def test_an_app_open_beat_takes_the_nearest_collector_report(store):
    store.heartbeat("app_open", T0 + HOUR)
    beat(store, "no_sensor", minutes=(-60,))
    beats = store.heartbeats(T0 - 2 * HOUR, END)
    found = coverage(store, "steps", T0, END, beats)
    assert shape(found)[1] == (60, 80, "source_off")


def test_a_beat_that_never_names_the_signal_is_no_data(store):
    store.heartbeat("app_open", T0)
    assert shape(run(store))[0] == (0, 20, "no_data")


def test_a_manual_kind_with_no_entries_is_not_logged(store):
    beat(store)
    assert shape(run(store, "sleep")) == [(0, 120, "not_logged")]


def test_an_unconfirmed_draft_is_unknown_until_confirmed(store):
    _, draft = store.record_passive("sleep", {}, (T0, END), "d", END, "Etc/UTC", "draft")
    assert shape(run(store, "sleep")) == [(0, 120, "not_logged")]
    store.confirm_draft(draft.entry_id)
    assert run(store, "sleep") == [Interval(T0, END, "known")]


def test_imprecise_entries_cover_their_stored_range(store):
    payload = {"mood": 0, "energy": 0}
    store.record("mood_moment", payload, T0 + HOUR, "within_30min", "manual", "Etc/UTC")
    assert shape(run(store, "mood_moment")) == [
        (0, 45, "not_logged"),
        (45, 75, None),
        (75, 120, "not_logged"),
    ]


def test_a_point_entry_covers_nothing_but_is_counted(store):
    payload = {"mood": 0, "energy": 0}
    store.record("mood_moment", payload, T0 + HOUR, "exact", "manual", "Etc/UTC")
    store.record("mood_moment", payload, T0, "exact", "manual", "Etc/UTC")
    store.record("mood_moment", payload, END, "exact", "manual", "Etc/UTC")
    assert shape(run(store, "mood_moment")) == [(0, 120, "not_logged")]
    assert entry_count(store, "mood_moment", T0, END) == 2


def test_entry_count_skips_drafts_and_ranges_that_only_touch(store):
    store.record_passive("sleep", {}, (T0, END), "d", END, "Etc/UTC", "draft")
    steps(store, T0 - HOUR, T0)
    steps(store, T0 + HOUR, END + HOUR, "s2")
    assert entry_count(store, "sleep", T0, END) == 0
    assert entry_count(store, "steps", T0, END) == 1


def test_points_only_signal_counts_as_used():
    gap = [Interval(T0, END, "unknown", "not_logged")]
    report = InputReport.build(
        {"mood_moment": gap}, {"mood_moment": ["manual"]}, 0.3, {"mood_moment": 2}
    )
    assert report.basis == "data"
    assert report.used == [UsedInput("mood_moment", ["manual"], 0.0)]
    assert report.missing == [MissingInput("mood_moment", "not_logged", 2.0)]
    assert InputReport.build({"mood_moment": gap}, {}, 0.3, {"mood_moment": 0}).basis == "prior"


def test_intervals_always_tile_the_range(store):
    rng = random.Random(7)
    for n in range(15):
        a = T0 + timedelta(minutes=rng.randrange(-60, 150))
        steps(store, a, a + timedelta(minutes=rng.randrange(0, 40)), f"r{n}")
    for status in ("ok", "error"):
        beat(store, status, minutes=[rng.randrange(-30, 120) for _ in range(4)])
    found = run(store)
    assert found[0].start == T0 and found[-1].end == END
    for left, right in pairwise(found):
        assert left.end == right.start
        assert (left.status, left.reason) != (right.status, right.reason)
    assert all(i.start < i.end for i in found)


def test_empty_and_invalid_ranges(store):
    assert run(store, end=T0) == []
    with pytest.raises(ValueError):
        coverage(store, "steps", END, T0, [])
    with pytest.raises(ValueError):
        coverage(store, "steps", T0.replace(tzinfo=None), END, [])


HALF = [Interval(T0, T0 + HOUR, "known"), Interval(T0 + HOUR, END, "unknown", "no_data")]


def test_covered_fraction():
    assert covered_fraction(HALF) == 0.5
    assert covered_fraction([]) == 0.0


def test_unknown_hours():
    assert unknown_hours(HALF) == 1.0
    assert unknown_hours([]) == 0.0


def test_report_json_matches_the_adr():
    gaps = [
        Interval(T0, T0 + HOUR, "unknown", "no_data"),
        Interval(T0 + HOUR, T0 + 4 * HOUR, "unknown", "source_off"),
    ]
    report = InputReport.build({"sleep": HALF, "hrv": gaps}, {"sleep": ["manual"]}, 0.55)
    assert report.used == [UsedInput("sleep", ["manual"], 0.5)]
    assert report.missing[1] == MissingInput("hrv", "source_off", 4.0)
    assert report.to_json() == {
        "used": [{"signal": "sleep", "sources": ["manual"], "coverage": 0.5}],
        "missing": [
            {"signal": "sleep", "reason": "no_data", "unknown_hours": 1.0},
            {"signal": "hrv", "reason": "source_off", "unknown_hours": 4.0},
        ],
        "confidence": 0.55,
        "basis": "data",
    }


def test_report_rests_on_priors_when_nothing_is_known():
    gap = [Interval(T0, END, "unknown", "not_logged")]
    assert InputReport.build({"sleep": gap}, {}, 0.1).basis == "prior"
    assert InputReport.build({}, {}, 0.0).basis == "prior"


@pytest.mark.parametrize("confidence", [-0.1, 1.1, float("nan")])
def test_report_refuses_bad_confidence(confidence):
    with pytest.raises(ValueError):
        InputReport.build({}, {}, confidence)


def test_import_does_not_load_numpy():
    code = "import sys, guna_engine.coverage; sys.exit('numpy' in sys.modules)"
    assert subprocess.run([sys.executable, "-c", code], check=False).returncode == 0


# ---------------------------------------------------------------------------
#  include_spans coverage tests

TZ_UTC = "Etc/UTC"
DAY0 = datetime(2025, 1, 1, tzinfo=UTC)
DAY3 = datetime(2025, 1, 4, tzinfo=UTC)


def _day_span(store, kind, payload, rng):
    return store.record(kind, payload, rng, "day_span", "manual", TZ_UTC)


def test_span_day_is_known_with_precision(store):
    _day_span(store, "ac_fan", {"device": "fan", "span": {"mode": "holds"}}, (DAY0, DAY3))
    intervals = coverage(store, "ac_fan", DAY0, DAY3, [], include_spans=True)
    assert len(intervals) == 1
    assert intervals[0].status == "known"
    assert intervals[0].precision == "day_span"


def test_except_day_is_unknown(store):
    span = {"mode": "holds", "except_days": ["2025-01-02"]}
    _day_span(store, "ac_fan", {"device": "fan", "span": span}, (DAY0, DAY3))
    intervals = coverage(store, "ac_fan", DAY0, DAY3, [], include_spans=True)
    assert len(intervals) == 3
    assert intervals[0].status == "known" and intervals[0].precision == "day_span"
    assert intervals[1].status == "unknown" and intervals[1].reason == "not_logged"
    assert intervals[2].status == "known" and intervals[2].precision == "day_span"


def test_span_day_is_ignored_without_include_spans(store):
    _day_span(
        store,
        "fresh_air",
        {"source": "window", "span": {"mode": "typical", "low": 20, "high": 30}},
        (DAY0, DAY3),
    )
    intervals = coverage(store, "fresh_air", DAY0, DAY3, [], include_spans=False)
    # fresh_air is not passive, so no heartbeat data
    assert all(i.status == "unknown" for i in intervals)


def test_a_point_entry_inside_a_span_leaves_the_days_span_known(store):
    # Which value wins on a day is ``spans.span_days``'s rule; coverage only says the days
    # are known. An exact entry has no width, so the span still covers the whole range.
    _day_span(
        store,
        "fresh_air",
        {"source": "window", "span": {"mode": "typical", "low": 20, "high": 30}},
        (DAY0, DAY3),
    )
    store.record(
        "fresh_air",
        {"source": "window", "minutes": 45},
        DAY0 + timedelta(days=1),
        "exact",
        "manual",
        TZ_UTC,
    )
    intervals = coverage(store, "fresh_air", DAY0, DAY3, [], include_spans=True)
    assert [(i.start, i.end, i.status, i.precision) for i in intervals] == [
        (DAY0, DAY3, "known", "day_span")
    ]
