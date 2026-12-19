"""Explicit local commit of selected intake proposals (W5-2). Synthetic data only."""

from __future__ import annotations

import json
import re
import sqlite3
from datetime import UTC, datetime
from pathlib import Path

import pytest

from guna_engine import backup, bridge
from guna_engine.intake import IntakeValidationError
from guna_engine.intake_commit import commit_extraction
from guna_engine.store import Store
from guna_engine.store.common import ConflictError

NOW = datetime(2030, 1, 5, 19, 0, tzinfo=UTC)
LUNCH_TEXT = "At lunch I had rice and stew. At lunch I felt heavy."
LUNCH_RESPONSE = {
    "schema_version": 1,
    "proposals": [
        {
            "temp_id": "m1",
            "kind": "food",
            "payload": {"items": ["rice", "stew"], "portion": "usual"},
            "spans": [{"start": 0, "end": 29, "text": "At lunch I had rice and stew."}],
            "time_phrase": "at lunch",
            "uncertain_fields": [],
            "missing_fields": [],
            "event_status": "completed",
        },
        {
            "temp_id": "b1",
            "kind": "body_signs",
            "payload": {"heaviness": 2},
            "spans": [{"start": 30, "end": 52, "text": "At lunch I felt heavy."}],
            "time_phrase": "at lunch",
            "uncertain_fields": ["heaviness"],
            "missing_fields": [],
            "event_status": "completed",
        },
        {
            "temp_id": "w1",
            "kind": "exercise",
            "payload": {"type": "walk", "intensity": "light"},
            "spans": [{"start": 0, "end": 29, "text": "At lunch I had rice and stew."}],
            "time_phrase": "tonight",
            "uncertain_fields": [],
            "missing_fields": [],
            "event_status": "hypothetical",
        },
    ],
    "unassigned_fragments": [],
}


def _commit(store: Store, **kw):
    args = {
        "action_id": "a1",
        "source_text": LUNCH_TEXT,
        "raw_response": json.dumps(LUNCH_RESPONSE),
        "selected_temp_ids": ["m1", "b1"],
        "now": NOW,
        "tz": "UTC",
    }
    args.update(kw)
    return commit_extraction(store, **args)


def test_selected_ready_proposals_save_once_and_repeat_is_idempotent(tmp_path):
    with Store(str(tmp_path / "i.db")) as store:
        result = _commit(store)
        assert result["count"] == 2 and result["replayed"] is False
        assert set(result["entry_ids"]) == {"m1", "b1"}
        food = store.current("food")
        body = store.current("body_signs")
        assert len(food) == 1 and len(body) == 1
        assert food[0].payload == {"items": ["rice", "stew"], "portion": "usual"}
        assert food[0].precision == "part_of_day"
        assert body[0].payload == {"heaviness": 2}
        assert not store.current("exercise")  # hypothetical never saved

        replay = _commit(store)
        assert replay["replayed"] is True and replay["entry_ids"] == result["entry_ids"]
        assert len(store.current("food")) == 1 and len(store.current("body_signs")) == 1
        assert len(store.history(food[0].entry_id)) == 1


def test_dependent_temp_reference_resolves_locally_after_its_meal(tmp_path):
    text = "At lunch I had rice and stew, the stew was spicier than usual. At lunch I felt heavy."
    response = {
        "schema_version": 1,
        "proposals": [
            {
                "temp_id": "m1",
                "kind": "food",
                "payload": {
                    "items": ["Rice", "Stew"],
                    "portion": "usual",
                    "item_keys": ["K1", "K2"],
                    "variations": {
                        "version": 1,
                        "observations": [
                            {
                                "item_key": "K2",
                                "dimension": "pungency",
                                "comparison": "more",
                                "scope": "item",
                            }
                        ],
                    },
                },
                "spans": [{"start": 0, "end": 63, "text": text[:63]}],
                "time_phrase": "at lunch",
                "uncertain_fields": [],
                "missing_fields": [],
                "event_status": "completed",
            },
            {
                "temp_id": "a1",
                "kind": "food_after",
                "payload": {"meal": "$temp:m1", "effects": ["heavy"]},
                "spans": [{"start": 63, "end": len(text), "text": text[63:]}],
                "time_phrase": "at lunch",
                "uncertain_fields": [],
                "missing_fields": [],
                "event_status": "completed",
            },
        ],
        "unassigned_fragments": [],
    }
    with Store(str(tmp_path / "d.db")) as store:
        with pytest.raises(IntakeValidationError) as err:
            _commit(
                store,
                source_text=text,
                raw_response=json.dumps(response),
                selected_temp_ids=["a1"],
            )
        assert err.value.code == "not_ready"
        assert not store.current()
        result = _commit(
            store,
            action_id="a2",
            source_text=text,
            raw_response=json.dumps(response),
            selected_temp_ids=["m1", "a1"],
        )
        meal_id = result["entry_ids"]["m1"]
        after = store.current("food_after")
        assert len(after) == 1 and after[0].payload == {"meal": meal_id, "effects": ["heavy"]}
        assert store.current("food")[0].payload["item_keys"] == ["K1", "K2"]


def test_overlap_with_a_manual_entry_or_draft_refuses_and_writes_nothing(tmp_path):
    with Store(str(tmp_path / "o.db"), clock=lambda: NOW) as store:
        existing = store.record(
            "food",
            {"items": ["Dish 1"], "portion": "usual"},
            datetime(2030, 1, 5, 13, 0, tzinfo=UTC),
            "exact",
            "manual",
            "UTC",
        )
        with pytest.raises(ConflictError):
            _commit(store)
        assert len(store.history(existing.entry_id)) == 1
        assert len(store.current("body_signs")) == 0
        assert store.profile_history("intake_actions", "a1") == []

        store.record(
            "food",
            {"items": ["Dish 2"], "portion": "small"},
            datetime(2030, 1, 5, 13, 30, tzinfo=UTC),
            "exact",
            "draft",
            "UTC",
        )
        with pytest.raises(ConflictError):
            _commit(store, action_id="a2")
        assert store.current("body_signs") == []


def test_medicine_planned_or_unready_proposals_are_refused(tmp_path):
    medicine_text = "Took 1 tablet of Med-A this morning."
    medicine = {
        "schema_version": 1,
        "proposals": [
            {
                "temp_id": "med1",
                "kind": "medicine_dose",
                "payload": {"medicine_id": "Med-A"},
                "spans": [{"start": 0, "end": len(medicine_text), "text": medicine_text}],
                "time_phrase": "this morning",
                "uncertain_fields": [],
                "missing_fields": ["amount", "unit", "taken"],
                "event_status": "completed",
            }
        ],
        "unassigned_fragments": [],
    }
    with Store(str(tmp_path / "m.db")) as store:
        with pytest.raises(IntakeValidationError) as err:
            _commit(
                store,
                source_text=medicine_text,
                raw_response=json.dumps(medicine),
                selected_temp_ids=["med1"],
            )
        assert err.value.code == "local_confirmation_required"
        with pytest.raises(IntakeValidationError) as err:
            _commit(store, selected_temp_ids=["w1"])
        assert err.value.code == "not_committable"
        with pytest.raises(IntakeValidationError):
            _commit(store, selected_temp_ids=["missing"])
        assert not store.current()


def test_bridge_intake_validate_and_commit_are_local_and_explicit(tmp_path):
    def call(op: str, args: dict) -> dict:
        return json.loads(bridge.handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))

    schema = call("intake.schema", {})
    assert schema["ok"] and schema["result"]["schema_version"] == 1
    hints = call("intake.hints", {"text": "Took 1 tablet of Med-A"})
    assert hints["ok"] and "medicine" in hints["result"]["hints"]

    validated = call(
        "intake.validate",
        {
            "source_text": LUNCH_TEXT,
            "raw_response": json.dumps(LUNCH_RESPONSE),
            "now": "2030-01-05T19:00:00Z",
            "tz": "UTC",
        },
    )
    assert validated["ok"], validated
    proposals = {p["temp_id"]: p for p in validated["result"]["proposals"]}
    assert proposals["m1"]["ready_to_commit"] is True
    assert proposals["w1"]["committable"] is False

    previous = bridge._engine.store, bridge._engine.path
    bridge._engine.store, bridge._engine.path = None, None
    try:
        assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
        committed = call(
            "intake.commit",
            {
                "action_id": "act-1",
                "source_text": LUNCH_TEXT,
                "raw_response": json.dumps(LUNCH_RESPONSE),
                "selected_temp_ids": ["m1"],
                "now": "2030-01-05T19:00:00Z",
                "tz": "UTC",
            },
        )
        assert committed["ok"] and committed["result"]["count"] == 1
        stored = call("store.current", {"kind": "food"})
        assert len(stored["result"]["entries"]) == 1
        rejected = call(
            "intake.commit",
            {
                "action_id": "act-2",
                "source_text": LUNCH_TEXT,
                "raw_response": json.dumps(LUNCH_RESPONSE),
                "selected_temp_ids": ["m1"],
                "now": "2030-01-05T19:00:00Z",
                "tz": "UTC",
            },
        )
        assert rejected["error"]["code"] == "conflict"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous


def _receipt(store: Store, action_id: str) -> tuple[str, dict] | None:
    row = store.connection.execute(
        "SELECT fingerprint, result FROM intake_actions WHERE action_id = ?", (action_id,)
    ).fetchone()
    return None if row is None else (row[0], json.loads(row[1]))


def test_receipts_are_local_keyed_and_block_changed_reuse_across_restart(tmp_path):
    path = tmp_path / "receipt.db"
    marker = "PRIVATE-MARKER-9f3a"
    text = f"At lunch I had Dal. {marker}"
    response = {
        "schema_version": 1,
        "proposals": [
            {
                "temp_id": "m1",
                "kind": "food",
                "payload": {"items": ["Dal"], "portion": "usual"},
                "spans": [{"start": 0, "end": 19, "text": "At lunch I had Dal."}],
                "time_phrase": "at lunch",
                "uncertain_fields": [],
                "missing_fields": [],
                "event_status": "completed",
            }
        ],
        "unassigned_fragments": [{"start": 20, "end": len(text), "text": marker}],
    }
    with Store(str(path), clock=lambda: NOW) as store:
        result = commit_extraction(
            store,
            action_id="a1",
            source_text=text,
            raw_response=json.dumps(response),
            selected_temp_ids=["m1"],
            now=NOW,
            tz="UTC",
        )
        assert result["replayed"] is False
        stored = _receipt(store, "a1")
        assert stored is not None
        fingerprint, replay_result = stored
        assert re.fullmatch(r"[0-9a-f]{64}", fingerprint)
        assert set(replay_result) == {"count", "entry_ids"}
        assert replay_result["entry_ids"] == result["entry_ids"]
        assert store.profile_history("intake_actions", "a1") == []
        # No source text, provider reply, plaintext payload or unkeyed digest is stored.
        assert marker.encode() not in Path(path).read_bytes()
        assert (
            marker.encode()
            not in store.connection.execute(
                "SELECT action_id || fingerprint || result || logged_at FROM intake_actions"
            )
            .fetchone()[0]
            .encode()
        )

    # Ordinary restart keeps the same secret and replay result.
    with Store(str(path), clock=lambda: NOW) as reopened:
        replay = commit_extraction(
            reopened,
            action_id="a1",
            source_text=text,
            raw_response=json.dumps(response),
            selected_temp_ids=["m1"],
            now=NOW,
            tz="UTC",
        )
        assert replay["replayed"] is True
        assert replay["entry_ids"] == result["entry_ids"]
        assert len(reopened.current("food")) == 1
        assert len(reopened.history(result["entry_ids"]["m1"])) == 1
        # Same action id with changed raw response or reviewed context is refused.
        with pytest.raises(IntakeValidationError) as err:
            commit_extraction(
                reopened,
                action_id="a1",
                source_text=text,
                raw_response=json.dumps(response) + " ",
                selected_temp_ids=["m1"],
                now=NOW,
                tz="UTC",
            )
        assert err.value.code == "action_id_reused"
        with pytest.raises(IntakeValidationError) as err:
            commit_extraction(
                reopened,
                action_id="a1",
                source_text=text,
                raw_response=json.dumps(response),
                selected_temp_ids=["m1"],
                now=NOW,
                tz="UTC",
                rollover_hour=4,
            )
        assert err.value.code == "action_id_reused"
        assert len(reopened.history(result["entry_ids"]["m1"])) == 1


def test_literal_temp_text_is_preserved_and_batch_duplicates_are_rejected(tmp_path):
    text = "At lunch I had Dal with $temp:p1."
    response = {
        "schema_version": 1,
        "proposals": [
            {
                "temp_id": "m1",
                "kind": "food",
                "payload": {"items": ["Dal"], "portion": "usual", "amount": "$temp:p1"},
                "spans": [{"start": 0, "end": len(text), "text": text}],
                "time_phrase": "at lunch",
                "uncertain_fields": [],
                "missing_fields": [],
                "event_status": "completed",
            }
        ],
        "unassigned_fragments": [],
    }
    with Store(str(tmp_path / "literal.db"), clock=lambda: NOW) as store:
        result = commit_extraction(
            store,
            action_id="lit",
            source_text=text,
            raw_response=json.dumps(response),
            selected_temp_ids=["m1"],
            now=NOW,
            tz="UTC",
        )
        saved = store.current("food")[0]
        assert saved.entry_id == result["entry_ids"]["m1"]
        assert saved.payload["amount"] == "$temp:p1"  # ordinary text round-trips literally

    with Store(str(tmp_path / "duplicate.db"), clock=lambda: NOW) as store:
        duplicate = {
            "schema_version": 1,
            "proposals": [
                {
                    "temp_id": "m1",
                    "kind": "food",
                    "payload": {"items": ["Dal"], "portion": "usual"},
                    "spans": [{"start": 0, "end": len(text), "text": text}],
                    "time_phrase": "at lunch",
                    "uncertain_fields": [],
                    "missing_fields": [],
                    "event_status": "completed",
                },
                {
                    "temp_id": "m2",
                    "kind": "food",
                    "payload": {"items": ["Rice"], "portion": "usual"},
                    "spans": [{"start": 0, "end": len(text), "text": text}],
                    "time_phrase": "at lunch",
                    "uncertain_fields": [],
                    "missing_fields": [],
                    "event_status": "completed",
                },
            ],
            "unassigned_fragments": [],
        }
        with pytest.raises(IntakeValidationError) as err:
            commit_extraction(
                store,
                action_id="dup",
                source_text=text,
                raw_response=json.dumps(duplicate),
                selected_temp_ids=["m1", "m2"],
                now=NOW,
                tz="UTC",
            )
        assert err.value.code == "duplicate_observation"
        assert store.current("food") == []
        assert _receipt(store, "dup") is None


def test_failure_on_second_write_rolls_back_entries_and_receipt(tmp_path, monkeypatch):
    with Store(str(tmp_path / "fail.db"), clock=lambda: NOW) as store:
        original = store.record
        calls = {"n": 0}

        def flaky(*args, **kwargs):
            calls["n"] += 1
            if calls["n"] == 2:
                raise RuntimeError("disk full")
            return original(*args, **kwargs)

        monkeypatch.setattr(store, "record", flaky)
        with pytest.raises(RuntimeError, match="disk full"):
            _commit(store)
        monkeypatch.setattr(store, "record", original)
        assert store.current() == []
        assert _receipt(store, "a1") is None
        assert store.profile_history("intake_actions", "a1") == []


def test_stale_review_after_restore_is_rejected_and_receipts_are_sanitized(tmp_path):
    path = tmp_path / "stale.db"
    with Store(str(path), clock=lambda: NOW) as store:
        db_id = store.db_id
        with pytest.raises(IntakeValidationError) as err:
            _commit(store, action_id="stale", reviewed_db_id="old-db")
        assert err.value.code == "stale_review"
        assert store.current() == [] and _receipt(store, "stale") is None

        done = _commit(store, action_id="a1", reviewed_db_id=db_id)
        assert done["count"] == 2
        # Collapse duplicate temp ids in the same selection set deterministically.
        reordered = _commit(store, action_id="a1", selected_temp_ids=["b1", "m1"])
        assert reordered["replayed"] is True
        assert reordered["entry_ids"] == done["entry_ids"]

        store.put_profile_item(
            "intake_actions",
            "legacy",
            {"action_id": "legacy", "entry_ids": {"m1": "x"}, "count": 1, "replayed": False},
        )
        snap = tmp_path / "snap.db"
        backup.snapshot(str(snap), store=store)
        snap_conn = sqlite3.connect(str(snap))
        try:
            assert snap_conn.execute("SELECT COUNT(*) FROM intake_actions").fetchone()[0] == 0
            assert (
                snap_conn.execute(
                    "SELECT COUNT(*) FROM profile_items WHERE section='intake_actions'"
                ).fetchone()[0]
                == 0
            )
        finally:
            snap_conn.close()

        raw = tmp_path / "raw.db"
        store.connection.backup(sqlite3.connect(str(raw)))
        backup.restore(store, str(raw))
        assert store.db_id != db_id
        assert _receipt(store, "a1") is None
        assert store.profile_history("intake_actions", "legacy") == []
        # A pending action reviewed before restore can no longer commit against the new DB.
        with pytest.raises(IntakeValidationError) as err:
            _commit(store, action_id="a2", reviewed_db_id=db_id)
        assert err.value.code == "stale_review"
