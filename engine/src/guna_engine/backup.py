"""Local backups of the whole database (issue #35; hard rules 1 and 4 in CLAUDE.md).

A snapshot is a copy of the SQLite file made with the online-backup API. The app
encrypts it before it reaches the folder he picked; nothing here encrypts or
sends anything. A restore replaces the database with a snapshot, migrated forward.
No stored entry is changed by either.

**Derived tables** hold what the engine computed and can compute again. Each has
``engine_version TEXT NOT NULL`` (the engine that produced the row) and
``stale INTEGER NOT NULL DEFAULT 0`` (1: recompute). A restore marks the rows of
other engine versions stale and leaves the rest to be reused. Records that are
frozen (what was offered at a moment, hard rule 4) must not have a ``stale``
column, so they are never touched. Since schema v5, ``forecast_scores`` is the derived table.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import os
import sqlite3
import uuid
from collections.abc import Iterator
from contextlib import contextmanager
from typing import Any

from . import __version__
from .store import Store
from .store.schema import (
    LEGACY_RECEIPT_SECTION,
    LOCAL_ONLY_TABLES,
    SCHEMA_VERSION,
    SchemaTooNewError,
    migrate,
)
from .store.time_shape import read_date_only

_SIDE_FILES = ("", "-wal", "-shm", "-journal")


@contextmanager
def _connect(path: str) -> Iterator[sqlite3.Connection]:
    conn = sqlite3.connect(path, isolation_level=None)
    try:
        yield conn
    finally:
        conn.close()


def _same_file(one: str, other: str) -> bool:
    return os.path.realpath(one) == os.path.realpath(other)


def _remove(path: str) -> None:
    for suffix in _SIDE_FILES:
        if os.path.exists(path + suffix):
            os.remove(path + suffix)


def _clear_local_only(conn: sqlite3.Connection) -> None:
    """Remove rows of local-only tables on a *copy* (never called on the live DB).

    Drops and restores any append-only DELETE trigger on those tables on the copy, resets
    their ``sqlite_sequence`` entry, removes legacy intake receipts stored in
    ``profile_items``, and runs ``VACUUM`` so removed receipt bytes do not linger in
    freelist pages (C5-2).
    """
    existing = {r[0] for r in conn.execute("SELECT name FROM sqlite_master WHERE type = 'table'")}
    tables = sorted(name for name in existing if name in LOCAL_ONLY_TABLES)
    removed = False
    for name in tables:
        quoted = _quote(name)
        count = conn.execute(f"SELECT COUNT(*) FROM {quoted}").fetchone()[0]
        if count == 0:
            continue
        removed = True
        triggers = conn.execute(
            "SELECT name, sql FROM sqlite_master WHERE type = 'trigger' AND tbl_name = ?",
            (name,),
        ).fetchall()
        for trig_name, _ in triggers:
            conn.execute(f"DROP TRIGGER {_quote(trig_name)}")
        conn.execute(f"DELETE FROM {quoted}")
        has_seq = conn.execute(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sqlite_sequence'"
        ).fetchone()
        if has_seq is not None:
            conn.execute("DELETE FROM sqlite_sequence WHERE name = ?", (name,))
        for _, trig_sql in triggers:
            if trig_sql:
                conn.execute(trig_sql)
    if "profile_items" in existing:
        legacy = conn.execute(
            "SELECT COUNT(*) FROM profile_items WHERE section = ?", (LEGACY_RECEIPT_SECTION,)
        ).fetchone()[0]
        if legacy:
            removed = True
            triggers = conn.execute(
                "SELECT name, sql FROM sqlite_master WHERE type = 'trigger'"
                " AND tbl_name = 'profile_items'"
            ).fetchall()
            for trig_name, _ in triggers:
                conn.execute(f"DROP TRIGGER {_quote(trig_name)}")
            conn.execute("DELETE FROM profile_items WHERE section = ?", (LEGACY_RECEIPT_SECTION,))
            for _, trig_sql in triggers:
                if trig_sql:
                    conn.execute(trig_sql)
    if removed:
        conn.execute("VACUUM")


def _copy(source: sqlite3.Connection, path: str, *, sanitize: bool = False) -> None:
    """Write ``source`` to a new single-file database at ``path``.

    When ``sanitize`` is set, device-local operational tables (``intake_actions``,
    ``local_state``) are emptied and vacuumed on the new file; ``source`` is never altered.
    """
    _remove(path)
    try:
        with _connect(path) as target:
            source.backup(target)
            target.execute("PRAGMA journal_mode = DELETE")
            if sanitize:
                _clear_local_only(target)
    except BaseException:
        _remove(path)
        raise


def _check_source_version(conn: sqlite3.Connection) -> None:
    """Refuse a source database written by a newer engine before touching the destination."""
    version = conn.execute("PRAGMA user_version").fetchone()[0]
    if version > SCHEMA_VERSION:
        raise SchemaTooNewError(
            f"the database has schema {version}, newer than this engine ({SCHEMA_VERSION}); "
            "update the app first"
        )


def snapshot(path: str, store: Store | None = None, source: str | None = None) -> dict[str, Any]:
    """Write a consistent copy of a database to ``path``, replacing any file there.

    Give the open ``store``, or ``source``, the path of a database that is not open.
    ``source`` is copied as it is, without migrating it, so a copy can be taken
    before an update changes the schema. A source newer than ``SCHEMA_VERSION`` is
    refused with ``SchemaTooNewError`` before ``path`` is created or replaced.
    """
    if (store is None) == (source is None):
        raise ValueError("give either the open store or a source path")
    live = source if store is None else store.path
    if _same_file(path, live):
        raise ValueError("a snapshot cannot replace the database it copies")
    if store is not None:
        _check_source_version(store.connection)
        _copy(store.connection, path, sanitize=True)
    else:
        if not os.path.isfile(source):
            raise ValueError("there is no database to copy")
        with _connect(source) as conn:
            _check_source_version(conn)
            _copy(conn, path, sanitize=True)
    with _connect(path) as conn:
        version = conn.execute("PRAGMA user_version").fetchone()[0]
    return {"schema_version": version, "engine": __version__}


def _check(conn: sqlite3.Connection) -> int:
    """The schema version of a usable snapshot. Raises ``ValueError`` otherwise."""
    try:
        version = conn.execute("PRAGMA user_version").fetchone()[0]
        healthy = conn.execute("PRAGMA quick_check").fetchone()[0] == "ok"
        has_entries = conn.execute(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'entry_versions'"
        ).fetchone()
    except sqlite3.DatabaseError:
        raise ValueError("not a Guna database") from None
    if version > SCHEMA_VERSION:
        raise SchemaTooNewError(
            f"the backup has schema {version}, newer than this engine ({SCHEMA_VERSION}); "
            "update the app first"
        )
    if version < 1 or has_entries is None:
        raise ValueError("not a Guna database")
    if not healthy:
        raise ValueError("the backup is damaged")
    return version


def inspect(path: str) -> dict[str, Any]:
    """What a snapshot holds, to show before anything is replaced.

    ``entries`` are his confirmed, non-retracted entries, ``signals`` the passive
    rows, ``drafts`` the unconfirmed drafts and ``versions`` every stored version.
    ``newest_entry`` is the latest occurred time among entries that have one, or None.
    ``newest_date`` is the latest calendar date among date-only meals, or None: their
    lookup envelope is never reported as a time (ADR-014).
    """
    if not os.path.isfile(path):
        raise ValueError("there is no snapshot at that path")
    with _connect(path) as conn:
        version = _check(conn)
        latest = (
            "FROM entry_versions v WHERE retracted = 0 AND version ="
            " (SELECT MAX(version) FROM entry_versions WHERE entry_id = v.entry_id)"
        )
        his = f"{latest} AND confirmed = 1 AND source != 'passive'"
        shaped = any(
            r[1] == "time_shape" for r in conn.execute("PRAGMA table_info(entry_versions)")
        )
        timed = " AND time_shape = 'instant'" if shaped else ""
        entries = conn.execute(f"SELECT COUNT(*) {his}").fetchone()[0]
        newest = conn.execute(f"SELECT MAX(occurred_start) {his}{timed}").fetchone()[0]
        metas = (
            conn.execute(f"SELECT time_meta {his} AND time_shape = 'date_only'").fetchall()
            if shaped
            else []
        )
        dates = [found.local_date for (meta,) in metas if (found := read_date_only(meta))]
        signals = conn.execute(f"SELECT COUNT(*) {latest} AND source = 'passive'").fetchone()[0]
        drafts = conn.execute(f"SELECT COUNT(*) {latest} AND confirmed = 0").fetchone()[0]
        versions = conn.execute("SELECT COUNT(*) FROM entry_versions").fetchone()[0]
    return {
        "schema_version": version,
        "entries": entries,
        "signals": signals,
        "drafts": drafts,
        "versions": versions,
        "newest_entry": newest,
        "newest_date": max(dates).isoformat() if dates else None,
    }


def _quote(name: str) -> str:
    return '"' + name.replace('"', '""') + '"'


def mark_stale(conn: sqlite3.Connection, engine_version: str = __version__) -> int:
    """Mark derived rows made by another engine version. Returns how many were marked."""
    names = [r[0] for r in conn.execute("SELECT name FROM sqlite_master WHERE type = 'table'")]
    marked = 0
    for name in names:
        columns = {r[1] for r in conn.execute(f"PRAGMA table_info({_quote(name)})")}
        if {"engine_version", "stale"} <= columns:
            marked += conn.execute(
                f"UPDATE {_quote(name)} SET stale = 1 WHERE engine_version != ? AND stale = 0",
                (engine_version,),
            ).rowcount
    return marked


def restore(store: Store, path: str) -> dict[str, Any]:
    """Replace the open database with the snapshot at ``path``.

    The snapshot is checked and prepared on a working copy first (migrated forward,
    derived rows of other engine versions marked), so a bad file leaves the
    database as it was, and the file at ``path`` is not changed.
    """
    if not os.path.isfile(path):
        raise ValueError("there is no snapshot at that path")
    if _same_file(path, store.path):
        raise ValueError("the database cannot be restored from itself")
    work = store.path + ".restoring"
    try:
        with _connect(path) as source:
            version = _check(source)
            _copy(source, work)
        with _connect(work) as prepared:
            migrate(prepared)
            marked = mark_stale(prepared)
            _clear_local_only(prepared)
            # Every restore starts a fresh opaque database instance id so local cursors and
            # provenance caches rebuild, and pending intake actions require fresh review.
            prepared.execute(
                "INSERT OR REPLACE INTO local_state (key, value) VALUES ('db_id', ?)",
                (uuid.uuid4().hex,),
            )
            prepared.backup(store.connection)
    finally:
        _remove(work)
    return {"schema_version": SCHEMA_VERSION, "from_schema_version": version, "stale": marked}
