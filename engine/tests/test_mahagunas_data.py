"""The guṇas of the mind data file (ADR-012 §1, #372)."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / "data" / "classical" / "mahagunas.json"
SCHEMA = ROOT / "data" / "schemas" / "mahagunas.schema.json"
PACKAGED = ROOT / "engine" / "src" / "guna_engine" / "data" / "mahagunas.json"


@pytest.fixture(scope="module")
def data() -> dict[str, Any]:
    return json.loads(DATA.read_text(encoding="utf-8"))


def _classical(node: Any) -> list[dict[str, Any]]:
    found = []
    if isinstance(node, dict):
        if node.get("mapping") == "classical":
            found.append(node)
        for value in node.values():
            found += _classical(value)
    elif isinstance(node, list):
        for value in node:
            found += _classical(value)
    return found


def test_packaged_copy_is_identical() -> None:
    assert DATA.read_bytes() == PACKAGED.read_bytes()


def test_validates_against_schema(data: dict[str, Any]) -> None:
    jsonschema = pytest.importorskip("jsonschema")
    jsonschema.validate(data, json.loads(SCHEMA.read_text(encoding="utf-8")))


def test_three_gunas_with_rajas_and_tamas_as_doshas_of_the_mind(data: dict[str, Any]) -> None:
    roles = {g["id"]: g["role"] for g in data["gunas"]}
    assert roles == {"sattva": "balanced", "rajas": "dosha_of_mind", "tamas": "dosha_of_mind"}


def test_sixteen_types_seven_six_three(data: dict[str, Any]) -> None:
    kinds = [t["guna"] for t in data["constitution_types"]["types"]]
    assert (kinds.count("sattva"), kinds.count("rajas"), kinds.count("tamas")) == (7, 6, 3)


def test_every_classical_claim_has_a_checked_source(data: dict[str, Any]) -> None:
    for node in _classical(data):
        source = node.get("source")
        verse = source["verse"] if isinstance(source, dict) else node.get("verse")
        assert verse, node
        if isinstance(source, dict):
            assert source["checked_against"].strip(), node


def test_app_links_are_ours(data: dict[str, Any]) -> None:
    assert data["app_signs"]
    assert all(sign["mapping"] == "ours" for sign in data["app_signs"])
    assert data["thresholds"]["mapping"] == "ours"
    assert data["forecast_shift"]["mapping"] == "ours"
