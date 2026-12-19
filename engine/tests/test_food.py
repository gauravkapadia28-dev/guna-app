import json
from datetime import UTC, datetime, timedelta

from guna_engine import bridge
from guna_engine.food import recent_items
from guna_engine.store import Store

START = datetime(2020, 1, 1, 12, tzinfo=UTC)


def _food(store, items, day, source="manual"):
    return store.record(
        "food",
        {"items": items, "portion": "usual"},
        START + timedelta(days=day),
        "exact",
        source,
        "UTC",
    )


def test_most_used_first_then_most_recent(tmp_path):
    store = Store(str(tmp_path / "a.db"))
    _food(store, ["rice", "dal"], 0)
    _food(store, [" rice ", "rice"], 1)
    _food(store, ["apple"], 2)
    assert recent_items(store.current("food")) == ["rice", "apple", "dal"]
    assert recent_items(store.current("food"), limit=1) == ["rice"]


def test_only_current_confirmed_entries_count(tmp_path):
    store = Store(str(tmp_path / "a.db"))
    gone = _food(store, ["retracted item"], 0)
    store.retract(gone.entry_id)
    edited = _food(store, ["old item"], 1)
    store.edit(edited.entry_id, {"payload": {"items": ["new item"], "portion": "usual"}})
    _food(store, ["draft item"], 2, source="draft")
    assert recent_items(store.current("food")) == ["new item"]


def test_bridge_op_returns_at_most_fifty(tmp_path):
    def call(name, args):
        request = {"v": 1, "id": "1", "op": name, "args": args}
        return json.loads(bridge.handle(json.dumps(request)))

    assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
    assert call("food.recent_items", {})["result"] == {"items": []}
    for number in range(60):
        moment = f"2020-01-01T10:{number:02d}:00Z"
        recorded = call(
            "store.record",
            {
                "kind": "food",
                "payload": {"items": [f"item {number}"], "portion": "small"},
                "occurred": {"start": moment, "end": moment, "precision": "exact", "tz": "UTC"},
                "source": "manual",
            },
        )
        assert recorded["ok"]
    items = call("food.recent_items", {})["result"]["items"]
    assert len(items) == 50
    assert items[0] == "item 59"


def test_recent_meals_reuses_items_and_portion_only(tmp_path):
    from guna_engine.food import recent_meals

    store = Store(str(tmp_path / "m.db"))
    store.record(
        "food",
        {
            "items": ["Rice", "Stew"],
            "portion": "usual",
            "temperature": "cold",
            "hunger_before": 2,
            "place": "home",
        },
        START,
        "exact",
        "manual",
        "UTC",
    )
    store.record(
        "food",
        {"items": [" rice ", "stew"], "portion": "usual"},
        START + timedelta(days=1),
        "exact",
        "manual",
        "UTC",
    )
    gone = _food(store, ["Old dish"], 2)
    store.retract(gone.entry_id)
    _food(store, ["Draft dish"], 3, source="draft")
    meals = recent_meals(store.current("food"))
    assert len(meals) == 1
    assert meals[0] == {"items": ["rice", "stew"], "portion": "usual", "count": 2}
    store.close()
