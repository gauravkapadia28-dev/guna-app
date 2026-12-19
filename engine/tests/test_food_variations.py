"""Per-occurrence food variations: parsing, descriptive retrieval and link checks (W2-4)."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta

from guna_engine import bridge
from guna_engine.exposures import exposures
from guna_engine.food import recent_items, recent_meals
from guna_engine.food_variations import (
    dish_labels,
    meal_observations,
    variation_lines,
    variation_summary,
)
from guna_engine.store import Store

START = datetime(2030, 1, 5, 12, 0, tzinfo=UTC)


def _obs(key: str | None = None, **kw: object) -> dict[str, object]:
    body: dict[str, object] = {"dimension": "pungency", "scope": "item" if key else "meal"}
    if key:
        body["item_key"] = key
    body.update(kw)
    return body


def meal(
    store: Store,
    items: list[str],
    labels: dict[str, dict[str, object]] | None = None,
    day: int = 0,
    scope_label: dict[str, object] | None = None,
):
    keys = [f"K{i + 1}" for i in range(len(items))]
    payload: dict[str, object] = {"items": items, "portion": "usual"}
    if labels or scope_label:
        observations = []
        for key, obs in (labels or {}).items():
            observations.append(_obs(key, **obs))
        if scope_label:
            observations.append(_obs(None, **scope_label))
        payload["item_keys"] = keys
        payload["variations"] = {"version": 1, "observations": observations}
    return store.record("food", payload, START + timedelta(days=day), "exact", "manual", "UTC")


def after(store: Store, meal_id: str, effects: list[str], day: int = 0):
    return store.record(
        "food_after",
        {"meal": meal_id, "effects": effects},
        START + timedelta(days=day, minutes=90),
        "exact",
        "manual",
        "UTC",
    )


def test_lines_describe_item_and_meal_scope_in_plain_words():
    payload = {
        "items": ["Rice", "Stew"],
        "portion": "usual",
        "item_keys": ["K1", "K2"],
        "variations": {
            "version": 1,
            "observations": [
                _obs("K2", comparison="more"),
                _obs("K1", comparison="usual"),
                _obs("K2", absolute="spicy"),
            ],
        },
    }
    assert [o.category for o in meal_observations(payload)] == ["more", "usual", "spicy"]
    assert variation_lines(payload)[0] == "Stew · spicier than usual"
    assert variation_lines(
        {
            "items": ["Rice"],
            "item_keys": ["K1"],
            "variations": {"version": 1, "observations": [_obs(None, comparison="less")]},
        }
    ) == ["Whole meal · less spicy than usual"]
    assert "Whole meal · spicy" in variation_lines(
        {
            "items": ["Rice"],
            "item_keys": ["K1"],
            "variations": {"version": 1, "observations": [_obs(None, absolute="spicy")]},
        }
    )


def test_malformed_or_legacy_observations_are_ignored_not_trusted():
    assert meal_observations({"items": ["Rice"], "portion": "usual"}) == []
    broken = {
        "items": ["Rice", "Stew"],
        "item_keys": ["K1", "K2"],
        "variations": {
            "version": 2,
            "observations": [_obs("K1", comparison="more")],
        },
    }
    assert meal_observations(broken) == []
    orphan = {
        "items": ["Rice"],
        "item_keys": ["K1"],
        "variations": {"version": 1, "observations": [_obs("K9", comparison="more")]},
    }
    assert meal_observations(orphan) == []
    bad_dimension = {
        "items": ["Rice"],
        "item_keys": ["K1"],
        "variations": {
            "version": 1,
            "observations": [_obs("K1", dimension="salt", comparison="more")],
        },
    }
    assert meal_observations(bad_dimension) == []


def test_dish_labels_detect_conflicts_and_mixed_meal_labels():
    repeated = {
        "items": ["Stew", "Stew"],
        "item_keys": ["K1", "K2"],
        "variations": {
            "version": 1,
            "observations": [
                _obs("K1", comparison="more"),
                _obs("K2", comparison="usual"),
            ],
        },
    }
    sets, mixed, mixed_label = dish_labels(repeated)
    assert sets == {"stew": {"more", "usual"}} and not mixed and not mixed_label

    mixed_meal = {
        "items": ["Rice", "Stew"],
        "item_keys": ["K1", "K2"],
        "variations": {"version": 1, "observations": [_obs(None, comparison="more")]},
    }
    sets, mixed, mixed_label = dish_labels(mixed_meal)
    assert mixed and mixed_label
    assert sets == {"rice": {None}, "stew": {None}}


def _comparison(summary: dict, dish: str, category: str) -> dict:
    found = next(d for d in summary["dishes"] if d["dish"].casefold() == dish)
    return found["comparisons"][("less", "usual", "more", "spicy").index(category)]


def test_counts_answered_denominators_missing_followups_and_heavy_separately(tmp_path):
    store = Store(str(tmp_path / "v.db"))
    try:
        first = meal(store, ["Rice", "Stew"], {"K2": {"comparison": "more"}}, day=0)
        after(store, first.entry_id, ["heavy"], day=0)
        meal(store, ["Rice", "Stew"], {"K2": {"comparison": "more"}}, day=1)  # no follow-up
        third = meal(store, ["Rice", "Stew"], {"K2": {"comparison": "usual"}}, day=2)
        after(store, third.entry_id, ["fine"], day=2)
        fourth = meal(store, ["Rice", "Stew"], {"K2": {"comparison": "usual"}}, day=3)
        after(store, fourth.entry_id, ["heavy"], day=3)
        meal(store, ["Rice", "Stew"], day=4)  # unanswered stays unknown

        summary = variation_summary(store, "stew")
        more = _comparison(summary, "stew", "more")
        usual = _comparison(summary, "stew", "usual")
        assert more["meals"] == 2 and more["answered"] == 1 and more["missing_follow_up"] == 1
        assert more["heavy"] == 1 and more["effects"] == {"heavy": 1}
        assert len(more["entry_ids"]) == 2
        assert usual["meals"] == 2 and usual["answered"] == 2 and usual["heavy"] == 1
        assert usual["effects"] == {"fine": 1, "heavy": 1}
        assert _comparison(summary, "stew", "less")["meals"] == 0
        assert next(d for d in summary["dishes"] if d["dish"] == "Stew")["sparse"] is False
        assert "causal" in summary["note"]
    finally:
        store.close()


def test_one_meal_contributes_once_even_with_two_follow_ups(tmp_path):
    store = Store(str(tmp_path / "v.db"))
    try:
        m = meal(store, ["Stew"], {"K1": {"comparison": "more"}}, day=0)
        after(store, m.entry_id, ["heavy"], day=0)
        after(store, m.entry_id, ["bloated"], day=0)
        group = _comparison(variation_summary(store, "stew"), "stew", "more")
        assert group["meals"] == 1 and group["answered"] == 1
        assert group["heavy"] == 1 and group["effects"] == {"bloated": 1, "heavy": 1}
    finally:
        store.close()


def test_mixed_meal_scope_and_conflicting_repeated_labels_are_flagged_and_excluded(tmp_path):
    store = Store(str(tmp_path / "v.db"))
    try:
        mixed = meal(store, ["Rice", "Stew"], scope_label={"comparison": "more"}, day=0)
        conflict = meal(
            store,
            ["Stew", "Stew"],
            {"K1": {"comparison": "more"}, "K2": {"comparison": "usual"}},
            day=1,
        )
        single = meal(store, ["Stew"], scope_label={"comparison": "more"}, day=2)

        summary = variation_summary(store, "stew")
        assert [m["entry_id"] for m in summary["mixed_meals"]] == [mixed.entry_id]
        assert [c["entry_id"] for c in summary["conflicting"]] == [conflict.entry_id]
        assert summary["conflicting"][0]["reason"] == "conflicting_repeated_labels"
        more = _comparison(summary, "stew", "more")
        assert more["entry_ids"] == [single.entry_id]
        assert more["meals"] == 1
    finally:
        store.close()


def test_unclear_legacy_links_are_reported_separately(tmp_path):
    store = Store(str(tmp_path / "v.db"))
    try:
        food = meal(store, ["Stew"], {"K1": {"comparison": "more"}}, day=0)
        after(store, food.entry_id, ["heavy"], day=0)
        store.retract(food.entry_id)
        note = store.record("note", {"text": "x"}, START, "exact", "manual", "UTC")
        counter = iter(range(1, 10))

        def raw_after(meal_ref: str, effects: list[str] | None) -> str:
            entry_id = f"legacy-{next(counter)}"
            payload = {"meal": meal_ref, "effects": effects if effects is not None else []}
            store.connection.execute(
                "INSERT INTO entry_versions (entry_id, version, kind, payload, occurred_start,"
                " occurred_end, precision, tz, logged_at, supersedes, retracted, source,"
                " confirmed, backfilled, external_ref, source_modified_at)"
                " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                (
                    entry_id,
                    1,
                    "food_after",
                    json.dumps(payload),
                    "2030-01-05T12:00:00.000000Z",
                    "2030-01-05T12:00:00.000000Z",
                    "exact",
                    "UTC",
                    "2030-01-05T13:00:00.000000Z",
                    None,
                    0,
                    "manual",
                    1,
                    0,
                    None,
                    None,
                ),
            )
            return entry_id

        missing_id = raw_after("no-such-meal", ["fine"])
        wrong_id = raw_after(note.entry_id, ["fine"])
        live = meal(store, ["Rice"], day=1)
        bad_effects_id = raw_after(live.entry_id, None)

        summary = variation_summary(store)
        reasons = {row["entry_id"]: row["reason"] for row in summary["unclear_links"]}
        assert reasons[missing_id] == "not_found"
        assert reasons[wrong_id] == "wrong_kind"
        assert reasons[bad_effects_id] == "bad_effects"
        assert any(row["reason"] == "retracted" for row in summary["unclear_links"])
    finally:
        store.close()


def test_variations_do_not_change_exposures_or_recent_meals(tmp_path):
    plain = Store(str(tmp_path / "p.db"))
    varied = Store(str(tmp_path / "v.db"))
    try:
        for store, with_variations in ((plain, False), (varied, True)):
            labels = {"K2": {"comparison": "more"}} if with_variations else None
            m = meal(store, ["Rice", "Stew"], labels, day=0)
            after(store, m.entry_id, ["heavy"], day=0)
        window = (START - timedelta(hours=1), START + timedelta(hours=3))
        assert exposures(plain, *window, "UTC").rows == exposures(varied, *window, "UTC").rows
        assert recent_items(plain.current("food")) == recent_items(varied.current("food"))
        assert recent_meals(plain.current("food")) == recent_meals(varied.current("food"))
    finally:
        plain.close()
        varied.close()


def test_bridge_op_returns_descriptive_summary_and_checks_args(tmp_path):
    def call(op: str, args: dict) -> dict:
        return json.loads(bridge.handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))

    previous = bridge._engine.store, bridge._engine.path
    bridge._engine.store, bridge._engine.path = None, None
    try:
        assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
        empty = call("food.variation_summary", {})
        assert empty["ok"] and empty["result"]["dishes"] == []
        bad = call("food.variation_summary", {"dish": 3})
        assert bad["error"]["code"] == "invalid_args"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous
