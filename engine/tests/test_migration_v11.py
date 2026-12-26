"""v10 -> v11 coordinated migration (G-MIG-1, G-RULE-1) and compatibility tests."""

from __future__ import annotations

import json
import sqlite3
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from guna_engine import backup, bridge
from guna_engine.kinds import PayloadError, validate_incomplete
from guna_engine.store import Store, schema
from guna_engine.store.schema import SCHEMA_VERSION, SchemaTooNewError, migrate

START = datetime(2030, 1, 2, 8, 0, tzinfo=UTC)
COLS = (
    "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
    "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
    "source_modified_at"
)


def _v10(path: Path) -> None:
    conn = sqlite3.connect(path, isolation_level=None)
    try:
        for version, script in enumerate(schema.MIGRATIONS[:10]):
            conn.executescript(f"BEGIN;\n{script}\nPRAGMA user_version = {version + 1};\nCOMMIT;")
    finally:
        conn.close()


def _at(minutes: int = 0) -> str:
    return (START + timedelta(minutes=minutes)).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def _insert(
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
    )
    conn.execute(f"INSERT INTO entry_versions ({COLS}) VALUES ({','.join('?' * 16)})", values)


def _legacy_db(path: Path) -> None:
    _v10(path)
    conn = sqlite3.connect(path, isolation_level=None)
    try:
        _insert(conn, "manual-1", 1, "note", {"text": "Synthetic note"}, logged_at=_at(0))
        _insert(conn, "edited-mood", 1, "mood_moment", {"mood": 1, "energy": 1}, logged_at=_at(1))
        _insert(
            conn,
            "edited-mood",
            2,
            "mood_moment",
            {"mood": 2, "energy": 1},
            supersedes=1,
            logged_at=_at(2),
        )
        _insert(
            conn,
            "draft-sleep",
            1,
            "sleep",
            {},
            source="draft",
            confirmed=False,
            external_ref="hc:sleep:r1",
            source_modified_at=_at(3),
            logged_at=_at(3),
        )
        _insert(
            conn,
            "confirmed-sleep",
            1,
            "sleep",
            {"quality": 4},
            source="draft",
            confirmed=True,
            external_ref="hc:sleep:r2",
            logged_at=_at(4),
        )
        _insert(
            conn,
            "dismissed-sleep",
            1,
            "sleep",
            {},
            source="draft",
            confirmed=False,
            retracted=True,
            external_ref="hc:sleep:r3",
            logged_at=_at(5),
        )
        _insert(
            conn,
            "merged-draft",
            1,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            retracted=True,
            logged_at=_at(6),
        )
        legacy_ex = START + timedelta(hours=1)
        _insert(
            conn,
            "legacy-ex",
            1,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            source="draft",
            confirmed=False,
            external_ref="hc:exercise:r4",
            start=legacy_ex,
            end=legacy_ex,
            logged_at=_at(7),
        )
        _insert(
            conn,
            "legacy-ex-edited",
            1,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            source="draft",
            confirmed=False,
            start=legacy_ex,
            end=legacy_ex,
            logged_at=_at(8),
        )
        _insert(
            conn,
            "legacy-ex-edited",
            2,
            "exercise",
            {"type": "walk", "intensity": "vigorous"},
            source="draft",
            confirmed=False,
            supersedes=1,
            start=legacy_ex,
            end=legacy_ex,
            logged_at=_at(9),
        )
        _insert(
            conn,
            "confirmed-ex",
            1,
            "exercise",
            {"type": "walk", "intensity": "moderate"},
            source="draft",
            confirmed=True,
            start=legacy_ex,
            end=legacy_ex,
            logged_at=_at(10),
        )
        _insert(
            conn,
            "legacy-fa",
            1,
            "food_after",
            {"meal": "gone", "effects": ["heavy"]},
            logged_at=_at(11),
        )
        span_start = datetime(2030, 1, 1, tzinfo=UTC)
        span_end = datetime(2030, 1, 3, tzinfo=UTC)
        _insert(
            conn,
            "span-1",
            1,
            "food",
            {"items": ["Dish 1"], "portion": "usual", "span": {"mode": "typical"}},
            precision="day_span",
            start=span_start,
            end=span_end,
            logged_at=_at(12),
        )
        _insert(
            conn,
            "pending-food",
            1,
            "food",
            {"items": ["Dish 2"], "portion": "usual"},
            source="draft",
            confirmed=False,
            logged_at=_at(13),
        )
        # A raw confirmed exercise missing intensity (for the strict merge rollback test).
        _insert(conn, "bad-target", 1, "exercise", {"type": "walk"}, logged_at=_at(14))
        _insert(
            conn,
            "bad-draft",
            1,
            "exercise",
            {"type": "walk"},
            source="draft",
            confirmed=False,
            logged_at=_at(15),
        )
    finally:
        conn.close()


def test_v10_upgrades_intact_and_flags_only_legacy_moderate_drafts(tmp_path):
    path = tmp_path / "old.db"
    _legacy_db(path)
    assert SCHEMA_VERSION == 15
    with Store(str(path), clock=lambda: START + timedelta(days=1)) as store:
        assert store.connection.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
        # Every old row survives unchanged; provenance starts unknown (never invented).
        total = store.connection.execute("SELECT COUNT(*) FROM entry_versions").fetchone()[0]
        assert total == 16
        assert all(e.source_origin is None for e in store.current(include_spans=True))
        legacy = store.history("legacy-ex")[-1]
        assert legacy.draft_incomplete is True and legacy.payload == {
            "type": "walk",
            "intensity": "moderate",
        }
        # An explicitly edited draft keeps its later version valid (no forced re-ask).
        assert store.history("legacy-ex-edited")[-1].draft_incomplete is False
        confirmed = store.history("confirmed-ex")[-1]
        assert confirmed.confirmed and not confirmed.draft_incomplete
        assert confirmed.payload == {"type": "walk", "intensity": "moderate"}
        # Legacy invalid food_after link is preserved on read.
        assert store.history("legacy-fa")[-1].payload == {"meal": "gone", "effects": ["heavy"]}
        assert store.history("span-1")[-1].precision == "day_span"
        # Repeat import of an unchanged v10 passive record adds no version.
        status, entry = store.record_passive(
            "sleep",
            {},
            (START + timedelta(minutes=3), START + timedelta(minutes=3)),
            "hc:sleep:r1",
            START + timedelta(minutes=3),
            "UTC",
            source="draft",
        )
        assert status == "unchanged" and entry.version == 1
        # Dismissed drafts stay dismissed.
        assert store.history("dismissed-sleep")[-1].retracted is True
        assert store.history("merged-draft")[-1].retracted is True


def test_legacy_moderate_draft_needs_explicit_effort_and_confirm_is_strict(tmp_path):
    path = tmp_path / "old.db"
    _legacy_db(path)
    with Store(str(path), clock=lambda: START + timedelta(days=1)) as store:
        with pytest.raises(PayloadError) as err:
            store.confirm_draft("legacy-ex")
        assert err.value.field == "payload"
        with pytest.raises(PayloadError) as err:
            store.confirm_draft("legacy-ex", {"type": "walk", "intensity": "harder"})
        assert err.value.field == "intensity"
        confirmed = store.confirm_draft("legacy-ex", {"type": "walk", "intensity": "light"})
        assert confirmed.confirmed and not confirmed.draft_incomplete
        assert confirmed.payload == {"type": "walk", "intensity": "light"}
        history = store.history("legacy-ex")
        assert [v.version for v in history] == [1, 2]
        assert history[0].payload["intensity"] == "moderate"  # history untouched
        # A complete draft still confirms without a payload.
        assert store.confirm_draft("draft-sleep").confirmed is True
        # An untouched edited draft confirms with its explicit manual edit.
        edited = store.confirm_draft("legacy-ex-edited")
        assert edited.payload == {"type": "walk", "intensity": "vigorous"}


def test_new_incomplete_exercise_draft_is_draft_only_and_strictly_confirmed(tmp_path):
    with Store(str(tmp_path / "new.db"), clock=lambda: START + timedelta(days=1)) as store:
        # He may enter a walk whose effort he can't say; a source's record stays strict.
        store.record("exercise", {"type": "walk"}, START, "exact", "manual", "UTC")
        with pytest.raises(PayloadError):
            store.record_passive(
                "exercise",
                {"type": "walk"},
                (START, START),
                "hc:exercise:x",
                START,
                "UTC",
                source="draft",
            )
        with pytest.raises(ValueError):
            store.record_passive(
                "heart_rate",
                {"bpm_avg": 60},
                (START, START),
                "hc:heart_rate:x",
                START,
                "UTC",
                source="passive",
                incomplete=True,
            )
        with pytest.raises(ValueError):
            store.record_passive(
                "sleep",
                {},
                (START, START),
                "hc:sleep:x",
                START,
                "UTC",
                source="draft",
                origin=" ",
            )
        status, draft = store.record_passive(
            "exercise",
            {"type": "walk"},
            (START, START),
            "hc:exercise:new",
            START,
            "UTC",
            source="draft",
            origin="com.example.watch",
            incomplete=True,
        )
        assert status == "added" and draft.draft_incomplete and draft.confirmed is False
        assert draft.source_origin == "com.example.watch"
        moved_at = START + timedelta(hours=1)
        moved = store.edit(draft.entry_id, {"occurred": (moved_at, moved_at)})
        assert moved.draft_incomplete and moved.version == 2
        with pytest.raises(PayloadError):
            store.confirm_draft(draft.entry_id)
        done = store.confirm_draft(draft.entry_id, {"type": "walk", "intensity": "moderate"})
        assert done.confirmed and not done.draft_incomplete
        assert done.source_origin == "com.example.watch"
        assert done.payload == {"type": "walk", "intensity": "moderate"}
        with pytest.raises(PayloadError):
            store.edit(done.entry_id, {"payload": {"type": "walk"}})
        assert validate_incomplete("exercise", {"type": "walk"}) is None
        with pytest.raises(PayloadError):
            validate_incomplete("exercise", {"type": "walk", "colour": "red"})


def test_merge_strict_validation_rolls_back_on_invalid_result(tmp_path):
    path = tmp_path / "old.db"
    _legacy_db(path)
    with Store(str(path), clock=lambda: START + timedelta(days=1)) as store:
        with pytest.raises(PayloadError):
            store.merge_draft("bad-draft", "bad-target")
        assert any(d.entry_id == "bad-draft" for d in store.drafts())
        assert len(store.history("bad-target")) == 1
        target = store.record(
            "exercise", {"type": "run", "intensity": "light"}, START, "exact", "manual", "UTC"
        )
        _, draft = store.record_passive(
            "exercise",
            {"type": "walk"},
            (START, START),
            "hc:exercise:m",
            START,
            "UTC",
            source="draft",
            incomplete=True,
        )
        merged = store.merge_draft(draft.entry_id, target.entry_id)
        assert merged.payload == {"type": "run", "intensity": "light"}
        assert store.history(draft.entry_id)[-1].retracted is True


def test_backup_restore_migrates_v10_and_preserves_provenance(tmp_path):
    old = tmp_path / "old.db"
    _legacy_db(old)
    snap = tmp_path / "snap.gunabak"
    info = backup.snapshot(str(snap), source=str(old))
    assert info["schema_version"] == 10
    conn = sqlite3.connect(old)
    try:
        assert conn.execute("PRAGMA user_version").fetchone()[0] == 10
    finally:
        conn.close()

    with Store(str(tmp_path / "live.db"), clock=lambda: START + timedelta(days=1)) as store:
        result = backup.restore(store, str(snap))
        assert result["schema_version"] == SCHEMA_VERSION and result["from_schema_version"] == 10
        assert store.history("legacy-ex")[-1].draft_incomplete is True
        assert store.history("confirmed-ex")[-1].payload["intensity"] == "moderate"
        _, entry = store.record_passive(
            "steps",
            {"count": 10},
            (START, START),
            "hc:steps:s1",
            START,
            "UTC",
            source="passive",
            origin="com.example.watch",
        )
        assert entry.source_origin == "com.example.watch"
        again = tmp_path / "again.gunabak"
        assert backup.snapshot(str(again), store=store)["schema_version"] == SCHEMA_VERSION
        inspected = backup.inspect(str(again))
        assert inspected["schema_version"] == SCHEMA_VERSION and inspected["versions"] == 17


def test_interrupted_migration_rolls_back_and_prior_clients_fail_closed(tmp_path):
    path = tmp_path / "old.db"
    _legacy_db(path)
    conn = sqlite3.connect(path, isolation_level=None)
    conn.execute("ALTER TABLE entry_versions ADD COLUMN source_origin TEXT")
    conn.close()
    with pytest.raises(sqlite3.OperationalError):
        Store(str(path))
    conn = sqlite3.connect(path)
    try:
        assert conn.execute("PRAGMA user_version").fetchone()[0] == 10
        columns = {r[1] for r in conn.execute("PRAGMA table_info(entry_versions)")}
        assert "draft_incomplete" not in columns
        assert conn.execute("SELECT COUNT(*) FROM entry_versions").fetchone()[0] == 16
    finally:
        conn.close()

    fresh = tmp_path / "new.db"
    with Store(str(fresh)) as store:
        store.record("note", {"text": "kept"}, START, "exact", "manual", "UTC")
    conn = sqlite3.connect(fresh)
    try:
        original = schema.SCHEMA_VERSION
        schema.SCHEMA_VERSION = 10
        try:
            with pytest.raises(SchemaTooNewError):
                migrate(conn)
        finally:
            schema.SCHEMA_VERSION = original
        assert conn.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
        assert conn.execute("SELECT COUNT(*) FROM entry_versions").fetchone()[0] == 1
    finally:
        conn.close()

    future = tmp_path / "future.db"
    with Store(str(future)) as store:
        store.record("note", {"text": "future"}, START, "exact", "manual", "UTC")
    conn = sqlite3.connect(future)
    conn.execute(f"PRAGMA user_version = {SCHEMA_VERSION + 1}")
    conn.commit()
    conn.close()
    with Store(str(tmp_path / "target.db")) as store:
        store.record("note", {"text": "mine"}, START, "exact", "manual", "UTC")
        with pytest.raises(SchemaTooNewError):
            backup.restore(store, str(future))
        assert [e.payload["text"] for e in store.current("note")] == ["mine"]


def test_dismissed_draft_is_not_revived_by_a_later_import(tmp_path):
    with Store(str(tmp_path / "d.db"), clock=lambda: START + timedelta(days=1)) as store:
        _, draft = store.record_passive(
            "sleep",
            {"awakenings": 1},
            (START, START + timedelta(hours=1)),
            "hc:sleep:1",
            START + timedelta(hours=2),
            "UTC",
            source="draft",
        )
        store.retract(draft.entry_id)
        status, entry = store.record_passive(
            "sleep",
            {"awakenings": 1},
            (START, START + timedelta(hours=1)),
            "hc:sleep:1",
            START + timedelta(hours=3),
            "UTC",
            source="draft",
        )
        assert status == "unchanged" and entry.retracted is True
        assert store.drafts() == []
        assert len(store.history(draft.entry_id)) == 2


def test_bridge_exposes_provenance_and_optional_confirm_payload(tmp_path):
    def call(op: str, args: dict) -> dict:
        return json.loads(bridge.handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))

    previous = bridge._engine.store, bridge._engine.path
    bridge._engine.store, bridge._engine.path = None, None
    try:
        assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
        added = call(
            "store.record_passive",
            {
                "kind": "exercise",
                "payload": {"type": "walk"},
                "occurred": {
                    "start": "2030-01-02T08:00:00Z",
                    "end": "2030-01-02T08:30:00Z",
                    "tz": "UTC",
                },
                "external_ref": "hc:exercise:1",
                "modified_at": "2030-01-02T09:00:00Z",
                "source": "draft",
                "origin": "com.example.watch",
                "incomplete": True,
            },
        )
        assert added["ok"], added
        entry_id = added["result"]["entry_id"]
        history = call("store.history", {"entry_id": entry_id})
        entry = history["result"]["versions"][-1]
        assert entry["source_origin"] == "com.example.watch" and entry["draft_incomplete"] is True
        refused = call("store.confirm_draft", {"entry_id": entry_id})
        assert refused["error"]["code"] == "invalid_payload"
        done = call(
            "store.confirm_draft",
            {"entry_id": entry_id, "payload": {"type": "walk", "intensity": "light"}},
        )
        assert done["ok"] and done["result"]["confirmed"] is True
        assert done["result"]["draft_incomplete"] is False
        bad = call(
            "store.record_passive",
            {
                "kind": "sleep",
                "payload": {},
                "external_ref": "x",
                "modified_at": "2030-01-02T09:00:00Z",
                "incomplete": True,
            },
        )
        assert bad["error"]["code"] == "invalid_args"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous
