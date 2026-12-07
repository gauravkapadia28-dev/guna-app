"""The measure catalogue (#110): content, gates and checks."""

from __future__ import annotations

import copy
import json
from pathlib import Path

import pytest

from guna_engine.measures import (
    STATES,
    SUPERNATURAL,
    load_measures,
    offerable,
    validate_measures,
)

ROOT = Path(__file__).resolve().parents[2]


def _raw() -> dict:
    return json.loads((ROOT / "data" / "measures.json").read_text(encoding="utf-8"))


@pytest.fixture(scope="module")
def catalogue():
    return load_measures()


def test_file_is_valid() -> None:
    assert validate_measures(_raw()) == []


def test_package_copy_is_identical() -> None:
    source = ROOT / "data" / "measures.json"
    copy_ = ROOT / "engine" / "src" / "guna_engine" / "data" / "measures.json"
    assert source.read_bytes() == copy_.read_bytes()


def test_every_entry_has_a_source_and_a_gate(catalogue) -> None:
    for measure in catalogue.measures:
        assert measure.item["sources"], measure.id
        assert measure.gate in ("G0", "G1", "G2", "G3"), measure.id


def test_no_entry_is_offerable_at_g2_or_g3(catalogue) -> None:
    gated = [m for m in catalogue.measures if m.gate in ("G2", "G3")]
    assert gated, "the catalogue recognises some G2 and G3 items"
    for measure in gated:
        assert measure.offered_in == frozenset(), measure.id
        for state in STATES:
            assert not offerable(measure, state), (measure.id, state)
            assert measure not in catalogue.offered_for(state)


def test_g1_entries_open_a_seven_day_watch(catalogue) -> None:
    for measure in catalogue.measures:
        assert (measure.gate == "G1") == (measure.data.get("watch_days") == 7), measure.id


def test_every_state_has_offerable_measures(catalogue) -> None:
    for state in STATES:
        assert len(catalogue.offered_for(state)) >= 10, state


def test_measures_carry_no_taste_potency_or_post_digestive_effect(catalogue) -> None:
    for measure in catalogue.measures:
        assert not {"rasa", "virya", "vipaka"} & set(measure.item["properties"]), measure.id


def test_no_supernatural_route_in_any_name(catalogue) -> None:
    for measure in catalogue.measures:
        names = [measure.english, measure.item.get("sanskrit", "")]
        names += measure.data.get("variants", [])
        for name in names:
            assert not any(word in name.lower() for word in SUPERNATURAL), (measure.id, name)


def test_supernatural_items_are_named_as_left_out(catalogue) -> None:
    assert "supernatural route" in catalogue.source


def test_every_measure_starts_from_the_wide_default(catalogue) -> None:
    for measure in catalogue.measures:
        prior = measure.item["fade"]["effect"]
        assert prior["basis"] == "wide_default", measure.id
        assert (prior["low_hours"], prior["high_hours"]) == (
            prior["median_hours"] / 4,
            prior["median_hours"] * 4,
        )


def test_midday_light_is_offered_only_in_lows(catalogue) -> None:
    midday = catalogue.by_id("midday_daylight")
    assert midday.gate == "G1"
    assert midday.offered_in == {"low_depletion", "low_obstruction"}
    assert not offerable(midday, "rising") and not offerable(midday, "high")


def test_pitta_regimen_items_lower_pitta(catalogue) -> None:
    for measure_id in ("time_by_water", "moonlit_evening", "cooling_fragrance", "cool_breeze"):
        actions = catalogue.by_id(measure_id).item["properties"]["dosha_action"]["actions"]
        assert {"dosha": "pitta", "direction": "lowers", "strength": 1.0} in actions, measure_id


def test_season_rules_flip_oil_and_store_both_rains_readings(catalogue) -> None:
    abhyanga = catalogue.by_id("abhyanga").data["season_rules"]
    assert any(r["rule"] == "avoid" and "sharad" in r["seasons"] for r in abhyanga)
    assert any(r["rule"] == "do" and "hemanta" in r["seasons"] for r in abhyanga)
    rains = [
        r for r in catalogue.by_id("clothing_by_season").data["season_rules"]
        if r["seasons"] == ["varsha"]
    ]  # fmt: skip
    assert {r["source"]["text"] for r in rains} == {"Caraka Saṃhitā", "Suśruta Saṃhitā"}


def test_withstanding_thirst_and_fasting_are_g3(catalogue) -> None:
    assert catalogue.by_id("withstanding_thirst").gate == "G3"
    assert catalogue.by_id("fasting").gate == "G3"


def test_offerable_refuses_an_unknown_state(catalogue) -> None:
    with pytest.raises(ValueError, match="unknown state"):
        offerable(catalogue.by_id("fixed_wake_time"), "manic")


def test_by_id_raises_for_an_unknown_measure(catalogue) -> None:
    with pytest.raises(KeyError):
        catalogue.by_id("crystal_healing")


# --- validate_measures refuses broken content ---------------------------------------------


def _entry(data: dict, measure_id: str) -> dict:
    return next(e for e in data["measures"] if e["item"]["id"] == measure_id)


@pytest.mark.parametrize(
    ("change", "message"),
    [
        (lambda d: _entry(d, "fasting").update(offered_in=["rising"]), "never offered"),
        (lambda d: _entry(d, "fixed_wake_time").update(offered_in=[]), "at least one state"),
        (lambda d: _entry(d, "abhyanga")["item"].update(sources=[]), "hard rule 6"),
        (
            lambda d: _entry(d, "abhyanga")["item"]["properties"].update(
                rasa={"source": "x", "mapping": "ours", "tastes": []}
            ),
            "only guna, dosha_action or prabhava",
        ),
        (lambda d: _entry(d, "gardens")["item"].update(english="Wearing a gem"), "supernatural"),
        (lambda d: _entry(d, "midday_daylight").pop("watch_days"), "7-day watch"),
        (lambda d: _entry(d, "gardens").update(watch_days=7), "7-day watch"),
        (lambda d: _entry(d, "gardens").update(offered_in=["manic"]), "known states"),
        (lambda d: _entry(d, "gardens").update(gate="G4"), "gate must be"),
        (
            lambda d: _entry(d, "abhyanga")["season_rules"][0].update(seasons=["monsoon"]),
            "known seasons",
        ),
        (lambda d: _entry(d, "gardens")["item"].update(item_class="food"), "item_class"),
        (lambda d: _entry(d, "gardens")["item"]["fade"]["effect"].update(low_hours=1), "median/4"),
        (lambda d: _entry(d, "gardens")["item"]["sources"].append({"study": "x"}), "https url"),
        (lambda d: d["measures"].append(copy.deepcopy(d["measures"][0])), "duplicate id"),
    ],
)
def test_validate_measures_names_the_problem(change, message: str) -> None:
    data = copy.deepcopy(_raw())
    change(data)
    problems = validate_measures(data)
    assert any(message in p for p in problems), problems
