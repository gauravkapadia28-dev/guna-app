"""Checks for the reference data: viruddha (Ca. Sū. 26) and food and cooking rules (Ca. Sū. 27)."""

import json
from pathlib import Path
from typing import Any

DATA_DIR = Path(__file__).resolve().parents[2] / "data"
VIRUDDHA = DATA_DIR / "classical" / "viruddha.json"
SCHEMA = DATA_DIR / "schemas" / "viruddha.schema.json"

ALLOWED_TESTABLE = {"yes", "no", "partly"}
ALLOWED_MAPPING = {"classical", "ours"}


def _load(path: Path) -> Any:
    with path.open(encoding="utf-8") as handle:
        return json.load(handle)


def _data() -> dict[str, Any]:
    result: dict[str, Any] = _load(VIRUDDHA)
    return result


def test_schema_is_valid_json() -> None:
    schema = _load(SCHEMA)
    assert schema["type"] == "object"


def test_there_are_18_kinds() -> None:
    assert len(_data()["kinds"]) == 18


def test_kind_ids_are_unique() -> None:
    ids = [kind["id"] for kind in _data()["kinds"]]
    assert len(ids) == len(set(ids))


def test_kinds_have_allowed_testability_values() -> None:
    for kind in _data()["kinds"]:
        assert kind["testable_within_days"] in ALLOWED_TESTABLE, kind["id"]


def test_kinds_cite_the_verse_range() -> None:
    for kind in _data()["kinds"]:
        assert kind["verse_range"].startswith("Ca. Sū. 26."), kind["id"]


def test_source_mapping_is_allowed() -> None:
    assert _data()["source"]["mapping"] in ALLOWED_MAPPING


def test_pair_ids_are_unique_and_nonempty() -> None:
    pairs = _data()["pairs"]
    ids = [pair["id"] for pair in pairs]
    assert len(ids) == len(set(ids))
    assert all(pair["items"] for pair in pairs)


def test_modifier_ids_are_unique_and_have_inputs() -> None:
    modifiers = _data()["modifiers"]
    ids = [modifier["id"] for modifier in modifiers]
    assert len(ids) == len(set(ids))
    assert all(modifier["input"] for modifier in modifiers)


ALLOWED_GATES = {"G0", "G1", "G2", "G3"}


def test_every_kind_marks_its_app_rule_as_ours() -> None:
    for kind in _data()["kinds"]:
        assert kind["app_rule_mapping"] == "ours", kind["id"]


def test_remedies_carry_an_allowed_gate() -> None:
    for remedy in _data()["remedies"]:
        assert remedy["gate"] in ALLOWED_GATES, remedy["id"]


def test_no_g3_remedy_mentions_the_psychiatrist() -> None:
    for remedy in _data()["remedies"]:
        if remedy["gate"] == "G3":
            assert "psychiatrist" not in remedy["note"].lower(), remedy["id"]


def test_purification_remedies_are_g3() -> None:
    gates = {remedy["id"]: remedy["gate"] for remedy in _data()["remedies"]}
    assert gates["vamana"] == "G3"
    assert gates["virechana"] == "G3"
    assert gates["samshamana"] == "G3"
    assert gates["virodhi_dravya"] == "G2"


# --- Ca. Sū. 27 food and cooking data -------------------------------------

FOODS = DATA_DIR / "classical" / "foods_ca_su_27.json"
FOODS_SCHEMA = DATA_DIR / "schemas" / "foods_ca_su_27.schema.json"
COOKING = DATA_DIR / "classical" / "cooking_rules_ca_su_27.json"
COOKING_SCHEMA = DATA_DIR / "schemas" / "cooking_rules_ca_su_27.schema.json"
QUALITIES = DATA_DIR / "classical" / "qualities.json"
TASTES = DATA_DIR / "classical" / "tastes.json"


def _axis_poles() -> dict[str, set[str]]:
    axes = _load(QUALITIES)["axes"]
    return {axis["id"]: {axis["pole_a"]["english"], axis["pole_b"]["english"]} for axis in axes}


def _taste_ids() -> set[str]:
    return {taste["id"] for taste in _load(TASTES)["tastes"]}


def _foods() -> list[dict[str, Any]]:
    result: list[dict[str, Any]] = _load(FOODS)["foods"]
    return result


def _cooking_rules() -> list[dict[str, Any]]:
    result: list[dict[str, Any]] = _load(COOKING)["rules"]
    return result


def test_food_and_cooking_schemas_are_valid_json() -> None:
    assert _load(FOODS_SCHEMA)["type"] == "object"
    assert _load(COOKING_SCHEMA)["type"] == "object"


def test_there_are_17_foods() -> None:
    assert len(_foods()) == 17


def test_food_ids_are_unique() -> None:
    ids = [food["id"] for food in _foods()]
    assert len(ids) == len(set(ids))


def test_foods_cite_a_verse_and_low_confidence() -> None:
    for food in _foods():
        assert food["verse"].startswith("27."), food["id"]
        assert food["mapping_confidence"] == "low", food["id"]


def test_food_qualities_use_known_axes_and_poles() -> None:
    poles = _axis_poles()
    for food in _foods():
        for quality in food["qualities"]:
            assert quality["axis"] in poles, food["id"]
            assert quality["pole"] in poles[quality["axis"]], food["id"]


def test_food_tastes_exist_in_tastes_table() -> None:
    known = _taste_ids()
    for food in _foods():
        assert set(food["tastes"]) <= known, food["id"]


def test_cooking_rule_ids_are_unique_and_cite_verses() -> None:
    rules = _cooking_rules()
    ids = [rule["id"] for rule in rules]
    assert len(ids) == len(set(ids))
    for rule in rules:
        assert rule["verse"].startswith("27."), rule["id"]


def test_cooking_rule_axis_effects_use_known_poles() -> None:
    poles = _axis_poles()
    for rule in _cooking_rules():
        effect = rule["effect"]
        if isinstance(effect, dict):
            assert effect["pole"] in poles[effect["axis"]], rule["id"]
