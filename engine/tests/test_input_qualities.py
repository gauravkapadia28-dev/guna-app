"""Checks the quality profiles of non-dish inputs (build issue #101).

Plain Python, standard library plus pytest. Files are loaded by path from data/.
Axis poles follow Aṣṭāṅga Hṛdaya, Sūtrasthāna 1.18.
"""

import json
from pathlib import Path
from typing import Any

import pytest

REPO_ROOT = Path(__file__).resolve().parents[2]
DATA = REPO_ROOT / "data"
INPUTS = DATA / "classical" / "input_qualities.json"
SCHEMA = DATA / "schemas" / "input_qualities.schema.json"
QUALITIES = DATA / "classical" / "qualities.json"
KINDS = DATA / "kinds" / "entry_kinds.json"


def _load(path: Path) -> Any:
    with path.open(encoding="utf-8") as handle:
        return json.load(handle)


@pytest.fixture(scope="module")
def data() -> dict[str, Any]:
    loaded: dict[str, Any] = _load(INPUTS)
    return loaded


@pytest.fixture(scope="module")
def axes() -> dict[str, dict[str, Any]]:
    return {axis["id"]: axis for axis in _load(QUALITIES)["axes"]}


@pytest.fixture(scope="module")
def kinds() -> dict[str, dict[str, Any]]:
    return {kind["id"]: kind for kind in _load(KINDS)["kinds"]}


def _fields_of(kind: dict[str, Any]) -> dict[str, dict[str, Any]]:
    return {field["name"]: field for field in kind["fields"]}


def _walk_keys(node: Any) -> set[str]:
    """Every object key used anywhere in a JSON value, recursively."""
    if isinstance(node, dict):
        keys = set(node.keys())
        for value in node.values():
            keys |= _walk_keys(value)
        return keys
    if isinstance(node, list):
        keys: set[str] = set()
        for item in node:
            keys |= _walk_keys(item)
        return keys
    return set()


def test_file_loads_and_version_is_two(data: dict[str, Any]) -> None:
    assert data["version"] == 2
    assert isinstance(data["source"], str) and data["source"]


def test_exactly_21_inputs_with_unique_ids(data: dict[str, Any]) -> None:
    ids = [item["id"] for item in data["inputs"]]
    assert len(ids) == 21
    assert len(set(ids)) == 21


def test_portion_weights_are_exact(data: dict[str, Any]) -> None:
    assert data["portion_weights"] == {"small": 0.5, "usual": 1.0, "large": 1.5, "overfull": 2.0}


def test_every_profile_axis_and_pole_exists(
    data: dict[str, Any], axes: dict[str, dict[str, Any]]
) -> None:
    for item in data["inputs"]:
        for entry in item["profile"]:
            assert entry["axis"] in axes, f"{item['id']}: unknown axis {entry['axis']}"
            axis = axes[entry["axis"]]
            poles = {axis["pole_a"]["english"], axis["pole_b"]["english"]}
            assert entry["pole"] in poles, (
                f"{item['id']}: {entry['pole']} is not a pole of {entry['axis']}"
            )


def test_no_input_names_the_same_axis_twice(data: dict[str, Any]) -> None:
    for item in data["inputs"]:
        axes_used = [entry["axis"] for entry in item["profile"]]
        assert len(axes_used) == len(set(axes_used)), item["id"]


def test_strengths_and_fade_hours_are_positive(data: dict[str, Any]) -> None:
    for item in data["inputs"]:
        assert item["fade_hours"] > 0, item["id"]
        for entry in item["profile"]:
            assert 0 < entry["strength"] <= 1, f"{item['id']}: strength {entry['strength']}"


def test_every_kind_exists(data: dict[str, Any], kinds: dict[str, dict[str, Any]]) -> None:
    for item in data["inputs"]:
        assert item["kind"] in kinds, f"{item['id']}: unknown kind {item['kind']}"


def test_every_field_belongs_to_the_kind(
    data: dict[str, Any], kinds: dict[str, dict[str, Any]]
) -> None:
    for item in data["inputs"]:
        fields = _fields_of(kinds[item["kind"]])
        when = item["when"]
        if when is not None:
            assert when["field"] in fields, f"{item['id']}: when.field {when['field']}"
        amount = item["amount"]
        if amount["type"] == "minutes_field":
            assert amount["field"] in fields, f"{item['id']}: amount.field {amount['field']}"


def test_when_values_are_possible_for_their_field(
    data: dict[str, Any], kinds: dict[str, dict[str, Any]]
) -> None:
    for item in data["inputs"]:
        when = item["when"]
        if when is None:
            continue
        field = _fields_of(kinds[item["kind"]])[when["field"]]
        if "equals" in when or "not_equals" in when:
            value = when.get("equals", when.get("not_equals"))
            if field["type"] in ("enum", "enum_list"):
                assert value in field["values"], f"{item['id']}: {value} not in {field['name']}"
            elif field["type"] == "bool":
                assert value in (True, False), item["id"]
        if "contains" in when:
            assert field["type"] == "enum_list", item["id"]
            assert when["contains"] in field["values"], f"{item['id']}: {when['contains']}"


def test_mapping_and_source_agree(data: dict[str, Any]) -> None:
    for item in data["inputs"]:
        assert item["mapping"] in ("classical", "ours"), item["id"]
        if item["mapping"] == "classical":
            assert isinstance(item["source"], str) and item["source"], item["id"]


def test_schema_loads_and_every_key_is_declared(data: dict[str, Any]) -> None:
    schema = _load(SCHEMA)
    assert schema["title"]
    declared = _walk_keys(schema)
    used = _walk_keys(data)
    assert used <= declared, f"undeclared keys: {sorted(used - declared)}"


def test_spot_checks(data: dict[str, Any]) -> None:
    by_id = {item["id"]: item for item in data["inputs"]}
    assert by_id["ac_air"]["profile"][0] == {"axis": "cold_hot", "pole": "cold", "strength": 1.0}
    assert {"axis": "unctuous_dry", "pole": "dry", "strength": 0.5} in by_id["ac_air"]["profile"]
    assert {"axis": "stable_mobile", "pole": "mobile", "strength": 0.5} in by_id["ac_air"][
        "profile"
    ]
    assert by_id["late_night_awake"]["amount"] == {
        "type": "hours_awake_after",
        "local_time": "22:00",
    }
