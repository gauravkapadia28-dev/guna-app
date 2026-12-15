"""Payload validation tests, one per rule. Synthetic data only."""

import json
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

import pytest

from guna_engine import kinds
from guna_engine.kinds import MAX_STRING, PayloadError, entry_refs, validate
from guna_engine.store import Store

REPO_ROOT = Path(__file__).resolve().parents[2]
WHEN = datetime(2030, 1, 1, 12, tzinfo=UTC)


def refused(kind: str, payload: Any, field: str) -> None:
    with pytest.raises(PayloadError) as caught:
        validate(kind, payload)
    assert caught.value.field == field
    assert caught.value.message


def test_packaged_catalogue_matches_the_repo_copy() -> None:
    packaged = Path(kinds.__file__).parent / "data" / "entry_kinds.json"
    assert packaged.read_bytes() == (REPO_ROOT / "data" / "kinds" / "entry_kinds.json").read_bytes()


def test_valid_payloads_pass() -> None:
    validate("bowel", {"bristol": 4, "strain": False})
    validate("food", {"items": ["Dish 1"], "portion": "usual", "processing": ["boiled"]})
    validate("laughing", {})


def test_unknown_kind() -> None:
    refused("nonsense", {}, "kind")


def test_payload_must_be_an_object() -> None:
    refused("note", ["text"], "payload")


def test_unknown_field() -> None:
    refused("bowel", {"bristol": 4, "colour": "x"}, "colour")


def test_missing_required_field() -> None:
    refused("bowel", {"strain": True}, "bristol")


@pytest.mark.parametrize("value", [True, 4.0, "4", None, 0, 8])
def test_int(value: Any) -> None:
    refused("bowel", {"bristol": value}, "bristol")


@pytest.mark.parametrize("value", [True, "1", -0.1, 24.5, float("nan")])
def test_number(value: Any) -> None:
    refused("mind", {"immersed_hours": value}, "immersed_hours")


def test_number_accepts_int_float_and_both_bounds() -> None:
    for value in (0, 1.5, 24):
        validate("mind", {"immersed_hours": value})


@pytest.mark.parametrize("value", [0, 1, "true"])
def test_bool(value: Any) -> None:
    refused("bowel", {"bristol": 4, "gas": value}, "gas")


@pytest.mark.parametrize("value", ["boat", 1, ["walk"]])
def test_enum(value: Any) -> None:
    refused("fresh_air", {"source": value}, "source")


@pytest.mark.parametrize("value", ["fried", ["steamed"], ["fried", "fried"], [["fried"]]])
def test_enum_list(value: Any) -> None:
    refused("food", {"items": ["Dish 1"], "portion": "usual", "processing": value}, "processing")


MEAL = {"items": ["Dish 1"], "portion": "usual"}


def test_food_meal_factors_are_optional() -> None:
    """Ca. Vi. 1.21: combination, quantity and time can be recorded; none is required."""
    validate("food", MEAL)
    validate(
        "food",
        MEAL
        | {
            "ingredient_tags": ["milk", "honey"],
            "eaten_with": ["Dish 2"],
            "amount": "one bowl",
            "since_last_meal": "3h_to_6h",
        },
    )


@pytest.mark.parametrize(
    ("field", "value"),
    [
        ("ingredient_tags", ["moon_dust"]),
        ("ingredient_tags", ["heated"]),
        ("ingredient_tags", ["chilled"]),
        ("eaten_with", []),
        ("amount", " "),
        ("since_last_meal", "yesterday"),
    ],
)
def test_food_meal_factors_are_checked(field: str, value: Any) -> None:
    refused("food", MEAL | {field: value}, field)


def test_typed_ingredient_tags_are_the_rule_vocabulary_without_derived_ones() -> None:
    """ADR-005 §6: ``heated`` and ``chilled`` are derived, never typed."""
    rules = json.loads(
        (REPO_ROOT / "data" / "classical" / "rules_incompatibility.json").read_text()
    )
    catalogue = json.loads((REPO_ROOT / "data" / "kinds" / "entry_kinds.json").read_text())
    food = next(kind for kind in catalogue["kinds"] if kind["id"] == "food")
    field = next(f for f in food["fields"] if f["name"] == "ingredient_tags")
    assert field["values"] == [
        tag for tag in rules["tag_vocabulary"] if tag not in {"heated", "chilled"}
    ]


@pytest.mark.parametrize("value", ["", "   ", "x" * (MAX_STRING + 1), 5])
def test_string(value: Any) -> None:
    refused("note", {"text": value}, "text")


def test_string_at_the_limit() -> None:
    validate("note", {"text": "x" * MAX_STRING})


@pytest.mark.parametrize("value", [[], "Dish 1", ["Dish 1", " "], [3]])
def test_string_list(value: Any) -> None:
    refused("food", {"items": value, "portion": "usual"}, "items")


@pytest.mark.parametrize("value", [7, ""])
def test_entry_ref_must_be_a_string(value: Any) -> None:
    refused("food_after", {"meal": value, "effects": ["fine"]}, "meal")


def test_min_fields() -> None:
    refused("body_signs", {}, "payload")
    validate("body_signs", {"thirst": 1})


def test_entry_refs() -> None:
    assert entry_refs("food_after", {"meal": "abc", "effects": []}) == [("meal", "abc")]
    assert entry_refs("note", {"text": "x"}) == []
    assert entry_refs("nonsense", {}) == []


@pytest.fixture
def db() -> Store:
    return Store(":memory:")


def record(db: Store, kind: str, payload: dict[str, Any], source: str = "manual"):
    return db.record(kind, payload, WHEN, "exact", source, "Etc/UTC")


@pytest.mark.parametrize("source", ["manual", "draft", "import"])
def test_store_refuses_bad_payloads_and_writes_nothing(db: Store, source: str) -> None:
    with pytest.raises(PayloadError):
        record(db, "bowel", {"bristol": 9}, source)
    assert db.current() == [] and db.drafts() == []


def test_store_checks_that_an_entry_ref_exists(db: Store) -> None:
    with pytest.raises(PayloadError) as caught:
        record(db, "food_after", {"meal": "missing", "effects": ["fine"]})
    assert caught.value.field == "meal"
    meal = record(db, "food", {"items": ["Dish 1"], "portion": "usual"})
    record(db, "food_after", {"meal": meal.entry_id, "effects": ["fine"]})


def test_edit_validates_the_resulting_payload(db: Store) -> None:
    entry = record(db, "bowel", {"bristol": 4})
    with pytest.raises(PayloadError):
        db.edit(entry.entry_id, {"payload": {"strain": True}})
    assert db.history(entry.entry_id) == [entry]
    assert db.edit(entry.entry_id, {"tz": "Europe/Lisbon"}).payload == {"bristol": 4}


def test_passive_source_and_passive_kinds_are_not_checked(
    db: Store, monkeypatch: pytest.MonkeyPatch
) -> None:
    entry = record(db, "synthetic_signal", {"value": 1}, "passive")
    db.edit(entry.entry_id, {"payload": {"value": 2}})
    monkeypatch.setattr("guna_engine.store.store.PASSIVE_KINDS", frozenset({"synthetic_kind"}))
    record(db, "synthetic_kind", {"value": 1}, "import")


def test_measure_log_accepts_done_and_not_done() -> None:
    validate("measure_log", {"measure_id": "measure-a", "status": "done"})
    validate(
        "measure_log",
        {"measure_id": "measure-a", "status": "not_done", "amount": 10, "unit": "min"},
    )


def test_measure_log_requires_measure_id() -> None:
    refused("measure_log", {"status": "done"}, "measure_id")


def test_measure_log_requires_status() -> None:
    refused("measure_log", {"measure_id": "measure-a"}, "status")


def test_measure_log_status_must_be_a_listed_value() -> None:
    refused("measure_log", {"measure_id": "measure-a", "status": "maybe"}, "status")


def test_measure_log_amount_cannot_be_negative() -> None:
    refused("measure_log", {"measure_id": "measure-a", "status": "done", "amount": -1}, "amount")


def test_exercise_minutes_is_optional() -> None:
    validate("exercise", {"type": "walk", "intensity": "light"})


def test_exercise_minutes_accepts_three_and_refuses_601() -> None:
    validate("exercise", {"type": "run", "intensity": "vigorous", "minutes": 3})
    refused("exercise", {"type": "run", "intensity": "vigorous", "minutes": 601}, "minutes")


def test_substance_strength_fields_are_optional() -> None:
    validate("substance", {"substance": "alcohol"})
    validate("substance", {"substance": "alcohol", "volume_ml": 330, "abv_percent": 5})
    validate("substance", {"substance": "cannabis", "form": "joint_mixed", "share": 1.5})


def test_old_substance_entries_still_validate() -> None:
    validate("substance", {"substance": "caffeine", "amount": 1, "unit": "cup"})


@pytest.mark.parametrize(
    ("field", "value"),
    [
        ("volume_ml", -1),
        ("volume_ml", 5001),
        ("abv_percent", 101),
        ("form", "bong"),
        ("share", 11),
    ],
)
def test_substance_strength_fields_are_checked(field: str, value: Any) -> None:
    refused("substance", {"substance": "alcohol", field: value}, field)


def test_laughing_context_is_optional() -> None:
    """ADR-003: a laughing entry with no context is unknown, not zero."""
    validate("laughing", {})


@pytest.mark.parametrize("value", ["conversation", "watching_reading", "alone_thinking", "other"])
def test_laughing_context_values(value: str) -> None:
    validate("laughing", {"context": value})


def test_laughing_context_unknown_value_is_refused() -> None:
    refused("laughing", {"context": "napping"}, "context")


def test_daylight_fields_are_optional() -> None:
    """ADR-003: a daylight entry with no fields is unknown, not zero minutes."""
    validate("daylight", {})
    validate(
        "daylight",
        {"minutes_outdoors": 30, "morning_light": True, "room_daylight": "bright"},
    )


@pytest.mark.parametrize(
    ("field", "value"),
    [
        ("minutes_outdoors", -1),
        ("minutes_outdoors", 1441),
        ("minutes_outdoors", True),
        ("morning_light", "yes"),
        ("room_daylight", "twilight"),
    ],
)
def test_daylight_fields_are_checked(field: str, value: Any) -> None:
    refused("daylight", {field: value}, field)


def test_company_fields_are_optional() -> None:
    validate("company", {})
    validate("company", {"with": "friends", "minutes": 45})


@pytest.mark.parametrize(
    ("field", "value"),
    [("with", "everyone"), ("minutes", -1), ("minutes", 1441)],
)
def test_company_fields_are_checked(field: str, value: Any) -> None:
    refused("company", {field: value}, field)


def test_stay_company_is_optional() -> None:
    validate("stay", {"land": "dry"})
    validate("stay", {"land": "dry", "company": "alone"})


def test_stay_company_values() -> None:
    for value in ("alone", "family", "partner", "friends", "housemates", "other"):
        validate("stay", {"land": "mixed", "company": value})
    refused("stay", {"land": "mixed", "company": "colleagues"}, "company")


def test_mind_sign_fields_are_optional() -> None:
    """ADR-012 §2: the five mind signs are optional; a missing one is unknown, not zero."""
    validate("mind", {"racing": 2})
    validate(
        "mind",
        {
            "racing": 2,
            "racing_object": "about_something",
            "wanting": 1,
            "irritation": 0,
            "inertia": 3,
        },
    )


def test_old_mind_entries_still_validate() -> None:
    validate(
        "mind",
        {"immersed_hours": 2, "overthinking_no_output": True, "crying_release": False},
    )


@pytest.mark.parametrize("field", ["racing", "wanting", "irritation", "inertia"])
@pytest.mark.parametrize("value", [-1, 4, True, "2"])
def test_mind_sign_fields_are_checked(field: str, value: Any) -> None:
    refused("mind", {field: value}, field)


@pytest.mark.parametrize("value", ["about_something", "about_nothing", "unsure"])
def test_mind_racing_object_values(value: str) -> None:
    validate("mind", {"racing_object": value})


def test_mind_racing_object_unknown_value_is_refused() -> None:
    refused("mind", {"racing_object": "about_everything"}, "racing_object")
