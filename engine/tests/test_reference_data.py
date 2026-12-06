"""Checks for the viruddha reference data (Ca. Sū. 26)."""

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


def test_remedies_are_not_offered_by_default() -> None:
    for remedy in _data()["remedies"]:
        assert remedy["offered"] is False, remedy["id"]
