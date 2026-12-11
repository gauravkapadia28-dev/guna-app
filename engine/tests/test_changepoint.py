"""Change-point detection (#268, ADR-004 §3). Synthetic data only."""

from __future__ import annotations

import json
import math
import random
import subprocess
import sys
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, date, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.analysis.changepoint import (
    NIG,
    change_points,
    find_changes,
    next_moments,
    range_prior,
    run_length_posterior,
)
from guna_engine.analysis.methods import BOCPD, get_method
from guna_engine.analysis.targets import TARGETS, target
from guna_engine.store import Store

D0 = datetime(2030, 3, 1, tzinfo=UTC)
DAY = timedelta(days=1)
H = timedelta(hours=1)
PRIOR = range_prior(-4, 4)
SLEEP = target("sleep_hours.night")


@pytest.fixture
def store(tmp_path) -> Iterator[Store]:
    with closing(Store(tmp_path / "events.db")) as opened:
        yield opened


def step_series(low: float = 0.0, high: float = 3.0, sd: float = 0.5) -> list[float | None]:
    rng = random.Random(7)
    return [(low if i < 40 else high) + rng.gauss(0, sd) for i in range(80)]


def night(store: Store, day: int, hours: float) -> None:
    start = D0 + day * DAY + 22 * H
    store.record("sleep", {"quality": 3}, (start, start + hours * H), "exact", "manual", "UTC")


def phase(store: Store, day: int, value: int, backfilled: bool = False) -> None:
    store.record(
        "phase_rating",
        {"phase": value},
        D0 + day * DAY + 12 * H,
        "exact",
        "manual",
        "UTC",
        backfilled=backfilled,
    )


def iso(day: int) -> date:
    return (D0 + day * DAY).date()


def near(text: str, day: int) -> bool:
    return abs((date.fromisoformat(text) - iso(day)).days) <= 2


def test_nig_update_and_predictive():
    after = NIG(mu0=0, beta0=4).update(2)
    assert (after.mu0, after.kappa0, after.alpha0, after.beta0) == (1.0, 2.0, 1.5, 5.0)
    assert (after.nu, after.scale2) == (3.0, 5.0)
    assert after.log_predictive(1) > after.log_predictive(4)
    assert range_prior(0, 14) == NIG(mu0=7, beta0=12.25)


def test_rows_sum_to_one_with_gaps_and_a_short_max_run():
    values = step_series()
    values[10:20] = [None] * 10
    for max_run in (365, 5):
        rows = run_length_posterior(values, PRIOR, max_run=max_run)
        assert len(rows) == len(values)
        assert len(rows[-1]) == min(len(values), max_run + 1)
        assert all(math.fsum(row) == pytest.approx(1, abs=1e-9) for row in rows)


def test_a_gap_is_only_the_change_point_step():
    rows = run_length_posterior([0.0, None], PRIOR, hazard=0.25)
    assert rows[1] == pytest.approx([0.25, 0.75])


def test_bad_arguments_are_refused():
    with pytest.raises(ValueError):
        run_length_posterior([1.0], PRIOR, hazard=0)
    with pytest.raises(ValueError):
        run_length_posterior([1.0], PRIOR, max_run=0)


def test_one_step_is_found_near_day_forty():
    rows = run_length_posterior(step_series(), PRIOR)
    found = find_changes(rows)
    assert len(found) == 1 and abs(found[0][0] - 40) <= 2
    run = max(range(len(rows[-1])), key=rows[-1].__getitem__)
    assert abs(79 - run - 40) <= 2


def test_a_flat_series_has_no_change_and_a_gap_makes_none():
    rng = random.Random(3)
    flat: list[float | None] = [rng.gauss(0, 0.5) for _ in range(80)]
    assert find_changes(run_length_posterior(flat, PRIOR)) == []
    flat[30:40] = [None] * 10
    assert find_changes(run_length_posterior(flat, PRIOR)) == []


def test_a_gap_elsewhere_does_not_hide_a_change():
    values = step_series()
    values[15:25] = [None] * 10
    found = find_changes(run_length_posterior(values, PRIOR))
    assert len(found) == 1 and abs(found[0][0] - 40) <= 2


def test_next_moments_follow_the_current_run():
    mean, variance = next_moments(step_series(), PRIOR)
    assert 2.4 < mean < 3.2 and variance > 0
    assert next_moments([], PRIOR) == (0.0, pytest.approx(3 * PRIOR.scale2))


def test_phase_reading_finds_the_step_and_ignores_backfill(store):
    for day in range(80):
        phase(store, day, (0 if day < 40 else 3) + (day % 5 == 0))
    phase(store, 79, -4, backfilled=True)
    got = change_points(store, D0 + 79 * DAY + 20 * H, "phase")
    assert got["series"] == "phase"
    assert len(got["changes"]) == 1 and near(got["changes"][0]["day"], 40)
    assert near(got["current_run"]["started"], 40)
    assert 0 < got["current_run"]["probability"] <= 1
    assert got["input_report"]["basis"] == "data"
    assert got["input_report"]["used"][0]["coverage"] == pytest.approx(80 / 120)


def test_sleep_reading_finds_the_step(store):
    rng = random.Random(11)
    for day in range(80):
        night(store, day, (5 if day < 40 else 9) + rng.gauss(0, 0.4))
    got = change_points(store, D0 + 80 * DAY + 13 * H, "sleep_hours")
    assert len(got["changes"]) == 1 and near(got["changes"][0]["day"], 40)
    assert near(got["current_run"]["started"], 40)


def test_nothing_logged_is_unknown(store):
    for series in ("phase", "sleep_hours"):
        got = change_points(store, D0, series)
        assert (got["current_run"], got["changes"]) == (None, [])
        assert got["input_report"]["basis"] == "prior"
    with pytest.raises(ValueError):
        change_points(store, D0, "mood")


def test_method_is_registered_and_stays_in_range(store):
    assert get_method("bocpd") is BOCPD
    assert set(BOCPD.targets) == {t.id for t in TARGETS if t.dist == "gaussian"}
    with pytest.raises(ValueError):
        BOCPD.forecast(store, D0, target("phase.next_day"))
    empty = BOCPD.forecast(store, D0 + 20 * DAY, SLEEP)
    assert empty.distribution["mu"] == 7 and empty.input_report.basis == "prior"
    for day in range(20):
        night(store, day, 14)
    got = BOCPD.forecast(store, D0 + 20 * DAY + 13 * H, SLEEP).distribution
    assert SLEEP.lo <= got["mu"] <= SLEEP.hi and got["mu"] > 12
    assert got["sigma"] >= 0.01 * SLEEP.span


def test_bridge_op(tmp_path):
    def call(op: str, args: dict) -> dict:
        return json.loads(bridge.handle(json.dumps({"v": 1, "id": "1", "op": op, "args": args})))

    previous = (bridge._engine.store, bridge._engine.path)
    bridge._engine.store = None
    try:
        assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
        got = call("state.change_points", {"series": "phase", "now": "2030-03-01T00:00:00Z"})
        assert got["ok"] and got["result"]["current_run"] is None
        for args in ({}, {"series": "mood"}, {"series": ["phase"]}):
            error = call("state.change_points", args)["error"]
            assert error["code"] == "invalid_args" and error["detail"]["field"] == "series"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous


def test_no_numpy_import():
    code = (
        "import sys, guna_engine.analysis.changepoint, guna_engine.analysis.methods.bocpd;"
        "sys.exit('numpy' in sys.modules)"
    )
    assert subprocess.run([sys.executable, "-c", code], check=False).returncode == 0
