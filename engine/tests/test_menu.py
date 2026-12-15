"""Today's menu (#260). Synthetic data only."""

import json
from collections.abc import Iterator
from contextlib import closing
from dataclasses import replace
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge, menu
from guna_engine.analysis.pairs import _state_at
from guna_engine.bridge import handle
from guna_engine.measures import STATES, Catalogue, load_measures
from guna_engine.menu import menu_today, purity_text
from guna_engine.option_sets import build_set
from guna_engine.state_now import StateReading, state_now
from guna_engine.store import Store

NOW = datetime(2030, 3, 10, 12, 0, tzinfo=UTC)
CATALOGUE = load_measures()
ALL_STATES = {m.id for m in CATALOGUE.measures if m.offered_in >= set(STATES)}


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:", clock=lambda: NOW)) as s:
        yield s


def force_state(monkeypatch, state):
    def reading(view, now):
        real = state_now(view, now)
        return StateReading(state, real.band, None, None, None, None, real.text, real.input_report)

    monkeypatch.setattr(menu, "state_now", reading)


def force_channels(monkeypatch, state, channels):
    """A reading of ``state`` resting on these candidate doṣas (#375, #376)."""

    def reading(view, now):
        real = state_now(view, now)
        return StateReading(
            state,
            real.band,
            None,
            None,
            None,
            None,
            real.text,
            real.input_report,
            candidate_doshas=list(channels),
        )

    monkeypatch.setattr(menu, "state_now", reading)


def ids(answer):
    return [m["id"] for s in answer["sets"] for m in s["members"]]


def records(store):
    return [s.record for s in store.offered_sets()]


def test_the_menu_is_frozen_for_the_day(store):
    first = menu_today(store, NOW)
    assert 1 <= len(first["sets"]) <= 3
    mechanisms = [s["mechanism"] for s in first["sets"]]
    assert len(set(mechanisms)) == len(mechanisms)
    assert [s["slot"] for s in first["sets"]] == list(range(len(mechanisms)))
    assert menu_today(store, NOW + timedelta(hours=15)) == first  # 03:00 the next morning
    assert len(store.offered_sets()) == len(first["sets"])
    later = menu_today(store, NOW + timedelta(hours=17))
    assert later["menu_id"] != first["menu_id"]
    assert later["day"] == "2030-03-11"


def test_the_day_turns_at_four_in_his_zone(store):
    store.record("phase_rating", {"phase": 0}, (NOW, NOW), "exact", "manual", "Asia/Tokyo")
    assert menu_today(store, NOW + timedelta(hours=6))["day"] == "2030-03-10"  # 03:00 local
    assert menu_today(store, NOW + timedelta(hours=8))["day"] == "2030-03-11"


def test_frozen_records_carry_the_draw(store):
    answer = menu_today(store, NOW, seed=7)
    for slot, record in enumerate(records(store)):
        found = record["menu"]
        assert (found["menu_id"], found["day"]) == (answer["menu_id"], answer["day"])
        assert (found["slot"], found["policy"], found["seed"]) == (slot, "uniform_v1", "7")
        assert 0 < found["offer_probability"] <= 1
        k = min(3, found["mechanisms_n"])
        assert found["offer_probability"] == pytest.approx(
            k / found["mechanisms_n"] / found["candidates_n"]
        )
        assert found["approximate"] is bool(found["dropped"])
        assert found["state"]["state"] is None


def test_the_same_seed_draws_the_same_menu():
    drawn = []
    for _ in range(2):
        with closing(Store(":memory:", clock=lambda: NOW)) as s:
            drawn.append(ids(menu_today(s, NOW, seed=12345)))
    assert drawn[0] == drawn[1]


def test_probabilities_add_up_over_the_candidates(store):
    menu_today(store, NOW, seed=1)
    found = records(store)[0]["menu"]
    dropped = {d["measure_id"] for d in found["dropped"]}
    per_mechanism: dict[str, int] = {}
    for m in CATALOGUE.measures:
        if m.id in ALL_STATES - dropped:
            per_mechanism[m.data["mechanism"]] = per_mechanism.get(m.data["mechanism"], 0) + 1
    assert len(per_mechanism) == found["mechanisms_n"]
    share = min(3, len(per_mechanism)) / len(per_mechanism)
    # Over all candidates the chances of being an anchor add up to the number of sets.
    total = sum(share / n for n in per_mechanism.values() for _ in range(n))
    assert total == pytest.approx(min(3, len(per_mechanism)))


@pytest.mark.parametrize("state", [None, *STATES])
def test_only_offerable_members_over_many_seeds(monkeypatch, state):
    force_state(monkeypatch, state)
    by_id = {m.id: m for m in CATALOGUE.measures}
    for seed in range(200):
        with closing(Store(":memory:", clock=lambda: NOW)) as s:
            answer = menu_today(s, NOW, seed=seed, catalogue=CATALOGUE)
        assert answer["sets"]
        for member_id in ids(answer):
            measure = by_id[member_id]
            assert measure.gate in ("G0", "G1")
            if state is None:
                assert member_id in ALL_STATES
            else:
                assert state in measure.offered_in


@pytest.mark.parametrize("state", [None, *STATES])
def test_conditional_g1_measures_are_never_drawn(monkeypatch, state):
    force_state(monkeypatch, state)
    conditional = {m.id for m in CATALOGUE.measures if m.gate == "G1" and m.data.get("when")}
    assert "bedtime_earlier_large" in conditional
    for seed in range(100):
        with closing(Store(":memory:", clock=lambda: NOW)) as s:
            answer = menu_today(s, NOW, seed=seed, catalogue=CATALOGUE)
        assert not conditional & set(ids(answer))


def test_an_active_comparison_arm_never_appears(store):
    arms = ["gardens", "less_glare"]
    store.put_comparison("c", {"arms": arms}, "active")
    for offset in range(60):
        answer = menu_today(store, NOW + timedelta(days=offset), seed=offset, catalogue=CATALOGUE)
        assert not set(arms) & set(ids(answer))


def test_a_season_avoided_measure_is_dropped_and_recorded(monkeypatch, store):
    # head_foot_oil has an avoid rule; offer it in a state it lists, in a season it avoids.
    force_state(monkeypatch, next(iter(CATALOGUE.by_id("head_foot_oil").offered_in)))
    rule = next(
        r for r in CATALOGUE.by_id("head_foot_oil").data["season_rules"] if r["rule"] == "avoid"
    )
    now = next(
        at
        for at in (NOW + timedelta(days=d) for d in range(366))
        if menu.season_on(store, at.date()).season in rule["seasons"]
    )
    answer = menu_today(store, now, seed=1)
    assert "head_foot_oil" not in ids(answer)
    dropped = records(store)[0]["menu"]["dropped"]
    [entry] = [d for d in dropped if d["measure_id"] == "head_foot_oil"]
    assert "avoided" in entry["reason"]


def test_g1_members_carry_the_watch(store):
    built = build_set("bedtime_earlier_large", state=None)
    assert built.anchor.watch_days == 7


def test_build_set_without_a_state():
    built = build_set("gardens", state=None)
    assert built.state is None
    assert {m.id for m in built.members} <= ALL_STATES
    narrow = next(m for m in CATALOGUE.measures if m.gate == "G0" and m.id not in ALL_STATES)
    with pytest.raises(ValueError, match="state unknown"):
        build_set(narrow.id, state=None)


def test_no_candidates_says_why(monkeypatch, store):
    monkeypatch.setattr(menu, "apply_source_preference", lambda candidates, preference: [])
    answer = menu_today(store, NOW)
    assert answer["sets"] == [] and store.offered_sets() == []
    signals = [m["signal"] for m in answer["input_report"]["missing"]]
    assert "menu_candidates:source_preference" in signals
    assert answer["input_report"]["basis"] == "prior"


def test_the_report_is_merged(store):
    answer = menu_today(store, NOW)
    report = answer["input_report"]
    assert "phase_rating" in [m["signal"] for m in report["missing"]]
    assert 0 <= report["confidence"] <= 1


def test_a_stateless_set_reads_as_no_state(store):
    menu_today(store, NOW)
    assert _state_at(store.offered_sets(), NOW + timedelta(hours=1)) == "none"


def test_purity_wording():
    assert purity_text("weakened", ["a", "b"]) == "Weaker: a; b."
    assert purity_text("pure", []).startswith("Nothing in this set")


def test_the_bridge_op(tmp_path):
    def call(op, args=None):
        request = {"v": 1, "op": op, "args": args or {}}
        return json.loads(handle(json.dumps(request)))

    assert call("engine.open", {"path": str(tmp_path / "g.db")})["ok"]
    try:
        first = call("menu.today", {"now": "2030-03-10T12:00:00Z"})
        assert first["ok"], first
        assert call("menu.today", {"now": "2030-03-10T13:00:00Z"})["result"] == first["result"]
        member = first["result"]["sets"][0]["members"][0]
        assert {"note", "sources", "watch_days", "step_text"} <= set(member)
        assert member["sources"]
    finally:
        bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None


# --- The channel route (#376, ADR-012 §6) --------------------------------------------------


def test_a_high_offers_oil_only_when_vata_is_a_candidate(monkeypatch):
    # A synthetic one-measure catalogue makes the draw certain; winter suits the oils.
    winter = datetime(2030, 1, 10, 12, 0, tzinfo=UTC)
    oil = Catalogue(source="synthetic test catalogue", measures=(CATALOGUE.by_id("abhyanga"),))
    answers = {}
    for channel in ("vata", "pitta"):
        force_channels(monkeypatch, "high", [channel])
        with closing(Store(":memory:", clock=lambda: winter)) as s:
            answers[channel] = menu_today(s, winter, seed=1, catalogue=oil)
    assert ids(answers["vata"]) == ["abhyanga"]
    assert answers["vata"]["state"]["candidate_doshas"] == ["vata"]
    assert answers["pitta"]["sets"] == []
    assert answers["pitta"]["state"]["candidate_doshas"] == ["pitta"]


def test_a_high_with_no_candidate_doshas_offers_no_oil(monkeypatch):
    winter = datetime(2030, 1, 10, 12, 0, tzinfo=UTC)
    oil = Catalogue(source="synthetic test catalogue", measures=(CATALOGUE.by_id("abhyanga"),))
    force_channels(monkeypatch, "high", [])
    with closing(Store(":memory:", clock=lambda: winter)) as s:
        assert menu_today(s, winter, seed=1, catalogue=oil)["sets"] == []


@pytest.mark.parametrize("gate", ["G2", "G3"])
def test_a_gated_measure_with_a_channel_route_never_reaches_a_menu(monkeypatch, gate):
    winter = datetime(2030, 1, 10, 12, 0, tzinfo=UTC)
    gated = replace(
        CATALOGUE.by_id("abhyanga"),
        gate=gate,
        offered_in=frozenset(),
        offered_via_channel={"vata": frozenset({"rising", "high"})},
    )
    force_channels(monkeypatch, "high", ["vata"])
    with closing(Store(":memory:", clock=lambda: winter)) as s:
        answer = menu_today(s, winter, seed=1, catalogue=Catalogue("synthetic", (gated,)))
        assert answer["sets"] == []
        assert s.offered_sets() == []


def low_kapha_baseline(store):
    from guna_engine.pack import import_pack

    import_pack(
        store,
        {
            "pack_version": 1,
            "created": "2030-03-01",
            "baseline": {"low_doshas": {"doshas": ["kapha"]}},
        },
    )


def kapha_lowering(measure_ids):
    from guna_engine.option_sets import measure_member
    from guna_engine.rules import load_rules

    rules = load_rules("rules_dosha_mapping")
    measures = {m.id: m for m in CATALOGUE.measures}
    return {
        i for i in measure_ids if "kapha" in measure_member(measures[i], "support", rules).lowers()
    }


def test_a_low_kapha_holds_back_kapha_lowering_measures(store, monkeypatch):
    force_state(monkeypatch, "low_obstruction")
    low_kapha_baseline(store)
    answer = menu_today(store, NOW, seed=3)
    assert answer["sets"]
    assert not kapha_lowering(ids(answer))
    held = {(row["measure_id"], row["dosha"], row["reason"]) for row in answer["held_back"]}
    assert ("udvartana", "kapha", "kshaya") in held
    assert ("vigorous_exercise_early", "kapha", "kshaya") in held
    assert menu_today(store, NOW, seed=3)["held_back"] == answer["held_back"]  # frozen


def test_nothing_low_holds_nothing_back(store, monkeypatch):
    force_state(monkeypatch, "low_obstruction")
    answer = menu_today(store, NOW, seed=3)
    assert answer["held_back"] == []
    assert answer["sets"]
