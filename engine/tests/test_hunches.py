"""Hunches: outcome rules, scoring, references and the bridge op (#339, ADR-010 §4).

Synthetic data only.
"""

from __future__ import annotations

import json
import subprocess
import sys
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.hunches import brier, log_score, score_hunches
from guna_engine.kinds import PayloadError
from guna_engine.store import Store

D0 = datetime(2030, 3, 1, tzinfo=UTC)
DAY = timedelta(days=1)
H = timedelta(hours=1)
LATE = D0 + 400 * DAY


class Clock:
    """A settable clock, so ``logged_at`` can be placed before or after what it is about."""

    def __init__(self) -> None:
        self.now = D0

    def __call__(self) -> datetime:
        return self.now


@pytest.fixture
def clock() -> Clock:
    return Clock()


@pytest.fixture
def store(clock: Clock) -> Iterator[Store]:
    with closing(Store(":memory:", clock=clock)) as opened:
        yield opened


def rate(store: Store, day: int, value: int) -> None:
    store.record(
        "phase_rating", {"phase": value}, D0 + day * DAY + 12 * H, "exact", "manual", "UTC"
    )


def hunch(store: Store, target: str = "phase_turn_down", confidence: int = 70, days: int = 7):
    payload = {
        "target": target,
        "confidence": confidence,
        "check_by": (D0 + days * DAY).date().isoformat(),
    }
    return store.record("hunch", payload, D0 + 13 * H, "exact", "manual", "UTC")


def only(store: Store, now: datetime = LATE):
    got = score_hunches(store, now)
    assert len(got.hunches) == 1
    return got.hunches[0]


def test_formulas() -> None:
    assert brier(70, True) == pytest.approx(0.09)
    assert brier(70, False) == pytest.approx(0.49)
    assert log_score(70, True) == pytest.approx(-0.35667, abs=1e-4)
    assert log_score(100, True) == pytest.approx(-0.01005, abs=1e-4)
    assert log_score(0, False) == pytest.approx(-0.01005, abs=1e-4)


def test_down_happens_on_a_lower_rating(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    entry = hunch(store)
    rate(store, 2, -1)
    clock.now = LATE
    got = only(store)
    assert got.entry_id == entry.entry_id
    assert got.status == "scored" and got.outcome == "happened"
    assert got.brier == pytest.approx(0.09)
    assert got.outcome_at == D0 + 2 * DAY + 12 * H
    assert got.log == pytest.approx(log_score(70, True))


def test_known_early_before_check_by(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    hunch(store, days=30)
    rate(store, 2, 0)
    got = only(store, D0 + 3 * DAY)
    assert got.outcome == "happened" and got.brier == pytest.approx(0.09)


def test_up_mirrors_down(store: Store, clock: Clock) -> None:
    rate(store, -1, -1)
    clock.now = D0 + 13 * H
    hunch(store, "phase_turn_up", 40)
    rate(store, 1, 0)
    got = only(store)
    assert got.outcome == "happened" and got.brier == pytest.approx(0.36)
    other = Store(":memory:", clock=Clock())
    other._clock.now = D0
    rate(other, -1, -1)
    other._clock.now = D0 + 13 * H
    hunch(other, "phase_turn_down", 40)
    rate(other, 1, 0)
    assert only(other).outcome == "did_not_happen"
    other.close()


def test_no_ratings_in_window_is_unscored(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    hunch(store)
    got = only(store)
    assert got.status == "unknown" and got.outcome is None and got.brier is None
    result = score_hunches(store, LATE)
    assert result.all["n"] == 0 and result.input_report.basis == "prior"
    assert result.input_report.missing[0].signal == "phase_rating"


def test_window_still_open_is_pending(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    hunch(store)
    rate(store, 2, 1)
    got = only(store, D0 + 3 * DAY)
    assert got.status == "pending" and got.brier is None


def test_ratings_that_stay_up_did_not_happen(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    hunch(store)
    for day in (1, 3, 5):
        rate(store, day, 1 + day % 2)
    got = only(store)
    assert got.status == "scored" and got.outcome == "did_not_happen"
    assert got.brier == pytest.approx(0.49)
    assert got.outcome_at == D0 + 8 * DAY


def test_no_rating_before_the_hunch_is_unknown(store: Store, clock: Clock) -> None:
    clock.now = D0 + 13 * H
    hunch(store)
    rate(store, 1, -2)
    rate(store, 2, -2)
    assert only(store).status == "unknown"


def test_change_point_alone_makes_it_happen(store: Store, clock: Clock) -> None:
    # a long high run with a dip to 1 just before the hunch, back up, then a new low run
    # that holds at 1: no rating is a step below the dip, but the run has dropped
    for day in range(-40, -1):
        rate(store, day, 3)
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    hunch(store, days=25)
    for day in range(1, 11):
        rate(store, day, 3)
    for day in range(11, 26):
        rate(store, day, 1)
    got = only(store)
    assert got.status == "scored" and got.outcome == "happened"
    assert got.outcome_at is not None and got.outcome_at >= D0 + 10 * DAY
    assert got.brier == pytest.approx(0.09)


def test_change_point_the_other_way_does_not_count(store: Store, clock: Clock) -> None:
    for day in range(-40, -1):
        rate(store, day, -3)
    rate(store, -1, -1)
    clock.now = D0 + 13 * H
    hunch(store, days=25)  # expects a turn down
    for day in range(1, 11):
        rate(store, day, -1)
    for day in range(11, 26):
        rate(store, day, 3)
    got = only(store)
    assert got.outcome == "did_not_happen"


def test_editing_confidence_after_outcome_changes_nothing(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    entry = hunch(store)
    rate(store, 2, -1)
    before = only(store)
    clock.now = D0 + 20 * DAY
    store.edit(entry.entry_id, {"payload": {**entry.payload, "confidence": 10}})
    after = only(store)
    assert (after.brier, after.confidence, after.version) == (before.brier, 70, 1)
    assert after.brier == pytest.approx(0.09)


def test_edit_before_the_outcome_does_count(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    entry = hunch(store)
    clock.now = D0 + 1 * DAY
    store.edit(entry.entry_id, {"payload": {**entry.payload, "confidence": 90}})
    clock.now = D0 + 5 * DAY
    rate(store, 2, -1)
    got = only(store)
    assert got.confidence == 90 and got.version == 2
    assert got.brier == pytest.approx(0.01)


def test_hunch_logged_after_the_outcome_is_not_scored(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    rate(store, 2, -1)
    clock.now = D0 + 5 * DAY
    store.record(
        "hunch",
        {"target": "phase_turn_down", "confidence": 70, "check_by": "2030-03-08"},
        D0 + 13 * H,
        "exact",
        "manual",
        "UTC",
        backfilled=True,
    )
    got = only(store)
    assert got.status == "logged_after_outcome" and got.brier is None


def test_other_sign_needs_an_outcome(store: Store, clock: Clock) -> None:
    entry = hunch(store, "other_sign", 80)
    got = only(store)
    assert got.status == "awaiting_outcome" and got.brier is None and got.outcome is None
    clock.now = D0 + 3 * DAY
    store.record(
        "hunch_outcome",
        {"hunch": entry.entry_id, "happened": False},
        D0 + 3 * DAY,
        "exact",
        "manual",
        "UTC",
    )
    got = only(store)
    assert got.status == "scored" and got.outcome == "did_not_happen"
    assert got.brier == pytest.approx(0.64) and got.climatology is None


def test_other_sign_latest_outcome_wins(store: Store, clock: Clock) -> None:
    entry = hunch(store, "other_sign", 50)
    for day, happened in ((2, False), (3, True)):
        clock.now = D0 + day * DAY
        store.record(
            "hunch_outcome",
            {"hunch": entry.entry_id, "happened": happened},
            D0 + day * DAY,
            "exact",
            "manual",
            "UTC",
        )
    assert only(store).outcome == "happened"


def test_check_by_bounds(store: Store) -> None:
    for days in (0, 61):
        with pytest.raises(PayloadError) as err:
            hunch(store, days=days)
        assert err.value.field == "check_by"
    hunch(store, days=1)
    hunch(store, days=60)


def test_hunch_outcome_must_name_a_hunch(store: Store) -> None:
    note = store.record("note", {"text": "x"}, D0, "exact", "manual", "UTC")
    with pytest.raises(PayloadError):
        store.record(
            "hunch_outcome",
            {"hunch": note.entry_id, "happened": True},
            D0,
            "exact",
            "manual",
            "UTC",
        )


def test_retracted_hunch_is_not_listed(store: Store, clock: Clock) -> None:
    entry = hunch(store, "other_sign")
    clock.now = D0 + DAY
    store.retract(entry.entry_id)
    assert score_hunches(store, LATE).hunches == []


def test_climatology_and_calibration(store: Store, clock: Clock) -> None:
    # 14 past one-week windows: alternating level 1 / level -1 blocks, so a drop happens
    # in about half of them
    for day in range(-98, 0):
        rate(store, day, 1 if (day // 7) % 2 else -1)
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    hunch(store, confidence=10)
    hunch(store, confidence=100, days=7)
    rate(store, 2, 0)
    clock.now = LATE
    got = score_hunches(store, LATE)
    assert [h.status for h in got.hunches] == ["scored", "scored"]
    clim = got.hunches[0].climatology
    assert clim is not None and 0.3 <= clim <= 0.7
    assert got.all["n"] == 2
    assert got.all["climatology"]["n"] == 2
    assert got.all["brier"] == pytest.approx((0.81 + 0.0) / 2)
    bands = {b["low"]: b for b in got.calibration}
    assert bands[0]["n"] == 1 and bands[80]["n"] == 1 and bands[40]["n"] == 0
    assert bands[40]["share_happened"] is None
    assert bands[80]["share_happened"] == 1.0
    assert len(got.calibration) == 5


def test_climatology_needs_five_windows(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    hunch(store)
    rate(store, 2, -1)
    got = only(store)
    assert got.climatology is None and got.ensemble is None


def test_ensemble_reference(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    hunch(store, days=2)
    rate(store, 1, -1)
    probs = {str(v): 0.0 for v in range(-4, 5)}
    probs.update({"1": 0.8, "0": 0.1, "-1": 0.1})
    for day in range(1, 4):
        start = D0 + day * DAY + 4 * H - DAY
        store.put_forecast(
            "ensemble",
            "1",
            "phase.next_day",
            start,
            start + DAY,
            start,
            "prospective",
            {"type": "categorical", "probs": probs},
            {"used": [], "missing": [], "confidence": 0.5, "basis": "prior"},
        )
    got = only(store)
    # "a rating at least 1 below +1" is 0 or lower: 0.2 a day over three days
    assert got.ensemble == pytest.approx(1 - 0.8**3)
    # a gap in the forecasts leaves it unknown
    sparse = Store(":memory:", clock=Clock())
    assert score_hunches(sparse, LATE).hunches == []
    sparse.close()


def test_unknown_zone_is_refused(store: Store) -> None:
    with pytest.raises(ValueError):
        score_hunches(store, LATE, "Nowhere/Land")


def test_check_by_day_ends_in_the_given_zone(store: Store, clock: Clock) -> None:
    rate(store, -1, 1)
    clock.now = D0 + 13 * H
    hunch(store, days=2)  # check_by 2030-03-03
    # 2030-03-03 23:00 UTC is after midnight at +02:00, so past that zone's check_by day
    store.record("phase_rating", {"phase": -1}, D0 + 2 * DAY + 23 * H, "exact", "manual", "UTC")
    inside = score_hunches(store, LATE, "UTC").hunches[0]
    assert inside.outcome == "happened"
    outside = score_hunches(store, LATE, "Etc/GMT-2").hunches[0]
    assert outside.status == "unknown"  # the rating falls after that zone's check_by day
    early = score_hunches(store, D0 + 2 * DAY + 22 * H, "UTC").hunches[0]
    assert early.status == "pending"


def test_bridge_op(tmp_path) -> None:
    def call(op: str, args: dict) -> dict:
        return json.loads(bridge.handle(json.dumps({"v": 1, "id": "1", "op": op, "args": args})))

    previous = (bridge._engine.store, bridge._engine.path)
    bridge._engine.store = None
    try:
        assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
        got = call("hunches.results", {"now": "2030-03-01T00:00:00Z"})
        assert got["ok"] and got["result"]["hunches"] == []
        assert [b["low"] for b in got["result"]["calibration"]] == [0, 20, 40, 60, 80]
        error = call("hunches.results", {"tz": "Nowhere/Land"})["error"]
        assert error["code"] == "invalid_args" and error["detail"]["field"] == "tz"
        assert call("hunches.results", {"tz": 5})["error"]["detail"]["field"] == "tz"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous


def test_no_numpy_import() -> None:
    code = "import sys, guna_engine.hunches; sys.exit('numpy' in sys.modules)"
    assert subprocess.run([sys.executable, "-c", code], check=False).returncode == 0
