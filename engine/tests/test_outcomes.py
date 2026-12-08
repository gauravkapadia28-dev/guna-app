"""Tests for the shared food_after reading (issue #196, ADR-006 §1, §4)."""

from __future__ import annotations

import json
from pathlib import Path

import pytest

from guna_engine.analysis.outcomes import (
    HEAVY_EFFECTS,
    LIGHT_EFFECTS,
    NEUTRAL_EFFECTS,
    meal_heavy,
)

KINDS_FILE = (
    Path(__file__).resolve().parents[1] / "src" / "guna_engine" / "data" / "entry_kinds.json"
)


@pytest.mark.parametrize(
    ("effects", "expected"),
    [
        (["heavy"], 1),
        (["bloated", "sleepy"], 1),
        (["heavy", "light"], 1),
        (["light"], 0),
        (["fine", "wired"], 0),
        (["sleepy"], None),
        (["sleepy", "wired"], None),
        ([], None),
        (("fine",), 0),
    ],
)
def test_meal_heavy_table(effects: list[str] | tuple[str, ...], expected: int | None) -> None:
    assert meal_heavy(effects) == expected


def test_unknown_effect_raises() -> None:
    with pytest.raises(ValueError, match="unknown food_after effect: spicy"):
        meal_heavy(["heavy", "spicy"])


def test_sets_match_food_after_effect_values() -> None:
    data = json.loads(KINDS_FILE.read_text(encoding="utf-8"))
    kinds = {kind["id"]: kind for kind in data["kinds"]}
    field = next(f for f in kinds["food_after"]["fields"] if f["name"] == "effects")
    union = HEAVY_EFFECTS | LIGHT_EFFECTS | NEUTRAL_EFFECTS
    assert union == set(field["values"])
    assert len(union) == len(field["values"])
