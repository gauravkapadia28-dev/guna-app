"""Benjamini–Hochberg filter (ADR-004 §4, ADR-006 §4 and §7)."""

from __future__ import annotations

import pytest

from guna_engine.analysis.stats import benjamini_hochberg


@pytest.mark.parametrize(
    ("p_values", "q", "expected"),
    [
        ([0.01, 0.04, 0.03, 0.005, 0.20], 0.10, [True, True, True, True, False]),
        ([0.04, 0.045, 0.06], 0.10, [True, True, True]),
        ([0.012, 0.05, 0.07, 0.5], 0.10, [True, True, True, False]),
        ([0.5, 0.6], 0.10, [False, False]),
        ([0.01, None, 0.2], 0.10, [True, None, False]),
        ([], 0.10, []),
        ([None, None], 0.10, [None, None]),
        ([0.03, 0.04], 0.05, [True, True]),
        ([0.03, 0.06], 0.05, [False, False]),
    ],
)
def test_benjamini_hochberg_cases(
    p_values: list[float | None], q: float, expected: list[bool | None]
) -> None:
    assert benjamini_hochberg(p_values, q=q) == expected


@pytest.mark.parametrize("q", [0.0, 1.5])
def test_rejects_q_outside_unit_interval(q: float) -> None:
    with pytest.raises(ValueError):
        benjamini_hochberg([0.01], q=q)


@pytest.mark.parametrize("p", [-0.1, 1.2])
def test_rejects_p_value_outside_unit_interval(p: float) -> None:
    with pytest.raises(ValueError):
        benjamini_hochberg([0.01, p])
