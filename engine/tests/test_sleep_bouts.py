"""Phone wake bouts by set rules (ADR-009 §2). Synthetic data only."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine.sleep_bouts import phone_bouts
from guna_engine.store import Store

NOW = datetime(2026, 3, 10, 12, 0, tzinfo=UTC)
DAY = datetime(2026, 3, 1, tzinfo=UTC)
START = DAY + timedelta(hours=23, minutes=30)
END = DAY + timedelta(days=1, hours=7)


def at(day: int, h: int, m: int = 0) -> datetime:
    return datetime(2026, 3, day, h, m, tzinfo=UTC)


@pytest.fixture
def store():
    s = Store(":memory:", clock=lambda: NOW)
    yield s
    s.close()


def beats(store, signals=("screen_session",), start=START, end=END):
    t = start - timedelta(minutes=10)
    while t < end:
        store.heartbeat("collector", t, {name: "ok" for name in signals})
        t += timedelta(minutes=15)


def screen(store, a, b, ref="s"):
    store.record_passive(
        "screen_session", {"seconds": 1}, (a, b), ref + a.isoformat(), b, "Etc/UTC"
    )


def unlock(store, t):
    store.record_passive("unlock", {}, t, "u" + t.isoformat(), t, "Etc/UTC")


def run(store, **kw):
    return phone_bouts(store, START, END, store.heartbeats(START - timedelta(hours=1), END), **kw)


def hm(result):
    return [(a.strftime("%H:%M"), b.strftime("%H:%M")) for a, b in result.bouts]


def test_screen_session_gives_one_bout_with_margin(store):
    beats(store)
    screen(store, at(2, 3, 12), at(2, 3, 16))
    r = run(store)
    assert r.status == "bouts" and r.reason is None
    assert hm(r) == [("03:12", "03:18")]
    assert r.awakenings == 1


def test_close_unlocks_merge(store):
    beats(store)
    unlock(store, at(2, 2, 0))
    unlock(store, at(2, 2, 3))
    assert hm(run(store)) == [("02:00", "02:05")]


def test_far_unlocks_stay_apart(store):
    beats(store)
    unlock(store, at(2, 2, 0))
    unlock(store, at(2, 2, 20))
    r = run(store)
    assert hm(r) == [("02:00", "02:02"), ("02:20", "02:22")]
    assert r.awakenings == 2


def test_no_events_with_full_coverage(store):
    beats(store, end=END + timedelta(hours=1))
    r = run(store)
    assert (r.status, r.reason, r.awakenings, r.bouts) == ("no_phone_data", "no_events", None, [])


HOUR = timedelta(hours=1)


def test_source_off_is_not_no_events(store):
    for m in range(-10, 450, 15):
        store.heartbeat(
            "collector", START + timedelta(minutes=m), {"screen_session": "no_permission"}
        )
    r = run(store)
    assert (r.status, r.reason, r.awakenings) == ("no_phone_data", "source_off", None)


def test_no_heartbeats_is_app_not_running(store):
    r = run(store)
    assert r.status == "no_phone_data"
    assert r.reason == "app_not_running"
    assert r.awakenings is None
    assert r.unknown_minutes == (END - START) / timedelta(minutes=1)


def test_session_before_sleep_is_clipped(store):
    beats(store)
    screen(store, at(1, 22, 0), at(1, 23, 40))
    r = run(store)
    assert hm(r) == [("23:30", "23:42")]


def test_unlock_at_end_excluded_and_margin_clipped(store):
    beats(store)
    unlock(store, END)
    screen(store, END - timedelta(minutes=1), END)
    assert hm(run(store)) == [("06:59", "07:00")]


def test_unlock_at_start_counts(store):
    beats(store)
    unlock(store, START)
    assert hm(run(store)) == [("23:30", "23:32")]


@pytest.mark.parametrize(
    "kw",
    [{"merge_minutes": 0}, {"merge_minutes": 31}, {"margin_minutes": -1}, {"margin_minutes": 11}],
)
def test_bad_settings_raise(store, kw):
    with pytest.raises(ValueError):
        run(store, **kw)


def test_settings_change_result(store):
    beats(store)
    unlock(store, at(2, 2, 0))
    unlock(store, at(2, 2, 10))
    assert len(run(store).bouts) == 2
    assert hm(run(store, merge_minutes=10, margin_minutes=0)) == [("02:00", "02:10")]


def test_to_json(store):
    beats(store)
    unlock(store, at(2, 2, 0))
    out = run(store).to_json()
    json.dumps(out)
    assert out["bouts"] == [
        {"start": "2026-03-02T02:00:00Z", "end": "2026-03-02T02:02:00Z", "from": "phone"}
    ]
    assert out["status"] == "bouts" and out["awakenings"] == 1
    assert "used" in out["input_report"]
    empty = run(Store(":memory:", clock=lambda: NOW)).to_json()
    assert empty["awakenings"] is None and empty["bouts"] == []
