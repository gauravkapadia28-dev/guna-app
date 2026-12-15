"""The agni data file: signs, weights and thresholds (ADR-011 §1–3, §5, #366)."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / "data" / "classical" / "agni.json"
SCHEMA = ROOT / "data" / "schemas" / "agni.schema.json"
PACKAGED = ROOT / "engine" / "src" / "guna_engine" / "data" / "agni.json"

STATE_IDS = {"sama", "tikshna", "manda", "vishama"}


@pytest.fixture(scope="module")
def data() -> dict[str, Any]:
    return json.loads(DATA.read_text(encoding="utf-8"))


def _mappings(node: Any) -> list[Any]:
    found: list[Any] = []
    if isinstance(node, dict):
        if "mapping" in node:
            found.append(node["mapping"])
        for value in node.values():
            found += _mappings(value)
    elif isinstance(node, list):
        for value in node:
            found += _mappings(value)
    return found


def test_packaged_copy_is_identical() -> None:
    assert DATA.read_bytes() == PACKAGED.read_bytes()


def test_validates_against_schema(data: dict[str, Any]) -> None:
    jsonschema = pytest.importorskip("jsonschema")
    jsonschema.validate(data, json.loads(SCHEMA.read_text(encoding="utf-8")))


def test_states_are_exactly_the_four(data: dict[str, Any]) -> None:
    assert len(data["states"]) == 4
    assert {state["id"] for state in data["states"]} == STATE_IDS


def test_state_dosha_mapping(data: dict[str, Any]) -> None:
    doshas = {state["id"]: state["dosha"] for state in data["states"]}
    assert doshas == {
        "sama": None,
        "tikshna": "pitta",
        "manda": "kapha",
        "vishama": "vata",
    }


def test_sign_states_are_known(data: dict[str, Any]) -> None:
    for sign in data["signs"]:
        assert sign["states"], sign["id"]
        assert set(sign["states"]) <= STATE_IDS, sign["id"]


def test_weights_are_positive(data: dict[str, Any]) -> None:
    for sign in data["signs"]:
        assert sign["weight"] > 0, sign["id"]


def test_thresholds_are_in_range(data: dict[str, Any]) -> None:
    thresholds = data["thresholds"]
    assert isinstance(thresholds["min_known_signs"], int)
    assert thresholds["min_known_signs"] >= 1
    for key in ("label_min_score", "label_margin", "sama_below", "baseline_weight"):
        assert 0 <= thresholds[key] <= 1, key


def test_every_mapping_is_classical_or_ours(data: dict[str, Any]) -> None:
    mappings = _mappings(data)
    assert mappings
    assert set(mappings) <= {"classical", "ours"}


def test_forecast_shift_covers_every_state(data: dict[str, Any]) -> None:
    shift = data["forecast_shift"]
    for key in ("meal_after.heavy.next_day", "bowel.next_day"):
        assert set(shift[key]) == STATE_IDS, key
