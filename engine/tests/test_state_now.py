"""state.now: bands and slope over phase ratings. Synthetic data only."""

import json
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.bridge import handle
from guna_engine.measures import STATES
from guna_engine.state_now import state_now
from guna_engine.store import Store

NOW = datetime(2020, 3, 10, 18, 0, tzinfo=UTC)
DEPLETION = ({"fear": 3, "weakness": 3}, {"fog": 0, "slow_start": 0})
OBSTRUCTION = ({"fear": 0, "weakness": 0}, {"fog": 3, "slow_start": 3})


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:")) as s:
        yield s


def record(store, kind, payload, at, tz="UTC", **extra):
    return store.record(kind, payload, (at, at), "exact", "manual", tz, **extra)


def rate(store, phase, days_ago=0, hours=-6, **extra):
    at = NOW - timedelta(days=days_ago) + timedelta(hours=hours)
    return record(store, "phase_rating", {"phase": phase}, at, **extra)


def signs(store, payloads):
    for payload in payloads:
        record(store, "low_signs", payload, NOW - timedelta(hours=2))


def history(store, latest, earlier):
    """Ratings on consecutive days, ``earlier`` oldest first, ``latest`` today."""
    for days_ago, phase in enumerate(reversed(earlier), start=1):
        rate(store, phase, days_ago)
    rate(store, latest)


def test_no_ratings_is_unknown(store):
    reading = state_now(store, NOW)
    assert (reading.state, reading.band) == (None, "unknown")
    assert reading.latest_phase is None and reading.latest_day is None and reading.slope is None
    assert reading.text == "Not enough recent phase ratings to read a state."
    report = reading.input_report
    assert (report.used, report.basis, report.confidence) == ([], "prior", 0)
    assert [(m.signal, m.reason) for m in report.missing] == [("phase_rating", "not_logged")]


@pytest.mark.parametrize("days_ago, band", [(2, "high"), (3, "unknown"), (4, "unknown")])
def test_latest_must_be_recent(store, days_ago, band):
    rate(store, 3, days_ago)
    reading = state_now(store, NOW)
    assert reading.band == band
    assert reading.input_report.confidence == pytest.approx(1 / 7)
    assert reading.input_report.basis == ("data" if band == "high" else "prior")


@pytest.mark.parametrize(
    "payloads, state, kind",
    [
        (DEPLETION, "low_depletion", "depletion"),
        (OBSTRUCTION, "low_obstruction", "obstruction"),
        ((), None, "unclear"),
    ],
)
def test_low_takes_its_kind_from_the_signs(store, payloads, state, kind):
    rate(store, -2)
    signs(store, payloads)
    reading = state_now(store, NOW)
    assert (reading.band, reading.state, reading.low_kind) == ("low", state, kind)
    assert state is None or state in STATES
    missing = {m.signal for m in reading.input_report.missing}
    used = {u.signal for u in reading.input_report.used}
    assert {"phase_rating", "low_signs", "body_signs", "sleep"} <= used | missing


@pytest.mark.parametrize(
    "latest, earlier, band, state",
    [
        (0, [2, 2], "sliding", "sliding"),
        (1, [-1, -1], "rising", "rising"),
        (0, [0, 1], "steady", None),
        (0, [], "steady", None),
        (3, [3], "high", "high"),
        (2, [4, 4], "sliding", "sliding"),
    ],
)
def test_bands(store, latest, earlier, band, state):
    history(store, latest, earlier)
    reading = state_now(store, NOW)
    assert (reading.band, reading.state, reading.low_kind) == (band, state, None)
    assert reading.latest_phase == latest
    assert reading.latest_day == "2020-03-10"
    assert (reading.slope is None) == (not earlier)


def test_slope_uses_only_the_three_latest_earlier_days(store):
    history(store, 1, [-4, 1, 1, 1])
    reading = state_now(store, NOW)
    assert (reading.slope, reading.band) == (0, "steady")
    assert reading.text.endswith("over the last 4 days).")


def test_later_rating_of_a_day_counts(store):
    rate(store, 3, hours=-2)
    rate(store, 0, hours=-8)
    assert state_now(store, NOW).latest_phase == 3


@pytest.mark.parametrize("extra", [{"backfilled": True}, {}], ids=["backfilled", "retracted"])
def test_ignored_ratings(store, extra):
    rate(store, 1, 1)
    entry = rate(store, 4, **extra)
    if not extra:
        store.retract(entry.entry_id)
    reading = state_now(store, NOW)
    assert (reading.latest_phase, reading.latest_day) == (1, "2020-03-09")


def test_day_follows_the_entry_zone(store):
    # 20:00 UTC on the 9th is already the 10th in a +05:30 zone.
    at = datetime(2020, 3, 9, 20, 0, tzinfo=UTC)
    record(store, "phase_rating", {"phase": 2}, at, tz="Asia/Kolkata")
    assert state_now(store, NOW).latest_day == "2020-03-10"


def test_future_rating_is_ignored(store):
    rate(store, 3, hours=2)
    assert state_now(store, NOW).band == "unknown"


def test_naive_now_is_refused(store):
    with pytest.raises(ValueError):
        state_now(store, NOW.replace(tzinfo=None))


def test_bridge_op(tmp_path):
    def call(op, args):
        return json.loads(handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))

    previous = bridge._engine.store, bridge._engine.path
    bridge._engine.store, bridge._engine.path = None, None
    try:
        assert call("engine.open", {"path": str(tmp_path / "s.db")})["ok"]
        response = call("state.now", {"now": "2020-03-10T18:00:00Z"})
        assert response["ok"], response
        assert response["result"]["band"] == "unknown"
        assert response["result"]["input_report"]["basis"] == "prior"
        assert call("state.now", {"now": "yesterday"})["error"]["code"] == "invalid_args"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous
