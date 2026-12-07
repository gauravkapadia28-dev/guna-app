"""Heartbeats and phone-signal day totals (ADR-001 §5, ADR-003 §3). Synthetic data only."""

from __future__ import annotations

import json
import sqlite3
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.store import Store
from guna_engine.store.schema import MIGRATIONS, SCHEMA_VERSION

T0 = datetime(2026, 1, 2, 0, 0, tzinfo=UTC)
DAY = (T0, T0 + timedelta(days=1))
PHONE_KINDS = (
    "screen_session",
    "app_use_day",
    "media_minutes_day",
    "barometer",
    "calendar_day",
    "calls_day",
)


@pytest.fixture
def store(tmp_path):
    s = Store(str(tmp_path / "t.db"))
    yield s
    s.close()


def test_heartbeats_are_listed_by_time_with_optional_signals(store):
    store.heartbeat("collector", T0 + timedelta(minutes=15), {"calls_day": "no_permission"})
    store.heartbeat("app_open", T0)
    beats = store.heartbeats(T0, T0 + timedelta(hours=1))
    assert [(b.what, b.signals) for b in beats] == [
        ("app_open", None),
        ("collector", {"calls_day": "no_permission"}),
    ]
    assert store.heartbeats(T0 + timedelta(hours=1), T0 + timedelta(hours=2)) == []
    assert store.current() == []  # a heartbeat is not an entry


def test_heartbeats_are_append_only(store):
    store.heartbeat("app_open", T0)
    for sql in ("UPDATE heartbeats SET what = 'x'", "DELETE FROM heartbeats"):
        with pytest.raises(sqlite3.IntegrityError, match="append-only"):
            store._conn.execute(sql)


def test_heartbeat_refuses_bad_values(store):
    with pytest.raises(ValueError):
        store.heartbeat("", T0)
    with pytest.raises(ValueError):
        store.heartbeat("collector", T0, {"barometer": "fine"})
    with pytest.raises(ValueError):
        store.heartbeat("collector", datetime(2026, 1, 2))  # noqa: DTZ001 - naive on purpose
    assert store.heartbeats(*DAY) == []


def test_an_older_database_gains_the_table(tmp_path):
    path = str(tmp_path / "old.db")
    raw = sqlite3.connect(path)
    raw.executescript("\n".join(MIGRATIONS[:3]) + "\nPRAGMA user_version = 3;")
    raw.close()
    upgraded = Store(path)
    upgraded.heartbeat("app_open", T0)
    assert upgraded._conn.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
    upgraded.close()


@pytest.mark.parametrize("kind", PHONE_KINDS)
def test_a_day_total_is_written_once(store, kind):
    ref = f"phone:{kind}:2026-01-02"
    payload = {"covered_minutes": 1440}
    args = (kind, payload, DAY, ref, DAY[1], "Etc/UTC")
    assert store.record_passive(*args)[0] == "added"
    assert store.record_passive(*args)[0] == "unchanged"
    # A rerun that reads something else keeps the first total.
    changed = (kind, {"covered_minutes": 1}, DAY, ref, DAY[1], "Etc/UTC")
    assert store.record_passive(*changed)[0] == "unchanged"
    assert [e.payload for e in store.current(kind)] == [payload]


def test_a_total_taken_during_the_day_is_settled_when_the_day_ends(store):
    ref = "phone:calendar_day:2026-01-02"
    early = ("calendar_day", {"events": 1}, DAY, ref, T0 + timedelta(hours=9), "Etc/UTC")
    final = ("calendar_day", {"events": 2}, DAY, ref, DAY[1], "Etc/UTC")
    assert store.record_passive(*early)[0] == "added"
    assert store.record_passive(*final)[0] == "updated"
    assert store.record_passive(*final)[0] == "unchanged"


def call(op, **args):
    return json.loads(bridge.handle(json.dumps({"v": 1, "op": op, "args": args})))


def test_bridge_heartbeat_ops(tmp_path):
    assert call("engine.open", path=str(tmp_path / "b.db"))["ok"]
    at = "2026-01-02T00:00:00Z"
    assert call("store.heartbeat", what="app_open", at=at)["ok"]
    assert call("store.heartbeat", what="collector", at=at, signals={"barometer": "ok"})["ok"]
    beats = call("store.heartbeats", start=at, end=at)["result"]["heartbeats"]
    assert [sorted(b) for b in beats] == [["at", "what"], ["at", "signals", "what"]]
    bad = call("store.heartbeat", what="collector", at=at, signals={"barometer": 1})
    assert bad["error"]["code"] == "invalid_args"
    assert call("store.heartbeats", start=at)["error"]["code"] == "invalid_args"
