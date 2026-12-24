"""The calendar's month and day views (ADR-008 §8, #323). Every value is synthetic."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge, calendar_view
from guna_engine.store import Store

NOW = datetime(2030, 4, 1, 9, tzinfo=UTC)
TZ = "UTC"


def at(day: int, hour: int = 0) -> datetime:
    return datetime(2030, 3, day, hour, tzinfo=UTC)


@pytest.fixture
def store() -> Store:
    s = Store(":memory:", clock=lambda: NOW)
    s.record("food", {"items": ["rice"], "portion": "usual"}, at(3, 13), "exact", "manual", TZ)
    _, sleep = s.record_passive(
        "sleep", {}, (at(4, 1), at(4, 7)), "hc:sleep:1", at(4, 7), TZ, "draft"
    )
    s.confirm_draft(sleep.entry_id)
    s.record_passive("sleep", {}, (at(5, 1), at(5, 7)), "hc:sleep:2", at(5, 7), TZ, "draft")
    for hour in range(3):
        s.record_passive(
            "heart_rate",
            {"bpm": 60},
            (at(6, hour), at(6, hour) + timedelta(minutes=5)),
            f"hc:hr:{hour}",
            at(6, hour),
            TZ,
        )
    s.record(
        "fresh_air",
        {"source": "walk", "span": {"mode": "typical", "except_days": ["2030-03-11"]}},
        (at(10), at(13)),
        "day_span",
        "manual",
        TZ,
    )
    s.record("stay", {"land": "dry"}, (at(20), at(23)), "exact", "manual", TZ)
    return s


def days(store: Store) -> dict[int, dict]:
    view = calendar_view.month(store, 2030, 3, TZ)
    assert len(view["days"]) == 31
    return {int(d["date"][-2:]): d for d in view["days"]}


def test_month_marks_each_kind_of_day(store: Store) -> None:
    d = days(store)
    assert d[3]["entries"] == {
        "food": {"manual": 1, "confirmed_draft": 0, "passive": 0, "import": 0}
    }
    assert d[3]["state"] == "logged"
    assert d[4]["entries"]["sleep"]["confirmed_draft"] == 1
    assert d[5]["drafts"] == 1
    assert d[5]["entries"] == {}
    assert d[5]["state"] == "unknown"
    assert d[6]["passive_signals"] > 0
    assert d[6]["entries"] == {}
    assert d[6]["state"] == "unknown"
    assert d[1]["state"] == "unknown"


def test_spans_are_bars_with_a_break_on_excepted_days(store: Store) -> None:
    d = days(store)
    for day in (10, 11, 12):
        (span,) = d[day]["spans"]
        assert (span["kind"], span["mode"], span["first"], span["last"]) == (
            "fresh_air",
            "typical",
            "2030-03-10",
            "2030-03-12",
        )
        assert span["excepted"] is (day == 11)
    assert d[10]["state"] == "logged"
    assert d[11]["state"] == "unknown"
    assert d[13]["spans"] == []


def test_stays_cover_their_days(store: Store) -> None:
    d = days(store)
    for day in (20, 21, 22):
        (stay,) = d[day]["stays"]
        assert (stay["land"], stay["first"], stay["last"]) == ("dry", "2030-03-20", "2030-03-22")
        assert d[day]["state"] == "logged"
    assert d[23]["stays"] == []
    assert "stay" not in d[20]["entries"]


def test_a_single_entry_overrides_a_span_day(store: Store) -> None:
    store.record("fresh_air", {"source": "window"}, at(12, 8), "exact", "manual", TZ)
    assert days(store)[12]["spans"][0]["overridden"] is True
    assert days(store)[10]["spans"][0]["overridden"] is False


def test_the_month_reports_its_inputs(store: Store) -> None:
    report = calendar_view.month(store, 2030, 3, TZ)["input_report"]
    assert report["basis"] == "data"
    assert report["used"][0]["signal"] == "entries"
    assert report["missing"][0]["reason"] == "not_logged"


def test_an_empty_month_is_unknown_never_zero() -> None:
    view = calendar_view.month(Store(":memory:", clock=lambda: NOW), 2030, 2, TZ)
    assert {d["state"] for d in view["days"]} == {"unknown"}
    assert view["input_report"]["basis"] == "prior"


def test_days_follow_the_zone() -> None:
    s = Store(":memory:", clock=lambda: NOW)
    # 20:00 UTC on the 2nd is the 3rd in Kolkata.
    s.record("food", {"items": ["rice"], "portion": "usual"}, at(2, 20), "exact", "manual", TZ)
    view = calendar_view.month(s, 2030, 3, "Asia/Kolkata")
    by_day = {int(d["date"][-2:]): d for d in view["days"]}
    assert by_day[3]["state"] == "logged"
    assert by_day[2]["state"] == "unknown"


def test_day_lists_entries_drafts_and_the_span(store: Store) -> None:
    view = calendar_view.day_view(store, at(10).date(), TZ)
    assert [s["entry_id"] for s in view["spans"]] and view["spans"][0]["kind"] == "fresh_air"
    assert view["state"] == "logged"
    day4 = calendar_view.day_view(store, at(4).date(), TZ)
    (entry,) = day4["entries"]
    assert (entry["kind"], entry["source"], entry["confirmed"]) == ("sleep", "draft", True)
    assert len(calendar_view.day_view(store, at(5).date(), TZ)["drafts"]) == 1


def call(op: str, args: dict) -> dict:
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": "1", "op": op, "args": args})))


@pytest.fixture
def opened(tmp_path):
    assert call("engine.open", {"path": str(tmp_path / "g.db")})["ok"]
    yield
    bridge._engine.store = None


@pytest.mark.usefixtures("opened")
@pytest.mark.parametrize(
    ("op", "args", "field"),
    [
        ("calendar.month", {"year": 2030, "month": 13, "tz": TZ}, "month"),
        ("calendar.month", {"year": "2030", "month": 3, "tz": TZ}, "year"),
        ("calendar.month", {"year": 2030, "month": 3, "tz": "Mars/Base"}, "tz"),
        ("calendar.day", {"date": "2030-3-1", "tz": TZ}, "date"),
        ("calendar.day", {"date": "2030-03-01"}, "tz"),
    ],
)
def test_bad_args_name_their_field(op: str, args: dict, field: str) -> None:
    answer = call(op, args)
    assert answer["ok"] is False
    assert answer["error"]["code"] == "invalid_args"
    assert answer["error"]["detail"]["field"] == field


@pytest.mark.usefixtures("opened")
def test_bridge_ops_answer() -> None:
    month = call("calendar.month", {"year": 2030, "month": 2, "tz": TZ})
    assert month["ok"] and len(month["result"]["days"]) == 28
    day = call("calendar.day", {"date": "2030-02-03", "tz": TZ})
    assert day["ok"] and day["result"]["state"] == "unknown"


def _utc(year: int, month: int, day: int, hour: int, minute: int = 0) -> datetime:
    return datetime(year, month, day, hour, minute, tzinfo=UTC)


def _month_by_day(
    s: Store, year: int, month_number: int, tz: str = TZ, rollover_hour: int = 0
) -> dict[int, dict]:
    view = calendar_view.month(s, year, month_number, tz, rollover_hour=rollover_hour)
    return {int(d["date"][-2:]): d for d in view["days"]}


def test_s9_exact_overnight_sleep_continues_without_double_counting() -> None:
    s = Store(":memory:", clock=lambda: NOW)
    s9 = s.record(
        "sleep",
        {"quality": 4},
        (_utc(2026, 3, 7, 23), _utc(2026, 3, 8, 7)),
        "exact",
        "manual",
        TZ,
    )

    mar7 = calendar_view.day_view(s, _utc(2026, 3, 7, 0).date(), TZ, rollover_hour=3)
    mar8 = calendar_view.day_view(s, _utc(2026, 3, 8, 0).date(), TZ, rollover_hour=3)
    assert [e["entry_id"] for e in mar7["entries"]] == [s9.entry_id]
    assert mar7["entries"][0]["occurred"]["tz"] == TZ
    assert mar7["continuations"] == []
    assert mar7["state"] == "logged"

    expected_cont = {
        "entry_id": s9.entry_id,
        "kind": "sleep",
        "source": "manual",
        "confirmed": True,
        "continued_from": "2026-03-07",
        "occurred": {
            "start": "2026-03-07T23:00:00Z",
            "end": "2026-03-08T07:00:00Z",
            "tz": "UTC",
        },
        "precision": "exact",
    }
    assert mar8["entries"] == []
    assert mar8["continuations"] == [expected_cont]
    assert mar8["state"] == "unknown"

    month_days = _month_by_day(s, 2026, 3, TZ, rollover_hour=3)
    assert month_days[7]["continuations"] == []
    assert month_days[7]["state"] == "logged"
    assert month_days[8]["entries"] == {}
    assert month_days[8]["continuations"] == [expected_cont]
    assert month_days[8]["state"] == "unknown"
    total_sleep = sum(d["entries"].get("sleep", {}).get("manual", 0) for d in month_days.values())
    assert total_sleep == 1


@pytest.mark.parametrize(
    ("rollover_hour", "end_hour", "end_minute", "continues"),
    [
        (3, 3, 0, False),
        (3, 3, 1, True),
        (0, 0, 0, False),
        (0, 0, 1, True),
    ],
)
def test_exact_boundary_end_does_not_spill_into_next_day(
    rollover_hour: int, end_hour: int, end_minute: int, continues: bool
) -> None:
    s = Store(":memory:", clock=lambda: NOW)
    entry = s.record(
        "sleep",
        {"quality": 3},
        (_utc(2026, 3, 7, 22), _utc(2026, 3, 8, end_hour, end_minute)),
        "exact",
        "manual",
        TZ,
    )
    mar8 = calendar_view.day_view(s, _utc(2026, 3, 8, 0).date(), TZ, rollover_hour=rollover_hour)
    if continues:
        assert [c["entry_id"] for c in mar8["continuations"]] == [entry.entry_id]
        assert mar8["continuations"][0]["continued_from"] == "2026-03-07"
    else:
        assert mar8["continuations"] == []
    assert mar8["state"] == "unknown"


def test_imprecise_points_spans_passive_and_drafts_do_not_continue() -> None:
    s = Store(":memory:", clock=lambda: NOW)
    # S1: within_30min straddling rollover 03:00
    s.record(
        "sleep",
        {"quality": 1},
        (_utc(2026, 3, 8, 2, 45), _utc(2026, 3, 8, 3, 15)),
        "within_30min",
        "manual",
        TZ,
    )
    # S3: within_30min overnight
    s.record(
        "sleep",
        {"quality": 2},
        (_utc(2026, 3, 7, 23), _utc(2026, 3, 8, 7)),
        "within_30min",
        "manual",
        TZ,
    )
    # S4: part_of_day overnight
    s.record(
        "sleep",
        {"quality": 3},
        (_utc(2026, 3, 7, 21), _utc(2026, 3, 8, 5)),
        "part_of_day",
        "manual",
        TZ,
    )
    # S8: exact zero-length point right at rollover (starts on Mar 8, never continues)
    s8 = s.record("sleep", {"quality": 4}, _utc(2026, 3, 8, 3), "exact", "manual", TZ)
    # day_span across Mar 7-Mar 9 (shown in spans, never in continuations)
    s.record(
        "fresh_air",
        {"source": "walk", "span": {"mode": "typical", "except_days": []}},
        (_utc(2026, 3, 7, 0), _utc(2026, 3, 10, 0)),
        "day_span",
        "manual",
        TZ,
    )
    # Passive exact interval crossing rollover
    s.record_passive(
        "heart_rate",
        {"bpm": 60},
        (_utc(2026, 3, 8, 2, 50), _utc(2026, 3, 8, 3, 10)),
        "hc:hr:cross",
        _utc(2026, 3, 8, 3, 10),
        TZ,
    )
    # Unconfirmed exact draft crossing rollover
    s.record_passive(
        "sleep",
        {},
        (_utc(2026, 3, 7, 23), _utc(2026, 3, 8, 7)),
        "hc:sleep:draft",
        _utc(2026, 3, 8, 7),
        TZ,
        "draft",
    )
    # Non-sleep exact positive interval crossing rollover SHOULD continue
    walk = s.record(
        "exercise",
        {"type": "walk", "intensity": "light"},
        (_utc(2026, 3, 8, 2, 30), _utc(2026, 3, 8, 3, 30)),
        "exact",
        "manual",
        TZ,
    )

    mar8 = calendar_view.day_view(s, _utc(2026, 3, 8, 0).date(), TZ, rollover_hour=3)
    assert [e["entry_id"] for e in mar8["entries"]] == [s8.entry_id]
    assert [c["entry_id"] for c in mar8["continuations"]] == [walk.entry_id]
    assert mar8["continuations"][0]["continued_from"] == "2026-03-07"
    assert mar8["state"] == "logged"


def test_draft_crossing_rollover_follows_rollover_hour() -> None:
    s = Store(":memory:", clock=lambda: NOW)
    _, draft = s.record_passive(
        "sleep",
        {},
        (_utc(2026, 3, 8, 1, 30), _utc(2026, 3, 8, 2, 30)),
        "hc:sleep:0130",
        _utc(2026, 3, 8, 2, 30),
        TZ,
        "draft",
    )

    mar7 = calendar_view.day_view(s, _utc(2026, 3, 7, 0).date(), TZ, rollover_hour=3)
    mar8 = calendar_view.day_view(s, _utc(2026, 3, 8, 0).date(), TZ, rollover_hour=3)
    assert [d["entry_id"] for d in mar7["drafts"]] == [draft.entry_id]
    assert mar8["drafts"] == []

    month_days = _month_by_day(s, 2026, 3, TZ, rollover_hour=3)
    assert month_days[7]["drafts"] == 1
    assert month_days[8]["drafts"] == 0


def test_multiday_and_cross_month_exact_sleep_continuations() -> None:
    s = Store(":memory:", clock=lambda: NOW)
    three_day = s.record(
        "sleep",
        {"quality": 4},
        (_utc(2026, 3, 7, 23), _utc(2026, 3, 9, 7)),
        "exact",
        "manual",
        TZ,
    )
    cross_month = s.record(
        "sleep",
        {"quality": 3},
        (_utc(2026, 2, 28, 22), _utc(2026, 3, 2, 6)),
        "exact",
        "manual",
        TZ,
    )

    mar = _month_by_day(s, 2026, 3, TZ, rollover_hour=3)
    assert [c["entry_id"] for c in mar[1]["continuations"]] == [cross_month.entry_id]
    assert mar[1]["continuations"][0]["continued_from"] == "2026-02-28"
    assert [c["entry_id"] for c in mar[2]["continuations"]] == [cross_month.entry_id]
    assert mar[2]["continuations"][0]["continued_from"] == "2026-02-28"
    assert mar[3]["continuations"] == []

    assert mar[7]["entries"]["sleep"]["manual"] == 1
    assert mar[7]["continuations"] == []
    assert [c["entry_id"] for c in mar[8]["continuations"]] == [three_day.entry_id]
    assert mar[8]["continuations"][0]["continued_from"] == "2026-03-07"
    assert [c["entry_id"] for c in mar[9]["continuations"]] == [three_day.entry_id]
    assert mar[9]["continuations"][0]["continued_from"] == "2026-03-07"
    assert mar[10]["continuations"] == []

    assert sum(d["entries"].get("sleep", {}).get("manual", 0) for d in mar.values()) == 1
    mar1 = calendar_view.day_view(s, _utc(2026, 3, 1, 0).date(), TZ, rollover_hour=3)
    assert [c["entry_id"] for c in mar1["continuations"]] == [cross_month.entry_id]


def test_shortening_or_retracting_updates_continuations_immediately() -> None:
    s = Store(":memory:", clock=lambda: NOW)
    s9 = s.record(
        "sleep",
        {"quality": 4},
        (_utc(2026, 3, 7, 23), _utc(2026, 3, 8, 7)),
        "exact",
        "manual",
        TZ,
    )
    assert (
        len(
            calendar_view.day_view(s, _utc(2026, 3, 8, 0).date(), TZ, rollover_hour=3)[
                "continuations"
            ]
        )
        == 1
    )

    s.edit(
        s9.entry_id,
        {"occurred": (_utc(2026, 3, 7, 23), _utc(2026, 3, 8, 3))},
        expected_version=1,
    )
    assert (
        calendar_view.day_view(s, _utc(2026, 3, 8, 0).date(), TZ, rollover_hour=3)["continuations"]
        == []
    )
    assert (
        len(calendar_view.day_view(s, _utc(2026, 3, 7, 0).date(), TZ, rollover_hour=3)["entries"])
        == 1
    )

    s.retract(s9.entry_id, expected_version=2)
    assert (
        calendar_view.day_view(s, _utc(2026, 3, 7, 0).date(), TZ, rollover_hour=3)["entries"] == []
    )
    assert (
        calendar_view.day_view(s, _utc(2026, 3, 8, 0).date(), TZ, rollover_hour=3)["continuations"]
        == []
    )


def test_stays_honor_rollover_hour_and_preserve_day_span() -> None:
    s = Store(":memory:", clock=lambda: NOW)
    # Ends at exact 03:00 rollover -> ends on Mar 22, does NOT spill into Mar 23.
    s.record(
        "stay",
        {"land": "dry"},
        (_utc(2026, 3, 20, 3), _utc(2026, 3, 23, 3)),
        "exact",
        "manual",
        TZ,
    )
    # Ends at 03:01 -> spills into Mar 26.
    s.record(
        "stay",
        {"land": "marshy"},
        (_utc(2026, 3, 24, 3), _utc(2026, 3, 26, 3, 1)),
        "exact",
        "manual",
        TZ,
    )
    # day_span stays whole-day in its own zone regardless of rollover_hour.
    s.record(
        "fresh_air",
        {"source": "walk", "span": {"mode": "typical", "except_days": []}},
        (_utc(2026, 3, 10, 0), _utc(2026, 3, 13, 0)),
        "day_span",
        "manual",
        TZ,
    )

    d = _month_by_day(s, 2026, 3, TZ, rollover_hour=3)
    for day in (20, 21, 22):
        assert d[day]["stays"][0]["last"] == "2026-03-22"
    assert d[23]["stays"] == []
    for day in (24, 25, 26):
        assert d[day]["stays"][0]["last"] == "2026-03-26"
    assert d[27]["stays"] == []

    for day in (10, 11, 12):
        assert (d[day]["spans"][0]["first"], d[day]["spans"][0]["last"]) == (
            "2026-03-10",
            "2026-03-12",
        )
    assert d[13]["spans"] == []


def test_dst_transitions_in_america_new_york() -> None:
    ny = "America/New_York"
    s = Store(":memory:", clock=lambda: NOW)
    # Spring forward 2026-03-08: 01:30 EST = 06:30Z, 03:00 EDT = 07:00Z, 03:30 EDT = 07:30Z
    spring_boundary = s.record(
        "sleep",
        {"quality": 3},
        (_utc(2026, 3, 8, 6, 30), _utc(2026, 3, 8, 7, 0)),
        "exact",
        "manual",
        ny,
    )
    spring_cross = s.record(
        "exercise",
        {"type": "walk", "intensity": "light"},
        (_utc(2026, 3, 8, 6, 30), _utc(2026, 3, 8, 7, 30)),
        "exact",
        "manual",
        ny,
    )
    mar7 = calendar_view.day_view(s, _utc(2026, 3, 7, 0).date(), ny, rollover_hour=3)
    mar8 = calendar_view.day_view(s, _utc(2026, 3, 8, 0).date(), ny, rollover_hour=3)
    assert {e["entry_id"] for e in mar7["entries"]} == {
        spring_boundary.entry_id,
        spring_cross.entry_id,
    }
    assert [c["entry_id"] for c in mar8["continuations"]] == [spring_cross.entry_id]
    assert mar8["continuations"][0]["continued_from"] == "2026-03-07"

    # Fall back 2026-11-01: 01:30 EDT = 05:30Z, 03:00 EST = 08:00Z, 03:01 EST = 08:01Z
    fall_boundary = s.record(
        "sleep",
        {"quality": 4},
        (_utc(2026, 11, 1, 5, 30), _utc(2026, 11, 1, 8, 0)),
        "exact",
        "manual",
        ny,
    )
    fall_cross = s.record(
        "exercise",
        {"type": "walk", "intensity": "light"},
        (_utc(2026, 11, 1, 5, 30), _utc(2026, 11, 1, 8, 1)),
        "exact",
        "manual",
        ny,
    )
    oct31 = calendar_view.day_view(s, _utc(2026, 10, 31, 0).date(), ny, rollover_hour=3)
    nov1 = calendar_view.day_view(s, _utc(2026, 11, 1, 0).date(), ny, rollover_hour=3)
    assert {e["entry_id"] for e in oct31["entries"]} == {
        fall_boundary.entry_id,
        fall_cross.entry_id,
    }
    assert [c["entry_id"] for c in nov1["continuations"]] == [fall_cross.entry_id]
    assert nov1["continuations"][0]["continued_from"] == "2026-10-31"


@pytest.mark.usefixtures("opened")
def test_bridge_returns_continuations_with_configured_rollover() -> None:
    assert call("settings.set", {"rollover_hour": 3})["ok"]
    rec = call(
        "store.record",
        {
            "kind": "sleep",
            "payload": {"quality": 4},
            "occurred": {
                "start": "2026-03-07T23:00:00Z",
                "end": "2026-03-08T07:00:00Z",
                "precision": "exact",
                "tz": "UTC",
            },
            "source": "manual",
        },
    )
    assert rec["ok"]
    eid = rec["result"]["entry_id"]

    month = call("calendar.month", {"year": 2026, "month": 3, "tz": TZ})
    assert month["ok"]
    by_day = {int(d["date"][-2:]): d for d in month["result"]["days"]}
    assert by_day[7]["entries"]["sleep"]["manual"] == 1
    assert by_day[7]["continuations"] == []
    assert [c["entry_id"] for c in by_day[8]["continuations"]] == [eid]
    assert by_day[8]["state"] == "unknown"

    day = call("calendar.day", {"date": "2026-03-08", "tz": TZ})
    assert day["ok"]
    assert [c["entry_id"] for c in day["result"]["continuations"]] == [eid]
    assert day["result"]["continuations"][0]["continued_from"] == "2026-03-07"


def test_continuations_sorted_by_occurred_start_and_entry_id() -> None:
    s = Store(":memory:", clock=lambda: NOW)
    later = s.record(
        "exercise",
        {"type": "walk", "intensity": "light"},
        (_utc(2026, 3, 8, 2, 30), _utc(2026, 3, 8, 3, 30)),
        "exact",
        "manual",
        TZ,
    )
    tie_a = s.record(
        "sleep",
        {"quality": 4},
        (_utc(2026, 3, 7, 23), _utc(2026, 3, 8, 7)),
        "exact",
        "manual",
        TZ,
    )
    tie_b = s.record(
        "exercise",
        {"type": "yoga", "intensity": "light"},
        (_utc(2026, 3, 7, 23), _utc(2026, 3, 8, 4)),
        "exact",
        "manual",
        TZ,
    )
    mar8 = calendar_view.day_view(s, _utc(2026, 3, 8, 0).date(), TZ, rollover_hour=3)
    expected = sorted([tie_a.entry_id, tie_b.entry_id]) + [later.entry_id]
    assert [c["entry_id"] for c in mar8["continuations"]] == expected
