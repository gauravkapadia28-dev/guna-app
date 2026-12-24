"""Proof for the ``local_state`` ``diary_action:`` receipt namespace (v13 fixture + v14 triggers).

Preserves a genuine v13 compatibility fixture (``MIGRATIONS[:13]``, ``user_version = 13``)
and verifies the actual migrated v14 triggers installed by ``schema.py`` ``_V14``.
Synthetic data only.
"""

from __future__ import annotations

import json
import sqlite3
from datetime import UTC, datetime
from pathlib import Path

import pytest

from guna_engine import backup, export
from guna_engine.store import SCHEMA_VERSION, Store
from guna_engine.store.schema import MIGRATIONS, migrate

AT = datetime(2030, 1, 2, 8, 0, tzinfo=UTC)

RECEIPT_TRIGGERS_SQL = """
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

EXPECTED_TRIGGER_NAMES = {
    "local_state_diary_action_no_replace",
    "local_state_diary_action_no_update",
    "local_state_diary_action_no_delete",
}

SAMPLE_RECEIPT = json.dumps(
    {
        "entry_id": "meal-synthetic-1",
        "version": 1,
        "op": "create",
        "time_shape": "instant",
        "retracted": False,
    },
    sort_keys=True,
    separators=(",", ":"),
)


def _open_memory_v13(recursive_triggers: int) -> sqlite3.Connection:
    conn = sqlite3.connect(":memory:", isolation_level=None)
    for idx, script in enumerate(MIGRATIONS[:13], start=1):
        conn.executescript(f"BEGIN;\n{script}\nPRAGMA user_version = {idx};\nCOMMIT;")
    assert conn.execute("PRAGMA user_version").fetchone()[0] == 13
    conn.execute(f"PRAGMA recursive_triggers = {recursive_triggers}")
    conn.executescript(RECEIPT_TRIGGERS_SQL)
    return conn


def _trigger_names(conn: sqlite3.Connection) -> set[str]:
    return {
        row[0]
        for row in conn.execute(
            "SELECT name FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'local_state'"
        ).fetchall()
    }


def _value(conn: sqlite3.Connection, key: str) -> str | None:
    row = conn.execute("SELECT value FROM local_state WHERE key = ?", (key,)).fetchone()
    return None if row is None else row[0]


def test_genuine_v13_fixture_has_no_triggers_and_migrates_to_v14() -> None:
    """Preserve a genuine v13 DB fixture and verify actual v14 migration installs triggers."""
    assert SCHEMA_VERSION == 15
    conn = sqlite3.connect(":memory:", isolation_level=None)
    try:
        for idx, script in enumerate(MIGRATIONS[:13], start=1):
            conn.executescript(f"BEGIN;\n{script}\nPRAGMA user_version = {idx};\nCOMMIT;")
        assert conn.execute("PRAGMA user_version").fetchone()[0] == 13
        assert _trigger_names(conn) == set()
        # Migrating the genuine v13 fixture to v14 installs all 3 exact-prefix triggers.
        migrate(conn)
        assert conn.execute("PRAGMA user_version").fetchone()[0] == 15
        assert _trigger_names(conn) == EXPECTED_TRIGGER_NAMES
    finally:
        conn.close()


def test_update_delete_only_triggers_leave_replace_gap_when_recursive_off() -> None:
    """Control test reproducing the ADR-014 gap: without ``no_replace``, REPLACE overwrites."""
    conn = sqlite3.connect(":memory:", isolation_level=None)
    try:
        for idx, script in enumerate(MIGRATIONS[:13], start=1):
            conn.executescript(f"BEGIN;\n{script}\nPRAGMA user_version = {idx};\nCOMMIT;")
        conn.execute("PRAGMA recursive_triggers = 0")
        conn.executescript(
            """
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
        )
        conn.execute("INSERT INTO local_state (key, value) VALUES ('diary_action:act-gap', 'orig')")
        conn.execute(
            "INSERT OR REPLACE INTO local_state (key, value) VALUES ('diary_action:act-gap', 'over')"
        )
        assert _value(conn, "diary_action:act-gap") == "over"
    finally:
        conn.close()


@pytest.mark.parametrize("recursive_triggers", [0, 1])
def test_receipt_namespace_cases_1_through_10(recursive_triggers: int) -> None:
    """Verify insert-only, immutable, exact-prefix semantics under both recursive settings."""
    conn = _open_memory_v13(recursive_triggers)
    try:
        assert _trigger_names(conn) == EXPECTED_TRIGGER_NAMES

        # 1. Initial insert of diary_action:act-1 succeeds and reads back verbatim.
        conn.execute(
            "INSERT INTO local_state (key, value) VALUES (?, ?)",
            ("diary_action:act-1", SAMPLE_RECEIPT),
        )
        assert _value(conn, "diary_action:act-1") == SAMPLE_RECEIPT

        # 2. Duplicate INSERT of diary_action:act-1 raises IntegrityError (aborted).
        with pytest.raises(sqlite3.IntegrityError, match="insert-only"):
            conn.execute(
                "INSERT INTO local_state (key, value) VALUES (?, ?)",
                ("diary_action:act-1", "tampered"),
            )
        assert _value(conn, "diary_action:act-1") == SAMPLE_RECEIPT

        # 3. INSERT OR REPLACE (and REPLACE INTO) raises IntegrityError (closes recursive=0 gap).
        with pytest.raises(sqlite3.IntegrityError, match="insert-only"):
            conn.execute(
                "INSERT OR REPLACE INTO local_state (key, value) VALUES (?, ?)",
                ("diary_action:act-1", "tampered"),
            )
        with pytest.raises(sqlite3.IntegrityError, match="insert-only"):
            conn.execute(
                "REPLACE INTO local_state (key, value) VALUES (?, ?)",
                ("diary_action:act-1", "tampered"),
            )
        assert _value(conn, "diary_action:act-1") == SAMPLE_RECEIPT

        # 4. Upsert (INSERT ... ON CONFLICT DO UPDATE) raises IntegrityError.
        with pytest.raises(sqlite3.IntegrityError, match="insert-only"):
            conn.execute(
                "INSERT INTO local_state (key, value) VALUES (?, ?)"
                " ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                ("diary_action:act-1", "tampered"),
            )
        assert _value(conn, "diary_action:act-1") == SAMPLE_RECEIPT

        # 5. UPDATE value raises IntegrityError.
        with pytest.raises(sqlite3.IntegrityError, match="immutable"):
            conn.execute(
                "UPDATE local_state SET value = 'tampered' WHERE key = 'diary_action:act-1'"
            )
        assert _value(conn, "diary_action:act-1") == SAMPLE_RECEIPT

        # 6. DELETE raises IntegrityError.
        with pytest.raises(sqlite3.IntegrityError, match="cannot be deleted"):
            conn.execute("DELETE FROM local_state WHERE key = 'diary_action:act-1'")
        assert _value(conn, "diary_action:act-1") == SAMPLE_RECEIPT

        # 7. Rename OUT of namespace raises IntegrityError.
        with pytest.raises(sqlite3.IntegrityError, match="immutable"):
            conn.execute("UPDATE local_state SET key = 'other' WHERE key = 'diary_action:act-1'")
        assert _value(conn, "diary_action:act-1") == SAMPLE_RECEIPT
        assert _value(conn, "other") is None

        # 8. Rename INTO namespace raises IntegrityError.
        conn.execute("INSERT INTO local_state (key, value) VALUES ('other', 'x')")
        with pytest.raises(sqlite3.IntegrityError, match="immutable"):
            conn.execute("UPDATE local_state SET key = 'diary_action:act-2' WHERE key = 'other'")
        assert _value(conn, "other") == "x"
        assert _value(conn, "diary_action:act-2") is None

        # 9. SQL LIKE wildcard control: '_' must not match 'X'.
        conn.execute("INSERT INTO local_state (key, value) VALUES ('diaryXaction:act-1', 'v1')")
        assert _value(conn, "diaryXaction:act-1") == "v1"
        conn.execute("UPDATE local_state SET value = 'v2' WHERE key = 'diaryXaction:act-1'")
        assert _value(conn, "diaryXaction:act-1") == "v2"
        conn.execute("DELETE FROM local_state WHERE key = 'diaryXaction:act-1'")
        assert _value(conn, "diaryXaction:act-1") is None

        # 10. Unrelated local keys remain writable, updatable, and deletable alongside receipts.
        for key, initial, updated in (
            ("db_id", "inst-1", "inst-2"),
            ("diary_action_secret", "sec-1", "sec-2"),
            ("other_key", "val-1", "val-2"),
        ):
            conn.execute("INSERT INTO local_state (key, value) VALUES (?, ?)", (key, initial))
            assert _value(conn, key) == initial
            conn.execute("UPDATE local_state SET value = ? WHERE key = ?", (updated, key))
            assert _value(conn, key) == updated
            conn.execute("DELETE FROM local_state WHERE key = ?", (key,))
            assert _value(conn, key) is None

        # Original receipt survived every probe unchanged.
        assert _value(conn, "diary_action:act-1") == SAMPLE_RECEIPT
    finally:
        conn.close()


@pytest.mark.parametrize("recursive_triggers", [0, 1])
def test_case_11_transactional_rollback_removes_entry_and_receipt(
    tmp_path: Path, recursive_triggers: int
) -> None:
    """Case 11: rolling back a failed write leaves neither entry_versions row nor receipt."""
    store = Store(str(tmp_path / f"rollback_rt{recursive_triggers}.db"))
    try:
        store.connection.execute(f"PRAGMA recursive_triggers = {recursive_triggers}")
        assert _trigger_names(store.connection) == EXPECTED_TRIGGER_NAMES

        before_entries = store.connection.execute("SELECT COUNT(*) FROM entry_versions").fetchone()[
            0
        ]
        assert before_entries == 0

        with pytest.raises(RuntimeError, match="simulated failure"):
            store.connection.execute("BEGIN IMMEDIATE")
            try:
                store.record(
                    "food",
                    {"items": ["synthetic_grain"], "portion": "small"},
                    AT,
                    "exact",
                    "manual",
                    "UTC",
                )
                store.connection.execute(
                    "INSERT INTO local_state (key, value) VALUES (?, ?)",
                    ("diary_action:act-rollback", SAMPLE_RECEIPT),
                )
                raise RuntimeError("simulated failure")
            except BaseException:
                store.connection.execute("ROLLBACK")
                raise

        after_entries = store.connection.execute("SELECT COUNT(*) FROM entry_versions").fetchone()[
            0
        ]
        assert after_entries == before_entries
        assert _value(store.connection, "diary_action:act-rollback") is None

        # Re-inserting the same receipt key succeeds in a subsequent transaction.
        store.connection.execute("BEGIN IMMEDIATE")
        store.connection.execute(
            "INSERT INTO local_state (key, value) VALUES (?, ?)",
            ("diary_action:act-rollback", SAMPLE_RECEIPT),
        )
        store.connection.execute("COMMIT")
        assert _value(store.connection, "diary_action:act-rollback") == SAMPLE_RECEIPT
    finally:
        store.close()


@pytest.mark.parametrize("recursive_triggers", [0, 1])
def test_case_12_pre_open_snapshot_export_and_restore_sanitization(
    tmp_path: Path, recursive_triggers: int
) -> None:
    """Case 12: actual v14 backup.snapshot, export.dump, and backup.restore handling."""
    assert SCHEMA_VERSION == 15
    src_path = tmp_path / f"live_rt{recursive_triggers}.db"
    copy_path = tmp_path / f"copy_rt{recursive_triggers}.db"
    target_path = tmp_path / f"target_rt{recursive_triggers}.db"

    receipt_key = "diary_action:act-secret-marker-999"
    receipt_value = json.dumps(
        {
            "entry_id": "meal-marker-999",
            "version": 1,
            "op": "create",
            "time_shape": "instant",
            "retracted": False,
        },
        sort_keys=True,
        separators=(",", ":"),
    )
    secret_key = "diary_action_secret"
    secret_value = "synthetic-hmac-secret-marker-777"

    seed = Store(str(src_path))
    try:
        seed.connection.execute(f"PRAGMA recursive_triggers = {recursive_triggers}")
        assert _trigger_names(seed.connection) == EXPECTED_TRIGGER_NAMES
        seed.record(
            "food",
            {"items": ["synthetic_grain"], "portion": "small"},
            AT,
            "exact",
            "manual",
            "UTC",
        )
        seed.connection.execute(
            "INSERT INTO local_state (key, value) VALUES (?, ?)", (receipt_key, receipt_value)
        )
        seed.connection.execute(
            "INSERT INTO local_state (key, value) VALUES (?, ?)", (secret_key, secret_value)
        )
        live_db_id = seed.db_id

        # export.dump() omits local_state and all receipt/secret markers.
        dumped = export.dump(seed, {"schema_version": SCHEMA_VERSION}, now=AT)
        assert "local_state" not in dumped["tables"]
        dumped_text = json.dumps(dumped)
        for marker in (
            "diary_action:",
            receipt_key,
            "meal-marker-999",
            secret_key,
            secret_value,
        ):
            assert marker not in dumped_text
    finally:
        seed.close()

    # Unchanged v13 pre-open backup.snapshot(source=...) copies, clears local_state
    # (dropping/restoring triggers on the copy), and vacuums marker bytes away.
    snap_info = backup.snapshot(str(copy_path), source=str(src_path))
    assert snap_info["schema_version"] == 15
    assert backup.inspect(str(copy_path))["entries"] == 1

    # Raw bytes contain none of the receipt/secret row markers; every occurrence of the
    # literal prefix ``b"diary_action:"`` comes from the trigger DDL literal `'diary_action:'`
    # (never from a receipt key such as `diary_action:<id>`).
    raw_bytes = copy_path.read_bytes()
    for marker in (
        receipt_key.encode("utf-8"),
        b"act-secret-marker-999",
        b"meal-marker-999",
        secret_key.encode("utf-8"),
        secret_value.encode("utf-8"),
    ):
        assert marker not in raw_bytes

    prefix = b"diary_action:"
    start = 0
    while (idx := raw_bytes.find(prefix, start)) != -1:
        assert raw_bytes[idx - 1 : idx + len(prefix) + 1] == b"'diary_action:'"
        start = idx + len(prefix)

    with sqlite3.connect(str(copy_path)) as copy_conn:
        assert copy_conn.execute("SELECT COUNT(*) FROM local_state").fetchone()[0] == 0
        assert _trigger_names(copy_conn) == EXPECTED_TRIGGER_NAMES

    # Live source database retains receipt, secret, and all triggers untouched.
    with sqlite3.connect(str(src_path)) as src_conn:
        assert _value(src_conn, receipt_key) == receipt_value
        assert _value(src_conn, secret_key) == secret_value
        assert _trigger_names(src_conn) == EXPECTED_TRIGGER_NAMES

    # backup.restore() rotates db_id cleanly and leaves zero receipts/secret behind.
    target = Store(str(target_path))
    try:
        old_target_db_id = target.db_id
        restored = backup.restore(target, str(copy_path))
        assert restored["schema_version"] == 15
        assert restored["from_schema_version"] == 15
        assert target.db_id != live_db_id
        assert target.db_id != old_target_db_id
        assert _value(target.connection, receipt_key) is None
        assert _value(target.connection, secret_key) is None
        assert _trigger_names(target.connection) == EXPECTED_TRIGGER_NAMES
        # Restored store still enforces insert-only semantics on new receipts.
        target.connection.execute(f"PRAGMA recursive_triggers = {recursive_triggers}")
        target.connection.execute(
            "INSERT INTO local_state (key, value) VALUES ('diary_action:post-restore', 'ok')"
        )
        with pytest.raises(sqlite3.IntegrityError, match="insert-only"):
            target.connection.execute(
                "INSERT OR REPLACE INTO local_state (key, value)"
                " VALUES ('diary_action:post-restore', 'tampered')"
            )
    finally:
        target.close()
