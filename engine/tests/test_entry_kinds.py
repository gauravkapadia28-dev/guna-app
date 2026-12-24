"""Checks the manual entry kinds in data/kinds/ (build issue #14).

Plain Python, standard library only. The file is loaded from the repo's data/
folder and checked against the rules in data/schemas/entry_kinds.schema.json.
"""

import json
import re
from pathlib import Path
from typing import Any

import pytest

REPO_ROOT = Path(__file__).resolve().parents[2]
DATA = REPO_ROOT / "data"
KINDS_FILE = DATA / "kinds" / "entry_kinds.json"

FIELD_TYPES = {
    "int",
    "number",
    "bool",
    "enum",
    "enum_list",
    "string",
    "string_list",
    "entry_ref",
    "interval_list",
    "date",
    "variations",
    "set_list",
}
PASSIVE_SOURCES = {"health_connect", "delivery_notification"}
ID_PATTERN = re.compile(r"^[a-z][a-z0-9_]*$")


@pytest.fixture(scope="module")
def doc() -> dict[str, Any]:
    with KINDS_FILE.open(encoding="utf-8") as handle:
        data: dict[str, Any] = json.load(handle)
    return data


def test_file_loads_and_version_is_one(doc: dict[str, Any]) -> None:
    assert doc["version"] == 1
    assert isinstance(doc["source"], str) and doc["source"]


def test_exactly_twenty_seven_unique_kinds(doc: dict[str, Any]) -> None:
    ids = [kind["id"] for kind in doc["kinds"]]
    assert len(ids) == 27
    assert len(set(ids)) == 27


def test_kind_ids_match_pattern(doc: dict[str, Any]) -> None:
    for kind in doc["kinds"]:
        assert ID_PATTERN.match(kind["id"]), kind["id"]


def test_kinds_have_label_and_valid_min_fields_and_sources(doc: dict[str, Any]) -> None:
    for kind in doc["kinds"]:
        assert kind["label"], kind["id"]
        assert kind["min_fields"] in (0, 1, 2), kind["id"]
        assert set(kind["drafts_from"]) <= PASSIVE_SOURCES, kind["id"]


def test_field_names_unique_within_kind(doc: dict[str, Any]) -> None:
    for kind in doc["kinds"]:
        names = [field["name"] for field in kind["fields"]]
        assert len(names) == len(set(names)), kind["id"]


def test_every_field_has_name_type_and_required(doc: dict[str, Any]) -> None:
    for kind in doc["kinds"]:
        for field in kind["fields"]:
            assert field["name"], kind["id"]
            assert "type" in field, (kind["id"], field.get("name"))
            assert "required" in field, (kind["id"], field.get("name"))
            assert isinstance(field["required"], bool), (kind["id"], field["name"])


def test_field_types_are_known(doc: dict[str, Any]) -> None:
    for kind in doc["kinds"]:
        for field in kind["fields"]:
            assert field["type"] in FIELD_TYPES, (kind["id"], field["name"])


def test_numeric_fields_have_ordered_bounds(doc: dict[str, Any]) -> None:
    for kind in doc["kinds"]:
        for field in kind["fields"]:
            if field["type"] in ("int", "number"):
                assert "min" in field and "max" in field, (kind["id"], field["name"])
                assert field["min"] <= field["max"], (kind["id"], field["name"])


def test_enum_fields_have_unique_nonempty_values(doc: dict[str, Any]) -> None:
    for kind in doc["kinds"]:
        for field in kind["fields"]:
            if field["type"] in ("enum", "enum_list"):
                values = field.get("values")
                assert isinstance(values, list) and values, (kind["id"], field["name"])
                assert len(values) == len(set(values)), (kind["id"], field["name"])


def test_known_kind_order_and_spot_values(doc: dict[str, Any]) -> None:
    ids = [kind["id"] for kind in doc["kinds"]]
    assert ids[0] == "mood_moment"
    assert ids[-3:] == ["note", "hunch", "hunch_outcome"]
    bowel = next(kind for kind in doc["kinds"] if kind["id"] == "bowel")
    bristol = next(field for field in bowel["fields"] if field["name"] == "bristol")
    assert (bristol["type"], bristol["min"], bristol["max"], bristol["required"]) == (
        "int",
        1,
        7,
        True,
    )
    food = next(kind for kind in doc["kinds"] if kind["id"] == "food")
    assert food["drafts_from"] == ["delivery_notification"]


def test_low_signs_fields(doc: dict[str, Any]) -> None:
    kind = next(k for k in doc["kinds"] if k["id"] == "low_signs")
    names = [f["name"] for f in kind["fields"]]
    assert names == [
        "fear",
        "weakness",
        "brooding",
        "dejection",
        "tired_but_wired",
        "fog",
        "slow_start",
    ]
    assert kind["min_fields"] == 1 and kind["drafts_from"] == []
    for field in kind["fields"]:
        assert (field["type"], field["required"], field["min"], field["max"]) == (
            "int",
            False,
            0,
            3,
        )


def test_stay_fields(doc: dict[str, Any]) -> None:
    ids = [k["id"] for k in doc["kinds"]]
    kind = next(k for k in doc["kinds"] if k["id"] == "stay")
    assert kind["interval"] is True
    assert kind["drafts_from"] == []
    assert kind["label"] == "Away (land type)"
    assert len(kind["fields"]) == 2
    land, company = kind["fields"]
    assert (land["name"], land["type"], land["required"]) == ("land", "enum", True)
    assert land["values"] == ["dry", "marshy", "mixed"]
    assert (company["name"], company["type"], company["required"]) == ("company", "enum", False)
    assert company["values"] == ["alone", "family", "partner", "friends", "housemates", "other"]
    assert ids[ids.index("stay") + 1] == "note"
    from guna_engine.kinds import is_interval

    assert is_interval("stay") is True


def test_daylight_fields(doc: dict[str, Any]) -> None:
    kind = next(k for k in doc["kinds"] if k["id"] == "daylight")
    assert kind["label"] == "Daylight"
    assert kind["drafts_from"] == []
    assert kind["min_fields"] == 0
    fields = {f["name"]: f for f in kind["fields"]}
    assert set(fields) == {"minutes_outdoors", "morning_light", "room_daylight", "through_glass"}
    outdoors = fields["minutes_outdoors"]
    assert (outdoors["type"], outdoors["required"], outdoors["min"], outdoors["max"]) == (
        "int",
        False,
        0,
        1440,
    )
    morning = fields["morning_light"]
    assert (morning["type"], morning["required"]) == ("bool", False)
    room = fields["room_daylight"]
    assert (room["type"], room["required"]) == ("enum", False)
    assert room["values"] == ["none", "dim", "bright"]


def test_company_fields(doc: dict[str, Any]) -> None:
    kind = next(k for k in doc["kinds"] if k["id"] == "company")
    assert kind["label"] == "Company"
    assert kind["drafts_from"] == []
    assert kind["min_fields"] == 0
    fields = {f["name"]: f for f in kind["fields"]}
    assert set(fields) == {"with", "minutes", "wanted"}
    with_field = fields["with"]
    assert (with_field["type"], with_field["required"]) == ("enum", False)
    assert with_field["values"] == [
        "alone",
        "family",
        "partner",
        "friends",
        "housemates",
        "other",
        "colleagues",
        "strangers",
    ]
    minutes = fields["minutes"]
    assert (minutes["type"], minutes["required"], minutes["min"], minutes["max"]) == (
        "int",
        False,
        0,
        1440,
    )


def test_season_mark_fields(doc: dict[str, Any]) -> None:
    kind = next(k for k in doc["kinds"] if k["id"] == "season_mark")
    assert kind["label"] == "Season started"
    assert kind["drafts_from"] == []
    assert "interval" not in kind
    (season,) = kind["fields"]
    assert (season["name"], season["type"], season["required"]) == ("season", "enum", True)
    assert season["values"] == ["shishira", "vasanta", "grishma", "varsha", "sharad", "hemanta"]


def test_substance_stomach_field(doc: dict[str, Any]) -> None:
    kind = next(k for k in doc["kinds"] if k["id"] == "substance")
    stomach = next(f for f in kind["fields"] if f["name"] == "stomach")
    assert (stomach["type"], stomach["required"]) == ("enum", False)
    assert stomach["values"] == ["empty", "light", "full"]


def test_medicine_dose_skip_fields(doc: dict[str, Any]) -> None:
    kind = next(k for k in doc["kinds"] if k["id"] == "medicine_dose")
    fields = {f["name"]: f for f in kind["fields"]}
    taken = fields["taken"]
    assert (taken["type"], taken["required"]) == ("bool", False)
    skip = fields["skip_reason"]
    assert (skip["type"], skip["required"]) == ("enum", False)
    assert skip["values"] == [
        "planned_break",
        "around_substance",
        "forgot",
        "ran_out",
        "side_effects",
        "other",
    ]


def test_laughing_context_field(doc: dict[str, Any]) -> None:
    kind = next(k for k in doc["kinds"] if k["id"] == "laughing")
    assert kind["min_fields"] == 0
    assert kind["drafts_from"] == []
    (context,) = kind["fields"]
    assert (context["name"], context["type"], context["required"]) == ("context", "enum", False)
    assert context["values"] == ["conversation", "watching_reading", "alone_thinking", "other"]
