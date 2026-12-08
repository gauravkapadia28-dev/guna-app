"""The source preference setting (#116). Synthetic data only."""

import json
from importlib import resources

import pytest

from guna_engine import bridge
from guna_engine.measures import load_measures
from guna_engine.option_sets import build_set
from guna_engine.settings import (
    LAND_TYPES,
    SOURCE_PREFERENCES,
    apply_source_preference,
    home_land,
    set_home_land,
    set_source_preference,
    source_preference,
)
from guna_engine.store import Store

CANDIDATES = [{"source_kind": k, "n": n} for n, k in
              enumerate(["study", "classical", "own", "other_text", "classical", "study"])]  # fmt: skip


def order(preference, candidates=CANDIDATES):
    return [c["n"] for c in apply_source_preference(candidates, preference)]


def test_the_four_values():
    assert order("both_by_data") == [0, 1, 2, 3, 4, 5]
    assert order("classical_first") == [1, 4, 0, 2, 3, 5]
    assert order("classical_only") == [1, 4]
    assert order("research_first") == [0, 5, 1, 2, 3, 4]


def test_an_empty_result_and_an_unknown_value():
    assert order("classical_only", [{"source_kind": "study", "n": 0}]) == []
    assert order("classical_first", []) == []
    with pytest.raises(ValueError, match="source_preference"):
        order("something")


@pytest.mark.parametrize("preference", list(SOURCE_PREFERENCES))
def test_what_a_gate_removed_stays_removed(preference):
    offered = load_measures().offered_for("high")
    result = apply_source_preference(offered, preference)
    assert {m.id for m in result} <= {m.id for m in offered}
    assert all(m.gate in ("G0", "G1") for m in result)


def test_it_steers_the_sets():
    built = build_set("warmth_sweating", state="low_depletion", preference="classical_only")
    catalogue = load_measures()
    assert all(catalogue.by_id(m.id).item["source_kind"] == "classical" for m in built.members)
    study = next(m for m in catalogue.offered_for("high") if m.item["source_kind"] == "study")
    with pytest.raises(ValueError, match="no classical source"):
        build_set(study.id, state="high", preference="classical_only")


def test_the_choice_is_kept_and_versioned(tmp_path):
    store = Store(str(tmp_path / "g.db"))
    assert source_preference(store) == "both_by_data"
    set_source_preference(store, "classical_first")
    set_source_preference(store, "research_first")
    assert source_preference(store) == "research_first"
    assert len(store.profile_history("settings", "source_preference")) == 2
    with pytest.raises(ValueError):
        set_source_preference(store, "x")
    store.close()


def test_the_bridge_ops(tmp_path):
    def call(op, args):
        return json.loads(bridge.handle(json.dumps({"v": 1, "id": "1", "op": op, "args": args})))

    assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
    try:
        got = call("settings.get", {})["result"]
        assert got["source_preference"] == "both_by_data"
        assert [o["label"] for o in got["source_preference_options"]] == list(
            SOURCE_PREFERENCES.values()
        )
        chosen = call("settings.set", {"source_preference": "classical_only"})
        assert chosen["result"]["source_preference"] == "classical_only"
        refused = call("settings.set", {"source_preference": "x"})
        assert refused["error"]["code"] == "invalid_args"
    finally:
        bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None


# -- home_land (#203, ADR-007 §3) -----------------------------------------------------


def test_home_land_is_unknown_until_set(tmp_path):
    store = Store(str(tmp_path / "h.db"))
    assert home_land(store) is None
    store.close()


def test_home_land_keeps_every_version(tmp_path):
    store = Store(str(tmp_path / "h.db"))
    set_home_land(store, "dry")
    set_home_land(store, "marshy")
    assert home_land(store) == "marshy"
    assert len(store.profile_history("settings", "home_land")) == 2
    with pytest.raises(ValueError, match="home_land must be one of dry, marshy, mixed"):
        set_home_land(store, "coast")
    assert home_land(store) == "marshy"
    store.close()


def test_land_types_match_the_stay_kind():
    doc = json.loads(
        resources.files("guna_engine.data").joinpath("entry_kinds.json").read_text(encoding="utf-8")
    )
    stay = next(k for k in doc["kinds"] if k["id"] == "stay")
    land = next(f for f in stay["fields"] if f["name"] == "land")
    assert set(LAND_TYPES) == set(land["values"])


def test_the_bridge_home_land_ops(tmp_path):
    def call(op, args):
        return json.loads(bridge.handle(json.dumps({"v": 1, "id": "1", "op": op, "args": args})))

    assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
    try:
        got = call("settings.get", {})["result"]
        assert got["home_land"] is None
        assert [o["value"] for o in got["home_land_options"]] == ["dry", "marshy", "mixed"]

        assert call("settings.set", {"source_preference": "classical_only"})["ok"]
        saved = call("settings.set", {"home_land": "mixed"})["result"]
        assert saved["home_land"] == "mixed"
        assert saved["source_preference"] == "classical_only"

        assert call("settings.set", {})["error"]["code"] == "invalid_args"
        assert call("settings.set", {"home_land": "x"})["error"]["code"] == "invalid_args"
        mixed = call("settings.set", {"source_preference": "both_by_data", "home_land": "x"})
        assert mixed["error"]["code"] == "invalid_args"
        assert call("settings.get", {})["result"]["source_preference"] == "classical_only"
    finally:
        bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None
