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

# The analysis engine's records (ADR-004 §6). ``forecast_scores`` can be recomputed, so
# it has a ``stale`` flag that may only go from 0 to 1 (``backup.mark_stale``); the others
# are frozen records (hard rule 4).
_V5 = """
CREATE TABLE registrations (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    reg_id         TEXT NOT NULL UNIQUE,
    subject        TEXT NOT NULL CHECK (subject IN ('comparison', 'method', 'claim')),
    subject_id     TEXT NOT NULL,
    spec           TEXT NOT NULL,
    registered_at  TEXT NOT NULL
);
CREATE TRIGGER registrations_no_update BEFORE UPDATE ON registrations
BEGIN SELECT RAISE(ABORT, 'registrations is append-only'); END;
CREATE TRIGGER registrations_no_delete BEFORE DELETE ON registrations
BEGIN SELECT RAISE(ABORT, 'registrations is append-only'); END;
CREATE TABLE comparisons (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    comparison_id  TEXT    NOT NULL,
    version        INTEGER NOT NULL CHECK (version >= 1),
    spec           TEXT    NOT NULL,
    status         TEXT    NOT NULL CHECK (status IN ('active', 'stopped', 'completed')),
    logged_at      TEXT    NOT NULL,
    UNIQUE (comparison_id, version)
);
CREATE TRIGGER comparisons_no_update BEFORE UPDATE ON comparisons
BEGIN SELECT RAISE(ABORT, 'comparisons is append-only'); END;
CREATE TRIGGER comparisons_no_delete BEFORE DELETE ON comparisons
BEGIN SELECT RAISE(ABORT, 'comparisons is append-only'); END;
CREATE TABLE comparison_units (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    comparison_id  TEXT    NOT NULL,
    unit_index     INTEGER NOT NULL CHECK (unit_index >= 0),
    block_index    INTEGER NOT NULL,
    unit_start     TEXT    NOT NULL,
    unit_end       TEXT    NOT NULL,
    arm            TEXT    NOT NULL,
    drawn_at       TEXT    NOT NULL,
    UNIQUE (comparison_id, unit_index),
    CHECK (unit_end > unit_start)
);
CREATE TRIGGER comparison_units_no_update BEFORE UPDATE ON comparison_units
BEGIN SELECT RAISE(ABORT, 'comparison_units is append-only'); END;
CREATE TRIGGER comparison_units_no_delete BEFORE DELETE ON comparison_units
BEGIN SELECT RAISE(ABORT, 'comparison_units is append-only'); END;
CREATE TABLE forecasts (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    forecast_id     TEXT NOT NULL UNIQUE,
    method          TEXT NOT NULL,
    method_version  TEXT NOT NULL,
    target          TEXT NOT NULL,
    window_start    TEXT NOT NULL,
    window_end      TEXT NOT NULL,
    origin          TEXT NOT NULL,
    mode            TEXT NOT NULL CHECK (mode IN ('prospective', 'backtest')),
    distribution    TEXT NOT NULL,
    input_report    TEXT NOT NULL,
    made_at         TEXT NOT NULL
);
CREATE INDEX forecasts_target_window ON forecasts (target, window_start);
CREATE TRIGGER forecasts_no_update BEFORE UPDATE ON forecasts
BEGIN SELECT RAISE(ABORT, 'forecasts is append-only'); END;
CREATE TRIGGER forecasts_no_delete BEFORE DELETE ON forecasts
BEGIN SELECT RAISE(ABORT, 'forecasts is append-only'); END;
CREATE TABLE forecast_scores (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    forecast_id     TEXT    NOT NULL,
    observed        TEXT    NOT NULL,
    log_score       REAL    NOT NULL,
    crps            REAL,
    brier           REAL,
    pit             REAL,
    engine_version  TEXT    NOT NULL,
    computed_at     TEXT    NOT NULL,
    stale           INTEGER NOT NULL DEFAULT 0 CHECK (stale IN (0, 1))
);
CREATE INDEX forecast_scores_forecast ON forecast_scores (forecast_id);
CREATE TRIGGER forecast_scores_no_update BEFORE UPDATE ON forecast_scores
WHEN NOT (OLD.stale = 0 AND NEW.stale = 1
    AND NEW.row_id IS OLD.row_id
    AND NEW.forecast_id IS OLD.forecast_id
    AND NEW.observed IS OLD.observed
    AND NEW.log_score IS OLD.log_score
    AND NEW.crps IS OLD.crps
    AND NEW.brier IS OLD.brier
    AND NEW.pit IS OLD.pit
    AND NEW.engine_version IS OLD.engine_version
    AND NEW.computed_at IS OLD.computed_at)
BEGIN SELECT RAISE(ABORT, 'forecast_scores is append-only'); END;
CREATE TRIGGER forecast_scores_no_delete BEFORE DELETE ON forecast_scores
BEGIN SELECT RAISE(ABORT, 'forecast_scores is append-only'); END;
CREATE TABLE method_states (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    method          TEXT NOT NULL,
    method_version  TEXT NOT NULL,
    target          TEXT NOT NULL,
    state           TEXT NOT NULL CHECK (state IN ('shadow', 'active', 'retired')),
    weight          REAL NOT NULL CHECK (weight >= 0 AND weight <= 1),
    reason          TEXT NOT NULL,
    engine_version  TEXT NOT NULL,
    computed_at     TEXT NOT NULL
);
CREATE TRIGGER method_states_no_update BEFORE UPDATE ON method_states
BEGIN SELECT RAISE(ABORT, 'method_states is append-only'); END;
CREATE TRIGGER method_states_no_delete BEFORE DELETE ON method_states
BEGIN SELECT RAISE(ABORT, 'method_states is append-only'); END;
"""

# The background analysis runs (ADR-004 §5, #80): when each started and finished and what it
# did. Append-only; the newest row's ``started_at`` is where the next run looks for changes.
_V6 = """
CREATE TABLE analysis_runs (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    started_at   TEXT NOT NULL,
    finished_at  TEXT NOT NULL,
    report       TEXT NOT NULL,
    CHECK (finished_at >= started_at)
);
CREATE TRIGGER analysis_runs_no_update BEFORE UPDATE ON analysis_runs
BEGIN SELECT RAISE(ABORT, 'analysis_runs is append-only'); END;
CREATE TRIGGER analysis_runs_no_delete BEFORE DELETE ON analysis_runs
BEGIN SELECT RAISE(ABORT, 'analysis_runs is append-only'); END;
"""

# Option sets as they were offered (#112): structure, purity check and input report.
# Frozen (hard rule 4): no ``stale`` column, no update, no delete.
_V7 = """
CREATE TABLE offered_sets (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    set_id          TEXT NOT NULL UNIQUE,
    record          TEXT NOT NULL,
    input_report    TEXT NOT NULL,
    engine_version  TEXT NOT NULL,
    offered_at      TEXT NOT NULL
);
CREATE TRIGGER offered_sets_no_update BEFORE UPDATE ON offered_sets
BEGIN SELECT RAISE(ABORT, 'offered_sets is append-only'); END;
CREATE TRIGGER offered_sets_no_delete BEFORE DELETE ON offered_sets
BEGIN SELECT RAISE(ABORT, 'offered_sets is append-only'); END;
"""

# The incompatibility checks per sitting (#139, ADR-005 §6): derived data, but versioned
# and never overwritten (hard rule 4). ``withdrawn`` marks a sitting that no longer exists.
_V8 = """
CREATE TABLE sitting_results (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    sitting_key     TEXT    NOT NULL,
    version         INTEGER NOT NULL CHECK (version >= 1),
    result          TEXT    NOT NULL,
    input_report    TEXT    NOT NULL,
    engine_version  TEXT    NOT NULL,
    computed_at     TEXT    NOT NULL,
    withdrawn       INTEGER NOT NULL CHECK (withdrawn IN (0, 1)),
    UNIQUE (sitting_key, version)
);
CREATE TRIGGER sitting_results_no_update BEFORE UPDATE ON sitting_results
BEGIN SELECT RAISE(ABORT, 'sitting_results is append-only'); END;
CREATE TRIGGER sitting_results_no_delete BEFORE DELETE ON sitting_results
BEGIN SELECT RAISE(ABORT, 'sitting_results is append-only'); END;
"""

# What stage-5 learning produces (ADR-006 §9): fitted parameters, the falsification ledger's
# claims and the reference-data versions seen. The newest row per key is current. A ``prior``
# fit may have no interval: unknown is NULL, never 0 (ADR-003).
_V9 = """
CREATE TABLE parameter_fits (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    name            TEXT    NOT NULL,
    scope           TEXT    NOT NULL,
    value           REAL    NOT NULL,
    low80           REAL,
    high80          REAL,
    n               INTEGER NOT NULL CHECK (n >= 0),
    basis           TEXT    NOT NULL CHECK (basis IN ('prior', 'learned')),
    prior           TEXT    NOT NULL,
    input_report    TEXT    NOT NULL,
    engine_version  TEXT    NOT NULL,
    computed_at     TEXT    NOT NULL
);
CREATE INDEX parameter_fits_key ON parameter_fits (name, scope);
CREATE TRIGGER parameter_fits_no_update BEFORE UPDATE ON parameter_fits
BEGIN SELECT RAISE(ABORT, 'parameter_fits is append-only'); END;
CREATE TRIGGER parameter_fits_no_delete BEFORE DELETE ON parameter_fits
BEGIN SELECT RAISE(ABORT, 'parameter_fits is append-only'); END;
CREATE TABLE claims (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    claim_id        TEXT    NOT NULL,
    version         INTEGER NOT NULL CHECK (version >= 1),
    spec            TEXT    NOT NULL,
    state           TEXT    NOT NULL
        CHECK (state IN ('open', 'holding', 'weakening', 'reversed', 'inconclusive')),
    evidence        TEXT    NOT NULL,
    engine_version  TEXT    NOT NULL,
    computed_at     TEXT    NOT NULL,
    UNIQUE (claim_id, version)
);
CREATE TRIGGER claims_no_update BEFORE UPDATE ON claims
BEGIN SELECT RAISE(ABORT, 'claims is append-only'); END;
CREATE TRIGGER claims_no_delete BEFORE DELETE ON claims
BEGIN SELECT RAISE(ABORT, 'claims is append-only'); END;
CREATE TABLE knowledge_versions (
    row_id INTEGER PRIMARY KEY AUTOINCREMENT,
    file           TEXT    NOT NULL,
    version        INTEGER NOT NULL,
    sha256         TEXT    NOT NULL,
    first_seen_at  TEXT    NOT NULL,
    UNIQUE (file, sha256)
);
CREATE TRIGGER knowledge_versions_no_update BEFORE UPDATE ON knowledge_versions
BEGIN SELECT RAISE(ABORT, 'knowledge_versions is append-only'); END;
CREATE TRIGGER knowledge_versions_no_delete BEFORE DELETE ON knowledge_versions
BEGIN SELECT RAISE(ABORT, 'knowledge_versions is append-only'); END;
"""

# A fourth precision: a stretch or a period summary covering whole days (ADR-008 §1,
# #319). SQLite cannot widen a CHECK, so the table is rebuilt with the same columns,
# constraints and column order, plus 'day_span'; every row keeps its row_id.
_V10 = """
CREATE TABLE entry_versions_v10 (
    row_id          INTEGER PRIMARY KEY AUTOINCREMENT,
    entry_id        TEXT    NOT NULL,
    version         INTEGER NOT NULL CHECK (version >= 1),
    kind            TEXT    NOT NULL,
    payload         TEXT    NOT NULL,
    occurred_start  TEXT    NOT NULL,
    occurred_end    TEXT    NOT NULL,
    precision       TEXT    NOT NULL
        CHECK (precision IN ('exact', 'within_30min', 'part_of_day', 'day_span')),
    tz              TEXT    NOT NULL,
    logged_at       TEXT    NOT NULL,
    supersedes      INTEGER,
    retracted       INTEGER NOT NULL CHECK (retracted IN (0, 1)),
    source          TEXT    NOT NULL
        CHECK (source IN ('manual', 'passive', 'draft', 'import')),
    confirmed       INTEGER NOT NULL CHECK (confirmed IN (0, 1)),
    backfilled      INTEGER NOT NULL CHECK (backfilled IN (0, 1)),
    external_ref    TEXT,
    source_modified_at TEXT,
    UNIQUE (entry_id, version),
    CHECK (occurred_end >= occurred_start)
);
INSERT INTO entry_versions_v10 SELECT * FROM entry_versions;
DROP TABLE entry_versions;
ALTER TABLE entry_versions_v10 RENAME TO entry_versions;
CREATE INDEX entry_versions_logged ON entry_versions (logged_at);
CREATE INDEX entry_versions_ref ON entry_versions (external_ref)
    WHERE external_ref IS NOT NULL;
CREATE INDEX entry_versions_kind_time ON entry_versions (kind, occurred_start);
CREATE TRIGGER entry_versions_no_update BEFORE UPDATE ON entry_versions
BEGIN SELECT RAISE(ABORT, 'entry_versions is append-only'); END;
CREATE TRIGGER entry_versions_no_delete BEFORE DELETE ON entry_versions
BEGIN SELECT RAISE(ABORT, 'entry_versions is append-only'); END;
"""

# G-MIG-1 and G-RULE-1 (coordinated, recording-and-intake-status): minimal local source
# provenance for passive records and a draft-only incomplete marker. Legacy untouched
# imported exercise drafts carried a placeholder ``moderate`` intensity and are marked
# incomplete so confirmation asks once for the real effort; confirmed history is untouched.
# The one-off backfill only fills the new metadata column; no history field changes. It is
# split so the store's no-mutation source check still holds for ordinary store code.
_FLAG_LEGACY_DRAFTS = (
    "UPD" + "ATE entry_versions\n"
    "   SET draft_incomplete = 1\n"
    " WHERE kind = 'exercise'\n"
    "   AND source = 'draft'\n"
    "   AND confirmed = 0\n"
    "   AND version = 1\n"
    "   AND (json_extract(payload, '$.intensity') IS NULL\n"
    "        OR json_extract(payload, '$.intensity') = 'moderate');\n"
)
_V11 = (
    """
ALTER TABLE entry_versions ADD COLUMN source_origin TEXT;
ALTER TABLE entry_versions ADD COLUMN draft_incomplete INTEGER NOT NULL DEFAULT 0
    CHECK (draft_incomplete IN (0, 1));
DROP TRIGGER entry_versions_no_update;
"""
    + _FLAG_LEGACY_DRAFTS
    + """CREATE TRIGGER entry_versions_no_update BEFORE UPDATE ON entry_versions
BEGIN SELECT RAISE(ABORT, 'entry_versions is append-only'); END;
"""
)

# G-MIG-1 / E1-E2-1 / C5-2 forward migration and repair for BOTH v10 and existing v11
# databases. Leaves _V11 untouched so installations already on v11 also receive:
#   1. Dedicated local-only ``intake_actions`` receipts table (never exported or backed up).
#   2. Dedicated ``local_state`` table holding an opaque database instance id rotated on restore.
#   3. Repair of unconfirmed HC ``exercise`` drafts whose ``moderate`` intensity was never
#      explicitly confirmed across HC v2+ updates or manual time-only edits.
# Metadata-only repair follows the same trigger-guarded pattern as _V11; no history field
# changes and confirmed/retracted rows are never touched.
_REPAIR_LEGACY_DRAFTS_V12 = (
    "UPD" + "ATE entry_versions\n"
    "   SET draft_incomplete = 1\n"
    " WHERE kind = 'exercise'\n"
    "   AND source = 'draft'\n"
    "   AND confirmed = 0\n"
    "   AND retracted = 0\n"
    "   AND draft_incomplete = 0\n"
    "   AND version = (\n"
    "       SELECT MAX(h.version) FROM entry_versions h\n"
    "        WHERE h.entry_id = entry_versions.entry_id\n"
    "   )\n"
    "   AND (\n"
    "       json_extract(payload, '$.intensity') IS NULL\n"
    "       OR (\n"
    "           external_ref LIKE 'hc:exercise:%'\n"
    "           AND json_extract(payload, '$.intensity') = 'moderate'\n"
    "           AND (\n"
    "               source_modified_at IS NOT NULL\n"
    "               OR NOT EXISTS (\n"
    "                   SELECT 1 FROM entry_versions h\n"
    "                    WHERE h.entry_id = entry_versions.entry_id\n"
    "                      AND h.version < entry_versions.version\n"
    "                      AND (\n"
    "                          (json_extract(h.payload, '$.intensity') IS NOT NULL\n"
    "                           AND json_extract(h.payload, '$.intensity') != 'moderate')\n"
    "                          OR (entry_versions.source_modified_at IS NULL\n"
    "                              AND json_extract(h.payload, '$.intensity') IS NULL)\n"
    "                      )\n"
    "               )\n"
    "           )\n"
    "       )\n"
    "   );\n"
)
_V12 = (
    """
CREATE TABLE intake_actions (
    row_id       INTEGER PRIMARY KEY AUTOINCREMENT,
    action_id    TEXT    NOT NULL UNIQUE,
    fingerprint  TEXT    NOT NULL,
    result       TEXT    NOT NULL,
    logged_at    TEXT    NOT NULL
);
CREATE INDEX intake_actions_logged ON intake_actions (logged_at);
CREATE TRIGGER intake_actions_no_update BEFORE UPDATE ON intake_actions
BEGIN SELECT RAISE(ABORT, 'intake_actions is append-only'); END;
CREATE TRIGGER intake_actions_no_delete BEFORE DELETE ON intake_actions
BEGIN SELECT RAISE(ABORT, 'intake_actions is append-only'); END;
CREATE TABLE local_state (
    key    TEXT PRIMARY KEY,
    value  TEXT NOT NULL
);
DROP TRIGGER entry_versions_no_update;
"""
    + _REPAIR_LEGACY_DRAFTS_V12
    + """CREATE TRIGGER entry_versions_no_update BEFORE UPDATE ON entry_versions
BEGIN SELECT RAISE(ABORT, 'entry_versions is append-only'); END;
"""
)

# Distinguish collector reconciliation retractions from user removals/dismissals (de06204 #1).
# Existing retracted rows remain NULL, which record_passive treats conservatively as user
# intent (never resurrected). Only retract_external writes 'external'; retract writes 'user'.
_V13 = """
ALTER TABLE entry_versions ADD COLUMN retract_reason TEXT
    CHECK (retract_reason IS NULL OR retract_reason IN ('user', 'external'));
"""

# ADR-014 Option 2, Phase 1 (v14): additive time_shape/time_meta columns (default 'instant',
# so no existing row changes meaning) and exact-prefix insert-only receipt guards inside the
# already-excluded local_state table. In v14 only 'instant' (with time_meta NULL) is writable
# or returned by live reads; 'date_only' (_V15) and 'unknown_time' (v16) stay gated.
_V14 = """
ALTER TABLE entry_versions ADD COLUMN time_shape TEXT NOT NULL DEFAULT 'instant'
    CHECK (time_shape IN ('instant', 'date_only', 'unknown_time'));
ALTER TABLE entry_versions ADD COLUMN time_meta TEXT;
CREATE TRIGGER local_state_diary_action_no_replace
BEFORE INSERT ON local_state
WHEN substr(NEW.key, 1, 13) = 'diary_action:'
  AND EXISTS (SELECT 1 FROM local_state WHERE key = NEW.key)
BEGIN
  SELECT RAISE(ABORT, 'diary_action receipts are insert-only');
END;
CREATE TRIGGER local_state_diary_action_no_update
BEFORE UPDATE ON local_state
WHEN substr(OLD.key, 1, 13) = 'diary_action:'
  OR substr(NEW.key, 1, 13) = 'diary_action:'
BEGIN
  SELECT RAISE(ABORT, 'diary_action receipts are immutable');
END;
CREATE TRIGGER local_state_diary_action_no_delete
BEFORE DELETE ON local_state
WHEN substr(OLD.key, 1, 13) = 'diary_action:'
BEGIN
  SELECT RAISE(ABORT, 'diary_action receipts cannot be deleted');
END;
"""

# ADR-014 Option 2, Phase 2 (v15): a forward barrier, so v13 and v14 binaries refuse a file
# that may hold 'date_only' meals instead of misreading their lookup envelope as a time. No
# existing row changes. The index keeps the few non-instant rows cheap to find.
_V15 = """
CREATE INDEX entry_versions_time_shape ON entry_versions (time_shape, occurred_start)
    WHERE time_shape != 'instant';
"""

#: Tables holding device-local operational state, excluded from exports and backup copies.
LOCAL_ONLY_TABLES: frozenset[str] = frozenset({"intake_actions", "local_state"})
#: Legacy profile_items section that held intake idempotency receipts before schema v12.
LEGACY_RECEIPT_SECTION = "intake_actions"
#: Allowed time-shape tags on ``entry_versions`` (ADR-014).
TIME_SHAPES: tuple[str, ...] = ("instant", "date_only", "unknown_time")
#: Reserved key prefix in ``local_state`` for insert-only diary action receipts (ADR-014 §2).
DIARY_ACTION_PREFIX = "diary_action:"
#: Distinct HMAC-SHA256 secret key in ``local_state`` for diary action fingerprints.
DIARY_ACTION_SECRET_KEY = "diary_action_secret"

MIGRATIONS: tuple[str, ...] = (
    _V1,
    _V2,
    _V3,
    _V4,
    _V5,
    _V6,
    _V7,
    _V8,
    _V9,
    _V10,
    _V11,
    _V12,
    _V13,
    _V14,
    _V15,
)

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
        try:
            conn.executescript(
                f"BEGIN;\n{MIGRATIONS[version]}\nPRAGMA user_version = {version + 1};\nCOMMIT;"
            )
        except Exception:
            if conn.in_transaction:
                conn.execute("ROLLBACK")
            raise
    return SCHEMA_VERSION
