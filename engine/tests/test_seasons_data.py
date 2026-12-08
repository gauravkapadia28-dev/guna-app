"""Checks the season calendar data file (ADR-007 section 1).

Plain Python, standard library only. The data file is checked for its shape,
its season order, its default start dates, its month names and its sandhi
source, and the packaged copy must match it byte for byte.
"""

import json
from datetime import date
from itertools import pairwise
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
DATA_FILE = REPO_ROOT / "data" / "classical" / "seasons.json"
SCHEMA_FILE = REPO_ROOT / "data" / "schemas" / "seasons.schema.json"
PACKAGED_FILE = REPO_ROOT / "engine" / "src" / "guna_engine" / "data" / "seasons.json"

SEASON_ORDER = ["shishira", "vasanta", "grishma", "varsha", "sharad", "hemanta"]


def load(path: Path) -> dict[str, Any]:
    with path.open(encoding="utf-8") as handle:
        data: dict[str, Any] = json.load(handle)
    return data


def test_file_loads_with_version_one_and_source() -> None:
    data = load(DATA_FILE)
    assert data["version"] == 1
    assert "Sūtrasthāna 6.4" in data["source"]


def test_season_ids_in_order() -> None:
    data = load(DATA_FILE)
    assert [season["id"] for season in data["seasons"]] == SEASON_ORDER


def test_halves_assigned_and_declared() -> None:
    data = load(DATA_FILE)
    seasons = data["seasons"]
    assert all(season["half"] == "adana" for season in seasons[:3])
    assert all(season["half"] == "visarga" for season in seasons[3:])
    half_ids = {half["id"] for half in data["halves"]}
    assert {"adana", "visarga"} <= half_ids


def test_default_starts_parse_and_increase() -> None:
    data = load(DATA_FILE)
    dates = []
    for season in data["seasons"]:
        month, day = season["default_start"].split("-")
        dates.append(date(2027, int(month), int(day)))
    assert all(later > earlier for earlier, later in pairwise(dates))


def test_months_are_two_non_empty_and_all_distinct() -> None:
    data = load(DATA_FILE)
    all_months: list[str] = []
    for season in data["seasons"]:
        months = season["months"]
        assert len(months) == 2
        assert all(isinstance(name, str) and name for name in months)
        all_months.extend(months)
    assert len(set(all_months)) == 12


def test_sandhi_days_and_verse() -> None:
    data = load(DATA_FILE)
    assert data["sandhi_days"] == 7
    assert data["sandhi_source"]["verse"] == "3.58"
    assert "3.58" in data["sandhi_source"]["checked_against"]


def test_default_start_mapping_is_ours() -> None:
    assert load(DATA_FILE)["default_start_mapping"] == "ours"


def test_packaged_copy_is_byte_identical() -> None:
    assert PACKAGED_FILE.read_bytes() == DATA_FILE.read_bytes()


def test_schema_required_matches_top_level_keys() -> None:
    schema = load(SCHEMA_FILE)
    data = load(DATA_FILE)
    assert schema["type"] == "object"
    assert set(schema["required"]) == set(data.keys())
