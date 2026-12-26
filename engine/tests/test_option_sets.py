"""Option sets and the purity check (#112). Synthetic data only."""

import json
import sqlite3
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine.items import item_from_record, load_items
from guna_engine.measures import load_measures
from guna_engine.option_sets import (
    OPERATION_QUALITIES,
    Dependency,
    Effect,
    Member,
    build_set,
    check_purity,
    item_effects,
    offer,
    operation_effects,
)
from guna_engine.quality_ledger import project
from guna_engine.rules import load_rules
from guna_engine.store import NotFoundError, Store


def member(item_id, role="support", raises=(), lowers=(), known=True):
    effects = tuple(Effect(d, "raises", "ours", "t") for d in raises)
    effects += tuple(Effect(d, "lowers", "ours", "t") for d in lowers)
    return Member(item_id, item_id, role, "G0", effects, known)


def test_projection_follows_like_increases_like():
    cold_dry = project(["cold", "dry"])
    assert cold_dry["vata"] > 0 > cold_dry["pitta"]


@pytest.mark.parametrize(
    ("operation", "raised", "lowered"),
    [
        ("langhana", {"vata", "pitta"}, {"kapha"}),
        ("brmhana", {"kapha"}, {"vata", "pitta"}),
        ("ruksana", {"vata"}, {"kapha"}),
        ("snehana", {"kapha"}, set()),
        ("svedana", {"pitta"}, set()),
        ("stambhana", {"vata"}, {"pitta"}),
    ],
)
def test_operation_effects_are_ours_and_cite_the_verse(operation, raised, lowered):
    effects = operation_effects(operation)
    assert {e.dosha for e in effects if e.direction == "raises"} == raised
    assert {e.dosha for e in effects if e.direction == "lowers"} == lowered
    assert all(e.mapping == "ours" for e in effects)
    assert all(e.source.startswith(OPERATION_QUALITIES[operation][0]) for e in effects)


def test_what_a_text_states_overrides_the_operation():
    record = load_measures().by_id("abhyanga").item
    effects, known = item_effects(item_from_record(record), load_rules("rules_dosha_mapping"))
    found = {(e.dosha, e.direction, e.mapping) for e in effects}
    assert known
    assert ("vata", "lowers", "classical") in found
    assert ("kapha", "raises", "ours") in found


def test_purity_verdicts():
    assert check_purity([member("a", lowers=["vata"])]).verdict == "pure"
    compensated = check_purity([member("a", raises=["kapha"]), member("b", lowers=["kapha"])])
    assert compensated.verdict == "compensated"
    assert compensated.rises[0].compensated_by == ("b",)
    weakened = check_purity([member("a", raises=["pitta"])])
    assert weakened.verdict == "weakened"
    assert weakened.reasons == ("a raises pitta and nothing in the set lowers it",)


def test_missing_data_is_unknown_not_passed():
    purity = check_purity([member("a", lowers=["vata"]), member("b", known=False)])
    assert purity.verdict == "unknown"
    assert purity.unknown == ("b",)
    # A known rise still weakens the set when something else is unknown.
    both = check_purity([member("a", raises=["vata"]), member("b", known=False)])
    assert both.verdict == "weakened"


def test_a_pure_set():
    built = build_set("time_by_water", state="high")
    assert built.purity.verdict == "pure"
    assert built.anchor.id == "time_by_water"
    assert built.input_report.basis == "prior"
    assert built.input_report.confidence == 1.0


def test_a_compensator_is_added():
    built = build_set("abhyanga", state="low_depletion")
    added = [m for m in built.members if m.role == "compensator"]
    assert len(added) == 1
    assert "kapha" in added[0].lowers()
    assert added[0].gate == "G0"
    assert built.purity.verdict == "compensated"


def test_a_set_with_no_compensator_left_is_weakened():
    catalogue = load_measures()
    held = [m.id for m in catalogue.measures if m.id != "abhyanga"]
    built = build_set("abhyanga", state="low_depletion", held_out=held)
    assert [m.id for m in built.members] == ["abhyanga"]
    assert built.purity.verdict == "weakened"


def test_light_has_no_assumed_direction():
    built = build_set("midday_daylight", state="low_depletion")
    assert built.purity.verdict == "unknown"
    assert built.anchor.watch_days == 7
    assert built.input_report.confidence == 0.0
    assert [m.signal for m in built.input_report.missing] == ["profile:midday_daylight"]


def test_food_support_without_potency_is_unknown():
    foods = load_items("items_ca_su_27")
    built = build_set("time_by_water", ["wheat"], state="high", items=foods)
    assert built.purity.verdict == "unknown"
    assert built.members[1].gate is None


def test_no_compensator_is_g1_or_conditional():
    catalogue = load_measures()
    for measure in catalogue.measures:
        for state in measure.offered_in:
            for added in build_set(measure.id, state=state).members[1:]:
                assert added.gate == "G0"
                assert added.when is None


@pytest.mark.parametrize(
    ("anchor", "state"),
    [("midday_daylight", "high"), ("fasting", "high"), ("light_box_daily", "low_depletion")],
)
def test_gates_refuse(anchor, state):
    with pytest.raises(ValueError, match="not offered"):
        build_set(anchor, state=state)


def test_bad_requests_are_refused():
    with pytest.raises(ValueError, match="unknown state"):
        build_set("time_by_water", state="x")
    with pytest.raises(ValueError, match="unknown season"):
        build_set("time_by_water", state="high", season="x")
    with pytest.raises(ValueError, match="unknown item"):
        build_set("nothing_here", state="high")
    with pytest.raises(ValueError, match="once"):
        build_set("time_by_water", ["time_by_water"], state="high")
    with pytest.raises(ValueError, match="held out"):
        build_set("time_by_water", state="high", held_out=["time_by_water"])
    with pytest.raises(ValueError, match="not in the set"):
        build_set("time_by_water", state="high", dependencies=[Dependency("a", "b", "c")])


def test_a_season_to_avoid_refuses_and_an_unknown_season_is_reported():
    catalogue = load_measures()
    measure, rule = next(
        (m, r)
        for m in catalogue.measures
        for r in m.data.get("season_rules", ())
        if r["rule"] == "avoid" and m.offered_in
    )
    state = min(measure.offered_in)
    with pytest.raises(ValueError, match="avoided"):
        build_set(measure.id, state=state, season=rule["seasons"][0])
    unknown = build_set(measure.id, state=state)
    assert "season" in [m.signal for m in unknown.input_report.missing]


def test_dependencies_travel_with_the_set():
    own = Dependency("bedtime_earlier_gradual", "screens_off", "Screens go off earlier too")
    built = build_set("bedtime_earlier_gradual", state="sliding", dependencies=[own])
    assert [d.needs for d in built.dependencies] == ["dinner_time", "night_routine", "screens_off"]


def test_an_offered_set_is_frozen(tmp_path):
    clock = [datetime(2030, 1, 1, tzinfo=UTC)]
    store = Store(str(tmp_path / "g.db"), clock=lambda: clock[0])
    built = build_set("abhyanga", state="low_depletion")
    set_id = offer(store, built)
    stored = store.offered_set(set_id)
    assert stored.record["purity"]["verdict"] == "compensated"
    assert stored.record["members"][0]["role"] == "anchor"
    assert stored.input_report["basis"] == "prior"
    for sql in ("UPDATE offered_sets SET record = '{}'", "DELETE FROM offered_sets"):
        with pytest.raises(sqlite3.IntegrityError, match="append-only"):
            store.connection.execute(sql)
    assert store.as_of(clock[0] - timedelta(days=1)).offered_sets() == []
    with pytest.raises(NotFoundError):
        store.offered_set("none")
    assert "offered_sets" in store.dump_tables()
    store.close()


def test_no_option_set_suggests_skipping_a_medicine():
    """Hard rule 5: nothing offered may suggest skipping or changing a medicine, so no
    set names a skip reason (the skip fields record what he did, they never feed a menu)."""
    for measure in load_measures().measures:
        for state in measure.offered_in:
            text = json.dumps(build_set(measure.id, state=state).to_json())
            assert "skip_reason" not in text
