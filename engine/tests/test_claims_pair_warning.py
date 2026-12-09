"""Tests for the learned-pair warning rule (ADR-006 §7, #173)."""

from __future__ import annotations

import pytest

from guna_engine.analysis.claims import learned_pair_warning_due


def h(estimate: float | None) -> dict[str, object]:
    return {"state": "holding", "estimate": estimate}


def s(state: str, estimate: float | None) -> dict[str, object]:
    return {"state": state, "estimate": estimate}


def test_fewer_than_two_checks_is_not_due() -> None:
    assert learned_pair_warning_due([]) is False
    assert learned_pair_warning_due([h(0.4)]) is False


def test_two_holding_worsening_checks_are_due() -> None:
    assert learned_pair_warning_due([h(0.3), h(0.4)]) is True


def test_last_two_only_are_considered() -> None:
    assert learned_pair_warning_due([s("inconclusive", 0.1), h(0.3), h(0.4)]) is True


def test_checks_must_be_in_a_row() -> None:
    assert learned_pair_warning_due([h(0.3), s("inconclusive", 0.1), h(0.4)]) is False


def test_helping_pair_does_not_warn() -> None:
    assert learned_pair_warning_due([h(0.3), h(-0.4)]) is False


def test_unknown_estimate_never_warns() -> None:
    assert learned_pair_warning_due([h(0.3), h(None)]) is False


def test_weakening_last_check_does_not_warn() -> None:
    assert learned_pair_warning_due([h(0.3), s("weakening", 0.1)]) is False


def test_unknown_state_raises_anywhere() -> None:
    checks = [s("proven", 1.0), h(0.3), h(0.4)]
    with pytest.raises(ValueError):
        learned_pair_warning_due(checks)
