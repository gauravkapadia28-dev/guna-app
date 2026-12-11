"""The local-level Kalman filter method (#267, ADR-004 §3). Synthetic data only."""

from __future__ import annotations

import subprocess
import sys
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, date, datetime, timedelta

import pytest

from guna_engine.analysis.methods import KALMAN, get_method, methods
from guna_engine.analysis.methods.kalman import Q_GRID, fit_level
from guna_engine.analysis.targets import TARGETS, target
from guna_engine.store import Store

D0 = datetime(2030, 3, 1, tzinfo=UTC)
DAY = timedelta(days=1)
H = timedelta(hours=1)
MOOD = target("mood.next_day")


@pytest.fixture
def store(tmp_path) -> Iterator[Store]:
    with closing(Store(tmp_path / "events.db")) as opened:
        yield opened


def mood(store: Store, day: int, value: int) -> None:
    store.record(
        "mood_moment",
        {"mood": value, "energy": 0},
        D0 + day * DAY + 12 * H,
        "exact",
        "manual",
        "UTC",
    )


def origin(day: int) -> datetime:
    return D0 + day * DAY + 4 * H


def series(values) -> list[tuple[date, float]]:
    return [(D0.date() + i * DAY, float(v)) for i, v in enumerate(values)]


def test_registered_after_persistence_for_gaussian_targets_only(store):
    names = [m.name for m in methods()]
    assert names.index("kalman_level") == names.index("persistence") + 1
    assert get_method("kalman_level") is KALMAN
    assert set(KALMAN.targets) == {t.id for t in TARGETS if t.dist == "gaussian"}
    assert set(KALMAN.key_signals) == {t.kind for t in TARGETS if t.dist == "gaussian"}
    with pytest.raises(ValueError):
        KALMAN.forecast(store, origin(5), target("phase.next_day"))


def test_constant_series_gives_the_constant_and_the_smallest_q():
    fit = fit_level(series([2] * 14), span=6)
    assert fit.q == Q_GRID[0]
    assert fit.level == pytest.approx(2)


def test_one_value_starts_from_the_range_and_empty_is_refused():
    fit = fit_level(series([1]), span=6)
    assert (fit.level, fit.variance) == (1.0, 2.25)
    with pytest.raises(ValueError):
        fit_level([], span=6)


def test_a_missing_day_is_unknown_not_zero():
    days = [(D0.date() + n * DAY, 2.0) for n in (0, 1, 7, 8)]
    assert fit_level(days, span=6).level == pytest.approx(2)


def test_a_step_pulls_the_level_to_the_new_value(store):
    for day in range(1, 21):
        mood(store, day, 0 if day <= 10 else 2)
    got = KALMAN.forecast(store, origin(21), MOOD)
    assert got.distribution["mu"] > 1.5
    assert got.input_report.basis == "data"
    assert (got.window_start, got.window_end) == (origin(22), origin(23))


def test_a_gap_before_the_window_gives_a_larger_sigma(store):
    for day, value in enumerate([0, 1, -1, 2, 0, 1, -2, 1, 0, 2, 1, -1], start=10):
        mood(store, day, value)
    no_gap = KALMAN.forecast(store, origin(22), MOOD).distribution["sigma"]
    gap = KALMAN.forecast(store, origin(27), MOOD).distribution["sigma"]
    assert gap > no_gap


def test_fewer_than_three_days_gives_the_prior(store):
    for day in (1, 2):
        mood(store, day, 3)
    got = KALMAN.forecast(store, origin(5), MOOD)
    assert got.input_report.basis == "prior"
    assert got.distribution == {"type": "gaussian", "mu": 0.0, "sigma": 1.5}


def test_output_stays_within_the_range_and_above_the_sigma_floor(store):
    for day in range(1, 11):
        mood(store, day, -3 if day % 2 else 3)
    for at in (origin(11), origin(12)):
        got = KALMAN.forecast(store, at, MOOD).distribution
        assert MOOD.lo <= got["mu"] <= MOOD.hi
        assert got["sigma"] >= 0.01 * MOOD.span


def test_constant_ratings_sit_on_the_sigma_floor(store):
    for day in range(1, 8):
        mood(store, day, 2)
    got = KALMAN.forecast(store, origin(9), MOOD).distribution
    assert got == {"type": "gaussian", "mu": 2.0, "sigma": pytest.approx(0.06)}


def test_module_does_not_import_numpy():
    code = "import sys, guna_engine.analysis.methods.kalman; assert 'numpy' not in sys.modules"
    subprocess.run([sys.executable, "-c", code], check=True)
