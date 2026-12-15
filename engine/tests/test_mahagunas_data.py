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
    found = _classical(data)
    assert len(found) >= 3 + 3 + 16 + 1  # the guṇas, their qualities, the types, sattvāvajaya
    for node in found:
        source = node.get("source")
        assert isinstance(source, dict), node
        assert source["text"].strip() and source["verse"].strip(), node
        assert source["checked_against"].strip(), node


def test_each_guna_has_qualities_and_signs(data: dict[str, Any]) -> None:
    for guna in data["gunas"]:
        assert guna["qualities"] and guna["signs"], guna["id"]
        for item in guna["qualities"] + guna["signs"]:
            assert item["mapping"] in ("classical", "ours")
            assert item["source"]["checked_against"].strip()


def test_rajas_and_tamas_cite_caraka_and_ashtanga_hridaya(data: dict[str, Any]) -> None:
    for guna in data["gunas"]:
        if guna["role"] == "dosha_of_mind":
            verses = {s["verse"] for s in guna["role_sources"]}
            assert verses == {"Ca. Sū. 1.57", "A.H. Sū. 1.21"}, guna["id"]


def test_types_have_names_and_their_own_sources(data: dict[str, Any]) -> None:
    types = data["constitution_types"]["types"]
    assert len({t["name"] for t in types}) == 16
    assert all(t["source"]["verse"].startswith("Ca. Śā. 4.") for t in types)


def test_unchecked_actions_are_not_classical(data: dict[str, Any]) -> None:
    actions = {a["id"]: a for a in data["guna_actions"]}
    assert actions["sattvavajaya"]["mapping"] == "classical"
    opposite = actions["opposite_emotions"]
    assert opposite["mapping"] == "ours" and opposite["source"] is None


def test_app_links_are_ours(data: dict[str, Any]) -> None:
    assert data["app_signs"]
    assert all(sign["mapping"] == "ours" for sign in data["app_signs"])
    assert data["thresholds"]["mapping"] == "ours"
    assert data["forecast_shift"]["mapping"] == "ours"
