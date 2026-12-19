"""Explicit local commit of selected intake proposals (W5-2). Synthetic data only."""

from __future__ import annotations

import json
from datetime import UTC, datetime

import pytest

from guna_engine import bridge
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
