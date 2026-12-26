"""The kṣaya data file: doṣa functions and the rule of decrease (ADR-013 §1, #380)."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / "data" / "classical" / "kshaya.json"
SCHEMA = ROOT / "data" / "schemas" / "kshaya.schema.json"
PACKAGED = ROOT / "engine" / "src" / "guna_engine" / "data" / "kshaya.json"


@pytest.fixture(scope="module")
def data() -> dict[str, Any]:
    return json.loads(DATA.read_text(encoding="utf-8"))


def test_packaged_copy_is_identical() -> None:
    assert DATA.read_bytes() == PACKAGED.read_bytes()


def test_validates_against_schema(data: dict[str, Any]) -> None:
    jsonschema = pytest.importorskip("jsonschema")
    jsonschema.validate(data, json.loads(SCHEMA.read_text(encoding="utf-8")))


def test_functions_cite_their_verse(data: dict[str, Any]) -> None:
    verses = {"vata": "Ca. Sū. 18.49", "pitta": "Ca. Sū. 18.50", "kapha": "Ca. Sū. 18.51"}
    for dosha, verse in verses.items():
        functions = data["functions"][dosha]
        assert functions
        assert {f["source"]["verse"] for f in functions} == {verse}
        assert all(f["source"]["checked_against"].strip() for f in functions)


def test_rule_is_18_52(data: dict[str, Any]) -> None:
    assert data["rule"]["source"]["verse"] == "Ca. Sū. 18.52"


def test_every_piece_reads_a_known_function_and_is_ours(data: dict[str, Any]) -> None:
    ids = {dosha: {f["id"] for f in fs} for dosha, fs in data["functions"].items()}
    for piece in data["app_pieces"]:
        assert piece["mapping"] == "ours"
        via = piece.get("via")
        # Its own doṣa's function, or the opposing doṣa's function rising (Ca. Sū. 18.52).
        owner = via["dosha"] if via else piece["dosha"]
        assert piece["reads"] in ids[owner], piece
        if via:
            assert via["how"] == "opposing_rise" and via["dosha"] != piece["dosha"], piece
