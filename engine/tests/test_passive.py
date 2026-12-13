"""Passive records, drafts, duplicates and merge (ADR-001 §5, ADR-003 §7). Synthetic data only."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.store import ConflictError, Store

T0 = datetime(2026, 1, 2, 1, 0, tzinfo=UTC)
NIGHT = (T0, T0 + timedelta(hours=7))
MOD = datetime(2026, 1, 2, 9, 0, tzinfo=UTC)
LATER = MOD + timedelta(hours=1)


@pytest.fixture
def store(tmp_path):
    s = Store(str(tmp_path / "t.db"))
    yield s
    s.close()


def sleep(store, payload=None, modified=MOD, occurred=NIGHT, ref="hc:sleep:a"):
    return store.record_passive(
        "sleep", payload or {}, occurred, ref, modified, "Etc/UTC", source="draft"
    )


def steps(store, count, modified=MOD, ref="hc:steps:a"):
    return store.record_passive("steps", {"count": count}, NIGHT, ref, modified, "Etc/UTC")


def test_record_passive_is_idempotent_and_versions_newer_changes(store):
    status, first = steps(store, 10)
    assert (status, first.source, first.confirmed) == ("added", "passive", True)
    assert steps(store, 10)[0] == "unchanged"
    assert steps(store, 10, LATER)[0] == "unchanged"  # newer but identical
    assert steps(store, 12)[0] == "unchanged"  # different but not newer
    status, second = steps(store, 12, LATER)
    assert (status, second.entry_id, second.version) == ("updated", first.entry_id, 2)
    assert [e.payload for e in store.current("steps")] == [{"count": 12}]


def test_record_passive_accepts_spo2_and_stores_its_payload(store):
    status, entry = store.record_passive("spo2", {"percent": 97.0}, T0, "hc:spo2:a", MOD, "Etc/UTC")
    assert (status, entry.source) == ("added", "passive")
    assert [e.payload for e in store.current("spo2")] == [{"percent": 97.0}]


def test_record_passive_accepts_a_skin_temp_row(store):
    payload = {"celsius": 33.4, "celsius_min": 33.1, "celsius_max": 33.8}
    status, entry = store.record_passive(
        "skin_temp", payload, NIGHT, "sh:skin_temp:a:1", MOD, "Etc/UTC"
    )
    assert (status, entry.source) == ("added", "passive")
    assert [e.payload for e in store.current("skin_temp")] == [payload]


def test_a_changed_time_alone_is_a_new_version(store):
    sleep(store)
    status, entry = sleep(store, modified=LATER, occurred=(T0, T0 + timedelta(hours=8)))
    assert (status, entry.version) == ("updated", 2)


def test_drafts_are_not_current_until_confirmed(store):
    _, draft = sleep(store)
    assert store.current("sleep") == []
    assert [e.entry_id for e in store.drafts()] == [draft.entry_id]
    store.confirm_draft(draft.entry_id)
    assert [e.entry_id for e in store.current("sleep")] == [draft.entry_id]


def test_his_changes_are_never_overwritten_and_dismissed_drafts_stay_gone(store):
    _, draft = sleep(store)
    store.edit(draft.entry_id, {"payload": {"quality": 4}})
    assert sleep(store, {"awakenings": 2}, LATER)[0] == "unchanged"
    store.retract(draft.entry_id)
    assert sleep(store, {"awakenings": 2}, LATER)[0] == "unchanged"
    assert store.drafts() == []


def test_retract_external_covers_parts_and_spares_confirmed_drafts(store):
    for ref in ("hc:steps:a:1", "hc:steps:a:2", "hc:steps:ab"):
        steps(store, 1, ref=ref)
    assert store.retract_external("hc:steps:a", keep=("hc:steps:a:2",)) == 1
    assert store.retract_external("hc:steps:a") == 1
    assert [e.external_ref for e in store.current("steps")] == ["hc:steps:ab"]

    _, draft = sleep(store)
    store.confirm_draft(draft.entry_id)
    assert store.retract_external("hc:sleep:a") == 0
    sleep(store, ref="hc:sleep:b")
    assert store.retract_external("hc:sleep:b") == 1
    assert store.drafts() == []


def test_duplicates_and_merge_fill_only_missing_fields(store):
    mine = store.record("sleep", {"quality": 4}, T0, "exact", "manual", "Etc/UTC")
    _, draft = sleep(store, {"awakenings": 2, "quality": 1})
    assert [e.entry_id for e in store.draft_duplicates()[draft.entry_id]] == [mine.entry_id]
    merged = store.merge_draft(draft.entry_id, mine.entry_id)
    assert merged.payload == {"quality": 4, "awakenings": 2}
    assert (merged.version, merged.occurred_start) == (2, T0)
    assert store.drafts() == []
    with pytest.raises(ConflictError):
        store.merge_draft(draft.entry_id, mine.entry_id)


def test_merge_refuses_another_kind_and_writes_nothing(store):
    other = store.record("note", {"text": "x"}, T0, "exact", "manual", "Etc/UTC")
    _, draft = sleep(store)
    with pytest.raises(ConflictError):
        store.merge_draft(draft.entry_id, other.entry_id)
    assert len(store.drafts()) == 1


def test_passive_and_draft_kinds_are_not_interchangeable(store):
    with pytest.raises(ValueError):
        store.record_passive("sleep", {}, NIGHT, "r", MOD, "Etc/UTC")
    with pytest.raises(ValueError):
        store.record_passive("steps", {}, NIGHT, "r", MOD, "Etc/UTC", source="draft")


def test_manual_exact_ranges_are_still_refused(store):
    with pytest.raises(ValueError):
        store.record("bowel", {"bristol": 4}, NIGHT, "exact", "manual", "Etc/UTC")


def call(op, **args):
    return json.loads(bridge.handle(json.dumps({"v": 1, "op": op, "args": args})))


def test_bridge_ops(tmp_path):
    assert call("engine.open", path=str(tmp_path / "b.db"))["ok"]
    occurred = {"start": "2026-01-02T01:00:00Z", "end": "2026-01-02T08:00:00Z", "tz": "Etc/UTC"}
    base = {"occurred": occurred, "modified_at": "2026-01-02T09:00:00Z"}
    added = call(
        "store.record_passive", kind="steps", payload={"count": 1}, external_ref="hc:s:1", **base
    )
    assert added["result"]["status"] == "added"
    draft = call(
        "store.record_passive",
        kind="sleep",
        payload={},
        external_ref="hc:sleep:1",
        source="draft",
        **base,
    )["result"]
    assert call("store.current", exclude_passive=True)["result"]["entries"] == []
    assert len(call("store.current")["result"]["entries"]) == 1
    assert call("store.draft_duplicates")["result"] == {"duplicates": {}}
    mine = call(
        "store.record",
        kind="sleep",
        payload={},
        source="manual",
        occurred={**occurred, "end": occurred["start"], "precision": "exact"},
    )["result"]
    assert draft["entry_id"] in call("store.draft_duplicates")["result"]["duplicates"]
    merged = call("store.merge_draft", draft_id=draft["entry_id"], entry_id=mine["entry_id"])
    assert merged["result"]["entry_id"] == mine["entry_id"]
    assert call("store.retract_external", external_ref="hc:s:1")["result"] == {"retracted": 1}
