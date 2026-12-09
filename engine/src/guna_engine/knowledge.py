"""Versions and hashes of the reference data files the engine ships.

A changed rule file can trigger re-scoring (ADR-006 section 8). This module only
computes the versions; storing them and marking results stale happen elsewhere.
A data file with no usable top-level ``version`` is recorded as version 0
(ADR-003): it is never skipped.

Standard library only (ADR-001).
"""

from __future__ import annotations

import hashlib
import json
from collections.abc import Sequence
from dataclasses import dataclass
from importlib import resources
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from guna_engine.store.analysis import KnowledgeVersion


@dataclass(frozen=True)
class DataFileVersion:
    """One packaged data file: its name, its ``version`` and the SHA-256 of its bytes."""

    file: str
    version: int
    sha256: str


def version_of(raw: bytes) -> int:
    """Return the top-level integer ``version`` of a JSON document, or 0.

    Booleans are not versions. Any other case (no ``version``, a string or float
    version, a top-level list, invalid JSON or invalid UTF-8) returns 0. Never raises.
    """
    try:
        document = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        return 0
    if not isinstance(document, dict):
        return 0
    version = document.get("version")
    if isinstance(version, int) and not isinstance(version, bool):
        return version
    return 0


def data_file_versions() -> list[DataFileVersion]:
    """Return every ``.json`` file directly under ``guna_engine.data``, sorted by name."""
    package = resources.files("guna_engine.data")
    entries = sorted(
        (entry for entry in package.iterdir() if entry.name.endswith(".json") and entry.is_file()),
        key=lambda entry: entry.name,
    )
    result: list[DataFileVersion] = []
    for entry in entries:
        raw = entry.read_bytes()
        result.append(
            DataFileVersion(
                file=entry.name,
                version=version_of(raw),
                sha256=hashlib.sha256(raw).hexdigest(),
            )
        )
    return result


def changed_files(
    stored: Sequence[KnowledgeVersion], current: Sequence[DataFileVersion]
) -> list[str]:
    """Return the names of data files whose content is new since the engine last recorded it.

    A file counts as changed when its ``(file, sha256)`` pair is not among ``stored``,
    which is the rule ``Store.put_knowledge_version`` uses, so the two always agree.
    Only the hash decides: a new ``version`` with the same hash is not a change.
    Files in ``stored`` but absent from ``current`` are ignored. With no stored rows,
    nothing is marked stale: the first start records every file (ADR-006 section 8; #174).
    Pure: no I/O and no store access. Result is sorted and without duplicates.
    """
    if not stored:
        return []
    known = {(row.file, row.sha256) for row in stored}
    return sorted({item.file for item in current if (item.file, item.sha256) not in known})
