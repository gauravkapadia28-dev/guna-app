"""Tests for the lag guard and lagged doses (ADR-006 §5), using synthetic dates only."""

from __future__ import annotations

from datetime import UTC, date, datetime

import pytest

from guna_engine.analysis.lags import lag_guard, lagged_rows, pool_sparse


def D(n: int) -> date:
    """Return a synthetic date in January 2030."""
    return date(2030, 1, n)


@pytest.mark.parametrize(
    ("n_known_days", "n_items", "n_covariates", "max_lag", "expected"),
    [
        (200, 3, 2, 3, 3),
        (150, 3, 2, 3, 3),
        (149, 3, 2, 3, 2),
        (120, 3, 2, 3, 2),
        (90, 3, 2, 3, 1),
        (60, 3, 2, 3, 0),
        (59, 3, 2, 3, None),
        (200, 3, 2, 1, 1),
        (10, 0, 0, 3, 3),
        (0, 0, 0, 3, None),
    ],
)
def test_lag_guard_table(
    n_known_days: int, n_items: int, n_covariates: int, max_lag: int, expected: int | None
) -> None:
    assert lag_guard(n_known_days, n_items, n_covariates, max_lag=max_lag) == expected


@pytest.mark.parametrize(
    ("args", "kwargs"),
    [
        ((-1, 1, 0), {}),
        ((100, -1, 0), {}),
        ((100, 1, -1), {}),
        ((100, 1, 0), {"max_lag": 4}),
        ((100, 1, 0), {"max_lag": -1}),
    ],
)
def test_lag_guard_rejects_bad_arguments(args: tuple[int, ...], kwargs: dict[str, int]) -> None:
    with pytest.raises(ValueError):
        lag_guard(*args, **kwargs)


def test_pool_sparse_default_threshold() -> None:
    known = {"a": 8, "b": 7, "c": 20, "d": 0}
    assert pool_sparse(known) == (["a", "c"], ["b", "d"])


def test_pool_sparse_min_days_one() -> None:
    known = {"a": 8, "b": 7, "c": 20, "d": 0}
    assert pool_sparse(known, min_days=1) == (["a", "b", "c"], ["d"])


def test_pool_sparse_empty_and_bad_threshold() -> None:
    assert pool_sparse({}) == ([], [])
    with pytest.raises(ValueError):
        pool_sparse({"a": 1}, min_days=0)


DOSES: dict[date, float | None] = {
    D(1): 1.0,
    D(2): 0.0,
    D(3): 0.5,
    D(5): 1.0,
    D(6): None,
}
DAYS = [D(1), D(2), D(3), D(4), D(5), D(6)]


def test_lagged_rows_lag_zero() -> None:
    assert lagged_rows(DOSES, DAYS, 0) == [[1.0], [0.0], [0.5], None, [1.0], None]


def test_lagged_rows_lag_one() -> None:
    assert lagged_rows(DOSES, DAYS, 1) == [None, [0.0, 1.0], [0.5, 0.0], None, None, None]


def test_lagged_rows_lag_two() -> None:
    assert lagged_rows(DOSES, DAYS, 2) == [None, None, [0.5, 0.0, 1.0], None, None, None]


def test_lagged_rows_across_month_end() -> None:
    doses: dict[date, float | None] = {date(2030, 1, 31): 1.0, date(2030, 2, 1): 0.0}
    assert lagged_rows(doses, [date(2030, 2, 1)], 1) == [[0.0, 1.0]]


def test_lagged_rows_empty_and_errors() -> None:
    assert lagged_rows(DOSES, [], 0) == []
    with pytest.raises(ValueError):
        lagged_rows(DOSES, DAYS, -1)
    with pytest.raises(TypeError):
        lagged_rows(DOSES, [datetime(2030, 1, 2, tzinfo=UTC)], 0)  # type: ignore[list-item]
