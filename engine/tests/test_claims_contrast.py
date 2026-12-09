"""Tests for the conflict-versus-clear contrast part of a claim (ADR-006 §7)."""

from __future__ import annotations

import pytest

from guna_engine.analysis.claims import contrast_part, decide_state
from guna_engine.analysis.stats import welch_interval


def test_known_values_give_the_welch_contrast() -> None:
    part = contrast_part([3, 4, 5], [1, 2, 3])
    expected = welch_interval([3, 4, 5], [1, 2, 3], 0.80)
    assert part["n"] == 6
    assert part["estimate"] == pytest.approx(2.0)
    assert part["low80"] < 2.0 < part["high80"]
    assert 0 < part["p"] < 1
    assert part["low80"] == pytest.approx(expected["low"])
    assert part["high80"] == pytest.approx(expected["high"])
    assert part["p"] == pytest.approx(expected["p"])


def test_none_values_are_dropped_and_not_counted() -> None:
    part = contrast_part([3, None, 5], [1, 2, None, 3])
    assert part["n"] == 5
    assert part["estimate"] == pytest.approx(2.0)


def test_one_known_value_gives_no_estimate() -> None:
    part = contrast_part([3], [1, 2, 3])
    assert part == {"n": 4, "estimate": None, "low80": None, "high80": None, "p": None}


def test_no_values_gives_no_estimate() -> None:
    part = contrast_part([], [])
    assert part == {"n": 0, "estimate": None, "low80": None, "high80": None, "p": None}


def test_identical_values_give_an_exact_zero_difference() -> None:
    part = contrast_part([2, 2], [2, 2])
    assert part == {"n": 4, "estimate": 0.0, "low80": 0.0, "high80": 0.0, "p": 1.0}


def test_six_values_stay_open_in_decide_state() -> None:
    part = contrast_part([3, 4, 5], [1, 2, 3])
    assert decide_state([], {"prospective": part, "retrospective": part}, 1) == ("open", "none")
