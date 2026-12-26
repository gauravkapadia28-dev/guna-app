"""Checks the classical reference tables in data/classical/ (build issue #6).

Plain Python, standard library only. Each table is loaded from the repo's data/
folder and checked for its required keys, types, unique ids and cross-references.
"""

import json
from pathlib import Path
from typing import Any

import pytest

REPO_ROOT = Path(__file__).resolve().parents[2]
DATA = REPO_ROOT / "data"
CLASSICAL = DATA / "classical"
SCHEMAS = DATA / "schemas"

DOSHAS = {"vata", "pitta", "kapha"}
TASTE_IDS = {"sweet", "sour", "salty", "pungent", "bitter", "astringent"}


def load(path: Path) -> dict[str, Any]:
    with path.open(encoding="utf-8") as handle:
        data: dict[str, Any] = json.load(handle)
    return data


@pytest.fixture(scope="module")
def tastes() -> dict[str, Any]:
    return load(CLASSICAL / "tastes.json")


@pytest.fixture(scope="module")
def qualities() -> dict[str, Any]:
    return load(CLASSICAL / "qualities.json")


@pytest.fixture(scope="module")
def dosha_qualities() -> dict[str, Any]:
    return load(CLASSICAL / "dosha_qualities.json")


def test_all_files_load_and_are_version_1() -> None:
    names = [
        CLASSICAL / "tastes.json",
        CLASSICAL / "qualities.json",
        CLASSICAL / "dosha_qualities.json",
        SCHEMAS / "tastes.schema.json",
        SCHEMAS / "qualities.schema.json",
        SCHEMAS / "dosha_qualities.schema.json",
    ]
    for path in names:
        data = load(path)
        assert isinstance(data, dict), path.name
        if path.parent == CLASSICAL:
            assert data["version"] == 1, path.name


def test_tastes_have_required_keys_and_unique_ids(tastes: dict[str, Any]) -> None:
    rows = tastes["tastes"]
    ids = [row["id"] for row in rows]
    assert len(ids) == len(set(ids)) == 6
    assert set(ids) == TASTE_IDS
    for row in rows:
        for key in ("english", "sanskrit", "lowers", "raises", "notes", "source"):
            assert key in row, (row["id"], key)
        assert isinstance(row["lowers"], list)
        assert set(row["lowers"]) <= DOSHAS
        assert set(row["raises"]) <= DOSHAS
        assert row["source"].strip(), row["id"]


def test_qualities_have_ten_unique_axes(qualities: dict[str, Any]) -> None:
    axes = qualities["axes"]
    ids = [axis["id"] for axis in axes]
    assert len(axes) == len(set(ids)) == 10
    for axis in axes:
        for pole in ("pole_a", "pole_b"):
            for key in ("sanskrit", "ascii", "english"):
                assert axis[pole][key].strip(), (axis["id"], pole, key)
        assert axis["source"].strip(), axis["id"]


def test_dosha_qualities_cover_three_doshas_with_sources(
    dosha_qualities: dict[str, Any],
) -> None:
    doshas = dosha_qualities["doshas"]
    assert {dosha["id"] for dosha in doshas} == DOSHAS
    for dosha in doshas:
        assert dosha["source"].strip(), dosha["id"]
        assert dosha["qualities"], dosha["id"]


def test_dosha_axes_exist_in_qualities(
    dosha_qualities: dict[str, Any], qualities: dict[str, Any]
) -> None:
    axis_ids = {axis["id"] for axis in qualities["axes"]}
    for dosha in dosha_qualities["doshas"]:
        for quality in dosha["qualities"]:
            if quality["axis"] is not None:
                assert quality["axis"] in axis_ids, (dosha["id"], quality["sanskrit"])
                assert quality["pole"] in ("pole_a", "pole_b"), quality["sanskrit"]


def test_dosha_tastes_exist_in_tastes_table(
    dosha_qualities: dict[str, Any], tastes: dict[str, Any]
) -> None:
    taste_ids = {row["id"] for row in tastes["tastes"]}
    for dosha in dosha_qualities["doshas"]:
        for quality in dosha["qualities"]:
            if quality["taste"] is not None:
                assert quality["taste"] in taste_ids, quality["sanskrit"]
                assert quality["axis"] is None, quality["sanskrit"]


def test_tastes_agree_with_the_engine_taste_rules(tastes: dict[str, Any]) -> None:
    """tastes.json must say what the engine's taste_dosha rules say (Ca. Vi. 1.6)."""
    rules = load(CLASSICAL / "rules_dosha_mapping.json")["rules"]
    pushes = {
        r["value"]: {(p["dosha"], p["direction"]) for p in r["pushes"]}
        for r in rules
        if r["kind"] == "taste_dosha"
    }
    for row in tastes["tastes"]:
        stated = {(d, "lowers") for d in row["lowers"]} | {(d, "raises") for d in row["raises"]}
        assert stated == pushes[row["id"]], row["id"]
