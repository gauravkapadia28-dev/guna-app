"""Group 2 regression tests: atomic compensating undo for morning ratings (de06204 #2)."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from guna_engine import bridge
from guna_engine.store import ConflictError, NotFoundError, Store

T0 = datetime(2026, 1, 1, 23, 0, tzinfo=UTC)
NIGHT = (T0, T0 + timedelta(hours=7))


def _wake_payload() -> dict:
    return {
        "awakenings": 2,
        "wake_bouts": [
            {
                "start": (T0 + timedelta(hours=2)).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "end": (T0 + timedelta(hours=2, minutes=5)).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "from": "health_connect",
            },
            {
                "start": (T0 + timedelta(hours=4)).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "end": (T0 + timedelta(hours=4, minutes=10)).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "from": "health_connect",
            },
        ],
    }


def _call(op: str, **args: object) -> dict:
    return json.loads(bridge.handle(json.dumps({"v": 1, "op": op, "args": args})))


def test_undo_morning_confirm_restores_watch_draft_and_allows_late_update(tmp_path: Path) -> None:
    """Repro from docs/recording-final-review-de06204.md §2, fixed with restore_version."""
    db_path = tmp_path / "morning.db"
    ref = "hc:sleep:s1"
    wake = _wake_payload()
    with Store(str(db_path)) as store:
        _, draft = store.record_passive(
            "sleep",
            wake,
            NIGHT,
            ref,
            T0 + timedelta(hours=8),
            "UTC",
            source="draft",
            origin="com.watch",
        )
        confirmed = store.confirm_draft(
            draft.entry_id, {**draft.payload, "quality": 4}, expected_version=draft.version
        )
        assert confirmed.version == 2 and confirmed.confirmed is True
        assert [e.entry_id for e in store.current("sleep")] == [draft.entry_id]

        # Undo restores unconfirmed draft with source linkage, wake bouts and modified_at.
        restored = store.restore_version(
            confirmed.entry_id, to_version=draft.version, expected_version=confirmed.version
        )
        assert restored.version == 3
        assert restored.confirmed is False and restored.retracted is False
        assert restored.source == "draft"
        assert restored.external_ref == ref
        assert restored.source_origin == "com.watch"
        assert restored.source_modified_at == T0 + timedelta(hours=8)
        assert restored.payload == wake
        assert restored.payload.get("quality") is None
        # Restored draft must NOT count as confirmed sleep!
        assert store.current("sleep") == []
        assert [e.entry_id for e in store.drafts()] == [draft.entry_id]

        # Repeat undo fails version check cleanly.
        with pytest.raises(ConflictError):
            store.restore_version(
                confirmed.entry_id, to_version=draft.version, expected_version=confirmed.version
            )

        # earliest_change_since notices that confirmed sleep reverted to draft.
        changed = store.earliest_change_since(confirmed.logged_at)
        assert changed == T0

    # Restart preserves restored draft; late Watch correction updates it; confirm succeeds.
    with Store(str(db_path)) as reopened:
        assert reopened.current("sleep") == []
        assert len(reopened.drafts()) == 1
        updated_wake = {**wake, "awakenings": 3}
        st, v4 = reopened.record_passive(
            "sleep",
            updated_wake,
            NIGHT,
            ref,
            T0 + timedelta(hours=10),
            "UTC",
            source="draft",
            origin="com.watch",
        )
        assert st == "updated" and v4.version == 4 and v4.confirmed is False
        assert v4.payload["awakenings"] == 3

        reconfirmed = reopened.confirm_draft(
            v4.entry_id, {**v4.payload, "quality": 5}, expected_version=v4.version
        )
        assert reconfirmed.version == 5 and reconfirmed.confirmed is True
        assert reconfirmed.payload["quality"] == 5 and reconfirmed.payload["awakenings"] == 3


def test_undo_edit_restores_prior_answer_and_guards_stale_writes() -> None:
    with Store(":memory:") as store:
        wake = _wake_payload()
        _, draft = store.record_passive(
            "sleep", wake, NIGHT, "hc:sleep:s2", T0 + timedelta(hours=8), "UTC", source="draft"
        )
        confirmed = store.confirm_draft(draft.entry_id, wake, expected_version=1)
        edited = store.edit(
            confirmed.entry_id,
            {"payload": {**wake, "quality": 4}},
            expected_version=confirmed.version,
        )
        # Concurrent edit between read and write is refused by expected_version.
        with pytest.raises(ConflictError):
            store.edit(
                confirmed.entry_id,
                {"payload": {**wake, "quality": 2}},
                expected_version=confirmed.version,
            )
        with pytest.raises(ConflictError):
            store.confirm_draft(draft.entry_id, wake, expected_version=1)

        # Undo restores version 2 (confirmed, no quality), preserving wake info.
        undone = store.restore_version(
            edited.entry_id, to_version=confirmed.version, expected_version=edited.version
        )
        assert undone.version == 4 and undone.confirmed is True
        assert undone.payload == wake
        assert [e.payload for e in store.current("sleep")] == [wake]

        # Later edit blocks stale undo.
        later = store.edit(undone.entry_id, {"payload": {**wake, "quality": 3}})
        with pytest.raises(ConflictError):
            store.restore_version(
                later.entry_id, to_version=confirmed.version, expected_version=edited.version
            )
        assert store.current("sleep")[0].payload["quality"] == 3

        # Missing entry raises NotFoundError; wrong expected_version raises ConflictError.
        with pytest.raises(NotFoundError):
            store.restore_version("missing-id", to_version=1, expected_version=2)
        with pytest.raises(ConflictError):
            store.restore_version(later.entry_id, to_version=4, expected_version=99)


def test_bridge_confirm_edit_and_restore_version_check_expected_version(tmp_path: Path) -> None:
    assert _call("engine.open", path=str(tmp_path / "b.db"))["ok"]
    occ = {
        "start": T0.isoformat().replace("+00:00", "Z"),
        "end": (T0 + timedelta(hours=7)).isoformat().replace("+00:00", "Z"),
        "tz": "UTC",
    }
    wake = _wake_payload()
    added = _call(
        "store.record_passive",
        kind="sleep",
        payload=wake,
        occurred=occ,
        external_ref="hc:sleep:b1",
        modified_at=(T0 + timedelta(hours=8)).isoformat().replace("+00:00", "Z"),
        source="draft",
        origin="com.watch",
    )["result"]
    conf = _call(
        "store.confirm_draft",
        entry_id=added["entry_id"],
        payload={**wake, "quality": 4},
        expected_version=added["version"],
    )
    assert conf["ok"] and conf["result"]["version"] == 2
    stale_edit = _call(
        "store.edit",
        entry_id=added["entry_id"],
        changes={"payload": {**wake, "quality": 2}},
        expected_version=1,
    )
    assert not stale_edit["ok"] and stale_edit["error"]["code"] == "conflict"
    restored = _call(
        "store.restore_version",
        entry_id=added["entry_id"],
        to_version=1,
        expected_version=2,
    )
    assert restored["ok"] and restored["result"]["confirmed"] is False
    assert restored["result"]["source_origin"] == "com.watch"
    assert _call("store.current", kind="sleep")["result"]["entries"] == []
    assert len(_call("store.drafts")["result"]["entries"]) == 1
