"""proposed_washout and comparison.propose_washout (ADR-006 §6). Synthetic values only."""

import json

import pytest

from guna_engine import bridge, comparisons
from guna_engine.comparisons import MeasureRef, SpecError, proposed_washout
from guna_engine.store import Store

ARMS = ["measure-a", "measure-b"]
CATALOGUE = {m: MeasureRef(m, "G0") for m in ARMS} | {"measure-g1": MeasureRef("measure-g1", "G1")}


@pytest.fixture(autouse=True)
def synthetic_catalogue():
    comparisons.set_catalogue(CATALOGUE)
    yield
    comparisons.set_catalogue({})


@pytest.fixture
def store():
    s = Store(":memory:")
    yield s
    s.close()


def put(store: Store, name: str, scope: str, value: float, basis: str = "learned") -> None:
    store.put_parameter_fit(
        name,
        scope,
        value,
        None,
        None,
        n=40,
        basis=basis,
        prior={"median": 1.0},
        input_report={"used": [], "missing": []},
        engine_version="e",
    )


@pytest.mark.parametrize(("tau", "hours"), [(10.0, 30), (30.0, 72)])
def test_learned_class_tau(store, tau: float, hours: int) -> None:
    put(store, "tau.effect", "global", tau)
    assert proposed_washout(store, ARMS, "day") == {
        "hours": hours,
        "basis": "learned",
        "tau_hours": tau,
        "n": 40,
        "arms_unlearned": [],
    }


@pytest.mark.parametrize(("unit", "hours"), [("half_day", 0), ("day", 0), ("block", 24)])
def test_nothing_learned_gives_defaults(store, unit: str, hours: int) -> None:
    assert proposed_washout(store, ARMS, unit) == {
        "hours": hours,
        "basis": "default",
        "tau_hours": None,
        "n": 0,
        "arms_unlearned": ARMS,
    }


def test_a_prior_fit_never_sets_it(store) -> None:
    put(store, "tau.effect", "global", 50.0, basis="prior")
    put(store, "tau", "measure-a", 50.0, basis="prior")
    result = proposed_washout(store, ARMS, "day")
    assert (result["hours"], result["basis"]) == (0, "default")


def test_the_longest_arm_counts_and_the_rest_are_reported(store) -> None:
    put(store, "tau", "measure-a", 5.0)
    result = proposed_washout(store, ARMS, "day")
    assert (result["hours"], result["arms_unlearned"]) == (15, ["measure-b"])
    put(store, "tau", "measure-b", 8.0)
    result = proposed_washout(store, ARMS, "day")
    assert (result["hours"], result["arms_unlearned"]) == (24, [])


def test_own_tau_stands_in_for_the_class(store) -> None:
    put(store, "tau.effect", "global", 20.0)
    put(store, "tau", "measure-a", 4.0)
    put(store, "tau", "measure-b", 6.0)
    assert proposed_washout(store, ARMS, "day")["hours"] == 18
    assert proposed_washout(store, ["measure-a", "none"], "day")["hours"] == 12


def test_other_classes_and_other_items_do_not_count(store) -> None:
    put(store, "tau.potency", "global", 20.0)
    put(store, "tau", "measure-c", 20.0)
    assert proposed_washout(store, ARMS, "day")["basis"] == "default"


def test_check_washout_request_refuses_a_gated_arm() -> None:
    check = comparisons.check_washout_request
    assert check(ARMS, {"type": "block", "days": 3}, CATALOGUE) == (tuple(ARMS), "block")
    with pytest.raises(SpecError) as caught:
        check(["measure-g1", "none"], {"type": "day"}, CATALOGUE)
    assert caught.value.field == "arms"


def call(op: str, args: dict) -> dict:
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": None, "op": op, "args": args})))


def test_bridge_op(tmp_path) -> None:
    assert call("engine.open", {"path": str(tmp_path / "guna.db")})["ok"]
    try:
        response = call("comparison.propose_washout", {"arms": ARMS, "unit": {"type": "day"}})
        assert (response["result"]["hours"], response["result"]["basis"]) == (0, "default")
        error = call("comparison.propose_washout", {"arms": ARMS})["error"]
        assert (error["code"], error["detail"]) == ("invalid_args", {"field": "unit"})
    finally:
        bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None
