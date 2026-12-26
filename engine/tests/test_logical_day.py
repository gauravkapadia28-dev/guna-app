"""Logical day helper and rollover_hour / home_tiles settings. Synthetic data only."""

import json
from datetime import UTC, date, datetime, timedelta, timezone

import pytest

from guna_engine import bridge
from guna_engine.calendar_view import month
from guna_engine.logical_day import (
    DEFAULT_ROLLOVER_HOUR,
    logical_day,
    logical_day_bounds,
    validate_rollover_hour,
)
from guna_engine.settings import home_tiles, rollover_hour, set_home_tiles, set_rollover_hour
from guna_engine.store import Store


def test_late_night_maps_to_previous_logical_day():
    ist = timezone(timedelta(hours=5, minutes=30))
    assert logical_day(datetime(2026, 12, 19, 1, 30, tzinfo=ist), "Asia/Kolkata", 3) == date(
        2026, 12, 18
    )
    assert logical_day(datetime(2026, 12, 19, 2, 59, tzinfo=ist), "Asia/Kolkata", 3) == date(
        2026, 12, 18
    )
    assert logical_day(datetime(2026, 12, 19, 3, 0, tzinfo=ist), "Asia/Kolkata", 3) == date(
        2026, 12, 19
    )


def test_rollover_hour_zero_uses_calendar_midnight():
    assert logical_day(datetime(2026, 12, 19, 0, 1, tzinfo=UTC), "UTC", 0) == date(2026, 12, 19)


def test_logical_day_bounds_cover_24_hours_utc():
    start, end = logical_day_bounds(date(2026, 12, 18), "UTC", 3)
    assert start == datetime(2026, 12, 18, 3, 0, tzinfo=UTC)
    assert end == datetime(2026, 12, 19, 3, 0, tzinfo=UTC)


def test_invalid_inputs_rejected():
    with pytest.raises(ValueError):
        logical_day(datetime(2026, 12, 19, 1, 0), "UTC", 3)
    for bad in (-1, 6, True, False, 2.5):
        with pytest.raises(ValueError):
            validate_rollover_hour(bad)  # type: ignore[arg-type]


def test_settings_rollover_and_home_tiles_versioned(tmp_path):
    store = Store(str(tmp_path / "s.db"))
    try:
        assert rollover_hour(store) == DEFAULT_ROLLOVER_HOUR
        set_rollover_hour(store, 4)
        set_rollover_hour(store, 2)
        assert rollover_hour(store) == 2
        assert len(store.profile_history("settings", "rollover_hour")) == 2

        defaults = home_tiles(store)
        assert "food" in defaults["pinned"] and defaults["hidden"] == []
        saved = set_home_tiles(store, ["food", "sleep"], ["sleep", "bowel"])
        assert saved == {"pinned": ["food", "sleep"], "hidden": ["bowel"]}
        assert home_tiles(store) == saved
    finally:
        store.close()


def test_calendar_month_respects_rollover_hour(tmp_path):
    store = Store(str(tmp_path / "c.db"))
    try:
        store.record(
            "note",
            {"text": "late"},
            datetime(2026, 12, 19, 1, 15, tzinfo=UTC),
            "exact",
            "manual",
            "UTC",
        )
        rolled = month(store, 2026, 12, "UTC", rollover_hour=3)
        by_date = {d["date"]: d for d in rolled["days"]}
        assert by_date["2026-12-18"]["state"] == "logged"
        assert by_date["2026-12-19"]["state"] == "unknown"
    finally:
        store.close()


def test_bridge_settings_rollover_and_tiles(tmp_path):
    def call(op, args):
        return json.loads(bridge.handle(json.dumps({"v": 1, "id": "1", "op": op, "args": args})))

    assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
    try:
        got = call("settings.get", {})["result"]
        assert got["rollover_hour"] == DEFAULT_ROLLOVER_HOUR
        assert call("settings.set", {"rollover_hour": 4})["result"]["rollover_hour"] == 4
        assert call("settings.set", {"rollover_hour": 9})["error"]["code"] == "invalid_args"
        tiles = call("settings.set", {"home_tiles": {"pinned": ["food"], "hidden": ["ac_fan"]}})
        assert tiles["result"]["home_tiles"] == {"pinned": ["food"], "hidden": ["ac_fan"]}
    finally:
        bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None
