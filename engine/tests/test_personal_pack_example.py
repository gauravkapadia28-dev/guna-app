"""Checks the personal-pack schema and its synthetic example (ADR-001 section 6)."""

import json
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCHEMA_PATH = REPO / "data" / "schemas" / "personal_pack.schema.json"
EXAMPLE_PATH = REPO / "data" / "examples" / "personal_pack.example.json"
SECTIONS = ("medicines", "phase_history", "dishes", "safety_contacts")


def _load(path: Path) -> dict:
    with path.open(encoding="utf-8") as handle:
        data = json.load(handle)
    assert isinstance(data, dict)
    return data


def test_schema_and_example_load() -> None:
    assert _load(SCHEMA_PATH)
    assert _load(EXAMPLE_PATH)


def test_schema_requires_version_and_created() -> None:
    schema = _load(SCHEMA_PATH)
    assert schema["required"] == ["pack_version", "created"]


def test_example_keys_are_in_schema() -> None:
    schema = _load(SCHEMA_PATH)
    example = _load(EXAMPLE_PATH)
    assert set(example) <= set(schema["properties"])


def test_example_version_is_one() -> None:
    assert _load(EXAMPLE_PATH)["pack_version"] == 1


def test_ids_are_unique_within_each_section() -> None:
    example = _load(EXAMPLE_PATH)
    for section in SECTIONS:
        ids = [item["id"] for item in example.get(section, [])]
        assert len(ids) == len(set(ids)), section


def test_dish_shares_sum_to_one() -> None:
    for dish in _load(EXAMPLE_PATH).get("dishes", []):
        total = sum(part["share"] for part in dish["ingredients"])
        assert abs(total - 1.0) <= 0.01, dish["id"]


def test_phases_are_integers_in_range() -> None:
    for row in _load(EXAMPLE_PATH).get("phase_history", []):
        phase = row["phase"]
        assert isinstance(phase, int) and not isinstance(phase, bool)
        assert -4 <= phase <= 4, row["id"]


def test_personal_files_are_gitignored() -> None:
    lines = (REPO / ".gitignore").read_text(encoding="utf-8").splitlines()
    assert "*.personal.*" in lines
