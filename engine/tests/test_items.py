"""Item profiles from the Ca. Sū. 27 foods, and the item loader and validator (#124)."""

from __future__ import annotations

import copy
import json
from pathlib import Path

import pytest

from guna_engine.items import item_by_id, load_items, validate_item, validate_items

ROOT = Path(__file__).resolve().parents[2]
ITEMS = ROOT / "data" / "classical" / "items_ca_su_27.json"
FOODS = ROOT / "data" / "classical" / "foods_ca_su_27.json"


def _raw() -> dict:
    return json.loads(ITEMS.read_text(encoding="utf-8"))


@pytest.fixture(scope="module")
def items():
    return load_items("items_ca_su_27")


def test_file_is_valid() -> None:
    assert validate_items(_raw()) == []


def test_package_copy_is_identical() -> None:
    copy_ = ROOT / "engine" / "src" / "guna_engine" / "data" / "items_ca_su_27.json"
    assert ITEMS.read_bytes() == copy_.read_bytes()


def test_one_item_per_food_with_the_same_ids(items) -> None:
    foods = json.loads(FOODS.read_text(encoding="utf-8"))["foods"]
    assert [i.id for i in items] == [f["id"] for f in foods]
    for item, food in zip(items, foods, strict=True):
        assert (item.english, item.sanskrit) == (food["english"], food["sanskrit"])


def test_every_item_has_a_classical_source(items) -> None:
    for item in items:
        assert item.sources and item.sources[0]["verse"].startswith("27."), item.id
        assert item.source_kind == "classical"


def test_no_food_has_a_dosha_action_or_potency(items) -> None:
    for item in items:
        assert not item.has("dosha_action"), item.id
        assert not item.has("virya"), item.id


def test_vipaka_items_match_their_after_digestion_notes(items) -> None:
    foods = {f["id"]: f for f in json.loads(FOODS.read_text("utf-8"))["foods"]}
    vipaka = {i.id: i.properties["vipaka"]["value"] for i in items if i.has("vipaka")}
    assert vipaka == {"shali_rice": "sweet", "green_gram": "pungent", "curd": "sour"}
    for item_id, value in vipaka.items():
        assert any(o.startswith(f"{value} after digestion") for o in foods[item_id]["other"])


def test_qualities_carry_over_with_slight_ones_at_half(items) -> None:
    ginger = item_by_id(items, "dry_ginger").properties["guna"]["profile"]
    assert {"axis": "unctuous_dry", "pole": "unctuous", "strength": 0.5} in ginger
    assert {"axis": "cold_hot", "pole": "hot", "strength": 1.0} in ginger


def test_empty_tastes_give_no_rasa(items) -> None:
    for item_id in ("shali_rice", "curd", "dry_ginger", "black_pepper"):
        assert not item_by_id(items, item_id).has("rasa"), item_id


def test_rock_salt_is_salty_and_slightly_sweet(items) -> None:
    tastes = item_by_id(items, "rock_salt").properties["rasa"]["tastes"]
    assert tastes == [{"taste": "salty", "strength": 1.0}, {"taste": "sweet", "strength": 0.5}]


def test_foods_fade_by_three_wide_default_classes(items) -> None:
    for item in items:
        medians = {cls: prior["median_hours"] for cls, prior in item.fade.items()}
        assert medians == {"taste": 3, "potency": 24, "post_digestive": 48}, item.id


def test_ingredient_tags_are_in_the_rule_vocabulary(items) -> None:
    rules = json.loads((ROOT / "data/classical/rules_incompatibility.json").read_text("utf-8"))
    vocabulary = set(rules["tag_vocabulary"])
    tagged = {i.id: i.ingredient_tags for i in items if i.ingredient_tags}
    assert tagged["cow_milk"] == ("milk",)
    assert tagged["honey"] == ("honey",)
    for tags in tagged.values():
        assert set(tags) <= vocabulary


def test_milk_is_a_drink(items) -> None:
    assert item_by_id(items, "cow_milk").item_class == "drink"
    assert item_by_id(items, "ghee").item_class == "food"


def test_item_by_id_raises_for_an_unknown_id(items) -> None:
    with pytest.raises(KeyError):
        item_by_id(items, "durian")


# --- validate_item refuses broken records -------------------------------------------------


def _wheat() -> dict:
    return copy.deepcopy(next(r for r in _raw()["items"] if r["id"] == "wheat"))


def _measure() -> dict:
    return {
        "id": "gardens",
        "english": "Gardens",
        "item_class": "measure",
        "properties": {},
        "dominant_property": None,
        "fade": {
            "effect": {
                "basis": "wide_default",
                "median_hours": 12,
                "low_hours": 3,
                "high_hours": 48,
                "source": "ADR-005",
            }
        },
        "source_kind": "classical",
        "sources": [{"text": "Aṣṭāṅga Hṛdaya", "verse": "A.H. Sū. 13.3–9"}],
    }


@pytest.mark.parametrize(
    ("change", "message"),
    [
        (lambda r: r.pop("sources"), "missing sources"),
        (lambda r: r.update(sources=[]), "hard rule 6"),
        (
            lambda r: r["properties"].update(
                dosha_action={"source": "x", "mapping": "ours", "actions": []}
            ),
            "not allowed on a food",
        ),
        (lambda r: r["properties"]["rasa"].update(tastes=[]), "non-empty list"),
        (lambda r: r["properties"]["rasa"]["tastes"][0].update(strength=0), "(0, 1]"),
        (lambda r: r["properties"]["rasa"]["tastes"][0].update(strength=1.5), "(0, 1]"),
        (lambda r: r["fade"].update(effect=r["fade"]["taste"]), "doesn't fit a food"),
        (lambda r: r["fade"]["taste"].update(low_hours=5), "low_hours < median_hours"),
        (lambda r: r["fade"]["potency"].update(high_hours=50), "median×4"),
        (lambda r: r.update(properties={}), "at least one property"),
        (lambda r: r["properties"]["guna"]["profile"][0].update(pole="sweet"), "not a pole"),
        (lambda r: r.update(dominant_property="virya"), "lacks"),
        (lambda r: r.update(item_class="mineral"), "unknown item_class"),
        (lambda r: r.update(source_kind="hearsay"), "source_kind"),
    ],
)
def test_validate_item_names_the_problem(change, message: str) -> None:
    record = _wheat()
    change(record)
    problems = validate_item(record)
    assert any(message in p for p in problems), problems


def test_a_measure_may_have_empty_properties() -> None:
    assert validate_item(_measure()) == []


def test_a_measure_may_not_fade_by_taste() -> None:
    record = _measure()
    record["fade"]["taste"] = record["fade"].pop("effect")
    assert any("doesn't fit a measure" in p for p in validate_item(record))


def test_rasa_is_refused_on_a_measure() -> None:
    record = _measure()
    record["properties"]["rasa"] = {
        "source": "x",
        "mapping": "ours",
        "tastes": [{"taste": "sweet", "strength": 1.0}],
    }
    assert any("not allowed on a measure" in p for p in validate_item(record))


def test_validate_items_refuses_duplicate_ids() -> None:
    data = _raw()
    data["items"].append(copy.deepcopy(data["items"][0]))
    assert any("duplicate id" in p for p in validate_items(data))
