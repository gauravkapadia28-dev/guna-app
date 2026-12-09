"""Tests for the Gaussian ridge helper (ADR-006 §5, ADR-005 §7)."""

from __future__ import annotations

import math
from pathlib import Path

import pytest

from guna_engine.analysis.ridge import (
    logistic_ridge_posterior,
    normal_interval,
    ridge_posterior,
    summed_effect,
)

INF = math.inf
X = [[1, 0], [1, 1], [1, 2], [1, 3], [1, 4]]
Y = [1.0, 2.9, 5.1, 7.0, 8.9]


def test_flat_prior_table_row() -> None:
    r = ridge_posterior(X, Y, [0, 0], [INF, INF], 0.5)
    assert r["mean"] == pytest.approx([1.0, 1.99], abs=1e-5)
    assert r["sd"] == pytest.approx([0.387298, 0.158114], abs=1e-5)
    assert r["cov"][0][1] == pytest.approx(-0.05, abs=1e-5)
    assert r["n"] == 5 and r["dropped"] == 0


def test_partly_informative_prior_row() -> None:
    r = ridge_posterior(X, Y, [0, 0], [INF, 1.0], 0.5)
    assert r["mean"] == pytest.approx([1.097073, 1.941463], abs=1e-5)
    assert r["sd"] == pytest.approx([0.384137, 0.156174], abs=1e-5)
    assert r["cov"][0][1] == pytest.approx(-0.04878, abs=1e-5)


def test_tight_prior_row() -> None:
    r = ridge_posterior(X, Y, [0, 0], [INF, 0.1], 0.5)
    assert r["mean"] == pytest.approx([3.842857, 0.568571], abs=1e-5)
    assert r["sd"] == pytest.approx([0.280306, 0.084515], abs=1e-5)
    assert r["cov"][0][1] == pytest.approx(-0.014286, abs=1e-5)


def test_nonzero_prior_mean() -> None:
    r = ridge_posterior(X, Y, [0, 1], [INF, 0.1], 0.5)
    assert r["mean"] == pytest.approx([2.414286, 1.282857], abs=1e-5)
    assert r["sd"] == pytest.approx([0.280306, 0.084515], abs=1e-5)


def test_single_observation() -> None:
    r = ridge_posterior([[1.0]], [3.0], [0], [1.0], 1.0)
    assert r["mean"] == pytest.approx([1.5], abs=1e-5)
    assert r["sd"] == pytest.approx([0.707107], abs=1e-5)


def test_unknown_rows_are_dropped_and_counted() -> None:
    xs = [*X, [1, 5], [None, 2]]
    ys: list[float | None] = [*Y, None, 4.0]
    r = ridge_posterior(xs, ys, [0, 0], [INF, INF], 0.5)
    assert r["mean"] == pytest.approx([1.0, 1.99], abs=1e-5)
    assert r["sd"] == pytest.approx([0.387298, 0.158114], abs=1e-5)
    assert r["n"] == 5
    assert r["dropped"] == 2


def test_no_rows_returns_prior() -> None:
    r = ridge_posterior([], [], [0.3, -0.2], [1.0, 2.0], 1.0)
    assert r["mean"] == pytest.approx([0.3, -0.2], abs=1e-5)
    assert r["sd"] == pytest.approx([1.0, 2.0], abs=1e-5)
    assert r["n"] == 0


def test_no_rows_flat_prior_is_not_identifiable() -> None:
    with pytest.raises(ValueError, match="not identifiable"):
        ridge_posterior([], [], [0], [INF], 1.0)


def test_collinear_flat_prior_is_not_identifiable() -> None:
    with pytest.raises(ValueError, match="not identifiable"):
        ridge_posterior([[1, 2], [1, 2]], [1, 2], [0, 0], [INF, INF], 1.0)


@pytest.mark.parametrize(
    ("kwargs"),
    [
        {"noise_sd": 0.0},
        {"prior_sd": [INF, 0.0]},
        {"X": [[1, 0, 9], [1, 1, 9]], "y": [1.0, 2.0]},
        {"y": [1.0, 2.0, 3.0, 4.0, 5.0]},
    ],
)
def test_bad_inputs_raise(kwargs: dict) -> None:
    args = {
        "X": [[1, 0], [1, 1]],
        "y": [1.0, 2.0],
        "prior_mean": [0, 0],
        "prior_sd": [INF, INF],
        "noise_sd": 0.5,
    }
    args.update(kwargs)
    with pytest.raises(ValueError):
        ridge_posterior(**args)


def test_result_holds_plain_python_types() -> None:
    r = ridge_posterior(X, Y, [0, 0], [INF, INF], 0.5)
    assert type(r["mean"][0]) is float
    assert type(r["sd"][0]) is float
    assert type(r["cov"][0][0]) is float
    assert type(r["n"]) is int
    assert type(r["dropped"]) is int


def test_summed_effect() -> None:
    r = ridge_posterior(X, Y, [0, 0], [INF, INF], 0.5)
    total, sd = summed_effect(r["mean"], r["cov"], [0, 1])
    assert (total, sd) == pytest.approx((2.99, 0.273861), abs=1e-5)
    total, sd = summed_effect(r["mean"], r["cov"], [1])
    assert (total, sd) == pytest.approx((1.99, 0.158114), abs=1e-5)
    with pytest.raises(ValueError):
        summed_effect(r["mean"], r["cov"], [])


def test_normal_interval() -> None:
    assert normal_interval(1.99, 0.158114, 0.80) == pytest.approx((1.787369, 2.192631), abs=1e-5)
    assert normal_interval(2.99, 0.273861, 0.95) == pytest.approx((2.453242, 3.526758), abs=1e-5)
    with pytest.raises(ValueError):
        normal_interval(0.0, 1.0, 1.0)
    with pytest.raises(ValueError):
        normal_interval(0.0, -1.0, 0.8)


def test_module_has_no_top_level_numpy_import() -> None:
    source = Path(__file__).parents[1].joinpath("src/guna_engine/analysis/ridge.py").read_text()
    for line in source.splitlines():
        assert not line.startswith(("import numpy", "from numpy"))


# Logistic ridge (ADR-006 §4): synthetic data only.


def test_logistic_intercept_only_flat_prior() -> None:
    r = logistic_ridge_posterior([[1]] * 40, [1] * 30 + [0] * 10, [0], [INF])
    assert r["mean"] == pytest.approx([1.0986123], abs=1e-6)
    assert r["sd"] == pytest.approx([0.3651484], abs=1e-6)
    assert r["n"] == 40


def test_logistic_intercept_only_tight_prior() -> None:
    r = logistic_ridge_posterior([[1]] * 40, [1] * 30 + [0] * 10, [0], [0.01])
    assert r["mean"] == pytest.approx([0.000999], abs=1e-5)
    assert r["sd"] == pytest.approx([0.009995], abs=1e-5)


def test_logistic_two_coefficients_flat_prior() -> None:
    xs = [[1, 0]] * 20 + [[1, 1]] * 20
    ys = [1] * 10 + [0] * 10 + [1] * 16 + [0] * 4
    r = logistic_ridge_posterior(xs, ys, [0, 0], [INF, INF])
    assert r["mean"] == pytest.approx([0.0, 1.3862944], abs=1e-6)
    assert r["sd"] == pytest.approx([0.4472136, 0.7158911], abs=1e-6)


def test_logistic_two_coefficients_partly_informative_prior() -> None:
    xs = [[1, 0]] * 20 + [[1, 1]] * 20
    ys = [1] * 10 + [0] * 10 + [1] * 16 + [0] * 4
    r = logistic_ridge_posterior(xs, ys, [0, 0], [INF, 0.5])
    assert r["mean"] == pytest.approx([0.3881094, 0.4791375], abs=1e-6)
    assert r["sd"] == pytest.approx([0.3818835, 0.4005165], abs=1e-6)


def test_logistic_separation_needs_a_prior() -> None:
    xs = [[1, 0]] * 5 + [[1, 1]] * 5
    ys = [0] * 5 + [1] * 5
    with pytest.raises(ValueError):
        logistic_ridge_posterior(xs, ys, [0, 0], [INF, INF])
    r = logistic_ridge_posterior(xs, ys, [0, 0], [INF, 1.0])
    assert r["mean"] == pytest.approx([-0.7837699, 1.5675398], abs=1e-6)
    assert r["sd"] == pytest.approx([0.7919486, 0.8063332], abs=1e-6)


def test_logistic_no_rows_returns_prior() -> None:
    r = logistic_ridge_posterior([], [], [0.3], [2.0])
    assert r["mean"] == pytest.approx([0.3], abs=1e-6)
    assert r["sd"] == pytest.approx([2.0], abs=1e-6)
    assert r["n"] == 0


def test_logistic_no_rows_flat_prior_is_not_identifiable() -> None:
    with pytest.raises(ValueError, match="not identifiable"):
        logistic_ridge_posterior([], [], [0], [INF])


def test_logistic_unknown_rows_are_dropped_and_counted() -> None:
    xs = [[1, 0]] * 20 + [[1, 1]] * 20
    ys: list[int | None] = [1] * 10 + [0] * 10 + [1] * 16 + [0] * 4
    base = logistic_ridge_posterior(xs, ys, [0, 0], [INF, INF])
    xs2 = [*xs, [1, 0], [None, 1]]
    ys2: list[int | None] = [*ys, None, 1]
    r = logistic_ridge_posterior(xs2, ys2, [0, 0], [INF, INF])
    assert r["dropped"] == 2
    assert r["n"] == 40
    assert r["mean"] == pytest.approx(base["mean"], abs=1e-9)


def test_logistic_rejects_outcome_other_than_0_1() -> None:
    with pytest.raises(ValueError):
        logistic_ridge_posterior([[1]], [2], [0], [1.0])


def test_logistic_rejects_mismatched_lengths() -> None:
    with pytest.raises(ValueError):
        logistic_ridge_posterior([[1], [1]], [1], [0], [1.0])
