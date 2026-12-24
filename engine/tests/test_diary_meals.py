"""ADR-014 Phase 1 (v14) timed sparse meals, bridge, receipts, and reader invariance tests.

Covers M1 (timed), M2, M8, M9 at engine level, Decision 1 precision rule, ADR-008 §4 span
override precedence, fitting threshold (29 -> 30 -> 29), pre-grouping sitting exclusion,
taste_habit, effect_checks, and v14 fail-closed time_shape checks. Synthetic data only.
"""

from __future__ import annotations

import json
import sqlite3
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, date, datetime, timedelta
from pathlib import Path
from typing import Any

import pytest

from guna_engine import bridge, calendar_view, effect_checks, food, habituation, incompatibility
from guna_engine.analysis import fits as fits_mod
from guna_engine.analysis import pairs as pairs_mod
from guna_engine.exposures import FED, exposures, stomach_reading
from guna_engine.intake_commit import SECRET_KEY as INTAKE_SECRET_KEY
from guna_engine.kinds import PayloadError
from guna_engine.quality_ledger import NO_FOOD_FACTOR, quality_reading
from guna_engine.similar import similar_exposures
from guna_engine.spans import span_days
from guna_engine.store import ConflictError, Store
from guna_engine.store.common import fmt

T0 = datetime(2030, 3, 8, 9, 0, tzinfo=UTC)
HOUR = timedelta(hours=1)
DAY = timedelta(days=1)


def _call(op: str, args: dict[str, Any] | None = None) -> dict[str, Any]:
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": "r1", "op": op, "args": args or {}})))


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:", clock=lambda: T0 + 2 * HOUR)) as db:
        yield db


@pytest.fixture
def opened_bridge(tmp_path: Path) -> Iterator[str]:
    path = str(tmp_path / "bridge_v14.db")
    res = _call("engine.open", {"path": path, "debug": True})
    assert res["ok"] is True
    assert res["result"]["schema_version"] == 14
    info = _call("engine.info")
    assert info["ok"] is True
    yield info["result"]["db_id"]
    if bridge._engine.store is not None:
        bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None


# --- Bridge & Store diary.save_meal / diary.retract_meal -------------------------------


def test_m1_timed_save_replay_edit_retract_and_stale_instance(opened_bridge: str) -> None:
    db_id = opened_bridge
    req = {
        "instance": db_id,
        "action_id": "act-001",
        "intent": "ate",
        "occurred": {
            "start": fmt(T0),
            "end": fmt(T0),
            "precision": "exact",
            "tz": "UTC",
        },
        "payload": {},
    }
    first = _call("diary.save_meal", req)
    assert first["ok"] is True
    r1 = first["result"]
    assert r1["action_id"] == "act-001"
    assert r1["version"] == 1
    assert r1["current_version"] == 1
    assert r1["time_shape"] == "instant"
    assert r1["retracted"] is False
    assert r1["replayed"] is False
    meal_id = r1["entry_id"]

    # Exact replay writes nothing and returns replayed=True.
    replay1 = _call("diary.save_meal", req)
    assert replay1["ok"] is True
    assert replay1["result"] == {**r1, "replayed": True}

    # Same action_id with changed payload conflicts.
    changed = {**req, "payload": {"items": ["X"]}}
    conflict = _call("diary.save_meal", changed)
    assert conflict["ok"] is False
    assert conflict["error"]["code"] == "conflict"
    assert conflict["error"]["detail"]["reason"] == "action_id_reused"

    # Enrich the SAME meal_id with duplicate servings and item_keys (M3/M5).
    edit_req = {
        "instance": db_id,
        "action_id": "act-002",
        "intent": "edit",
        "entry_id": meal_id,
        "expected_version": 1,
        "payload": {
            "items": ["A", "B", "B"],
            "item_keys": ["K1", "K2", "K3"],
            "variations": {
                "version": 1,
                "observations": [
                    {
                        "dimension": "pungency",
                        "scope": "item",
                        "item_key": "K3",
                        "comparison": "more",
                    }
                ],
            },
        },
    }
    edited = _call("diary.save_meal", edit_req)
    assert edited["ok"] is True
    assert edited["result"]["entry_id"] == meal_id
    assert edited["result"]["version"] == 2
    assert edited["result"]["current_version"] == 2
    assert edited["result"]["time_shape"] == "instant"

    # Preserve occurred bounds on payload-only edit.
    hist = _call("store.history", {"entry_id": meal_id})
    assert hist["ok"] is True
    v1, v2 = hist["result"]["versions"]
    assert v2["occurred"] == v1["occurred"]
    assert v2["time_shape"] == "instant"
    assert v2["time_meta"] is None

    # Replay act-001 after edit: original version=1 + current_version=2, never reverts!
    replay_after_edit = _call("diary.save_meal", req)
    assert replay_after_edit["ok"] is True
    assert replay_after_edit["result"]["version"] == 1
    assert replay_after_edit["result"]["current_version"] == 2
    assert replay_after_edit["result"]["time_shape"] == "instant"
    assert replay_after_edit["result"]["retracted"] is False
    assert replay_after_edit["result"]["replayed"] is True

    # Stale expected_version rejected without appending.
    stale = _call("diary.save_meal", {**edit_req, "action_id": "act-stale", "expected_version": 1})
    assert stale["ok"] is False
    assert stale["error"]["code"] == "conflict"
    assert stale["error"]["detail"]["expected_version"] == 1
    assert stale["error"]["detail"]["actual_version"] == 2

    # Dropping observation without clear_variations=true is refused.
    bad_drop = _call(
        "diary.save_meal",
        {
            "instance": db_id,
            "action_id": "act-drop",
            "intent": "edit",
            "entry_id": meal_id,
            "expected_version": 2,
            "payload": {"items": ["A", "B", "B"], "item_keys": ["K1", "K2", "K3"]},
        },
    )
    assert bad_drop["ok"] is False
    assert bad_drop["error"]["code"] == "invalid_payload"

    # Retract via diary.retract_meal (Undo).
    ret_req = {
        "instance": db_id,
        "action_id": "act-009",
        "entry_id": meal_id,
        "expected_version": 2,
    }
    retracted = _call("diary.retract_meal", ret_req)
    assert retracted["ok"] is True
    assert retracted["result"]["version"] == 3
    assert retracted["result"]["current_version"] == 3
    assert retracted["result"]["retracted"] is True
    assert retracted["result"]["replayed"] is False

    # Replay act-001 after retraction: tombstone-safe replay, never resurrects!
    replay_after_retract = _call("diary.save_meal", req)
    assert replay_after_retract["ok"] is True
    assert replay_after_retract["result"]["version"] == 1
    assert replay_after_retract["result"]["current_version"] == 3
    assert replay_after_retract["result"]["time_shape"] == "instant"
    assert replay_after_retract["result"]["retracted"] is True
    assert replay_after_retract["result"]["replayed"] is True

    # Stale instance check runs BEFORE receipt lookup.
    wrong_inst = _call("diary.save_meal", {**req, "instance": "rotated-other-instance"})
    assert wrong_inst["ok"] is False
    assert wrong_inst["error"]["code"] == "conflict"
    assert wrong_inst["error"]["detail"]["reason"] == "stale_instance"

    # Receipt uses its own HMAC secret and stores no dish text.
    assert bridge._engine.store is not None
    conn = bridge._engine.store.connection
    keys = {r[0] for r in conn.execute("SELECT key FROM local_state").fetchall()}
    assert "diary_action_secret" in keys
    assert INTAKE_SECRET_KEY not in keys
    raw_receipt = conn.execute(
        "SELECT value FROM local_state WHERE key = 'diary_action:act-002'"
    ).fetchone()[0]
    assert "pungency" not in raw_receipt
    assert "K3" not in raw_receipt
    # Receipt is immutable under the real v14 triggers.
    with pytest.raises(sqlite3.IntegrityError):
        conn.execute("DELETE FROM local_state WHERE key = 'diary_action:act-001'")


def test_v14_rejects_date_only_unknown_time_and_non_manual_routing(store: Store) -> None:
    db_id = store.db_id
    for shape in ("date_only", "unknown_time"):
        with pytest.raises(PayloadError, match="time_shape|not supported"):
            store.save_manual_meal(
                instance=db_id,
                action_id=f"act-bad-{shape}",
                intent="ate",
                occurred=(T0, T0),
                precision="exact",
                tz="UTC",
                payload={},
                time_shape=shape,
            )
    # day_span is also refused on diary.save_meal.
    with pytest.raises(ValueError, match="day_span"):
        store.save_manual_meal(
            instance=db_id,
            action_id="act-span",
            intent="ate",
            occurred=(
                datetime(2030, 3, 1, 0, 0, tzinfo=UTC),
                datetime(2030, 3, 2, 0, 0, tzinfo=UTC),
            ),
            precision="day_span",
            tz="UTC",
            payload={},
        )
    # Generic store.record still rejects sparse food (even with no bypass flag).
    with pytest.raises(PayloadError):
        store.record("food", {}, T0, "exact", "manual", "UTC")
    # Generic store.edit still rejects sparse edit on a complete food entry.
    complete = store.record(
        "food", {"items": ["shali_rice"], "portion": "small"}, T0, "exact", "manual", "UTC"
    )
    with pytest.raises(PayloadError):
        store.edit(complete.entry_id, {"payload": {}})
    # Draft food cannot be edited/retracted through diary.save_meal / diary.retract_meal.
    draft = store.record(
        "food", {"items": ["shali_rice"], "portion": "small"}, T0, "exact", "draft", "UTC"
    )
    with pytest.raises(ConflictError):
        store.save_manual_meal(
            instance=db_id,
            action_id="act-draft-edit",
            intent="edit",
            entry_id=draft.entry_id,
            expected_version=draft.version,
            payload={},
        )
    with pytest.raises(ConflictError):
        store.retract_meal(
            instance=db_id,
            action_id="act-draft-ret",
            entry_id=draft.entry_id,
            expected_version=draft.version,
        )
    # Fail closed on read: a corrupt/future date_only row is excluded from current/drafts.
    store.connection.execute(
        "INSERT INTO entry_versions ("
        "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
        "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
        "source_modified_at, source_origin, draft_incomplete, retract_reason, "
        "time_shape, time_meta"
        ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            "future-date-only",
            1,
            "food",
            "{}",
            fmt(datetime(2030, 3, 7, 3, 0, tzinfo=UTC)),
            fmt(datetime(2030, 3, 8, 3, 0, tzinfo=UTC)),
            "part_of_day",
            "UTC",
            fmt(T0),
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
            "date_only",
            json.dumps({"local_date": "2030-03-07", "basis": "logical_day", "rollover_hour": 3}),
        ),
    )
    assert all(e.entry_id != "future-date-only" for e in store.current("food"))
    with pytest.raises(ValueError, match="time_shape"):
        store.edit("future-date-only", {"payload": {"items": ["rice"], "portion": "small"}})


def test_validate_sparse_food_rejects_orphan_keys_and_bad_enums(store: Store) -> None:
    db_id = store.db_id
    for bad_payload in (
        {"item_keys": ["K1"]},
        {"items": ["A"], "portion": "bogus"},
        {"unknown_field": 1},
    ):
        with pytest.raises(PayloadError):
            store.save_manual_meal(
                instance=db_id,
                action_id=f"act-bad-{hash(json.dumps(bad_payload, sort_keys=True))}",
                intent="ate",
                occurred=(T0, T0),
                precision="exact",
                tz="UTC",
                payload=bad_payload,
            )


def test_decision_1_inferred_eating_precision_rules(store: Store) -> None:
    db_id = store.db_id
    at_10 = T0 + HOUR  # 10:00 UTC

    # 09:00–13:00 part_of_day (default time_shape='instant') CANNOT prove earlier eating at 10:00.
    pod = store.record(
        "food",
        {"items": ["shali_rice"], "portion": "usual"},
        (T0, T0 + 4 * HOUR),
        "part_of_day",
        "manual",
        "UTC",
    )
    assert pod.time_shape == "instant"
    assert stomach_reading(at_10, [pod]) == (None, False)
    sub = store.record("substance", {"substance": "caffeine"}, at_10, "exact", "manual", "UTC")
    exp = exposures(store, T0, T0 + 5 * HOUR)
    (sub_row,) = [r for r in exp.rows if r.kind == "substance"]
    assert sub_row.stomach is None and sub_row.stomach_inferred is False
    sim = similar_exposures(store, sub.entry_id)
    assert sim["current"]["stomach"] == "unknown"

    # Exact 09:00 manual sparse meal CAN prove eating ("fed", inferred=True) without dose!
    res = store.save_manual_meal(
        instance=db_id,
        action_id="act-fed",
        intent="ate",
        occurred=(T0, T0),
        precision="exact",
        tz="UTC",
        payload={},
    )
    exp2 = exposures(store, T0, T0 + 5 * HOUR)
    # Neither the imprecise pod entry nor the sparse meal produces a food dose row.
    assert len([r for r in exp2.rows if r.kind == "food"]) == 0
    (sub_row2,) = [r for r in exp2.rows if r.kind == "substance"]
    assert sub_row2.stomach == FED
    assert sub_row2.stomach_inferred is True
    assert any(u.signal == "stomach" and u.sources == ["inferred"] for u in exp2.input_report.used)
    sim2 = similar_exposures(store, sub.entry_id)
    assert sim2["current"]["stomach"] == FED
    assert sim2["current"]["stomach_source"] == "inferred"

    # Explicit user stomach report still takes priority.
    sub_explicit = store.record(
        "substance",
        {"substance": "caffeine", "stomach": "empty"},
        at_10 + timedelta(minutes=10),
        "exact",
        "manual",
        "UTC",
    )
    exp3 = exposures(store, T0, T0 + 5 * HOUR)
    row_exp = [r for r in exp3.rows if r.kind == "substance"]
    assert any(r.stomach == "empty" and r.stomach_inferred is False for r in row_exp)
    assert similar_exposures(store, sub_explicit.entry_id)["current"]["stomach"] == "empty"

    # Unconfirmed draft or retracted sparse meal cannot infer eating.
    store.retract_meal(
        instance=db_id, action_id="act-fed-ret", entry_id=res["entry_id"], expected_version=1
    )
    exp4 = exposures(store, T0, T0 + 5 * HOUR)
    (sub_row4,) = [
        r
        for r in exp4.rows
        if r.kind == "substance" and r.stomach_inferred is False and r.stomach is None
    ]
    assert sub_row4.stomach is None


def test_ledger_sittings_pairs_taste_habit_effect_checks_and_recent_meals(store: Store) -> None:
    db_id = store.db_id
    # Baseline with NO food: NO_FOOD_FACTOR = 0.5.
    base_ledger = quality_reading(store, T0 + 6 * HOUR)
    assert base_ledger.input_report.confidence == pytest.approx(NO_FOOD_FACTOR)

    # Save a blank timed sparse meal at 12:40 between 12:00 and 13:20 complete meals.
    m12 = store.record(
        "food",
        {"items": ["shali_rice"], "portion": "small"},
        T0 + 3 * HOUR,
        "exact",
        "manual",
        "UTC",
    )
    m1320 = store.record(
        "food",
        {"items": ["mudga"], "portion": "small"},
        T0 + 3 * HOUR + timedelta(minutes=80),
        "exact",
        "manual",
        "UTC",
    )
    before_sittings = incompatibility.group_sittings(store.current("food"))
    assert len(before_sittings) == 2

    blank = store.save_manual_meal(
        instance=db_id,
        action_id="act-bridge",
        intent="ate",
        occurred=(T0 + 3 * HOUR + timedelta(minutes=40), T0 + 3 * HOUR + timedelta(minutes=40)),
        precision="exact",
        tz="UTC",
        payload={},
    )
    blank_id = blank["entry_id"]
    after_sittings = incompatibility.group_sittings(store.current("food"))
    assert [[e.entry_id for e in s] for s in after_sittings] == [[m12.entry_id], [m1320.entry_id]]

    # Blank meal stays out of food.recent_meals.
    recent = food.recent_meals(store.current("food"))
    assert all(r["items"] for r in recent)

    # taste_habit skips unnamed sparse meals (no confidence drop, no item_rasa missing).
    th = habituation.taste_habit(store, T0 + 6 * HOUR)
    assert all(m.signal != "item_rasa" for m in th.input_report.missing)
    assert th.input_report.confidence == pytest.approx(1.0)

    # effect_check attached to unnamed sparse meal stays out of check_rows.
    store.record(
        "effect_check",
        {"exposure": blank_id, "mind": 2},
        T0 + 5 * HOUR,
        "exact",
        "manual",
        "UTC",
    )
    assert effect_checks.check_rows(store) == []

    # Strict G-MIG-2 food_after.meal refuses a blank sparse meal; pairs._sittings stays 2.
    with pytest.raises(PayloadError, match="invalid food"):
        store.record(
            "food_after",
            {"meal": blank_id, "effects": ["heavy"]},
            T0 + 5 * HOUR,
            "exact",
            "manual",
            "UTC",
        )
    sittings = pairs_mod._sittings(store, T0 + 6 * HOUR)
    assert len(sittings) == 2

    # Imprecise part_of_day and within_30min food entries are excluded from pairs._sittings
    # and pairs._meal_outcomes while staying in store.current("food").
    pod = store.record(
        "food",
        {"items": ["shali_rice"], "portion": "usual"},
        (T0, T0 + 4 * HOUR),
        "part_of_day",
        "manual",
        "UTC",
    )
    w30 = store.record(
        "food",
        {"items": ["mudga"], "portion": "usual"},
        (T0 + 2 * HOUR, T0 + 2 * HOUR + timedelta(minutes=30)),
        "within_30min",
        "manual",
        "UTC",
    )
    store.record(
        "food_after",
        {"meal": pod.entry_id, "effects": ["heavy"]},
        T0 + 5 * HOUR,
        "exact",
        "manual",
        "UTC",
    )
    store.record(
        "food_after",
        {"meal": w30.entry_id, "effects": ["heavy"]},
        T0 + 5 * HOUR,
        "exact",
        "manual",
        "UTC",
    )
    assert len(pairs_mod._sittings(store, T0 + 6 * HOUR)) == 2
    assert pairs_mod._meal_outcomes(store, T0 + 6 * HOUR) == {}
    assert {e.entry_id for e in store.current("food")} >= {pod.entry_id, w30.entry_id}

    # Ledger with ONLY a blank meal keeps NO_FOOD_FACTOR = 0.5.
    with closing(Store(":memory:", clock=lambda: T0 + 6 * HOUR)) as s2:
        s2.save_manual_meal(
            instance=s2.db_id,
            action_id="act-only-blank",
            intent="ate",
            occurred=(T0, T0),
            precision="exact",
            tz="UTC",
            payload={},
        )
        assert quality_reading(s2, T0 + 6 * HOUR).input_report.confidence == pytest.approx(
            NO_FOOD_FACTOR
        )


def test_fit_threshold_29_to_30_to_29_with_manual_sparse_meal() -> None:
    now = datetime(2030, 5, 1, 12, 0, tzinfo=UTC)
    with closing(Store(":memory:", clock=lambda: now)) as store:
        for i in range(29):
            at = now - timedelta(days=30 - i)
            store.record(
                "food",
                {"items": ["shali_rice"], "portion": "usual"},
                at,
                "exact",
                "manual",
                "UTC",
            )
        uses = fits_mod._uses(store, now)
        assert uses["shali_rice"] == 29
        assert all(p.key != "tau.shali_rice" for p in fits_mod.parameters(uses))

        # Add 1 named unportioned MANUAL sparse meal: stays 29 (ineligible)!
        added = store.save_manual_meal(
            instance=store.db_id,
            action_id="act-fit-1",
            intent="ate",
            occurred=(now - timedelta(hours=2), now - timedelta(hours=2)),
            precision="exact",
            tz="UTC",
            payload={"items": ["shali_rice"]},
        )
        uses = fits_mod._uses(store, now)
        assert uses["shali_rice"] == 29
        assert all(p.key != "tau.shali_rice" for p in fits_mod.parameters(uses))

        # Supply an actual portion: rises to 30 (eligible)!
        store.save_manual_meal(
            instance=store.db_id,
            action_id="act-fit-2",
            intent="edit",
            entry_id=added["entry_id"],
            expected_version=1,
            payload={"items": ["shali_rice"], "portion": "small"},
        )
        uses = fits_mod._uses(store, now)
        assert uses["shali_rice"] == 30
        assert any(p.key == "tau.shali_rice" for p in fits_mod.parameters(uses))

        # Clear portion again: drops back to 29 (ineligible)!
        store.save_manual_meal(
            instance=store.db_id,
            action_id="act-fit-3",
            intent="edit",
            entry_id=added["entry_id"],
            expected_version=2,
            payload={"items": ["shali_rice"]},
        )
        uses = fits_mod._uses(store, now)
        assert uses["shali_rice"] == 29
        assert all(p.key != "tau.shali_rice" for p in fits_mod.parameters(uses))


def test_adr008_section4_span_override_preserved_with_calendar_and_exposures() -> None:
    s0 = datetime(2030, 3, 1, 0, 0, tzinfo=UTC)
    s_end = datetime(2030, 3, 4, 0, 0, tzinfo=UTC)
    now = datetime(2030, 3, 10, 12, 0, tzinfo=UTC)
    with closing(Store(":memory:", clock=lambda: now)) as store:
        store.record(
            "food",
            {
                "items": ["shali_rice"],
                "portion": "usual",
                "span": {"mode": "typical", "days_off": 0},
            },
            (s0, s_end),
            "day_span",
            "manual",
            "UTC",
        )
        # Before blank single: all 3 days are span exposures.
        before_exp = exposures(store, s0, s_end)
        assert {r.day for r in before_exp.rows if r.from_span} == {
            date(2030, 3, 1),
            date(2030, 3, 2),
            date(2030, 3, 3),
        }

        # Blank confirmed timed sparse meal on Mar 2 overrides span -> entries for Mar 2.
        mar2 = datetime(2030, 3, 2, 12, 0, tzinfo=UTC)
        blank = store.save_manual_meal(
            instance=store.db_id,
            action_id="act-override",
            intent="ate",
            occurred=(mar2, mar2),
            precision="exact",
            tz="UTC",
            payload={},
        )
        sd = span_days(store, "food", date(2030, 3, 1), date(2030, 3, 3), "UTC")
        by_day = {d.date: d.basis for d in sd.days}
        assert by_day == {
            date(2030, 3, 1): "span",
            date(2030, 3, 2): "entries",
            date(2030, 3, 3): "span",
        }
        after_exp = exposures(store, s0, s_end)
        assert {r.day for r in after_exp.rows if r.from_span} == {
            date(2030, 3, 1),
            date(2030, 3, 3),
        }
        # Calendar shows the blank meal on Mar 2 without creating a continuation.
        cal = calendar_view.month(store, 2030, 3, "UTC", rollover_hour=3)
        mar2_cal = next(d for d in cal["days"] if d["date"] == "2030-03-02")
        assert mar2_cal["entries"]["food"]["manual"] == 1
        assert mar2_cal["continuations"] == []
        # Changing display zone shifts Mar 2 12:00 UTC cleanly (no crash, still counts once).
        cal_ny = calendar_view.month(store, 2030, 3, "America/New_York", rollover_hour=3)
        mar2_ny = next(d for d in cal_ny["days"] if d["date"] == "2030-03-02")
        assert mar2_ny["entries"]["food"]["manual"] == 1

        # Retracting the blank meal restores the span exposure for Mar 2.
        store.retract_meal(
            instance=store.db_id,
            action_id="act-override-ret",
            entry_id=blank["entry_id"],
            expected_version=1,
        )
        restored_exp = exposures(store, s0, s_end)
        assert {r.day for r in restored_exp.rows if r.from_span} == {
            date(2030, 3, 1),
            date(2030, 3, 2),
            date(2030, 3, 3),
        }
