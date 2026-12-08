"""Plain-words wording for claim states (hard rule 6, ADR-006 §7)."""

from __future__ import annotations

import pytest

from guna_engine.analysis.claims import MIN_UNITS, STATES, describe_claim

FORBIDDEN = ("proven", "proof", "established", "confirmed", "true", "fact")


def test_table_cells_for_n_25() -> None:
    """Every cell of the wording table, at n = 25."""
    n = 25
    assert describe_claim("open", n, 1) == "Not tested yet: 25 of 20 observations so far."
    assert describe_claim("open", n, None) == "Not tested yet: 25 of 20 observations so far."
    assert (
        describe_claim("holding", n, 1)
        == "Holding so far: your data agree with the text (25 observations)."
    )
    assert (
        describe_claim("holding", n, -1)
        == "Holding so far: your data agree with the text (25 observations)."
    )
    assert (
        describe_claim("holding", n, None)
        == "Holding so far: your data show an effect (25 observations)."
    )
    assert (
        describe_claim("reversed", n, 1)
        == "Going the other way so far: your data disagree with the text (25 observations)."
    )
    assert (
        describe_claim("reversed", n, -1)
        == "Going the other way so far: your data disagree with the text (25 observations)."
    )
    assert describe_claim("reversed", n, None) == "Going the other way so far (25 observations)."
    assert (
        describe_claim("weakening", n, 1)
        == "Weakening: it held before, but the effect has shrunk (25 observations)."
    )
    assert (
        describe_claim("weakening", n, None)
        == "Weakening: it held before, but the effect has shrunk (25 observations)."
    )
    assert (
        describe_claim("inconclusive", n, 1) == "No clear effect either way yet (25 observations)."
    )
    assert (
        describe_claim("inconclusive", n, None)
        == "No clear effect either way yet (25 observations)."
    )


def test_open_with_three_units() -> None:
    assert describe_claim("open", 3, 1) == "Not tested yet: 3 of 20 observations so far."


def test_singular_observation_for_holding_with_one_unit() -> None:
    assert (
        describe_claim("holding", 1, 1)
        == "Holding so far: your data agree with the text (1 observation)."
    )


def test_singular_observation_for_other_states_with_one_unit() -> None:
    assert describe_claim("reversed", 1, None) == "Going the other way so far (1 observation)."
    assert (
        describe_claim("inconclusive", 1, None) == "No clear effect either way yet (1 observation)."
    )
    assert (
        describe_claim("weakening", 1, -1)
        == "Weakening: it held before, but the effect has shrunk (1 observation)."
    )


def test_open_always_says_observations_even_for_one() -> None:
    assert (
        describe_claim("open", 1, None) == f"Not tested yet: 1 of {MIN_UNITS} observations so far."
    )


@pytest.mark.parametrize("state", STATES)
@pytest.mark.parametrize("direction", [1, -1, None])
@pytest.mark.parametrize("n", [0, 1, 25])
def test_no_certainty_words(state: str, direction: int | None, n: int) -> None:
    text = describe_claim(state, n, direction).lower()
    for word in FORBIDDEN:
        assert word not in text, (state, direction, n, word)


@pytest.mark.parametrize(
    ("state", "n", "direction"),
    [
        ("x", 5, 1),
        ("open", -1, 1),
        ("open", 5, 2),
    ],
)
def test_invalid_inputs_raise(state: str, n: int, direction: int) -> None:
    with pytest.raises(ValueError):
        describe_claim(state, n, direction)
