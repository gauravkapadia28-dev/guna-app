"""Schema v14 migration, rollback, downgrade refusal, backup, and compatibility tests.

Covers ADR-014 Phase 1 (Option 2: v14 timed sparse meals + three-trigger local_state
``diary_action:`` receipt namespace). Synthetic data only.
"""

from __future__ import annotations

import hashlib
import json
import sqlite3
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from guna_engine import backup, export
from guna_engine.store import SCHEMA_VERSION, SchemaTooNewError, Store
from guna_engine.store import schema as schema_mod
from guna_engine.store.common import fmt
from guna_engine.store.schema import LOCAL_ONLY_TABLES, MIGRATIONS, migrate

AT = datetime(2030, 3, 8, 12, 0, tzinfo=UTC)
EXPECTED_RECEIPT_TRIGGERS = {
    "local_state_diary_action_no_replace",
    "local_state_diary_action_no_update",
    "local_state_diary_action_no_delete",
}


def _build_at(path: Path, version: int) -> None:
    conn = sqlite3.connect(str(path), isolation_level=None)
    try:
        for idx, script in enumerate(MIGRATIONS[:version], start=1):
            conn.executescript(f"BEGIN;\n{script}\nPRAGMA user_version = {idx};\nCOMMIT;")
    finally:
        conn.close()


def _trigger_names(conn: sqlite3.Connection, table: str) -> set[str]:
    return {
        r[0]
        for r in conn.execute(
            "SELECT name FROM sqlite_master WHERE type = 'trigger' AND tbl_name = ?",
            (table,),
        ).fetchall()
    }


def _seed_v13_entries(path: Path) -> None:
    _build_at(path, 13)
    conn = sqlite3.connect(str(path), isolation_level=None)
    try:
        cols = (
            "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
            "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
            "source_modified_at, source_origin, draft_incomplete, retract_reason"
        )
        rows = [
            (
                "m-exact",
                1,
                "food",
                json.dumps({"items": ["shali_rice"], "portion": "usual"}),
                fmt(AT),
                fmt(AT),
                "exact",
                "UTC",
                fmt(AT),
                None,
                0,
                "manual",
                1,
                0,
                None,
                None,
                None,
                0,
                None,
            ),
            (
                "m-within",
                1,
                "food",
                json.dumps({"items": ["mudga"], "portion": "small"}),
                fmt(AT - timedelta(minutes=15)),
                fmt(AT + timedelta(minutes=15)),
                "within_30min",
                "UTC",
                fmt(AT + timedelta(seconds=1)),
                None,
                0,
                "manual",
                1,
                0,
                None,
                None,
                None,
                0,
                None,
            ),
            (
                "m-part",
                1,
                "food",
                json.dumps({"items": ["barley"], "portion": "large"}),
                fmt(datetime(2030, 3, 8, 9, 0, tzinfo=UTC)),
                fmt(datetime(2030, 3, 8, 13, 0, tzinfo=UTC)),
                "part_of_day",
                "UTC",
                fmt(AT + timedelta(seconds=2)),
                None,
                0,
                "import",
                1,
                0,
                None,
                None,
                None,
                0,
                None,
            ),
            (
                "m-span",
                1,
                "food",
                json.dumps(
                    {
                        "items": ["wheat"],
                        "portion": "usual",
                        "span": {"mode": "typical", "days_off": 1},
                    }
                ),
                fmt(datetime(2030, 3, 1, 0, 0, tzinfo=UTC)),
                fmt(datetime(2030, 3, 8, 0, 0, tzinfo=UTC)),
                "day_span",
                "UTC",
                fmt(AT + timedelta(seconds=3)),
                None,
                0,
                "manual",
                1,
                0,
                None,
                None,
                None,
                0,
                None,
            ),
            (
                "d-sleep",
                1,
                "sleep",
                json.dumps({"quality": 4}),
                fmt(datetime(2030, 3, 7, 23, 0, tzinfo=UTC)),
                fmt(datetime(2030, 3, 8, 7, 0, tzinfo=UTC)),
                "exact",
                "UTC",
                fmt(AT + timedelta(seconds=4)),
                None,
                0,
                "draft",
                0,
                0,
                "hc:sleep:1",
                fmt(AT + timedelta(seconds=4)),
                "com.example.watch",
                0,
                None,
            ),
            (
                "p-steps",
                1,
                "steps",
                json.dumps({"count": 4200}),
                fmt(datetime(2030, 3, 8, 8, 0, tzinfo=UTC)),
                fmt(datetime(2030, 3, 8, 9, 0, tzinfo=UTC)),
                "exact",
                "UTC",
                fmt(AT + timedelta(seconds=5)),
                None,
                0,
                "passive",
                1,
                0,
                "hc:steps:1",
                fmt(AT + timedelta(seconds=5)),
                "com.example.watch",
                0,
                None,
            ),
        ]
        for row in rows:
            conn.execute(
                f"INSERT INTO entry_versions ({cols}) VALUES ({','.join('?' * 19)})",
                row,
            )
        conn.execute("INSERT INTO local_state (key, value) VALUES ('db_id', 'v13-instance-id')")
    finally:
        conn.close()


def test_schema_version_is_current() -> None:
    assert SCHEMA_VERSION == 15


@pytest.mark.parametrize("start_version", [9, 10, 11, 12, 13])
def test_migrate_legacy_versions_to_v14(tmp_path: Path, start_version: int) -> None:
    path = tmp_path / f"v{start_version}.db"
    if start_version == 13:
        _seed_v13_entries(path)
    else:
        _build_at(path, start_version)

    with Store(str(path), clock=lambda: AT + timedelta(days=1)) as store:
        assert store.connection.execute("PRAGMA user_version").fetchone()[0] == 15
        cols = {r[1] for r in store.connection.execute("PRAGMA table_info(entry_versions)")}
        assert {"time_shape", "time_meta"} <= cols
        assert _trigger_names(store.connection, "local_state") == EXPECTED_RECEIPT_TRIGGERS
        assert "entry_versions_no_update" in _trigger_names(store.connection, "entry_versions")
        assert "entry_versions_no_delete" in _trigger_names(store.connection, "entry_versions")

        if start_version == 13:
            assert store.db_id == "v13-instance-id"
            for entry_id in ("m-exact", "m-within", "m-part", "m-span", "d-sleep", "p-steps"):
                e = store.history(entry_id)[-1]
                assert e.time_shape == "instant"
                assert e.time_meta is None


def test_interrupted_v13_to_v14_migration_rolls_back(tmp_path: Path) -> None:
    path = tmp_path / "partial.db"
    _seed_v13_entries(path)
    conn = sqlite3.connect(str(path), isolation_level=None)
    try:
        # Simulate pre-existing time_shape column causing ALTER TABLE in _V14 to abort.
        conn.execute(
            "ALTER TABLE entry_versions ADD COLUMN time_shape TEXT NOT NULL DEFAULT 'instant'"
        )
    finally:
        conn.close()

    with pytest.raises(sqlite3.OperationalError):
        Store(str(path))

    check = sqlite3.connect(str(path))
    try:
        assert check.execute("PRAGMA user_version").fetchone()[0] == 13
        cols = {r[1] for r in check.execute("PRAGMA table_info(entry_versions)")}
        assert "time_meta" not in cols
        assert _trigger_names(check, "local_state") == set()
        assert check.execute("SELECT COUNT(*) FROM entry_versions").fetchone()[0] == 6
    finally:
        check.close()


def test_v14_downgrade_refused_on_open_inspect_restore_and_snapshot(tmp_path: Path) -> None:
    v14_path = tmp_path / "v14.db"
    with Store(str(v14_path), clock=lambda: AT) as store:
        store.record("note", {"text": "synthetic"}, AT, "exact", "manual", "UTC")

    # Simulate an older v13 engine attempting to open/migrate v14.
    raw = sqlite3.connect(str(v14_path))
    try:
        orig = schema_mod.SCHEMA_VERSION
        schema_mod.SCHEMA_VERSION = 13
        try:
            with pytest.raises(SchemaTooNewError):
                migrate(raw)
        finally:
            schema_mod.SCHEMA_VERSION = orig
        assert raw.execute("PRAGMA user_version").fetchone()[0] == 15
    finally:
        raw.close()

    # A future schema is refused by backup.snapshot(source=...), preserving existing dest.
    newer_path = tmp_path / "newer.db"
    _build_at(newer_path, SCHEMA_VERSION)
    c = sqlite3.connect(str(newer_path), isolation_level=None)
    try:
        c.execute(f"PRAGMA user_version = {SCHEMA_VERSION + 1}")
    finally:
        c.close()

    dest = tmp_path / "existing.gunabak"
    sentinel = b"KEEP-EXISTING-SNAPSHOT"
    dest.write_bytes(sentinel)
    with pytest.raises(SchemaTooNewError):
        backup.snapshot(str(dest), source=str(newer_path))
    assert dest.read_bytes() == sentinel

    with pytest.raises(SchemaTooNewError):
        backup.inspect(str(newer_path))

    with Store(str(tmp_path / "live.db"), clock=lambda: AT) as live:
        with pytest.raises(SchemaTooNewError):
            backup.restore(live, str(newer_path))
        assert live.current("note") == []


def test_v14_export_backup_restore_and_future_variations_round_trip(tmp_path: Path) -> None:
    live_path = tmp_path / "live.db"
    snap_path = tmp_path / "snap.gunabak"
    target_path = tmp_path / "target.db"
    future_payload = {
        "items": ["shali_rice"],
        "portion": "small",
        "item_keys": ["K1"],
        "variations": {"version": 2, "observations": [{"custom": "future"}]},
    }
    with Store(str(live_path), clock=lambda: AT) as store:
        live_db_id = store.db_id
        # Seed a real v14 sparse meal + receipt + a future variations.version=2 row.
        res = store.save_manual_meal(
            instance=live_db_id,
            action_id="act-mig-1",
            intent="ate",
            occurred=(AT, AT),
            precision="exact",
            tz="UTC",
            payload={},
        )
        # Seed future v2 variations directly (v1 writer preserves it read-only on edit).
        store.connection.execute(
            "INSERT INTO entry_versions ("
            "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
            "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
            "source_modified_at, source_origin, draft_incomplete, retract_reason, "
            "time_shape, time_meta"
            ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            (
                "future-v2",
                1,
                "food",
                json.dumps(future_payload, separators=(",", ":")),
                fmt(AT),
                fmt(AT),
                "exact",
                "UTC",
                fmt(AT),
                None,
                0,
                "manual",
                1,
                0,
                None,
                None,
                None,
                0,
                None,
                "instant",
                None,
            ),
        )
        dumped = export.dump(store, {"schema_version": SCHEMA_VERSION}, now=AT)
        assert not (set(dumped["tables"]) & LOCAL_ONLY_TABLES)
        ev_rows = dumped["tables"]["entry_versions"]
        meal_row = next(r for r in ev_rows if r["entry_id"] == res["entry_id"])
        assert meal_row["time_shape"] == "instant"
        assert meal_row["time_meta"] is None
        future_row = next(r for r in ev_rows if r["entry_id"] == "future-v2")
        assert json.loads(future_row["payload"]) == future_payload
        dumped_text = json.dumps(dumped)
        assert "act-mig-1" not in dumped_text
        assert "diary_action_secret" not in dumped_text
        assert "diary_action:" not in dumped_text

        snap = backup.snapshot(str(snap_path), store=store)
        assert snap["schema_version"] == 15

    raw_bytes = snap_path.read_bytes()
    assert b"act-mig-1" not in raw_bytes
    assert b"diary_action_secret" not in raw_bytes

    with Store(str(target_path), clock=lambda: AT + timedelta(days=1)) as target:
        old_target_id = target.db_id
        restored = backup.restore(target, str(snap_path))
        assert restored["schema_version"] == 15
        assert target.db_id != live_db_id
        assert target.db_id != old_target_id
        assert _trigger_names(target.connection, "local_state") == EXPECTED_RECEIPT_TRIGGERS
        assert target.history("future-v2")[-1].payload == future_payload
        assert target.history(res["entry_id"])[-1].time_shape == "instant"
        # Old receipt is wiped; stale instance rejected BEFORE lookup.
        assert target.diary_action("act-mig-1") is None


def test_public_extraction_schema_isolated_from_v14_fields() -> None:
    root = Path(__file__).resolve().parents[2]
    src = root / "data" / "generated" / "recording" / "public_extraction_schema.json"
    pkg = root / "engine" / "src" / "guna_engine" / "data" / "public_extraction_schema.json"
    src_bytes = src.read_bytes()
    assert src_bytes == pkg.read_bytes()
    # Hash with LF endings, so a Windows checkout gives the same answer as CI.
    lf_bytes = src_bytes.replace(b"\r\n", b"\n")
    assert hashlib.sha256(lf_bytes).hexdigest()[:12].upper() == "AD5C688071E9"
    text = src_bytes.decode("utf-8")
    for forbidden in ("time_shape", "time_meta", "action_id", "diary_action", "diary.save_meal"):
        assert forbidden not in text
