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
from datetime import datetime, timedelta
from importlib import resources
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from guna_engine.store import Store
    from guna_engine.store.analysis import KnowledgeVersion

#: Rows first seen within this long of the very first row belong to the first recording.
FIRST_BATCH = timedelta(minutes=1)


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


def record_versions(store: Store) -> list[str]:
    """Record every shipped data file's content; return the names that changed.

    Called where the bridge opens the store. The first call on a store records every
    file and returns ``[]``: nothing is marked stale (ADR-006 section 8; #174). Later
    calls record only new content (``put_knowledge_version`` ignores a known pair), so
    an unchanged restart writes nothing. Entries, forecasts and offered sets are never
    touched here (hard rule 4).
    """
    current = data_file_versions()
    changed = changed_files(store.knowledge_versions(), current)
    with store.transaction():
        for item in current:
            store.put_knowledge_version(item.file, item.version, item.sha256)
    return changed


def changed_since(rows: Sequence[KnowledgeVersion], moment: datetime) -> bool:
    """Whether reference data changed after ``moment`` (a run's start).

    ``rows`` are the stored knowledge versions. Rows from the first recording
    (within :data:`FIRST_BATCH` of the earliest row) are not changes. Pure.
    """
    if not rows:
        return False
    first = min(row.first_seen_at for row in rows)
    return any(
        row.first_seen_at > moment and row.first_seen_at - first > FIRST_BATCH for row in rows
    )
