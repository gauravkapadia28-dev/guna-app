"""Schema and forward-only migrations for the event store (ADR-001 §1).

The schema version lives in ``PRAGMA user_version``. ``MIGRATIONS[i]`` takes the
database from version ``i`` to ``i + 1``. Migrations only ever move forward.
"""

from __future__ import annotations

import sqlite3

_V1 = """
CREATE TABLE entry_versions (
    row_id          INTEGER PRIMARY KEY AUTOINCREMENT,
    entry_id        TEXT    NOT NULL,
    version         INTEGER NOT NULL CHECK (version >= 1),
    kind            TEXT    NOT NULL,
    payload         TEXT    NOT NULL,
    occurred_start  TEXT    NOT NULL,
    occurred_end    TEXT    NOT NULL,
    precision       TEXT    NOT NULL
        CHECK (precision IN ('exact', 'within_30min', 'part_of_day')),
    tz              TEXT    NOT NULL,
    logged_at       TEXT    NOT NULL,
    supersedes      INTEGER,
    retracted       INTEGER NOT NULL CHECK (retracted IN (0, 1)),
    source          TEXT    NOT NULL
        CHECK (source IN ('manual', 'passive', 'draft', 'import')),
    confirmed       INTEGER NOT NULL CHECK (confirmed IN (0, 1)),
    backfilled      INTEGER NOT NULL CHECK (backfilled IN (0, 1)),
    external_ref    TEXT,
    UNIQUE (entry_id, version),
    CHECK (occurred_end >= occurred_start)
);
CREATE INDEX entry_versions_logged ON entry_versions (logged_at);
CREATE INDEX entry_versions_ref ON entry_versions (external_ref)
    WHERE external_ref IS NOT NULL;
CREATE INDEX entry_versions_kind_time ON entry_versions (kind, occurred_start);
CREATE TRIGGER entry_versions_no_update BEFORE UPDATE ON entry_versions
BEGIN SELECT RAISE(ABORT, 'entry_versions is append-only'); END;
CREATE TRIGGER entry_versions_no_delete BEFORE DELETE ON entry_versions
BEGIN SELECT RAISE(ABORT, 'entry_versions is append-only'); END;
"""

_V2 = """
CREATE TABLE profile_items (
    row_id      INTEGER PRIMARY KEY AUTOINCREMENT,
    section     TEXT    NOT NULL,
    item_id     TEXT    NOT NULL,
    version     INTEGER NOT NULL CHECK (version >= 1),
    data        TEXT    NOT NULL,
    logged_at   TEXT    NOT NULL,
    retracted   INTEGER NOT NULL CHECK (retracted IN (0, 1)),
    UNIQUE (section, item_id, version)
);
CREATE INDEX profile_items_logged ON profile_items (logged_at);
CREATE TRIGGER profile_items_no_update BEFORE UPDATE ON profile_items
BEGIN SELECT RAISE(ABORT, 'profile_items is append-only'); END;
CREATE TRIGGER profile_items_no_delete BEFORE DELETE ON profile_items
BEGIN SELECT RAISE(ABORT, 'profile_items is append-only'); END;
"""

# The source record's last-modified time on versions a collector wrote (ADR-001 §5).
# Adding a column changes no existing row.
_V3 = """
ALTER TABLE entry_versions ADD COLUMN source_modified_at TEXT;
"""

# What the app and its collectors were doing, and which signals they could see
# (ADR-001 §5, ADR-003 §3). Not entries; append-only.
_V4 = """
CREATE TABLE heartbeats (
    row_id   INTEGER PRIMARY KEY AUTOINCREMENT,
    what     TEXT NOT NULL,
    at       TEXT NOT NULL,
    signals  TEXT
);
CREATE INDEX heartbeats_at ON heartbeats (at);
CREATE TRIGGER heartbeats_no_update BEFORE UPDATE ON heartbeats
BEGIN SELECT RAISE(ABORT, 'heartbeats is append-only'); END;
CREATE TRIGGER heartbeats_no_delete BEFORE DELETE ON heartbeats
BEGIN SELECT RAISE(ABORT, 'heartbeats is append-only'); END;
"""

MIGRATIONS: tuple[str, ...] = (_V1, _V2, _V3, _V4)

SCHEMA_VERSION = len(MIGRATIONS)


class SchemaTooNewError(RuntimeError):
    """The database was written by a newer engine than this one."""


def migrate(conn: sqlite3.Connection) -> int:
    """Bring ``conn`` up to ``SCHEMA_VERSION`` and return the version reached."""
    current = conn.execute("PRAGMA user_version").fetchone()[0]
    if current > SCHEMA_VERSION:
        raise SchemaTooNewError(
            f"database schema {current} is newer than this engine ({SCHEMA_VERSION})"
        )
    for version in range(current, SCHEMA_VERSION):
        conn.executescript(
            f"BEGIN;\n{MIGRATIONS[version]}\nPRAGMA user_version = {version + 1};\nCOMMIT;"
        )
    return SCHEMA_VERSION
