"""washout_from_tau: a proposed washout from a learned fade time. Synthetic values only."""

import math

import pytest

from guna_engine.comparisons import SpecError, washout_from_tau


@pytest.mark.parametrize(
    ("tau", "unit", "hours"),
    [
        (10, "day", 30),
        (30, "block", 72),
        (23.4, "half_day", 71),
        (0.2, "day", 1),
        (24, "day", 72),
    ],
)
def test_learned_tau_table(tau: float, unit: str, hours: int) -> None:
    result = washout_from_tau(tau, unit)
    assert result == {"hours": hours, "basis": "learned", "tau_hours": tau}
    assert isinstance(result["hours"], int)


@pytest.mark.parametrize(
    ("unit", "hours"),
    [("day", 0), ("half_day", 0), ("block", 24)],
)
def test_no_tau_gives_stated_defaults(unit: str, hours: int) -> None:
    assert washout_from_tau(None, unit) == {
        "hours": hours,
        "basis": "default",
        "tau_hours": None,
    }


@pytest.mark.parametrize("tau", [0, -5, float("nan"), float("inf"), True])
def test_bad_tau_raises(tau: object) -> None:
    with pytest.raises(ValueError, match="tau_hours must be a positive number"):
        washout_from_tau(tau, "day")  # type: ignore[arg-type]


def test_unknown_unit_raises_spec_error() -> None:
    with pytest.raises(SpecError) as caught:
        washout_from_tau(10, "week")
    assert caught.value.field == "unit"


def test_unit_checked_even_without_tau() -> None:
    with pytest.raises(SpecError):
        washout_from_tau(None, "week")


def test_result_is_finite_int_for_small_tau() -> None:
    assert math.isfinite(washout_from_tau(0.01, "day")["hours"])
