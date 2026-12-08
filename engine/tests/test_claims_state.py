"""Claim state table (ADR-006 §7). Cases are the ones listed in #189."""

from typing import Any

import pytest

from guna_engine.analysis.claims import MIN_UNITS, STATES, decide_state

Z: dict[str, Any] = {"n": 0, "estimate": None, "low80": None, "high80": None}


def P(n: int, est: float | None, lo: float | None, hi: float | None) -> dict[str, Any]:
    return {"n": n, "estimate": est, "low80": lo, "high80": hi}


def H(state: str, estimate: float | None) -> dict[str, Any]:
    return {"state": state, "estimate": estimate}


CASES = [
    (1, [], Z, Z, +1, ("open", "none")),
    (2, [], P(19, 0.5, 0.2, 0.8), P(5, 0.5, 0.2, 0.8), +1, ("open", "none")),
    (3, [], P(20, 0.5, 0.2, 0.8), Z, +1, ("holding", "prospective")),
    (4, [], P(10, -0.5, -0.8, -0.2), P(40, 0.5, 0.2, 0.8), +1, ("holding", "retrospective")),
    (5, [], P(25, -0.5, -0.8, -0.2), P(40, 0.5, 0.2, 0.8), +1, ("reversed", "prospective")),
    (6, [], P(25, -0.5, -0.8, -0.2), Z, -1, ("holding", "prospective")),
    (7, [], P(25, 0.1, -0.2, 0.4), Z, +1, ("inconclusive", "prospective")),
    (8, [H("holding", 0.6)], P(30, 0.3, -0.1, 0.7), Z, +1, ("weakening", "prospective")),
    (9, [H("holding", 0.6)], P(30, 0.31, -0.1, 0.7), Z, +1, ("inconclusive", "prospective")),
    (
        10,
        [H("holding", 0.8), H("inconclusive", 0.5), H("holding", 0.4)],
        P(30, 0.2, -0.1, 0.5),
        Z,
        +1,
        ("weakening", "prospective"),
    ),
    (11, [H("inconclusive", 0.6)], P(30, 0.1, -0.1, 0.3), Z, +1, ("inconclusive", "prospective")),
    (12, [], P(30, -0.4, -0.7, -0.1), Z, None, ("holding", "prospective")),
    (13, [], P(30, 0.0, -0.3, 0.3), Z, None, ("inconclusive", "prospective")),
    (14, [H("holding", -0.6)], P(30, -0.2, -0.5, 0.1), Z, None, ("weakening", "prospective")),
    (15, [], P(30, None, None, None), Z, +1, ("open", "prospective")),
    (16, [H("holding", -0.6)], P(30, -0.25, -0.5, 0.1), Z, -1, ("weakening", "prospective")),
]


@pytest.mark.parametrize(
    ("case", "previous", "prospective", "retrospective", "direction", "expected"),
    CASES,
    ids=[f"case-{c[0]}" for c in CASES],
)
def test_decide_state_table(
    case: int,
    previous: list[dict[str, Any]],
    prospective: dict[str, Any],
    retrospective: dict[str, Any],
    direction: int | None,
    expected: tuple[str, str],
) -> None:
    evidence = {"prospective": prospective, "retrospective": retrospective}
    assert decide_state(previous, evidence, direction) == expected


def test_invalid_direction_raises() -> None:
    with pytest.raises(ValueError):
        decide_state([], {"prospective": Z, "retrospective": Z}, 2)


def test_exported_constants() -> None:
    assert STATES == ("open", "holding", "reversed", "weakening", "inconclusive")
    assert MIN_UNITS == 20
