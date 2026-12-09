"""longest_learned_tau: pick the longest learned fade time among a comparison's arms (ADR-006 §6).

Synthetic values only.
"""

from datetime import UTC, datetime

import pytest

from guna_engine.comparisons import longest_learned_tau, washout_from_tau
from guna_engine.store import ParameterFit


def fit(name: str, value: float, basis: str = "learned") -> ParameterFit:
    return ParameterFit(
        name,
        "global",
        value,
        None,
        None,
        40,
        basis,
        {},
        {},
        "test",
        datetime(2030, 1, 1, tzinfo=UTC),
    )


def test_picks_longest_among_keys() -> None:
    fits = [fit("tau.m_a", 10.0), fit("tau.m_b", 30.0)]
    assert longest_learned_tau(fits, ["m_a", "m_b"]) == fits[1]


def test_only_wanted_keys_count() -> None:
    fits = [fit("tau.m_a", 10.0), fit("tau.m_b", 30.0)]
    assert longest_learned_tau(fits, ["m_a"]) == fits[0]


def test_prior_fits_are_ignored() -> None:
    fits = [fit("tau.m_a", 10.0), fit("tau.m_b", 50.0, basis="prior")]
    assert longest_learned_tau(fits, ["m_a", "m_b"]) == fits[0]


def test_only_prior_gives_none() -> None:
    fits = [fit("tau.m_b", 50.0, basis="prior")]
    assert longest_learned_tau(fits, ["m_b"]) is None


def test_fade_classes_count_like_items() -> None:
    fits = [fit("tau.potency", 12.0), fit("tau.m_a", 8.0)]
    assert longest_learned_tau(fits, ["m_a", "potency"]) == fits[0]


def test_other_parameter_names_are_ignored() -> None:
    fits = [fit("beta", 99.0), fit("tau.m_a", 5.0)]
    assert longest_learned_tau(fits, ["m_a"]) == fits[1]


def test_zero_nan_and_inf_never_count() -> None:
    fits = [
        fit("tau.m_a", 0.0),
        fit("tau.m_b", float("nan")),
        fit("tau.m_c", float("inf")),
    ]
    assert longest_learned_tau(fits, ["m_a", "m_b", "m_c"]) is None


def test_tie_returns_name_that_sorts_first() -> None:
    fits = [fit("tau.m_b", 20.0), fit("tau.m_a", 20.0)]
    assert longest_learned_tau(fits, ["m_a", "m_b"]) == fits[1]


@pytest.mark.parametrize("keys", [["m_a"], []])
def test_empty_fits_give_none(keys: list[str]) -> None:
    assert longest_learned_tau([], keys) is None


def test_empty_keys_give_none() -> None:
    assert longest_learned_tau([fit("tau.m_a", 7.0)], []) is None


def test_accepts_a_generator() -> None:
    result = longest_learned_tau((f for f in [fit("tau.m_a", 7.0)]), ["m_a"])
    assert result == fit("tau.m_a", 7.0)


def test_chains_into_washout_from_tau() -> None:
    chosen = longest_learned_tau([fit("tau.m_a", 10.0)], ["m_a"])
    assert chosen is not None
    assert washout_from_tau(chosen.value, "day")["hours"] == 30

    chosen = longest_learned_tau([fit("tau.m_a", 30.0)], ["m_a"])
    assert chosen is not None
    assert washout_from_tau(chosen.value, "day")["hours"] == 72
