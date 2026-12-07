"""Checks the two kinds of Vāta low reference data (build issue #87).

Caraka, Cikitsāsthāna 28.59: Vāta provoked by depletion or by obstruction.
Plain Python, standard library plus pytest. Files are loaded by path from data/.
"""

import json
from pathlib import Path
from typing import Any

import pytest

REPO_ROOT = Path(__file__).resolve().parents[2]
DATA = REPO_ROOT / "data"
TWO_LOWS = DATA / "classical" / "two_lows.json"
SCHEMA = DATA / "schemas" / "two_lows.schema.json"

LOW_KEYS = {
    "id",
    "sanskrit",
    "english",
    "classical_treatment",
    "signs",
    "correction_class",
    "misread_cost",
}
FORBIDDEN = ("fast", "skip", "medic")


def _load(path: Path) -> Any:
    with path.open(encoding="utf-8") as handle:
        return json.load(handle)


def _strings(node: Any) -> list[str]:
    """Collect every string in a JSON value, recursively."""
    if isinstance(node, str):
        return [node]
    if isinstance(node, list):
        return [s for item in node for s in _strings(item)]
    if isinstance(node, dict):
        return [s for value in node.values() for s in _strings(value)]
    return []


@pytest.fixture(scope="module")
def data() -> dict[str, Any]:
    loaded: dict[str, Any] = _load(TWO_LOWS)
    return loaded


def test_both_files_load_and_version_is_one(data: dict[str, Any]) -> None:
    assert _load(SCHEMA)["title"]
    assert data["version"] == 1
    assert [low["id"] for low in data["lows"]] == ["dhatu_kshaya", "avarana"]


def test_sign_ids_are_unique_and_match_the_tables(data: dict[str, Any]) -> None:
    expected = {
        "dhatu_kshaya": [
            "fear",
            "weakness",
            "brooding",
            "dryness",
            "dejection",
            "tired_but_wired",
        ],
        "avarana": ["heaviness", "fog", "oversleeping", "slow_start"],
    }
    for low in data["lows"]:
        ids = [sign["id"] for sign in low["signs"]]
        assert len(ids) == len(set(ids))
        assert ids == expected[low["id"]]


def test_mapping_values_are_allowed(data: dict[str, Any]) -> None:
    for low in data["lows"]:
        assert low["classical_treatment"]["mapping"] == "classical"
        assert low["correction_class"]["mapping"] == "ours"
        for sign in low["signs"]:
            assert sign["mapping"] in {"classical", "ours"}


def test_classical_signs_cite_a_source(data: dict[str, Any]) -> None:
    for low in data["lows"]:
        for sign in low["signs"]:
            if sign["mapping"] == "classical":
                assert sign["source"] is not None


def test_no_fasting_skipping_or_medicine_wording(data: dict[str, Any]) -> None:
    # Hard rule 5 (G3): nothing in this file may suggest fasting, skipped
    # meals or medicine changes.
    for text in _strings(data):
        lowered = text.lower()
        for word in FORBIDDEN:
            assert word not in lowered, text


def test_each_low_has_exactly_the_listed_keys(data: dict[str, Any]) -> None:
    for low in data["lows"]:
        assert set(low.keys()) == LOW_KEYS
