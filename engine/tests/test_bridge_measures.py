"""Bridge op ``measures.list`` (#264): the catalogue as the app lists it. Synthetic data only."""

import json

import pytest

from guna_engine import bridge, measures
from guna_engine.bridge import handle

CATALOGUE = measures.load_measures()


def call(args: dict | None = None) -> dict:
    request = {"v": 1, "id": "m1", "op": "measures.list", "args": args or {}}
    return json.loads(handle(json.dumps(request)))


def listed(args: dict | None = None) -> list[dict]:
    response = call(args)
    assert response["ok"], response
    return response["result"]["measures"]


def gate_count(gate: str) -> int:
    return sum(1 for m in CATALOGUE.measures if m.gate == gate)


@pytest.fixture(autouse=True)
def no_store_open():
    """The op must work with no store open, so every test starts with none."""
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None
    yield
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None


def test_no_args_lists_only_g0_and_g1() -> None:
    items = listed()

    assert items, "the catalogue has offerable measures"
    assert all(item["gate"] in ("G0", "G1") for item in items)
    assert len(items) == gate_count("G0") + gate_count("G1")


def test_gate_g0_lists_only_g0() -> None:
    items = listed({"gate": "G0"})

    assert items
    assert all(item["gate"] == "G0" for item in items)
    assert len(items) == gate_count("G0")


def test_gate_g2_lists_only_g2() -> None:
    items = listed({"gate": "G2"})

    assert all(item["gate"] == "G2" for item in items)
    assert len(items) == gate_count("G2")


@pytest.mark.parametrize("gate", ["G3", "X"])
def test_unlistable_gate_is_invalid_args(gate: str) -> None:
    response = call({"gate": gate})

    assert response["ok"] is False
    assert response["error"]["code"] == "invalid_args"
    assert response["error"]["detail"] == {"field": "gate"}


def test_state_keeps_only_measures_offered_in_it() -> None:
    items = listed({"state": "high"})

    assert items
    assert all("high" in item["offered_in"] for item in items)


def test_unknown_state_is_invalid_args() -> None:
    response = call({"state": "nope"})

    assert response["ok"] is False
    assert response["error"]["code"] == "invalid_args"
    assert response["error"]["detail"] == {"field": "state"}


def test_works_before_engine_open() -> None:
    assert bridge._engine.store is None

    response = call()

    assert response["ok"] is True
    assert bridge._engine.store is None


def test_no_answer_ever_contains_g3() -> None:
    for args in ({}, {"gate": "G0"}, {"gate": "G1"}, {"gate": "G2"}, {"state": "high"}):
        assert all(item["gate"] != "G3" for item in listed(args)), args


def test_item_carries_the_fields_the_app_shows() -> None:
    item = listed({"gate": "G0"})[0]

    assert set(item) == {
        "id",
        "english",
        "gate",
        "mechanism",
        "offered_in",
        "watch_days",
        "note",
        "sources",
    }
    assert item["offered_in"] == sorted(item["offered_in"])
    assert item["sources"], "every measure names its source (hard rule 6)"


def test_file_order_is_kept() -> None:
    ids = [item["id"] for item in listed()]
    expected = [m.id for m in CATALOGUE.measures if m.gate in ("G0", "G1")]

    assert ids == expected


def test_absent_watch_days_and_note_are_null() -> None:
    items = listed({"gate": "G0"})
    raw = {m.id: m.data for m in CATALOGUE.measures}

    for item in items:
        assert item["watch_days"] == raw[item["id"]].get("watch_days")
        assert item["note"] == raw[item["id"]].get("note")


def test_bad_argument_types_are_invalid_args() -> None:
    assert call({"gate": 1})["error"]["code"] == "invalid_args"
    assert call({"state": True})["error"]["code"] == "invalid_args"
