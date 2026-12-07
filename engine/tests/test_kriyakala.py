"""Checks for the kriyākāla reference data (Suśruta, Sūtrasthāna 21)."""

import json
from pathlib import Path
from typing import Any

DATA_DIR = Path(__file__).resolve().parents[2] / "data"
KRIYAKALA = DATA_DIR / "classical" / "kriyakala.json"
SCHEMA = DATA_DIR / "schemas" / "kriyakala.schema.json"

STAGE_IDS = [
    "sanchaya",
    "prakopa",
    "prasara",
    "sthana_samshraya",
    "vyakti",
    "bheda",
]
SIGN_IDS = [
    "stiff_full_abdomen",
    "yellowish_tinge",
    "low_warmth",
    "heavy_limbs",
    "lassitude",
    "aversion_to_causes",
]
STAGE_KEYS = {"order", "id", "sanskrit", "english", "source", "mapping"}
SIGN_KEYS = {"id", "sanskrit", "english", "dosha", "dosha_mapping", "source"}


def _load(path: Path) -> Any:
    with path.open(encoding="utf-8") as handle:
        return json.load(handle)


def _data() -> dict[str, Any]:
    result: dict[str, Any] = _load(KRIYAKALA)
    return result


def test_both_files_load_as_objects() -> None:
    assert isinstance(_load(KRIYAKALA), dict)
    assert isinstance(_load(SCHEMA), dict)


def test_data_version_is_1() -> None:
    assert _data()["version"] == 1


def test_there_are_six_stages_in_order() -> None:
    stages = _data()["stages"]
    assert len(stages) == 6
    assert [stage["order"] for stage in stages] == [1, 2, 3, 4, 5, 6]
    assert [stage["id"] for stage in stages] == STAGE_IDS


def test_there_are_six_unique_signs() -> None:
    signs = _data()["sanchaya_signs"]
    ids = [sign["id"] for sign in signs]
    assert len(signs) == 6
    assert len(ids) == len(set(ids))
    assert ids == SIGN_IDS


def test_dosha_and_mapping_values_are_allowed() -> None:
    for sign in _data()["sanchaya_signs"]:
        assert sign["dosha"] in {"vata", "pitta", "kapha", None}
        assert sign["dosha_mapping"] in {"classical", "ours"}


def test_every_stage_is_classical() -> None:
    for stage in _data()["stages"]:
        assert stage["mapping"] == "classical"


def test_sources_name_susruta() -> None:
    for stage in _data()["stages"]:
        assert stage["source"]
        assert stage["source"].startswith("Suśruta")
    for sign in _data()["sanchaya_signs"]:
        assert sign["source"]
        assert sign["source"].startswith("Suśruta")


def test_objects_have_exactly_the_listed_keys() -> None:
    for stage in _data()["stages"]:
        assert set(stage) == STAGE_KEYS
    for sign in _data()["sanchaya_signs"]:
        assert set(sign) == SIGN_KEYS


def test_schema_requires_the_top_level_keys() -> None:
    schema = _load(SCHEMA)
    assert schema["required"] == ["version", "source", "stages", "sanchaya_signs"]
