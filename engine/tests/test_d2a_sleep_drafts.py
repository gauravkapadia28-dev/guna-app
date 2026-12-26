"""D2a engine regression tests: atomic sleep draft correction, confirmation, and merge guards."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from guna_engine import bridge
from guna_engine.kinds import PayloadError
from guna_engine.sleep_bouts import sleep_awakenings
from guna_engine.sleep_time import has_precise_sleep_interval
from guna_engine.store import ConflictError, Store

WATCH_START = datetime(2026, 3, 7, 22, 30, tzinfo=UTC)
WATCH_END = datetime(2026, 3, 8, 7, 30, tzinfo=UTC)
WATCH_MOD = datetime(2026, 3, 8, 7, 35, tzinfo=UTC)
WATCH_REF = "hc:sleep:synth-20260307-1"
WATCH_ORIGIN = "com.example.watch"

CORR_START = datetime(2026, 3, 7, 23, 15, tzinfo=UTC)
CORR_END = datetime(2026, 3, 8, 6, 45, tzinfo=UTC)
BOUT_0200 = {
    "start": "2026-03-08T02:00:00Z",
    "end": "2026-03-08T02:45:00Z",
    "from": "manual",
}
BOUT_0650 = {
    "start": "2026-03-08T06:50:00Z",
    "end": "2026-03-08T07:00:00Z",
    "from": "health_connect",
}


def _call(op: str, **args: object) -> dict:
    return json.loads(bridge.handle(json.dumps({"v": 1, "op": op, "args": args})))


def _seed_watch_draft(store: Store, payload: dict | None = None, ref: str = WATCH_REF):
    status, draft = store.record_passive(
        "sleep",
        {} if payload is None else payload,
        (WATCH_START, WATCH_END),
        ref,
        WATCH_MOD,
        "UTC",
        source="draft",
        origin=WATCH_ORIGIN,
    )
    assert status == "added"
    return draft


def test_save_draft_changes_preserves_unconfirmed_draft_and_history() -> None:
    """Separate 'Save draft changes' (store.edit w/ expected_version) keeps draft unconfirmed."""
    with Store(":memory:") as store:
        v1 = _seed_watch_draft(store)
        v2 = store.edit(
            v1.entry_id,
            {
                "occurred": (CORR_START, CORR_END),
                "precision": "exact",
                "tz": "UTC",
                "payload": {"wake_bouts": [BOUT_0200]},
            },
            expected_version=1,
        )
        assert v2.version == 2
        assert v2.confirmed is False
        assert v2.source == "draft"
        assert v2.external_ref == WATCH_REF
        assert v2.source_origin == WATCH_ORIGIN
        assert v2.source_modified_at is None
        assert (v2.occurred_start, v2.occurred_end) == (CORR_START, CORR_END)
        assert v2.payload == {"wake_bouts": [BOUT_0200]}
        assert store.current("sleep") == []
        assert [e.entry_id for e in store.drafts()] == [v1.entry_id]

        hist = store.history(v1.entry_id)
        assert [h.version for h in hist] == [1, 2]
        assert (hist[0].occurred_start, hist[0].occurred_end) == (WATCH_START, WATCH_END)
        assert hist[0].source_modified_at == WATCH_MOD


def test_confirm_draft_single_transaction_corrects_time_and_payload() -> None:
    """Single-tx 'Confirm sleep' writes v2 confirmed=True preserving external_ref and v1 history."""
    with Store(":memory:") as store:
        v1 = _seed_watch_draft(store)
        v2 = store.confirm_draft(
            v1.entry_id,
            {"quality": 3, "wake_bouts": [BOUT_0200]},
            expected_version=1,
            occurred=(CORR_START, CORR_END),
            precision="exact",
            tz="UTC",
        )
        assert v2.version == 2
        assert v2.supersedes == 1
        assert v2.confirmed is True
        assert v2.source == "draft"
        assert v2.external_ref == WATCH_REF
        assert v2.source_origin == WATCH_ORIGIN
        assert v2.source_modified_at is None
        assert (v2.occurred_start, v2.occurred_end) == (CORR_START, CORR_END)
        assert v2.precision == "exact"
        assert v2.tz == "UTC"
        assert v2.payload == {"quality": 3, "wake_bouts": [BOUT_0200]}
        assert sleep_awakenings(v2) == 1
        assert has_precise_sleep_interval(v2) is True

        assert store.drafts() == []
        assert [e.version for e in store.current("sleep")] == [2]
        hist = store.history(v1.entry_id)
        assert [h.version for h in hist] == [1, 2]
        assert (hist[0].occurred_start, hist[0].occurred_end) == (WATCH_START, WATCH_END)
        assert hist[0].confirmed is False
        assert hist[0].logged_at < hist[1].logged_at


def test_confirm_draft_defaults_precision_tz_and_occurred_from_previous() -> None:
    with Store(":memory:") as store:
        v1 = _seed_watch_draft(store)
        v2 = store.confirm_draft(
            v1.entry_id,
            {"quality": 4},
            expected_version=1,
            occurred=(CORR_START, CORR_END),
        )
        assert v2.precision == v1.precision == "exact"
        assert v2.tz == v1.tz == "UTC"
        assert (v2.occurred_start, v2.occurred_end) == (CORR_START, CORR_END)


def test_confirm_draft_rejects_shortened_session_excluding_wake_bout_atomically() -> None:
    """Shortening to 23:15-06:45 with bout 06:50-07:00 fails cleanly naming the bout."""
    with Store(":memory:") as store:
        v1 = _seed_watch_draft(store, payload={"wake_bouts": [BOUT_0200, BOUT_0650]})
        with pytest.raises(PayloadError) as exc:
            store.confirm_draft(
                v1.entry_id,
                expected_version=1,
                occurred=(CORR_START, CORR_END),
            )
        assert exc.value.field == "wake_bouts"
        assert "2026-03-08T06:50:00Z" in exc.value.message
        assert "2026-03-08T07:00:00Z" in exc.value.message
        # Zero new versions written, draft still unconfirmed.
        hist = store.history(v1.entry_id)
        assert len(hist) == 1
        assert hist[0].confirmed is False
        assert hist[0].source_modified_at == WATCH_MOD
        assert [e.entry_id for e in store.drafts()] == [v1.entry_id]
        assert store.current("sleep") == []


def test_confirm_draft_preserves_distinct_awakening_states_and_disagreement() -> None:
    cases = [
        ("missing", {}, None),
        ("explicit_zero", {"awakenings": 0}, 0),
        ("empty_list", {"wake_bouts": []}, 0),
        ("disagreement", {"awakenings": 3, "wake_bouts": [BOUT_0200]}, 3),
    ]
    with Store(":memory:") as store:
        for idx, (label, payload, expected_count) in enumerate(cases):
            v1 = _seed_watch_draft(store, payload=payload, ref=f"{WATCH_REF}:{label}:{idx}")
            v2 = store.confirm_draft(
                v1.entry_id,
                payload,
                expected_version=1,
                occurred=(CORR_START, CORR_END),
            )
            assert v2.payload == payload
            assert sleep_awakenings(v2) == expected_count
            if label == "missing":
                assert "awakenings" not in v2.payload and "wake_bouts" not in v2.payload
            elif label == "explicit_zero":
                assert "awakenings" in v2.payload and "wake_bouts" not in v2.payload
            elif label == "empty_list":
                assert "awakenings" not in v2.payload and v2.payload["wake_bouts"] == []
            else:
                assert v2.payload["awakenings"] == 3 and len(v2.payload["wake_bouts"]) == 1


def test_confirm_draft_supports_within_30min_precision() -> None:
    with Store(":memory:") as store:
        v1 = _seed_watch_draft(store)
        v2 = store.confirm_draft(
            v1.entry_id,
            {"quality": 3},
            expected_version=1,
            occurred=(CORR_START, CORR_END),
            precision="within_30min",
            tz="UTC",
        )
        assert v2.precision == "within_30min"
        assert has_precise_sleep_interval(v2) is False
        assert (v2.occurred_start, v2.occurred_end) == (CORR_START, CORR_END)


def test_concurrent_version_bump_conflicts_on_edit_and_confirm() -> None:
    with Store(":memory:") as store:
        v1 = _seed_watch_draft(store)
        st, v2 = store.record_passive(
            "sleep",
            {"wake_bouts": [BOUT_0200]},
            (WATCH_START, WATCH_END + timedelta(minutes=15)),
            WATCH_REF,
            WATCH_MOD + timedelta(minutes=20),
            "UTC",
            source="draft",
            origin=WATCH_ORIGIN,
        )
        assert st == "updated" and v2.version == 2

        with pytest.raises(ConflictError):
            store.edit(
                v1.entry_id,
                {"occurred": (CORR_START, CORR_END)},
                expected_version=1,
            )
        with pytest.raises(ConflictError):
            store.confirm_draft(
                v1.entry_id,
                {"quality": 3},
                expected_version=1,
                occurred=(CORR_START, CORR_END),
            )
        hist = store.history(v1.entry_id)
        assert [h.version for h in hist] == [1, 2]
        assert hist[-1].confirmed is False
        assert hist[-1].source_modified_at == WATCH_MOD + timedelta(minutes=20)


def test_merge_draft_expected_version_guards() -> None:
    with Store(":memory:") as store:
        # Stale expected_draft_version -> ConflictError, 0 writes.
        target = store.record("sleep", {"quality": 4}, CORR_START, "exact", "manual", "UTC")
        draft = _seed_watch_draft(store, payload={"awakenings": 2}, ref="hc:sleep:m1")
        st, draft_v2 = store.record_passive(
            "sleep",
            {"awakenings": 3},
            (WATCH_START, WATCH_END),
            "hc:sleep:m1",
            WATCH_MOD + timedelta(minutes=5),
            "UTC",
            source="draft",
            origin=WATCH_ORIGIN,
        )
        assert st == "updated" and draft_v2.version == 2
        with pytest.raises(ConflictError):
            store.merge_draft(
                draft.entry_id,
                target.entry_id,
                expected_draft_version=1,
                expected_entry_version=1,
            )
        assert len(store.history(draft.entry_id)) == 2
        assert len(store.history(target.entry_id)) == 1
        assert store.drafts() != []

        # Stale expected_entry_version -> ConflictError, 0 writes.
        target_v2 = store.edit(target.entry_id, {"payload": {"quality": 5}})
        assert target_v2.version == 2
        with pytest.raises(ConflictError):
            store.merge_draft(
                draft.entry_id,
                target.entry_id,
                expected_draft_version=2,
                expected_entry_version=1,
            )
        assert len(store.history(draft.entry_id)) == 2
        assert len(store.history(target.entry_id)) == 2
        assert store.history(target.entry_id)[-1].payload == {"quality": 5}

        # Non-bool int validation.
        with pytest.raises(ValueError):
            store.merge_draft(draft.entry_id, target.entry_id, expected_draft_version=True)
        with pytest.raises(ValueError):
            store.merge_draft(draft.entry_id, target.entry_id, expected_entry_version=False)

        # Matching both versions succeeds atomically.
        merged = store.merge_draft(
            draft.entry_id,
            target.entry_id,
            expected_draft_version=2,
            expected_entry_version=2,
        )
        assert merged.version == 3
        assert merged.payload == {"quality": 5, "awakenings": 3}
        assert store.history(draft.entry_id)[-1].retracted is True

        # Omitted versions remain backwards-compatible.
        draft2 = _seed_watch_draft(store, payload={"nap": True}, ref="hc:sleep:m2")
        merged2 = store.merge_draft(draft2.entry_id, target.entry_id)
        assert merged2.version == 4
        assert merged2.payload == {"quality": 5, "awakenings": 3, "nap": True}


def test_sync_and_external_retraction_protect_edited_confirmed_and_dismissed_drafts() -> None:
    with Store(":memory:") as store:
        # Edited draft is not overwritten or retracted externally.
        edited = _seed_watch_draft(store, ref="hc:sleep:edited")
        store.edit(edited.entry_id, {"occurred": (CORR_START, CORR_END)}, expected_version=1)
        assert store.retract_external("hc:sleep:edited") == 0
        st, after = store.record_passive(
            "sleep",
            {"awakenings": 4},
            (WATCH_START, WATCH_END),
            "hc:sleep:edited",
            WATCH_MOD + timedelta(hours=1),
            "UTC",
            source="draft",
            origin=WATCH_ORIGIN,
        )
        assert st == "unchanged" and (after.occurred_start, after.occurred_end) == (
            CORR_START,
            CORR_END,
        )

        # Confirmed draft is not overwritten or retracted externally.
        conf = _seed_watch_draft(store, ref="hc:sleep:confirmed")
        store.confirm_draft(
            conf.entry_id,
            {"quality": 4},
            expected_version=1,
            occurred=(CORR_START, CORR_END),
        )
        assert store.retract_external("hc:sleep:confirmed") == 0
        st_c, after_c = store.record_passive(
            "sleep",
            {"awakenings": 2},
            (WATCH_START, WATCH_END),
            "hc:sleep:confirmed",
            WATCH_MOD + timedelta(hours=2),
            "UTC",
            source="draft",
            origin=WATCH_ORIGIN,
        )
        assert st_c == "unchanged" and after_c.confirmed is True

        # User-dismissed draft stays retracted forever on re-sync.
        dismissed = _seed_watch_draft(store, ref="hc:sleep:dismissed")
        store.retract(dismissed.entry_id, expected_version=1)
        st_d, after_d = store.record_passive(
            "sleep",
            {"awakenings": 1},
            (WATCH_START, WATCH_END),
            "hc:sleep:dismissed",
            WATCH_MOD + timedelta(hours=3),
            "UTC",
            source="draft",
            origin=WATCH_ORIGIN,
        )
        assert st_d == "unchanged" and after_d.retracted is True
        assert after_d.retract_reason == "user"

        # Untouched draft gets retract_reason='external' and can revive on re-sync.
        untouched = _seed_watch_draft(store, ref="hc:sleep:ext")
        assert store.retract_external("hc:sleep:ext") == 1
        assert store.history(untouched.entry_id)[-1].retract_reason == "external"
        st_e, revived = store.record_passive(
            "sleep",
            {},
            (WATCH_START, WATCH_END),
            "hc:sleep:ext",
            WATCH_MOD,
            "UTC",
            source="draft",
            origin=WATCH_ORIGIN,
        )
        assert st_e == "updated" and not revived.retracted


def test_restore_version_undoes_confirmation_and_rejects_reopening_retracted() -> None:
    with Store(":memory:") as store:
        v1 = _seed_watch_draft(store)
        v2 = store.confirm_draft(
            v1.entry_id,
            {"quality": 3, "wake_bouts": [BOUT_0200]},
            expected_version=1,
            occurred=(CORR_START, CORR_END),
        )
        v3 = store.restore_version(v1.entry_id, to_version=1, expected_version=v2.version)
        assert v3.version == 3
        assert v3.confirmed is False
        assert v3.source == "draft"
        assert (v3.occurred_start, v3.occurred_end) == (WATCH_START, WATCH_END)
        assert v3.source_modified_at == WATCH_MOD

        # Retracted entry cannot be reopened (owner decision 1).
        retracted = store.retract(v3.entry_id, expected_version=3)
        assert retracted.retracted is True
        with pytest.raises(ConflictError):
            store.restore_version(v1.entry_id, to_version=1, expected_version=4)


def test_bridge_confirm_draft_and_merge_draft_round_trips(tmp_path: Path) -> None:
    assert _call("engine.open", path=str(tmp_path / "d2a.db"))["ok"]
    occ_watch = {
        "start": "2026-03-07T22:30:00Z",
        "end": "2026-03-08T07:30:00Z",
        "tz": "UTC",
    }
    occ_corr = {
        "start": "2026-03-07T23:15:00Z",
        "end": "2026-03-08T06:45:00Z",
        "precision": "exact",
        "tz": "UTC",
    }
    draft = _call(
        "store.record_passive",
        kind="sleep",
        payload={},
        occurred=occ_watch,
        external_ref=WATCH_REF,
        modified_at="2026-03-08T07:35:00Z",
        source="draft",
        origin=WATCH_ORIGIN,
    )["result"]

    # Confirm with occurred + payload + expected_version in one bridge call.
    conf = _call(
        "store.confirm_draft",
        entry_id=draft["entry_id"],
        expected_version=draft["version"],
        occurred=occ_corr,
        payload={"quality": 3, "wake_bouts": [BOUT_0200]},
    )
    assert conf["ok"] is True
    res = conf["result"]
    assert res["version"] == 2
    assert res["confirmed"] is True
    assert res["occurred"]["start"] == "2026-03-07T23:15:00.000000Z"
    assert res["occurred"]["end"] == "2026-03-08T06:45:00.000000Z"
    assert res["occurred"]["precision"] == "exact"
    assert res["occurred"]["tz"] == "UTC"
    assert res["external_ref"] == WATCH_REF

    # Stale confirm via bridge returns conflict.
    stale_conf = _call(
        "store.confirm_draft",
        entry_id=draft["entry_id"],
        expected_version=1,
        occurred=occ_corr,
    )
    assert stale_conf["ok"] is False and stale_conf["error"]["code"] == "conflict"

    # Merge draft round-trip with expected_draft_version / expected_entry_version.
    draft2 = _call(
        "store.record_passive",
        kind="sleep",
        payload={"awakenings": 2},
        occurred=occ_watch,
        external_ref="hc:sleep:bridge-merge",
        modified_at="2026-03-08T07:40:00Z",
        source="draft",
        origin=WATCH_ORIGIN,
    )["result"]
    bad_ver = _call(
        "store.merge_draft",
        draft_id=draft2["entry_id"],
        entry_id=draft["entry_id"],
        expected_draft_version=0,
    )
    assert bad_ver["ok"] is False and bad_ver["error"]["code"] == "invalid_args"

    stale_merge = _call(
        "store.merge_draft",
        draft_id=draft2["entry_id"],
        entry_id=draft["entry_id"],
        expected_draft_version=1,
        expected_entry_version=1,
    )
    assert stale_merge["ok"] is False and stale_merge["error"]["code"] == "conflict"

    merged = _call(
        "store.merge_draft",
        draft_id=draft2["entry_id"],
        entry_id=draft["entry_id"],
        expected_draft_version=1,
        expected_entry_version=2,
    )
    assert merged["ok"] is True
    assert merged["result"]["version"] == 3
    assert merged["result"]["payload"]["awakenings"] == 2
