"""Data contract for the whole reference set (CLAUDE.md: each data file names its source and has a schema).

Covers every reference data file at once, so a new file cannot ship without a schema and
the engine's packaged copies cannot drift from the originals under ``data/``.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest

REPO = Path(__file__).resolve().parents[2]
DATA_DIR = REPO / "data"
SCHEMA_DIR = DATA_DIR / "schemas"
PACKAGED_DIR = REPO / "engine" / "src" / "guna_engine" / "data"

#: Data files whose schema name does not follow ``X.json`` -> ``X.schema.json``.
SCHEMA_EXCEPTIONS: dict[str, str] = {
    "items_ca_su_27.json": "item_profile.schema.json",
    "rules_dosha_mapping.json": "rule.schema.json",
    "rules_incompatibility.json": "rule.schema.json",
}


def _reference_files() -> list[Path]:
    """Every reference data file: JSON directly in classical/, modern/, kinds/, plus measures.json."""
    files: list[Path] = []
    for folder in ("classical", "modern", "kinds"):
        files.extend(sorted((DATA_DIR / folder).glob("*.json")))
    files.append(DATA_DIR / "measures.json")
    return files


def _schema_schemas() -> list[Path]:
    return sorted(SCHEMA_DIR.glob("*.schema.json"))


def _packaged_copies() -> list[Path]:
    return sorted(PACKAGED_DIR.glob("*.json"))


def _schema_for(data_file: Path) -> Path:
    name = SCHEMA_EXCEPTIONS.get(data_file.name, data_file.stem + ".schema.json")
    return SCHEMA_DIR / name


def _load(path: Path) -> Any:
    with path.open(encoding="utf-8") as handle:
        return json.load(handle)


REFERENCE_FILES = _reference_files()
SCHEMA_FILES = _schema_schemas()
PACKAGED_FILES = _packaged_copies()


def test_there_are_at_least_ten_reference_files() -> None:
    assert len(REFERENCE_FILES) >= 10


@pytest.mark.parametrize("data_file", REFERENCE_FILES, ids=lambda p: p.name)
def test_reference_file_is_object_with_source(data_file: Path) -> None:
    content = _load(data_file)
    assert isinstance(content, dict), f"{data_file.name} is not a JSON object"
    source = content.get("source")
    if isinstance(source, str):
        assert source.strip(), f"{data_file.name} has an empty source string"
    else:
        assert isinstance(source, dict) and source, f"{data_file.name} has no usable source"


@pytest.mark.parametrize("data_file", REFERENCE_FILES, ids=lambda p: p.name)
def test_reference_file_has_schema(data_file: Path) -> None:
    schema = _schema_for(data_file)
    assert schema.is_file(), f"{data_file.name} needs schema {schema.name}"


@pytest.mark.parametrize("schema_file", SCHEMA_FILES, ids=lambda p: p.name)
def test_schema_is_object_with_title_and_dollar_schema(schema_file: Path) -> None:
    content = _load(schema_file)
    assert isinstance(content, dict), f"{schema_file.name} is not a JSON object"
    title = content.get("title")
    assert isinstance(title, str) and title.strip(), f"{schema_file.name} has no title"
    assert "$schema" in content, f"{schema_file.name} has no $schema key"


@pytest.mark.parametrize("packaged", PACKAGED_FILES, ids=lambda p: p.name)
def test_packaged_copy_matches_one_original(packaged: Path) -> None:
    matches = [path for path in DATA_DIR.rglob(packaged.name) if path.is_file()]
    assert len(matches) == 1, (
        f"{packaged.name} must exist exactly once under data/, found {len(matches)}"
    )
    assert matches[0].read_bytes() == packaged.read_bytes(), (
        f"{packaged.name} differs from {matches[0]}"
    )


def test_schema_exceptions_name_existing_classical_files() -> None:
    for name in SCHEMA_EXCEPTIONS:
        assert (DATA_DIR / "classical" / name).is_file(), (
            f"exception {name} is not in data/classical/"
        )
