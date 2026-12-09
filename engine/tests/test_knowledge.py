"""Tests for knowledge.py: data-file versions and hashes (ADR-006 section 8, ADR-003)."""

from __future__ import annotations

import hashlib
import re
from datetime import UTC, datetime
from importlib import resources

import pytest

from guna_engine.knowledge import DataFileVersion, changed_files, data_file_versions, version_of
from guna_engine.store.analysis import KnowledgeVersion


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        (b'{"version": 3}', 3),
        (b'{"source": "x"}', 0),
        (b'{"version": "2"}', 0),
        (b'{"version": true}', 0),
        (b"[1, 2]", 0),
        (b"not json", 0),
        (b'{"version": 2.0}', 0),
        (b"\xff\xfe", 0),
    ],
)
def test_version_of(raw: bytes, expected: int) -> None:
    assert version_of(raw) == expected


def test_lists_exactly_the_json_files_sorted_without_duplicates() -> None:
    package = resources.files("guna_engine.data")
    names = sorted(
        entry.name
        for entry in package.iterdir()
        if entry.name.endswith(".json") and entry.is_file()
    )
    listed = [item.file for item in data_file_versions()]
    assert listed == names
    assert listed == sorted(listed)
    assert len(listed) == len(set(listed))


def test_known_versions() -> None:
    by_name = {item.file: item for item in data_file_versions()}
    assert by_name["measures.json"].version == 1
    assert by_name["personal_pack.schema.json"].version == 0


def test_hashes_match_file_bytes_and_are_stable() -> None:
    first = data_file_versions()
    second = data_file_versions()
    assert first == second
    package = resources.files("guna_engine.data")
    for item in first:
        assert isinstance(item, DataFileVersion)
        assert re.fullmatch(r"[0-9a-f]{64}", item.sha256)
        raw = package.joinpath(item.file).read_bytes()
        assert item.sha256 == hashlib.sha256(raw).hexdigest()


def _stored(file: str, sha256: str, version: int = 1) -> KnowledgeVersion:
    return KnowledgeVersion(
        file=file, version=version, sha256=sha256, first_seen_at=datetime(2026, 1, 1, tzinfo=UTC)
    )


def _current(file: str, sha256: str, version: int = 1) -> DataFileVersion:
    return DataFileVersion(file=file, version=version, sha256=sha256)


@pytest.mark.parametrize(
    ("stored", "current", "expected"),
    [
        ([], [_current("a.json", "h1")], []),
        ([_stored("a.json", "h1")], [_current("a.json", "h1")], []),
        ([_stored("a.json", "h1")], [_current("a.json", "h2")], ["a.json"]),
        (
            [_stored("a.json", "h1")],
            [_current("a.json", "h1"), _current("b.json", "h3")],
            ["b.json"],
        ),
        (
            [_stored("a.json", "h1"), _stored("a.json", "h2")],
            [_current("a.json", "h1")],
            [],
        ),
        ([_stored("a.json", "h1", 1)], [_current("a.json", "h1", 2)], []),
        (
            [_stored("a.json", "h1"), _stored("z.json", "h9")],
            [_current("c.json", "h4"), _current("b.json", "h5")],
            ["b.json", "c.json"],
        ),
    ],
)
def test_changed_files(
    stored: list[KnowledgeVersion], current: list[DataFileVersion], expected: list[str]
) -> None:
    assert changed_files(stored, current) == expected


def test_changed_files_has_no_duplicates() -> None:
    current = [_current("b.json", "h1"), _current("b.json", "h2")]
    assert changed_files([_stored("a.json", "h0")], current) == ["b.json"]
