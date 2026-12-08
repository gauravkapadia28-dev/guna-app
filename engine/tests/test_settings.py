"""The source preference setting (#116). Synthetic data only."""

import json

import pytest

from guna_engine import bridge
from guna_engine.measures import load_measures
from guna_engine.option_sets import build_set
from guna_engine.settings import (
    SOURCE_PREFERENCES,
    apply_source_preference,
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
