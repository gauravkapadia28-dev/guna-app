"""Group 1 regression tests: schema v13 retract_reason and passive reconciliation."""

from __future__ import annotations

import json
import sqlite3
from datetime import UTC, datetime, timedelta
from pathlib import Path

from guna_engine import backup, bridge
from guna_engine.store.schema import MIGRATIONS, SCHEMA_VERSION
from guna_engine.store.store import Store

T0 = datetime(2026, 1, 1, tzinfo=UTC)
DAY = (T0, T0 + timedelta(days=1))


def _call(op: str, **args: object) -> dict:
    return json.loads(bridge.handle(json.dumps({"v": 1, "op": op, "args": args})))


def _seed_at(path: Path, version: int) -> None:
    conn = sqlite3.connect(path, isolation_level=None)
    try:
        for idx, script in enumerate(MIGRATIONS[:version]):
            conn.executescript(f"BEGIN;\n{script}\nPRAGMA user_version = {idx + 1};\nCOMMIT;")
    finally:
        conn.close()


def test_documented_repro_delete_and_readd_restores_live_steps() -> None:
    """Exact reproduction from docs/recording-final-review-de06204.md §1."""
    s = Store(":memory:")
    try:
        ref = "hc:steps:day:2026-01-01"

        def put(count: int, revision: int):
            return s.record_passive(
                "steps",
                {"count": count},
                DAY,
                ref,
                T0 + timedelta(days=revision),
                "UTC",
                origin="example",
            )

        status1, v1 = put(10, 2)
        assert status1 == "added" and v1.version == 1 and not v1.retracted
        assert s.retract_external(ref) == 1
        assert s.current("steps") == []

        status2, row = put(20, 3)
        assert status2 == "updated"
        assert not row.retracted and row.retract_reason is None
        assert row.payload["count"] == 20
        assert [e.payload["count"] for e in s.current("steps")] == [20]

        history = s.history(row.entry_id)
        assert [h.version for h in history] == [1, 2, 3]
        assert history[0].payload == {"count": 10} and history[0].retract_reason is None
        assert history[1].retracted is True and history[1].retract_reason == "external"
        assert history[2].retracted is False and history[2].payload == {"count": 20}

        # Repeated read is idempotent.
        status3, row3 = put(20, 3)
        assert status3 == "unchanged" and row3.version == 3 and not row3.retracted
    finally:
        s.close()


def test_priority_reversal_a_b_a_with_unchanged_modified_at() -> None:
    s = Store(":memory:")
    try:
        mod = T0 + timedelta(hours=12)
        ref_a = "hc:hrv:a1"
        ref_b = "hc:hrv:b1"

        st, a1 = s.record_passive("hrv", {"rmssd_ms": 50.0}, T0, ref_a, mod, "UTC", origin="com.a")
        assert st == "added" and not a1.retracted

        # Priority flips A -> B.
        assert s.retract_external(ref_a) == 1
        s.record_passive("hrv", {"rmssd_ms": 62.0}, T0, ref_b, mod, "UTC", origin="com.b")
        assert [(e.external_ref, e.source_origin) for e in s.current("hrv")] == [(ref_b, "com.b")]

        # Priority flips B -> A with exact same upstream modified_at.
        assert s.retract_external(ref_b) == 1
        st_back, a3 = s.record_passive(
            "hrv", {"rmssd_ms": 50.0}, T0, ref_a, mod, "UTC", origin="com.a"
        )
        assert st_back == "updated" and not a3.retracted and a3.version == 3
        assert [
            (e.external_ref, e.source_origin, e.payload["rmssd_ms"]) for e in s.current("hrv")
        ] == [(ref_a, "com.a", 50.0)]

        # Idempotent repeat read.
        assert (
            s.record_passive("hrv", {"rmssd_ms": 50.0}, T0, ref_a, mod, "UTC", origin="com.a")[0]
            == "unchanged"
        )
    finally:
        s.close()


def test_changed_buckets_retract_and_reappear_without_stale_overwrite() -> None:
    s = Store(":memory:")
    try:
        base = "hc:heart_rate:r1"
        b1 = f"{base}:100"
        b2 = f"{base}:1000"
        s.record_passive(
            "heart_rate",
            {"bpm_min": 60, "bpm_avg": 60, "bpm_max": 60, "samples": 4},
            (T0, T0 + timedelta(minutes=15)),
            b1,
            T0 + timedelta(hours=2),
            "UTC",
            origin="com.watch",
        )
        s.record_passive(
            "heart_rate",
            {"bpm_min": 70, "bpm_avg": 70, "bpm_max": 70, "samples": 4},
            (T0 + timedelta(minutes=15), T0 + timedelta(minutes=30)),
            b2,
            T0 + timedelta(hours=2),
            "UTC",
            origin="com.watch",
        )
        # Bucket b1 disappears; b2 stays live.
        assert s.retract_external(base, keep=(b2,)) == 1
        assert [e.external_ref for e in s.current("heart_rate")] == [b2]

        # Stale older update to b1 must NOT revive b1.
        st_stale, stale_row = s.record_passive(
            "heart_rate",
            {"bpm_min": 99, "bpm_avg": 99, "bpm_max": 99, "samples": 1},
            (T0, T0 + timedelta(minutes=15)),
            b1,
            T0 + timedelta(hours=1),
            "UTC",
            origin="com.watch",
        )
        assert st_stale == "unchanged" and stale_row.retracted

        # Conflicting payload at the same modified_at must NOT revive b1.
        st_same_mod, conflict_row = s.record_passive(
            "heart_rate",
            {"bpm_min": 88, "bpm_avg": 88, "bpm_max": 88, "samples": 1},
            (T0, T0 + timedelta(minutes=15)),
            b1,
            T0 + timedelta(hours=2),
            "UTC",
            origin="com.watch",
        )
        assert st_same_mod == "unchanged" and conflict_row.retracted

        # Legitimate bucket b1 reappears at same modified_at and payload.
        st_revive, revived = s.record_passive(
            "heart_rate",
            {"bpm_min": 60, "bpm_avg": 60, "bpm_max": 60, "samples": 4},
            (T0, T0 + timedelta(minutes=15)),
            b1,
            T0 + timedelta(hours=2),
            "UTC",
            origin="com.watch",
        )
        assert st_revive == "updated" and not revived.retracted
        assert sorted(e.external_ref for e in s.current("heart_rate")) == [b1, b2]
    finally:
        s.close()


def test_user_dismissal_confirmation_and_manual_edit_are_never_revived_or_overwritten() -> None:
    s = Store(":memory:")
    try:
        # 1. User-dismissed draft stays retracted even on newer source revision.
        _, draft = s.record_passive(
            "sleep",
            {},
            (T0, T0 + timedelta(hours=7)),
            "hc:sleep:d1",
            T0 + timedelta(hours=8),
            "UTC",
            source="draft",
            origin="com.watch",
        )
        s.retract(draft.entry_id)
        assert s.history(draft.entry_id)[-1].retract_reason == "user"
        st, row = s.record_passive(
            "sleep",
            {"awakenings": 2},
            (T0, T0 + timedelta(hours=7)),
            "hc:sleep:d1",
            T0 + timedelta(hours=12),
            "UTC",
            source="draft",
            origin="com.watch",
        )
        assert st == "unchanged" and row.retracted and row.retract_reason == "user"
        assert s.drafts() == []

        # 2. User-retracted passive row stays retracted.
        _, steps = s.record_passive(
            "steps",
            {"count": 100},
            DAY,
            "hc:steps:u1",
            T0 + timedelta(days=1),
            "UTC",
            origin="com.watch",
        )
        s.retract(steps.entry_id)
        st2, row2 = s.record_passive(
            "steps",
            {"count": 200},
            DAY,
            "hc:steps:u1",
            T0 + timedelta(days=2),
            "UTC",
            origin="com.watch",
        )
        assert st2 == "unchanged" and row2.retracted and row2.retract_reason == "user"

        # 3. Manually edited passive row is neither retracted by retract_external nor overwritten.
        _, edited_steps = s.record_passive(
            "steps",
            {"count": 50},
            DAY,
            "hc:steps:e1",
            T0 + timedelta(days=1),
            "UTC",
            origin="com.watch",
        )
        s.edit(edited_steps.entry_id, {"payload": {"count": 75}})
        assert s.retract_external("hc:steps:e1") == 0
        st3, row3 = s.record_passive(
            "steps",
            {"count": 999},
            DAY,
            "hc:steps:e1",
            T0 + timedelta(days=3),
            "UTC",
            origin="com.watch",
        )
        assert st3 == "unchanged" and not row3.retracted and row3.payload == {"count": 75}

        # 4. Confirmed draft stays confirmed and untouched.
        _, confirmed = s.record_passive(
            "sleep",
            {},
            (T0, T0 + timedelta(hours=6)),
            "hc:sleep:c1",
            T0 + timedelta(hours=7),
            "UTC",
            source="draft",
            origin="com.watch",
        )
        s.confirm_draft(confirmed.entry_id, {"quality": 4})
        assert s.retract_external("hc:sleep:c1") == 0
        st4, row4 = s.record_passive(
            "sleep",
            {"awakenings": 3},
            (T0, T0 + timedelta(hours=6)),
            "hc:sleep:c1",
            T0 + timedelta(hours=10),
            "UTC",
            source="draft",
            origin="com.watch",
        )
        assert st4 == "unchanged" and row4.confirmed and row4.payload == {"quality": 4}
    finally:
        s.close()


def test_legacy_v12_retracted_rows_default_to_preserving_user_intent(tmp_path: Path) -> None:
    path = tmp_path / "v12.db"
    _seed_at(path, 12)
    conn = sqlite3.connect(path, isolation_level=None)
    try:
        conn.execute(
            "INSERT INTO entry_versions (entry_id, version, kind, payload, occurred_start, "
            "occurred_end, precision, tz, logged_at, supersedes, retracted, source, confirmed, "
            "backfilled, external_ref, source_modified_at, source_origin, draft_incomplete) "
            "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            (
                "legacy-steps",
                1,
                "steps",
                json.dumps({"count": 10}),
                T0.strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
                (T0 + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
                "exact",
                "UTC",
                (T0 + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
                None,
                0,
                "passive",
                1,
                0,
                "hc:steps:day:2026-01-01",
                (T0 + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
                "example",
                0,
            ),
        )
        conn.execute(
            "INSERT INTO entry_versions (entry_id, version, kind, payload, occurred_start, "
            "occurred_end, precision, tz, logged_at, supersedes, retracted, source, confirmed, "
            "backfilled, external_ref, source_modified_at, source_origin, draft_incomplete) "
            "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            (
                "legacy-steps",
                2,
                "steps",
                json.dumps({"count": 10}),
                T0.strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
                (T0 + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
                "exact",
                "UTC",
                (T0 + timedelta(days=2)).strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
                1,
                1,
                "passive",
                1,
                0,
                "hc:steps:day:2026-01-01",
                None,
                "example",
                0,
            ),
        )
    finally:
        conn.close()

    assert SCHEMA_VERSION == 15
    with Store(str(path)) as store:
        assert store.connection.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
        latest = store.history("legacy-steps")[-1]
        assert latest.retracted is True and latest.retract_reason is None
        status, row = store.record_passive(
            "steps",
            {"count": 20},
            DAY,
            "hc:steps:day:2026-01-01",
            T0 + timedelta(days=3),
            "UTC",
            origin="example",
        )
        assert status == "unchanged" and row.retracted is True

    # Backup and restore preserve schema v13 and retract_reason metadata.
    snap = tmp_path / "snap.db"
    restored = tmp_path / "restored.db"
    with Store(str(path)) as store:
        store.record_passive(
            "steps",
            {"count": 5},
            DAY,
            "hc:steps:r2",
            T0 + timedelta(days=1),
            "UTC",
            origin="example",
        )
        store.retract_external("hc:steps:r2")
        assert backup.snapshot(str(snap), store=store)["schema_version"] == SCHEMA_VERSION
    with Store(str(restored)) as dest:
        info = backup.restore(dest, str(snap))
        assert info["schema_version"] == SCHEMA_VERSION
        assert dest.history("legacy-steps")[-1].retract_reason is None
        r2_entry = dest.live_by_external_ref("hc:steps:r2")
        assert r2_entry is None
        status, revived = dest.record_passive(
            "steps",
            {"count": 8},
            DAY,
            "hc:steps:r2",
            T0 + timedelta(days=2),
            "UTC",
            origin="example",
        )
        assert status == "updated" and not revived.retracted and revived.payload == {"count": 8}


def test_bridge_record_passive_reports_retracted_and_survives_restart(tmp_path: Path) -> None:
    db_path = str(tmp_path / "bridge.db")
    assert _call("engine.open", path=db_path)["ok"]
    occ = {"start": "2026-01-01T00:00:00Z", "end": "2026-01-02T00:00:00Z", "tz": "UTC"}
    r1 = _call(
        "store.record_passive",
        kind="steps",
        payload={"count": 10},
        occurred=occ,
        external_ref="hc:steps:day:2026-01-01",
        modified_at="2026-01-03T00:00:00Z",
        origin="example",
    )["result"]
    assert r1["status"] == "added" and r1["retracted"] is False

    # User dismissal reports retracted=True over bridge so Android will not mark provenance live.
    assert _call("store.retract", entry_id=r1["entry_id"])["ok"]
    r_user = _call(
        "store.record_passive",
        kind="steps",
        payload={"count": 20},
        occurred=occ,
        external_ref="hc:steps:day:2026-01-01",
        modified_at="2026-01-04T00:00:00Z",
        origin="example",
    )["result"]
    assert r_user["status"] == "unchanged" and r_user["retracted"] is True

    # External retraction survives reopening a fresh Store instance and revives on re-add.
    ext_ref = "hc:steps:day:2026-01-02"
    occ2 = {"start": "2026-01-02T00:00:00Z", "end": "2026-01-03T00:00:00Z", "tz": "UTC"}
    _call(
        "store.record_passive",
        kind="steps",
        payload={"count": 100},
        occurred=occ2,
        external_ref=ext_ref,
        modified_at="2026-01-03T00:00:00Z",
        origin="example",
    )
    assert _call("store.retract_external", external_ref=ext_ref)["result"]["retracted"] == 1
    with Store(db_path) as reopened:
        st, revived = reopened.record_passive(
            "steps",
            {"count": 150},
            (T0 + timedelta(days=1), T0 + timedelta(days=2)),
            ext_ref,
            T0 + timedelta(days=4),
            "UTC",
            origin="example",
        )
        assert st == "updated" and not revived.retracted and revived.payload == {"count": 150}
