"""Tests for the stage-5 prior values (ADR-006 §5, ADR-005 §7)."""

import math

import pytest

from guna_engine.analysis.priors import (
    LOGIT_INTERACTION_PRIOR,
    interaction_prior,
    text_direction_prior,
)


def test_text_direction_prior_positive() -> None:
    assert text_direction_prior(1, 2.0) == pytest.approx((0.5, 1.0))


def test_text_direction_prior_negative() -> None:
    assert text_direction_prior(-1, 2.0) == pytest.approx((-0.5, 1.0))


def test_text_direction_prior_none_is_zero_mean() -> None:
    assert text_direction_prior(None, 2.0) == pytest.approx((0.0, 1.0))


@pytest.mark.parametrize("direction", [0, 2, True, "up"])
def test_text_direction_prior_rejects_other_directions(direction: object) -> None:
    with pytest.raises(ValueError):
        text_direction_prior(direction, 1.0)  # type: ignore[arg-type]


@pytest.mark.parametrize("target_sd", [0.0, -1.0, math.inf, math.nan])
def test_text_direction_prior_rejects_bad_sd(target_sd: float) -> None:
    with pytest.raises(ValueError):
        text_direction_prior(1, target_sd)


def test_interaction_prior() -> None:
    assert interaction_prior(4.0) == pytest.approx((0.0, 1.0))


@pytest.mark.parametrize("outcome_sd", [0.0, -2.0, math.inf, math.nan])
def test_interaction_prior_rejects_bad_sd(outcome_sd: float) -> None:
    with pytest.raises(ValueError):
        interaction_prior(outcome_sd)


def test_logit_interaction_prior() -> None:
    assert LOGIT_INTERACTION_PRIOR == (0.0, 0.5)
