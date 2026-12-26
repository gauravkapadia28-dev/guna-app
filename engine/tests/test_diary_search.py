"""Tests for private local diary search (PRD §6, C2). Synthetic data only."""

from __future__ import annotations

import json
import subprocess
import sys
from collections.abc import Iterator
from datetime import UTC, date, datetime, timedelta
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

import pytest

from guna_engine import backup, bridge, diary_search, guide
from guna_engine.store import Store
from guna_engine.store.common import fmt

T0 = datetime(2030, 5, 10, 12, 0, tzinfo=UTC)
HOUR = timedelta(hours=1)
DAY = timedelta(days=1)


class _Clock:
    def __init__(self, start: datetime) -> None:
        self.now = start

    def __call__(self) -> datetime:
        return self.now

    def advance(self, delta: timedelta) -> datetime:
        self.now += delta
        return self.now


@pytest.fixture
def clock() -> _Clock:
    return _Clock(T0)


@pytest.fixture
def store(clock: _Clock) -> Iterator[Store]:
    db = Store(":memory:", clock=clock)
    try:
        yield db
    finally:
        db.close()


@pytest.fixture
def opened_bridge(tmp_path: Path) -> Iterator[str]:
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None
    path = str(tmp_path / "diary_search.db")
    opened = json.loads(
        bridge.handle(
            json.dumps({"v": 1, "id": "open", "op": "engine.open", "args": {"path": path}})
        )
    )
    assert opened["ok"] is True
    info = json.loads(
        bridge.handle(json.dumps({"v": 1, "id": "info", "op": "engine.info", "args": {}}))
    )
    assert info["ok"] is True
    yield info["result"]["db_id"]
    if bridge._engine.store is not None:
        bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None


def _call(op: str, args: dict[str, Any] | None = None) -> dict[str, Any]:
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": "r1", "op": op, "args": args or {}})))


def _insert_non_instant(
    store: Store,
    entry_id: str,
    kind: str,
    payload: dict[str, Any],
    *,
    time_shape: str = "date_only",
    retracted: bool = False,
) -> None:
    store.connection.execute(
        "INSERT INTO entry_versions ("
        "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
        "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
        "source_modified_at, source_origin, draft_incomplete, retract_reason, "
        "time_shape, time_meta"
        ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            entry_id,
            1,
            kind,
            json.dumps(payload),
            fmt(T0),
            fmt(T0),
            "exact",
            "UTC",
            fmt(T0),
            None,
            int(retracted),
            "manual",
            1,
            0,
            None,
            None,
            None,
            0,
            "user" if retracted else None,
            time_shape,
            json.dumps({"local_date": "2030-05-10"}),
        ),
    )


def test_empty_query_and_sparse_food_snippet(store: Store, clock: _Clock) -> None:
    empty_res = diary_search.search(store, "")
    assert empty_res["total"] == 0
    assert empty_res["results"] == []
    assert empty_res["query"] == ""
    assert empty_res["sort"] == "occurred"
    assert empty_res["input_report"]["basis"] == "prior"
    assert empty_res["input_report"]["used"] == []

    sparse = store.save_manual_meal(
        instance=store.db_id,
        action_id="a1",
        intent="ate",
        occurred=(T0 - HOUR, T0 - HOUR),
        precision="exact",
        tz="UTC",
        payload={},
    )
    clock.advance(HOUR)
    note = store.record("note", {"text": "Calm evening walk"}, T0, "exact", "manual", "UTC")

    res = diary_search.search(store)
    assert res["total"] == 2
    assert [r["entry_id"] for r in res["results"]] == [note.entry_id, sparse["entry_id"]]
    assert res["results"][0]["snippet"] == "Calm evening walk"
    assert res["results"][1]["snippet"] == "Meal \u00b7 details not recorded"
    assert "usual" not in res["results"][1]["snippet"].casefold()
    assert res["input_report"]["basis"] == "data"
    assert res["input_report"]["used"][0]["sources"] == ["manual"]


def test_text_matching_unicode_and_case_insensitive(store: Store) -> None:
    meal = store.record(
        "food",
        {"items": ["Cr\u00e8me br\u00fbl\u00e9e", "Dal Tadka"], "portion": "small"},
        T0 - 2 * HOUR,
        "exact",
        "manual",
        "UTC",
    )
    note = store.record(
        "note",
        {"text": "Visited Stra\u00dfe caf\u00e9 after lunch"},
        T0 - HOUR,
        "exact",
        "manual",
        "UTC",
    )
    sub = store.record(
        "substance",
        {"substance": "caffeine"},
        T0,
        "exact",
        "manual",
        "UTC",
    )

    assert [r["entry_id"] for r in diary_search.search(store, "CR\u00c8ME")["results"]] == [
        meal.entry_id
    ]
    assert [r["entry_id"] for r in diary_search.search(store, "dal tadka")["results"]] == [
        meal.entry_id
    ]
    assert [r["entry_id"] for r in diary_search.search(store, "STRASSE")["results"]] == [
        note.entry_id
    ]
    assert [r["entry_id"] for r in diary_search.search(store, "CAFFEINE")["results"]] == [
        sub.entry_id
    ]
    # Matches kind name as well.
    assert [r["entry_id"] for r in diary_search.search(store, "substance")["results"]] == [
        sub.entry_id
    ]


def test_food_real_fields_and_unsupported_note_ignored(store: Store) -> None:
    meal = store.record(
        "food",
        {
            "items": ["Khichdi"],
            "portion": "small",
            "temperature": "warm",
            "hunger_before": 2,
            "previous_digested": "yes",
            "processing": ["boiled"],
            "ingredient_tags": ["ghee"],
            "eaten_with": ["pickle"],
            "amount": "1 bowl",
            "since_last_meal": "3h_to_6h",
            "place": "outside",
            "company": "with_people",
            "liking": 3,
        },
        T0 - HOUR,
        "exact",
        "manual",
        "UTC",
    )
    sparse_meal = store.save_manual_meal(
        instance=store.db_id,
        action_id="real-meal-1",
        intent="ate",
        occurred=(T0 - 2 * HOUR, T0 - 2 * HOUR),
        precision="exact",
        tz="UTC",
        payload={"items": ["Poha"], "portion": "small", "place": "home"},
    )
    # Legacy row carrying unsupported food.note and unknown field must NOT match or leak.
    store.connection.execute(
        "INSERT INTO entry_versions ("
        "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
        "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
        "source_modified_at, source_origin, draft_incomplete, retract_reason, "
        "time_shape, time_meta"
        ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            "food-legacy-note",
            1,
            "food",
            json.dumps(
                {
                    "items": ["Upma"],
                    "portion": "usual",
                    "note": "legacy-hidden-note",
                    "secret_ext": "leak-me",
                }
            ),
            fmt(T0),
            fmt(T0),
            "exact",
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
            "instant",
            None,
        ),
    )
    for token in (
        "khichdi",
        "ghee",
        "outside",
        "with_people",
        "with people",
        "boiled",
        "warm",
        "pickle",
        "bowl",
        "3h_to_6h",
    ):
        found = diary_search.search(store, token)
        assert meal.entry_id in {r["entry_id"] for r in found["results"]}, token
    assert sparse_meal["entry_id"] in {
        r["entry_id"] for r in diary_search.search(store, "poha")["results"]
    }
    assert diary_search.search(store, "legacy-hidden-note")["total"] == 0
    assert diary_search.search(store, "leak-me")["total"] == 0
    upma_snippet = diary_search.search(store, "upma")["results"][0]["snippet"]
    assert upma_snippet == "Upma"


def test_excluded_parent_food_not_leaked_through_food_after(store: Store, clock: _Clock) -> None:
    meal = store.record(
        "food",
        {"items": ["Secret Biriyani"], "portion": "large"},
        T0 - HOUR,
        "exact",
        "manual",
        "UTC",
    )
    clock.advance(HOUR)
    after = store.record(
        "food_after",
        {"meal": meal.entry_id, "effects": ["heavy", "bloated"]},
        T0,
        "exact",
        "manual",
        "UTC",
    )

    # With parent excluded, querying hidden parent's raw entry_id or dish name returns 0 hits.
    by_id = diary_search.search(store, meal.entry_id, exclude_kinds=["food"])
    assert by_id["total"] == 0
    assert by_id["results"] == []
    assert by_id["input_report"]["used"] == []

    by_dish = diary_search.search(store, "Secret Biriyani", exclude_kinds=["food"])
    assert by_dish["total"] == 0
    assert by_dish["results"] == []

    # Visible food_after remains readable on its own safe fields only.
    by_effect = diary_search.search(store, "heavy", exclude_kinds=["food"])
    assert by_effect["total"] == 1
    row = by_effect["results"][0]
    assert row["entry_id"] == after.entry_id
    assert "heavy" in row["snippet"]
    assert "bloated" in row["snippet"]
    assert meal.entry_id not in row["snippet"]
    assert "meal" not in row["snippet"].casefold()
    assert "biriyani" not in row["snippet"].casefold()
    assert by_effect["input_report"]["used"] == [
        {"signal": "entries", "sources": ["manual"], "coverage": 1.0}
    ]

    # Reverse direction: excluding food_after never leaks effects or child ID onto food.
    rev = diary_search.search(store, "heavy", exclude_kinds=["food_after"])
    assert rev["total"] == 0
    parent_row = diary_search.search(store, "biriyani", exclude_kinds=["food_after"])["results"][0]
    assert after.entry_id not in parent_row["snippet"]
    assert "heavy" not in parent_row["snippet"]

    # private_mode blocks both payload values and parent IDs.
    assert diary_search.search(store, meal.entry_id, private_mode=True)["total"] == 0
    assert diary_search.search(store, "heavy", private_mode=True)["total"] == 0
    priv_meta = diary_search.search(store, "food_after", private_mode=True)
    assert [r["entry_id"] for r in priv_meta["results"]] == [after.entry_id]
    assert priv_meta["results"][0]["snippet"] is None


def test_excluded_parent_not_leaked_through_effect_check(store: Store, clock: _Clock) -> None:
    meal = store.record(
        "food",
        {"items": ["Hidden Paneer"], "portion": "small"},
        T0 - 2 * HOUR,
        "exact",
        "manual",
        "UTC",
    )
    sub = store.record(
        "substance",
        {"substance": "cannabis", "form": "edible"},
        T0 - HOUR,
        "exact",
        "manual",
        "UTC",
    )
    clock.advance(HOUR)
    chk_food = store.record(
        "effect_check",
        {"exposure": meal.entry_id, "mind": 2, "body": 1, "wearing_off": True},
        T0,
        "exact",
        "manual",
        "UTC",
    )
    chk_sub = store.record(
        "effect_check",
        {"exposure": sub.entry_id, "mind": 3, "body": 2},
        T0 + timedelta(minutes=10),
        "exact",
        "manual",
        "UTC",
    )

    excl = ["food", "substance"]
    assert diary_search.search(store, meal.entry_id, exclude_kinds=excl)["total"] == 0
    assert diary_search.search(store, sub.entry_id, exclude_kinds=excl)["total"] == 0
    assert diary_search.search(store, "paneer", exclude_kinds=excl)["total"] == 0
    assert diary_search.search(store, "cannabis", exclude_kinds=excl)["total"] == 0
    assert diary_search.search(store, "edible", exclude_kinds=excl)["total"] == 0
    assert diary_search.search(store, "wearing_off", exclude_kinds=excl)["total"] == 0

    found = diary_search.search(store, "mind", exclude_kinds=excl)
    assert {r["entry_id"] for r in found["results"]} == {chk_food.entry_id, chk_sub.entry_id}
    for row in found["results"]:
        assert meal.entry_id not in row["snippet"]
        assert sub.entry_id not in row["snippet"]
        assert "exposure" not in row["snippet"].casefold()
        assert "wearing_off" not in row["snippet"].casefold()
    by_id = {r["entry_id"]: r["snippet"] for r in found["results"]}
    assert by_id[chk_food.entry_id] == "mind: 2 \u00b7 body: 1"
    assert by_id[chk_sub.entry_id] == "mind: 3 \u00b7 body: 2"


def test_unknown_kind_and_internal_fields_never_dumped(store: Store) -> None:
    hunch = store.record(
        "hunch",
        {
            "target": "phase_turn_down",
            "confidence": 70,
            "check_by": "2030-05-15",
            "text": "energy dipping soon",
        },
        T0 - HOUR,
        "exact",
        "manual",
        "UTC",
    )
    outcome = store.record(
        "hunch_outcome",
        {"hunch": hunch.entry_id, "happened": True},
        T0,
        "exact",
        "manual",
        "UTC",
    )
    assert diary_search.search(store, hunch.entry_id, exclude_kinds=["hunch"])["total"] == 0
    out_row = diary_search.search(store, "hunch_outcome", exclude_kinds=["hunch"])["results"][0]
    assert out_row["entry_id"] == outcome.entry_id
    assert hunch.entry_id not in out_row["snippet"]
    assert "happened: True" == out_row["snippet"]

    sleep_entry = store.record(
        "sleep",
        {
            "quality": 4,
            "awakenings": 2,
            "nap": False,
            "sleep_aid": True,
            "wake_bouts": [
                {
                    "start": fmt(T0 - 4 * HOUR),
                    "end": fmt(T0 - 3 * HOUR - timedelta(minutes=45)),
                    "from": "phone",
                }
            ],
        },
        (T0 - 8 * HOUR, T0),
        "exact",
        "manual",
        "UTC",
    )
    assert diary_search.search(store, "wake_bouts")["total"] == 0
    assert diary_search.search(store, "sleep_aid")["total"] == 0
    assert diary_search.search(store, "phone")["total"] == 0
    sleep_row = diary_search.search(store, "sleep")["results"][0]
    assert sleep_row["entry_id"] == sleep_entry.entry_id
    assert sleep_row["snippet"] == "quality: 4 \u00b7 awakenings: 2 \u00b7 nap: False"

    # Unknown kind: match/show ONLY non-sensitive metadata (kind, date).
    store.connection.execute(
        "INSERT INTO entry_versions ("
        "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
        "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
        "source_modified_at, source_origin, draft_incomplete, retract_reason, "
        "time_shape, time_meta"
        ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            "mystery-1",
            1,
            "mystery_kind",
            json.dumps({"secret": "top-secret-token", "external_ref": "ext-999"}),
            fmt(T0),
            fmt(T0),
            "exact",
            "UTC",
            fmt(T0),
            None,
            0,
            "manual",
            1,
            0,
            "ext-999",
            None,
            None,
            0,
            None,
            "instant",
            None,
        ),
    )
    assert diary_search.search(store, "top-secret-token")["total"] == 0
    assert diary_search.search(store, "ext-999")["total"] == 0
    mystery = diary_search.search(store, "mystery_kind")
    assert mystery["total"] == 1
    assert mystery["results"][0]["snippet"] is None


def test_food_typed_aliases_and_serving_descriptions(store: Store) -> None:
    more_meal = store.record(
        "food",
        {
            "items": ["Dal", "Dal"],
            "item_keys": ["K1", "K2"],
            "portion": "usual",
            "variations": {
                "version": 1,
                "observations": [
                    {
                        "scope": "item",
                        "item_key": "K2",
                        "dimension": "pungency",
                        "comparison": "more",
                    }
                ],
            },
        },
        T0 - 4 * HOUR,
        "exact",
        "manual",
        "UTC",
    )
    less_meal = store.record(
        "food",
        {
            "items": ["Sambar"],
            "item_keys": ["L1"],
            "portion": "usual",
            "variations": {
                "version": 1,
                "observations": [
                    {
                        "scope": "item",
                        "item_key": "L1",
                        "dimension": "pungency",
                        "comparison": "less",
                    }
                ],
            },
        },
        T0 - 3 * HOUR,
        "exact",
        "manual",
        "UTC",
    )
    usual_meal = store.record(
        "food",
        {
            "items": ["Rasam"],
            "item_keys": ["U1"],
            "portion": "usual",
            "variations": {
                "version": 1,
                "observations": [
                    {
                        "scope": "item",
                        "item_key": "U1",
                        "dimension": "pungency",
                        "comparison": "usual",
                    }
                ],
            },
        },
        T0 - 2 * HOUR,
        "exact",
        "manual",
        "UTC",
    )
    abs_meal = store.record(
        "food",
        {
            "items": ["Chutney"],
            "item_keys": ["A1"],
            "portion": "small",
            "variations": {
                "version": 1,
                "observations": [
                    {
                        "scope": "item",
                        "item_key": "A1",
                        "dimension": "pungency",
                        "absolute": "spicy",
                    }
                ],
            },
        },
        T0 - HOUR,
        "exact",
        "manual",
        "UTC",
    )

    for term in ("spicier", "more spicy", "pungency", "spicy"):
        ids = {r["entry_id"] for r in diary_search.search(store, term)["results"]}
        assert more_meal.entry_id in ids, term

    dal_row = next(
        r
        for r in diary_search.search(store, "spicier")["results"]
        if r["entry_id"] == more_meal.entry_id
    )
    assert dal_row["snippet"] == "Dal, Dal (more spicy)"
    assert "K1" not in dal_row["snippet"]
    assert "K2" not in dal_row["snippet"]
    assert diary_search.search(store, "K1")["total"] == 0
    assert diary_search.search(store, "K2")["total"] == 0

    less_res = diary_search.search(store, "less spicy")
    assert [r["entry_id"] for r in less_res["results"]] == [less_meal.entry_id]
    assert less_res["results"][0]["snippet"] == "Sambar (less spicy)"

    usual_res = diary_search.search(store, "usual spice")
    assert [r["entry_id"] for r in usual_res["results"]] == [usual_meal.entry_id]
    assert usual_res["results"][0]["snippet"] == "Rasam (usual spice)"

    spicy_ids = {r["entry_id"] for r in diary_search.search(store, "spicy")["results"]}
    assert {more_meal.entry_id, less_meal.entry_id, abs_meal.entry_id} <= spicy_ids
    chutney_row = next(
        r
        for r in diary_search.search(store, "chutney")["results"]
        if r["entry_id"] == abs_meal.entry_id
    )
    assert chutney_row["snippet"] == "Chutney (spicy)"


def test_visibility_lifecycle_rename_clear_relink_retract_as_of_restore(
    clock: _Clock, tmp_path: Path
) -> None:
    store = Store(str(tmp_path / "live.db"), clock=clock)
    try:
        meal_a = store.record(
            "food",
            {
                "items": ["Old Dal", "Old Dal"],
                "item_keys": ["K1", "K2"],
                "portion": "usual",
                "variations": {
                    "version": 1,
                    "observations": [
                        {
                            "scope": "item",
                            "item_key": "K2",
                            "dimension": "pungency",
                            "comparison": "more",
                        }
                    ],
                },
            },
            T0 - 2 * HOUR,
            "exact",
            "manual",
            "UTC",
        )
        clock.advance(timedelta(minutes=5))
        meal_b = store.record(
            "food",
            {"items": ["Plain Curd"], "portion": "small"},
            T0 - HOUR,
            "exact",
            "manual",
            "UTC",
        )
        clock.advance(timedelta(minutes=5))
        after = store.record(
            "food_after",
            {"meal": meal_a.entry_id, "effects": ["heavy"]},
            T0,
            "exact",
            "manual",
            "UTC",
        )

        t_before = clock.now
        snap = str(tmp_path / "before_edits.db")
        backup.snapshot(snap, store)

        clock.advance(timedelta(minutes=10))
        # Rename items with new item_keys and explicitly clear variations.
        store.edit(
            meal_a.entry_id,
            {
                "payload": {
                    "items": ["Renamed Dal", "Renamed Dal"],
                    "item_keys": ["K3", "K4"],
                    "portion": "usual",
                },
                "clear_variations": True,
            },
        )
        clock.advance(timedelta(minutes=5))
        # Relink food_after to meal_b.
        store.edit(after.entry_id, {"payload": {"meal": meal_b.entry_id, "effects": ["fine"]}})
        clock.advance(timedelta(minutes=5))
        # Retract meal_b so food_after points at a retracted parent.
        store.retract(meal_b.entry_id)

        assert diary_search.search(store, "Old Dal")["total"] == 0
        assert [r["entry_id"] for r in diary_search.search(store, "Renamed Dal")["results"]] == [
            meal_a.entry_id
        ]
        assert diary_search.search(store, "spicier")["total"] == 0
        assert diary_search.search(store, "pungency")["total"] == 0
        assert diary_search.search(store, meal_a.entry_id)["total"] == 0
        assert diary_search.search(store, meal_b.entry_id)["total"] == 0
        assert diary_search.search(store, "Plain Curd")["total"] == 0
        fine_row = diary_search.search(store, "fine")["results"][0]
        assert fine_row["entry_id"] == after.entry_id
        assert fine_row["snippet"] == "effects: fine"

        # Historical as_of cutoff sees pre-edit state accurately.
        hist = store.as_of(t_before)
        assert [r["entry_id"] for r in diary_search.search(hist, "spicier")["results"]] == [
            meal_a.entry_id
        ]
        assert [r["entry_id"] for r in diary_search.search(hist, "Old Dal")["results"]] == [
            meal_a.entry_id
        ]
        assert diary_search.search(hist, "Renamed Dal")["total"] == 0
        assert [r["entry_id"] for r in diary_search.search(hist, "heavy")["results"]] == [
            after.entry_id
        ]
        assert diary_search.search(hist, meal_a.entry_id)["total"] == 0

        # After backup.restore(), state reverts cleanly and parent IDs still never leak.
        backup.restore(store, snap)
        assert [r["entry_id"] for r in diary_search.search(store, "Old Dal")["results"]] == [
            meal_a.entry_id
        ]
        assert [r["entry_id"] for r in diary_search.search(store, "spicier")["results"]] == [
            meal_a.entry_id
        ]
        assert diary_search.search(store, "Renamed Dal")["total"] == 0
        assert diary_search.search(store, meal_a.entry_id, exclude_kinds=["food"])["total"] == 0
        assert (
            diary_search.search(store, "heavy", exclude_kinds=["food"])["results"][0]["snippet"]
            == "effects: heavy"
        )
    finally:
        store.close()


def test_half_open_rollover_day_boundaries_and_dst(store: Store) -> None:
    # Exact 03:00 boundary in UTC: 2030-03-07 vs 2030-03-08.
    before_cut = store.record(
        "note",
        {"text": "before rollover"},
        datetime(2030, 3, 8, 2, 59, 59, tzinfo=UTC),
        "exact",
        "manual",
        "UTC",
    )
    at_cut = store.record(
        "note",
        {"text": "at rollover"},
        datetime(2030, 3, 8, 3, 0, 0, tzinfo=UTC),
        "exact",
        "manual",
        "UTC",
    )
    draft_at_cut = store.record(
        "note",
        {"text": "draft at rollover"},
        datetime(2030, 3, 8, 3, 0, 0, tzinfo=UTC),
        "exact",
        "draft",
        "UTC",
    )
    ret_at_cut = store.record(
        "note",
        {"text": "retracted at rollover"},
        datetime(2030, 3, 8, 3, 0, 0, tzinfo=UTC),
        "exact",
        "manual",
        "UTC",
    )
    store.retract(ret_at_cut.entry_id)

    # Positive overnight interval spanning rollover vs ending/starting right on rollover.
    overnight = store.record(
        "sleep",
        {"quality": 4},
        (datetime(2030, 3, 7, 23, 0, tzinfo=UTC), datetime(2030, 3, 8, 7, 0, tzinfo=UTC)),
        "exact",
        "manual",
        "UTC",
    )
    ends_at_cut = store.record(
        "exercise",
        {"type": "walk", "intensity": "light"},
        (datetime(2030, 3, 8, 2, 0, tzinfo=UTC), datetime(2030, 3, 8, 3, 0, tzinfo=UTC)),
        "exact",
        "manual",
        "UTC",
    )
    starts_at_cut = store.record(
        "exercise",
        {"type": "run", "intensity": "moderate"},
        (datetime(2030, 3, 8, 3, 0, tzinfo=UTC), datetime(2030, 3, 8, 4, 0, tzinfo=UTC)),
        "exact",
        "manual",
        "UTC",
    )

    d7 = diary_search.search(
        store,
        "",
        day=date(2030, 3, 7),
        tz="UTC",
        rollover_hour=3,
        include_drafts=True,
        include_retracted=True,
    )
    d8 = diary_search.search(
        store,
        "",
        day=date(2030, 3, 8),
        tz="UTC",
        rollover_hour=3,
        include_drafts=True,
        include_retracted=True,
    )
    d7_ids = {r["entry_id"] for r in d7["results"]}
    d8_ids = {r["entry_id"] for r in d8["results"]}

    assert d7_ids == {before_cut.entry_id, overnight.entry_id, ends_at_cut.entry_id}
    assert d8_ids == {
        at_cut.entry_id,
        draft_at_cut.entry_id,
        ret_at_cut.entry_id,
        overnight.entry_id,
        starts_at_cut.entry_id,
    }
    assert at_cut.entry_id not in d7_ids
    assert draft_at_cut.entry_id not in d7_ids
    assert ret_at_cut.entry_id not in d7_ids

    # Explicit start/end with half_open=True vs default closed.
    win_start = datetime(2030, 3, 7, 3, 0, tzinfo=UTC)
    win_end = datetime(2030, 3, 8, 3, 0, tzinfo=UTC)
    ho = diary_search.search(store, "", start=win_start, end=win_end, half_open=True)
    assert {r["entry_id"] for r in ho["results"]} == d7_ids
    closed = diary_search.search(store, "", start=win_start, end=win_end, half_open=False)
    assert at_cut.entry_id in {r["entry_id"] for r in closed["results"]}

    # Zone change: 2030-03-08T08:00Z is 03:00 EST in America/New_York (rollover boundary).
    ny_zone = ZoneInfo("America/New_York")
    ny_at_cut = store.record(
        "note",
        {"text": "ny rollover"},
        datetime(2030, 3, 8, 3, 0, tzinfo=ny_zone),
        "exact",
        "manual",
        "America/New_York",
    )
    ny_d7 = diary_search.search(
        store, "ny rollover", day=date(2030, 3, 7), tz="America/New_York", rollover_hour=3
    )
    ny_d8 = diary_search.search(
        store, "ny rollover", day=date(2030, 3, 8), tz="America/New_York", rollover_hour=3
    )
    assert ny_d7["total"] == 0
    assert [r["entry_id"] for r in ny_d8["results"]] == [ny_at_cut.entry_id]

    # DST spring-forward in America/New_York (2030-03-10): 03:00 EDT is 07:00Z.
    dst_point = store.record(
        "note",
        {"text": "dst edge"},
        datetime(2030, 3, 10, 7, 0, tzinfo=UTC),
        "exact",
        "manual",
        "America/New_York",
    )
    assert (
        diary_search.search(
            store, "dst edge", day=date(2030, 3, 9), tz="America/New_York", rollover_hour=3
        )["total"]
        == 0
    )
    assert [
        r["entry_id"]
        for r in diary_search.search(
            store, "dst edge", day=date(2030, 3, 10), tz="America/New_York", rollover_hour=3
        )["results"]
    ] == [dst_point.entry_id]


def test_sort_occurred_vs_logged_at_and_alias(store: Store, clock: _Clock) -> None:
    older_entry = store.record("note", {"text": "entry A"}, T0 - 2 * DAY, "exact", "manual", "UTC")
    clock.advance(HOUR)
    newer_entry = store.record("note", {"text": "entry B"}, T0 - DAY, "exact", "manual", "UTC")
    clock.advance(HOUR)
    backfilled = store.record(
        "note",
        {"text": "entry C backfilled"},
        T0 - 10 * DAY,
        "exact",
        "manual",
        "UTC",
        backfilled=True,
    )
    clock.advance(HOUR)
    edited = store.edit(older_entry.entry_id, {"payload": {"text": "entry A edited"}})

    by_occ = diary_search.search(store, sort="occurred")
    assert [r["entry_id"] for r in by_occ["results"]] == [
        newer_entry.entry_id,
        edited.entry_id,
        backfilled.entry_id,
    ]
    assert by_occ["sort"] == "occurred"

    by_logged = diary_search.search(store, sort="logged_at")
    assert [r["entry_id"] for r in by_logged["results"]] == [
        edited.entry_id,
        backfilled.entry_id,
        newer_entry.entry_id,
    ]
    assert by_logged["sort"] == "logged_at"

    by_alias = diary_search.search(store, sort="recently_changed")
    assert by_alias["sort"] == "logged_at"
    assert [r["entry_id"] for r in by_alias["results"]] == [
        edited.entry_id,
        backfilled.entry_id,
        newer_entry.entry_id,
    ]


def test_sort_tie_breaks_by_entry_id(store: Store) -> None:
    e1 = store.record("note", {"text": "tie 1"}, T0, "exact", "manual", "UTC")
    e2 = store.record("note", {"text": "tie 2"}, T0, "exact", "manual", "UTC")
    expected = sorted([e1.entry_id, e2.entry_id])
    res = diary_search.search(store, sort="occurred")
    assert [r["entry_id"] for r in res["results"]] == expected


def test_include_drafts_passive_retracted_kinds_and_range(store: Store, clock: _Clock) -> None:
    manual = store.record("note", {"text": "alpha"}, T0 - 2 * DAY, "exact", "manual", "UTC")
    clock.advance(HOUR)
    draft = store.record("note", {"text": "alpha draft"}, T0 - DAY, "exact", "draft", "UTC")
    clock.advance(HOUR)
    _, passive = store.record_passive(
        "heart_rate",
        {"bpm_avg": 62, "note": "alpha passive"},
        (T0 - 3 * HOUR, T0 - 2 * HOUR),
        "hc:hr:1",
        T0,
        "UTC",
    )
    clock.advance(HOUR)
    to_retract = store.record("note", {"text": "alpha gone"}, T0 - HOUR, "exact", "manual", "UTC")
    store.retract(to_retract.entry_id)
    clock.advance(HOUR)
    draft_retract = store.record("note", {"text": "alpha draft gone"}, T0, "exact", "draft", "UTC")
    store.retract(draft_retract.entry_id)

    # Default: confirmed non-retracted non-passive only.
    default_res = diary_search.search(store, "alpha")
    assert [r["entry_id"] for r in default_res["results"]] == [manual.entry_id]

    with_drafts = diary_search.search(store, "alpha", include_drafts=True)
    assert {r["entry_id"] for r in with_drafts["results"]} == {manual.entry_id, draft.entry_id}

    # Passive heart_rate is NOT in the safe field allowlist: its unexpected "note" must NOT match.
    with_passive = diary_search.search(store, "alpha", include_passive=True)
    assert [r["entry_id"] for r in with_passive["results"]] == [manual.entry_id]
    with_passive_meta = diary_search.search(store, "heart_rate", include_passive=True)
    assert [r["entry_id"] for r in with_passive_meta["results"]] == [passive.entry_id]
    assert with_passive_meta["results"][0]["snippet"] is None

    with_retracted = diary_search.search(store, "alpha", include_retracted=True)
    assert {r["entry_id"] for r in with_retracted["results"]} == {
        manual.entry_id,
        to_retract.entry_id,
    }
    ret_row = next(r for r in with_retracted["results"] if r["entry_id"] == to_retract.entry_id)
    assert ret_row["retracted"] is True

    with_all = diary_search.search(
        store, "alpha", include_drafts=True, include_passive=True, include_retracted=True
    )
    assert with_all["total"] == 4
    with_all_meta = diary_search.search(
        store, "", include_drafts=True, include_passive=True, include_retracted=True
    )
    assert with_all_meta["total"] == 5

    # kinds filter (including empty list).
    only_hr = diary_search.search(store, "", kinds=["heart_rate"], include_passive=True)
    assert [r["entry_id"] for r in only_hr["results"]] == [passive.entry_id]
    assert diary_search.search(store, "", kinds=[])["total"] == 0

    # start/end range overlap.
    ranged = diary_search.search(
        store, "", start=T0 - 90 * timedelta(minutes=1), end=T0, include_retracted=True
    )
    assert [r["entry_id"] for r in ranged["results"]] == [to_retract.entry_id]


def test_privacy_filtering_before_snippets_and_counts(store: Store) -> None:
    store.record("note", {"text": "private-secret-word"}, T0 - HOUR, "exact", "manual", "UTC")
    meal = store.record(
        "food",
        {"items": ["secret-soup"], "portion": "small"},
        T0,
        "exact",
        "manual",
        "UTC",
    )

    # exclude_kinds removes entries from BOTH results, total, and input_report.
    excluded = diary_search.search(store, "secret", exclude_kinds=["note"])
    assert excluded["total"] == 1
    assert [r["entry_id"] for r in excluded["results"]] == [meal.entry_id]

    excluded_all = diary_search.search(store, "secret", exclude_kinds=["note", "food"])
    assert excluded_all["total"] == 0
    assert excluded_all["results"] == []
    assert excluded_all["input_report"]["used"] == []

    # exclude_kinds wins over kinds.
    both = diary_search.search(store, "", kinds=["note"], exclude_kinds=["note"])
    assert both["total"] == 0

    # private_mode=True must NOT match payload text (no leak via counts!) and redacts snippets.
    leaked = diary_search.search(store, "private-secret-word", private_mode=True)
    assert leaked["total"] == 0
    assert leaked["results"] == []
    assert leaked["input_report"]["used"] == []

    meta_only = diary_search.search(store, "note", private_mode=True)
    assert meta_only["total"] == 1
    assert meta_only["results"][0]["snippet"] is None

    date_only = diary_search.search(store, "2030-05-10", private_mode=True)
    assert date_only["total"] == 2
    assert all(r["snippet"] is None for r in date_only["results"])


def test_private_mode_matches_local_date_in_tz(store: Store) -> None:
    # 2030-05-10T23:30:00Z is 2030-05-11 in Asia/Tokyo (UTC+9).
    late = datetime(2030, 5, 10, 23, 30, tzinfo=UTC)
    entry = store.record("note", {"text": "hidden"}, late, "exact", "manual", "UTC")
    res_tokyo = diary_search.search(store, "2030-05-11", private_mode=True, tz="Asia/Tokyo")
    assert [r["entry_id"] for r in res_tokyo["results"]] == [entry.entry_id]
    assert res_tokyo["results"][0]["snippet"] is None


def test_time_shape_non_instant_excluded_fail_closed(store: Store) -> None:
    live = store.record("note", {"text": "instant ok"}, T0, "exact", "manual", "UTC")
    _insert_non_instant(store, "ni-live", "note", {"text": "instant date_only"}, retracted=False)
    _insert_non_instant(
        store,
        "ni-ret",
        "note",
        {"text": "instant unknown_time"},
        time_shape="unknown_time",
        retracted=True,
    )

    res = diary_search.search(store, "instant", include_retracted=True, include_drafts=True)
    assert [r["entry_id"] for r in res["results"]] == [live.entry_id]
    assert res["total"] == 1


def test_limit_and_total_before_truncation(store: Store, clock: _Clock) -> None:
    for i in range(5):
        store.record("note", {"text": f"item {i}"}, T0 + i * HOUR, "exact", "manual", "UTC")
        clock.advance(HOUR)
    res = diary_search.search(store, "item", limit=2)
    assert res["total"] == 5
    assert len(res["results"]) == 2


def test_argument_validation(store: Store) -> None:
    with pytest.raises(ValueError, match="sort"):
        diary_search.search(store, sort="relevance")
    for bad_limit in (0, 201, True, False):
        with pytest.raises(ValueError, match="limit"):
            diary_search.search(store, limit=bad_limit)  # type: ignore[arg-type]
    with pytest.raises(ValueError, match="time zone"):
        diary_search.search(store, tz="Mars/Olympus")
    with pytest.raises(ValueError, match="timezone-aware"):
        diary_search.search(store, start=datetime(2030, 5, 10, 12, 0))
    with pytest.raises(ValueError, match="before start"):
        diary_search.search(store, start=T0, end=T0 - HOUR)
    with pytest.raises(TypeError, match="kinds"):
        diary_search.search(store, kinds="note")  # type: ignore[arg-type]
    with pytest.raises(ValueError, match="rollover_hour"):
        diary_search.search(store, rollover_hour=6)
    with pytest.raises(ValueError, match="day"):
        diary_search.search(store, day=date(2030, 5, 10), start=T0)
    with pytest.raises(TypeError, match="day"):
        diary_search.search(store, day=T0)  # type: ignore[arg-type]


def test_separate_from_guide_search(store: Store, monkeypatch: pytest.MonkeyPatch) -> None:
    def fail(*args: Any, **kwargs: Any) -> Any:
        raise AssertionError("diary_search must not call guide search/loader")

    monkeypatch.setattr(guide, "load_guide", fail)
    monkeypatch.setattr(guide, "search_pages", fail)
    store.record("note", {"text": "ordinary note"}, T0, "exact", "manual", "UTC")
    assert diary_search.search(store, "ordinary")["total"] == 1


def test_bridge_diary_search(opened_bridge: str) -> None:
    db_id = opened_bridge
    saved = _call(
        "diary.save_meal",
        {
            "instance": db_id,
            "action_id": "search-meal-1",
            "intent": "ate",
            "occurred": {"start": fmt(T0), "end": fmt(T0), "precision": "exact", "tz": "UTC"},
            "payload": {},
        },
    )
    assert saved["ok"] is True
    note = _call(
        "store.record",
        {
            "kind": "note",
            "payload": {"text": "Sensitive private remark"},
            "occurred": {
                "start": fmt(T0 + HOUR),
                "end": fmt(T0 + HOUR),
                "precision": "exact",
                "tz": "UTC",
            },
            "source": "manual",
        },
    )
    assert note["ok"] is True

    all_res = _call("diary.search", {})
    assert all_res["ok"] is True
    assert all_res["result"]["total"] == 2
    assert all_res["result"]["results"][1]["snippet"] == "Meal \u00b7 details not recorded"

    priv = _call("diary.search", {"query": "Sensitive", "private_mode": True})
    assert priv["ok"] is True
    assert priv["result"]["total"] == 0

    excl = _call(
        "diary.search", {"exclude_kinds": ["note"], "sort": "recently_changed", "limit": 1}
    )
    assert excl["ok"] is True
    assert excl["result"]["total"] == 1
    assert excl["result"]["sort"] == "logged_at"
    assert excl["result"]["results"][0]["entry_id"] == saved["result"]["entry_id"]

    # Validation errors carry detail.field.
    bad_sort = _call("diary.search", {"sort": "bogus"})
    assert bad_sort["ok"] is False
    assert bad_sort["error"]["code"] == "invalid_args"
    assert bad_sort["error"]["detail"]["field"] == "sort"

    bad_limit = _call("diary.search", {"limit": 201})
    assert bad_limit["ok"] is False
    assert bad_limit["error"]["code"] == "invalid_args"
    assert bad_limit["error"]["detail"]["field"] == "limit"

    bad_tz = _call("diary.search", {"tz": "Invalid/Zone"})
    assert bad_tz["ok"] is False
    assert bad_tz["error"]["code"] == "invalid_args"
    assert bad_tz["error"]["detail"]["field"] == "tz"

    # Bridge day / rollover_hour / half_open support.
    at_cut = _call(
        "store.record",
        {
            "kind": "note",
            "payload": {"text": "bridge rollover note"},
            "occurred": {
                "start": "2030-05-11T03:00:00Z",
                "end": "2030-05-11T03:00:00Z",
                "precision": "exact",
                "tz": "UTC",
            },
            "source": "manual",
        },
    )
    assert at_cut["ok"] is True
    day_prev = _call(
        "diary.search",
        {"query": "bridge rollover", "day": "2030-05-10", "rollover_hour": 3, "tz": "UTC"},
    )
    assert day_prev["ok"] is True
    assert day_prev["result"]["total"] == 0
    day_next = _call(
        "diary.search",
        {"query": "bridge rollover", "day": "2030-05-11", "rollover_hour": 3, "tz": "UTC"},
    )
    assert day_next["ok"] is True
    assert [r["entry_id"] for r in day_next["result"]["results"]] == [at_cut["result"]["entry_id"]]

    ho = _call(
        "diary.search",
        {
            "query": "bridge rollover",
            "start": "2030-05-10T03:00:00Z",
            "end": "2030-05-11T03:00:00Z",
            "half_open": True,
        },
    )
    assert ho["ok"] is True
    assert ho["result"]["total"] == 0

    bad_day = _call("diary.search", {"day": "2030/05/10"})
    assert bad_day["ok"] is False
    assert bad_day["error"]["code"] == "invalid_args"
    assert bad_day["error"]["detail"]["field"] == "day"

    bad_combo = _call("diary.search", {"day": "2030-05-10", "start": "2030-05-10T00:00:00Z"})
    assert bad_combo["ok"] is False
    assert bad_combo["error"]["code"] == "invalid_args"
    assert bad_combo["error"]["detail"]["field"] == "day"

    bad_rollover = _call("diary.search", {"rollover_hour": 7})
    assert bad_rollover["ok"] is False
    assert bad_rollover["error"]["code"] == "invalid_args"
    assert bad_rollover["error"]["detail"]["field"] == "rollover_hour"


def test_diary_search_not_open() -> None:
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None
    res = _call("diary.search", {"query": "x"})
    assert res["ok"] is False
    assert res["error"]["code"] == "not_open"


def test_diary_search_imports_without_numpy() -> None:
    code = (
        "import sys; sys.modules['numpy'] = None\n"
        "import guna_engine.diary_search as ds\n"
        "assert ds.DEFAULT_LIMIT == 50\n"
    )
    subprocess.run([sys.executable, "-I", "-c", code], check=True)
