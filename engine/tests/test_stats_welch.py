"""Welch two-sample interval (ADR-006 §7, ADR-003)."""

from __future__ import annotations

import pytest

from guna_engine.analysis.stats import welch_interval

A1 = [1, 2, 3, 4, 5]
B1 = [2, 4, 6, 8, 10, 12]
A2 = [0.5, 1.5, 1.0, 2.0]
B2 = [1.0, 1.0, 1.5, 0.5, 1.0]


@pytest.mark.parametrize(
    ("a", "b", "level", "diff", "low", "high", "df", "p"),
    [
        (A1, B1, 0.80, -4.0, -6.382654, -1.617346, 6.972256, 0.049284),
        (A1, B1, 0.95, -4.0, -7.983469, -0.016531, 6.972256, 0.049284),
        (A2, B2, 0.80, 0.25, -0.291032, 0.791032, 4.421779, 0.521514),
        (A2, B2, 0.95, 0.25, -0.711408, 1.211408, 4.421779, 0.521514),
    ],
)
def test_welch_interval_cases(
    a: list[float],
    b: list[float],
    level: float,
    diff: float,
    low: float,
    high: float,
    df: float,
    p: float,
) -> None:
    result = welch_interval(a, b, level=level)
    assert result is not None
    assert result["diff"] == pytest.approx(diff, abs=1e-4)
    assert result["low"] == pytest.approx(low, abs=1e-4)
    assert result["high"] == pytest.approx(high, abs=1e-4)
    assert result["df"] == pytest.approx(df, abs=1e-4)
    assert result["p"] == pytest.approx(p, abs=1e-4)
    assert result["level"] == level


def test_none_values_are_dropped_and_counted() -> None:
    result = welch_interval([1, None, 2, 3], B1, level=0.80)
    assert result is not None
    assert result["n_a"] == 3
    assert result["n_b"] == 6


def test_too_few_known_values_returns_none() -> None:
    assert welch_interval([1], [1, 2]) is None
    assert welch_interval([None, None, 1], [1, 2]) is None


def test_zero_standard_error_gives_exact_difference() -> None:
    result = welch_interval([2, 2, 2], [1, 1])
    assert result is not None
    assert result["diff"] == pytest.approx(1.0)
    assert result["low"] == result["high"] == pytest.approx(1.0)
    assert result["df"] == pytest.approx(3.0)
    assert result["p"] == 0.0


def test_zero_standard_error_with_equal_means_has_p_one() -> None:
    result = welch_interval([2, 2], [2, 2, 2])
    assert result is not None
    assert result["p"] == 1.0


@pytest.mark.parametrize("level", [0.0, 1.0])
def test_level_outside_open_interval_raises(level: float) -> None:
    with pytest.raises(ValueError, match="level must be in"):
        welch_interval(A1, B1, level=level)
