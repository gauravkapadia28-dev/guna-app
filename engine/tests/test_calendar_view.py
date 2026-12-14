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
