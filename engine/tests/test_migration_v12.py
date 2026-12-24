"""v10/v11 -> v12 forward migration, exercise draft integrity, and receipt table tests (E1/E2-1, C5-2)."""

from __future__ import annotations

import json
import sqlite3
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from guna_engine import backup, export
from guna_engine.kinds import PayloadError
from guna_engine.store import Store
from guna_engine.store.schema import (
    LOCAL_ONLY_TABLES,
    MIGRATIONS,
    SCHEMA_VERSION,
    SchemaTooNewError,
)

START = datetime(2030, 1, 2, 8, 0, tzinfo=UTC)
COLS_V10 = (
    "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
    "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
    "source_modified_at"
)
COLS_V11 = COLS_V10 + ", source_origin, draft_incomplete"


def _at(minutes: int = 0) -> str:
    return (START + timedelta(minutes=minutes)).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def _build_at(path: Path, version: int) -> None:
    conn = sqlite3.connect(path, isolation_level=None)
    try:
        for idx, script in enumerate(MIGRATIONS[:version]):
            conn.executescript(f"BEGIN;\n{script}\nPRAGMA user_version = {idx + 1};\nCOMMIT;")
    finally:
        conn.close()


def _insert_v11(
    conn: sqlite3.Connection, entry_id: str, version: int, kind: str, payload: dict, **kw: object
) -> None:
    start = kw.get("start", START)
    end = kw.get("end", start)
    values = (
        entry_id,
        version,
        kind,
        json.dumps(payload),
        start.strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
        end.strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
        kw.get("precision", "exact"),
        "UTC",
        kw.get("logged_at", _at(version * 10)),
        kw.get("supersedes"),
        int(kw.get("retracted", False)),
        kw.get("source", "manual"),
        int(kw.get("confirmed", True)),
        int(kw.get("backfilled", False)),
        kw.get("external_ref"),
        kw.get("source_modified_at"),
        kw.get("source_origin"),
        int(kw.get("draft_incomplete", False)),
    )
    conn.execute(f"INSERT INTO entry_versions ({COLS_V11}) VALUES ({','.join('?' * 18)})", values)


def _seed_v11_edge_cases(path: Path) -> None:
    _build_at(path, 11)
    conn = sqlite3.connect(path, isolation_level=None)
    try:
        # 1. HC exercise draft updated to v2 with placeholder 'moderate' -> missed by v11!
        _insert_v11(
            conn,
            "hc-v2-mod",
            1,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:v2mod",
            source_modified_at=_at(1),
            source_origin="com.example.watch",
        )
        _insert_v11(
            conn,
            "hc-v2-mod",
            2,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            supersedes=1,
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:v2mod",
            source_modified_at=_at(2),
            source_origin="com.example.watch",
            logged_at=_at(20),
        )
        # 2. HC exercise draft with manual time-only edit (source_modified_at=NULL on v2)
        _insert_v11(
            conn,
            "hc-time-only",
            1,
            "exercise",
            {"type": "run", "intensity": "moderate"},
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:timeonly",
            source_modified_at=_at(1),
        )
        _insert_v11(
            conn,
            "hc-time-only",
            2,
            "exercise",
            {"type": "run", "intensity": "moderate"},
            supersedes=1,
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:timeonly",
            start=START + timedelta(minutes=5),
            end=START + timedelta(minutes=5),
            source_modified_at=None,
            logged_at=_at(25),
        )
        # 3. HC exercise draft where user explicitly edited effort to vigorous
        _insert_v11(
            conn,
            "hc-user-vigorous",
            1,
            "exercise",
            {"type": "run", "intensity": "moderate"},
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:vig",
            source_modified_at=_at(1),
        )
        _insert_v11(
            conn,
            "hc-user-vigorous",
            2,
            "exercise",
            {"type": "run", "intensity": "vigorous"},
            supersedes=1,
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:vig",
            source_modified_at=None,
            logged_at=_at(30),
        )
        # 4. HC exercise draft edited light -> moderate explicitly
        _insert_v11(
            conn,
            "hc-light-then-mod",
            1,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:l2m",
            source_modified_at=_at(1),
        )
        _insert_v11(
            conn,
            "hc-light-then-mod",
            2,
            "exercise",
            {"type": "walk", "intensity": "light"},
            supersedes=1,
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:l2m",
            source_modified_at=None,
        )
        _insert_v11(
            conn,
            "hc-light-then-mod",
            3,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            supersedes=2,
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:l2m",
            source_modified_at=None,
        )
        # 5. New incomplete v11 draft (intensity NULL) explicitly filled as 'moderate' by user
        _insert_v11(
            conn,
            "hc-null-then-mod",
            1,
            "exercise",
            {"type": "walk"},
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:n2m",
            source_modified_at=_at(1),
            draft_incomplete=True,
        )
        _insert_v11(
            conn,
            "hc-null-then-mod",
            2,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            supersedes=1,
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:n2m",
            source_modified_at=None,
            draft_incomplete=False,
        )
        # 6. Genuine manual moderate, confirmed HC moderate, and dismissed HC moderate
        _insert_v11(conn, "manual-mod", 1, "exercise", {"type": "walk", "intensity": "moderate"})
        _insert_v11(
            conn,
            "confirmed-hc",
            1,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            source="draft",
            confirmed=True,
            external_ref="hc:exercise:conf",
        )
        _insert_v11(
            conn,
            "dismissed-hc",
            1,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            source="draft",
            confirmed=False,
            retracted=True,
            external_ref="hc:exercise:dism",
        )
        # 7. Confirmed raw target lacking intensity (edge-case regression)
        _insert_v11(conn, "raw-no-effort", 1, "exercise", {"type": "walk"})
    finally:
        conn.close()


def test_v11_to_v12_repairs_multi_revision_and_time_only_hc_drafts(tmp_path: Path) -> None:
    path = tmp_path / "v11.db"
    _seed_v11_edge_cases(path)
    assert SCHEMA_VERSION == 15

    with Store(str(path), clock=lambda: START + timedelta(days=1)) as store:
        assert store.connection.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
        # Row count and original payloads are untouched.
        assert store.connection.execute("SELECT COUNT(*) FROM entry_versions").fetchone()[0] == 15

        assert store.history("hc-v2-mod")[-1].draft_incomplete is True
        assert store.history("hc-v2-mod")[-1].payload == {"type": "walk", "intensity": "moderate"}
        assert store.history("hc-time-only")[-1].draft_incomplete is True
        assert store.history("hc-user-vigorous")[-1].draft_incomplete is False
        assert store.history("hc-light-then-mod")[-1].draft_incomplete is False
        assert store.history("hc-null-then-mod")[-1].draft_incomplete is False
        assert store.history("manual-mod")[-1].draft_incomplete is False
        assert store.history("confirmed-hc")[-1].draft_incomplete is False
        assert store.history("dismissed-hc")[-1].draft_incomplete is False

        # Re-open keeps db_id stable on ordinary restart.
        first_db_id = store.db_id
        # intake_actions table is append-only.
        store.connection.execute(
            "INSERT INTO intake_actions (action_id, fingerprint, result, logged_at)"
            " VALUES ('a1', 'hmac1', '{\"count\":1}', '2030-01-02T08:00:00.000000Z')"
        )
        with pytest.raises(sqlite3.IntegrityError, match="append-only"):
            store.connection.execute("UPDATE intake_actions SET result = '{}'")
        with pytest.raises(sqlite3.IntegrityError, match="append-only"):
            store.connection.execute("DELETE FROM intake_actions")

        # Merging an incomplete exercise draft NEVER copies placeholder 'moderate'.
        with pytest.raises(PayloadError) as err:
            store.merge_draft("hc-v2-mod", "raw-no-effort")
        assert err.value.field == "intensity"
        assert store.history("hc-v2-mod")[-1].retracted is False
        assert store.history("raw-no-effort")[-1].payload == {"type": "walk"}

        # Valid target effort is preserved when merging.
        target = store.record(
            "exercise", {"type": "run", "intensity": "light"}, START, "exact", "manual", "UTC"
        )
        merged = store.merge_draft("hc-v2-mod", target.entry_id)
        assert merged.payload == {"type": "run", "intensity": "light"}

    with Store(str(path), clock=lambda: START + timedelta(days=1)) as reopened:
        assert reopened.db_id == first_db_id
        count = reopened.connection.execute("SELECT COUNT(*) FROM intake_actions").fetchone()[0]
        assert count == 1
        dumped = export.dump(reopened, {})
        assert not (set(dumped["tables"]) & LOCAL_ONLY_TABLES)


def test_v10_to_v12_converges_identically_and_edit_clears_incomplete_only_when_answered(
    tmp_path: Path,
) -> None:
    path = tmp_path / "v10.db"
    _build_at(path, 10)
    conn = sqlite3.connect(path, isolation_level=None)
    try:
        for ver, mod in ((1, _at(1)), (2, _at(2))):
            conn.execute(
                f"INSERT INTO entry_versions ({COLS_V10}) VALUES ({','.join('?' * 16)})",
                (
                    "legacy-multi",
                    ver,
                    "exercise",
                    json.dumps({"type": "walk", "intensity": "moderate"}),
                    _at(0),
                    _at(0),
                    "exact",
                    "UTC",
                    _at(ver * 5),
                    None if ver == 1 else 1,
                    0,
                    "draft",
                    0,
                    0,
                    "hc:exercise:multi",
                    mod,
                ),
            )
    finally:
        conn.close()

    with Store(str(path), clock=lambda: START + timedelta(days=1)) as store:
        assert store.connection.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
        draft = store.history("legacy-multi")[-1]
        assert draft.draft_incomplete is True
        # Round-tripping placeholder 'moderate' while changing type keeps it incomplete!
        changed_type = store.edit(
            "legacy-multi", {"payload": {"type": "run", "intensity": "moderate"}}
        )
        assert changed_type.draft_incomplete is True
        with pytest.raises(PayloadError):
            store.confirm_draft("legacy-multi")
        # Supplying a real effort answer clears incomplete so confirm succeeds.
        answered = store.edit("legacy-multi", {"payload": {"type": "run", "intensity": "light"}})
        assert answered.draft_incomplete is False
        confirmed = store.confirm_draft("legacy-multi")
        assert confirmed.confirmed is True and confirmed.payload["intensity"] == "light"

        # New incomplete draft cleared when moderate IS explicitly supplied (was NULL).
        _, new_draft = store.record_passive(
            "exercise",
            {"type": "cycle"},
            (START, START),
            "hc:exercise:new",
            START,
            "UTC",
            source="draft",
            incomplete=True,
        )
        assert new_draft.draft_incomplete is True
        filled = store.edit(
            new_draft.entry_id, {"payload": {"type": "cycle", "intensity": "moderate"}}
        )
        assert filled.draft_incomplete is False
        assert store.confirm_draft(new_draft.entry_id).payload["intensity"] == "moderate"


def test_confirm_draft_enforces_food_edit_and_span_checks(tmp_path: Path) -> None:
    with Store(str(tmp_path / "c.db"), clock=lambda: START + timedelta(days=1)) as store:
        _, food_draft = store.record_passive(
            "food",
            {
                "items": ["Dal"],
                "item_keys": ["k1"],
                "portion": "usual",
                "variations": {
                    "version": 1,
                    "observations": [
                        {
                            "scope": "item",
                            "item_key": "k1",
                            "dimension": "pungency",
                            "comparison": "more",
                        }
                    ],
                },
            },
            (START, START),
            "hc:food:1",
            START,
            "UTC",
            source="draft",
        )
        with pytest.raises(PayloadError) as err:
            store.confirm_draft(food_draft.entry_id, {"items": ["Dal"], "portion": "usual"})
        assert err.value.field == "item_keys"

        _, span_draft = store.record_passive(
            "fresh_air",
            {"source": "window"},
            (START, START),
            "hc:air:1",
            START,
            "UTC",
            source="draft",
        )
        with pytest.raises(ValueError, match="span"):
            store.confirm_draft(
                span_draft.entry_id,
                {"source": "window", "span": {"mode": "typical"}},
            )


def test_interrupted_v12_migration_rolls_back_and_backup_sanitizes_local_tables(
    tmp_path: Path,
) -> None:
    path = tmp_path / "v11_fail.db"
    _build_at(path, 11)
    conn = sqlite3.connect(path, isolation_level=None)
    # Pre-create intake_actions so _V12 fails midway and must roll back cleanly.
    conn.execute("CREATE TABLE intake_actions (x TEXT)")
    conn.close()
    with pytest.raises(sqlite3.OperationalError):
        Store(str(path))
    conn = sqlite3.connect(path)
    try:
        assert conn.execute("PRAGMA user_version").fetchone()[0] == 11
        tables = {r[0] for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        assert "local_state" not in tables
    finally:
        conn.close()

    # Clean v12 snapshot excludes intake_actions without deleting from live DB.
    live = tmp_path / "live.db"
    snap = tmp_path / "snap.db"
    with Store(str(live), clock=lambda: START) as store:
        store.record("note", {"text": "keep"}, START, "exact", "manual", "UTC")
        store.connection.execute(
            "INSERT INTO intake_actions (action_id, fingerprint, result, logged_at)"
            " VALUES ('secret-act', 'hmac-xyz', '{\"entry_ids\":{}}', '2030-01-02T08:00:00Z')"
        )
        old_id = store.db_id
        backup.snapshot(str(snap), store=store)
        # Live DB retains receipt.
        assert store.connection.execute("SELECT COUNT(*) FROM intake_actions").fetchone()[0] == 1
        # Snapshot omits receipt and local_state rows, even in raw file bytes.
        snap_conn = sqlite3.connect(str(snap))
        try:
            assert snap_conn.execute("SELECT COUNT(*) FROM intake_actions").fetchone()[0] == 0
            assert snap_conn.execute("SELECT COUNT(*) FROM local_state").fetchone()[0] == 0
            # Triggers remain present on the snapshot.
            with pytest.raises(sqlite3.IntegrityError, match="append-only"):
                snap_conn.execute(
                    "INSERT INTO intake_actions (action_id, fingerprint, result, logged_at)"
                    " VALUES ('a', 'f', '{}', 't')"
                )
                snap_conn.execute("DELETE FROM intake_actions")
        finally:
            snap_conn.close()
        assert b"secret-act" not in snap.read_bytes()
        assert b"hmac-xyz" not in snap.read_bytes()

        # Restoring clears receipts even from an unsanitized raw physical DB copy and rotates db_id.
        raw_copy = tmp_path / "raw_copy.db"
        store.connection.backup(sqlite3.connect(str(raw_copy)))
        backup.restore(store, str(raw_copy))
        assert store.connection.execute("SELECT COUNT(*) FROM intake_actions").fetchone()[0] == 0
        assert store.db_id != old_id
        assert [e.payload["text"] for e in store.current("note")] == ["keep"]

        # Newer schema version still fails closed.
        future = tmp_path / "future.db"
        backup.snapshot(str(future), store=store)
        fc = sqlite3.connect(str(future))
        fc.execute(f"PRAGMA user_version = {SCHEMA_VERSION + 1}")
        fc.commit()
        fc.close()
        with pytest.raises(SchemaTooNewError):
            backup.restore(store, str(future))
