"""Pacing season measures across a ṛtusandhi (#167, ADR-007 §2). Synthetic data only."""

from datetime import UTC, date, datetime, timedelta

import pytest

from guna_engine.measures import load_measures
from guna_engine.option_sets import Effect, Member, build_set, find_compensator, offer
from guna_engine.rules import load_rules
from guna_engine.seasons import season_on
from guna_engine.store import Store

DAYS = (1, 2, 4, 7, 8, 14)
#: The default calendar's varṣā start; sandhi day 8 is that day (grīṣma -> varṣā).
VARSHA = date(2030, 7, 16)
#: hemanta -> śiśira starts 14 January, shishira -> vasanta 14 March.
SHISHIRA = date(2030, 1, 14)
VASANTA = date(2030, 3, 14)


@pytest.fixture
def store(tmp_path):
    opened = Store(str(tmp_path / "g.db"), clock=lambda: datetime(2031, 1, 1, tzinfo=UTC))
    yield opened
    opened.close()


def sandhi_day(store, start, day):
    found = season_on(store, start + timedelta(days=day - 8))
    assert found.sandhi.day == day
    return found


def offered_step(measure_id, season_day):
    """The anchor's step, or "refused"."""
    state = min(load_measures().by_id(measure_id).offered_in)
    try:
        built = build_set(measure_id, state=state, season_day=season_day)
    except ValueError:
        return "refused"
    return built.anchor.step


@pytest.mark.parametrize(
    ("measure_id", "start", "steps"),
    [
        # do for the incoming season only: paced up.
        ("warmth_sweating", date(2029, 11, 16), (0.25, 0.5, 0.75, None, None, None)),
        # do for the outgoing season only: paced down, then not offered.
        ("warmth_sweating", VASANTA, (0.75, 0.5, 0.25, "refused", "refused", "refused")),
        # avoid for the incoming season (and no do): refused from day 8, never paced.
        ("head_foot_oil", date(2030, 9, 17), (None, None, None, None, "refused", "refused")),
        # do for both: unchanged.
        ("warmth_sweating", SHISHIRA, (None,) * 6),
        # no season rules: unchanged.
        ("time_by_water", VASANTA, (None,) * 6),
        # avoid for the outgoing season holds until the incoming one starts.
        ("no_daytime_sleep", VARSHA, ("refused",) * 4 + (None, None)),
    ],
)
def test_each_row_by_sandhi_day(store, measure_id, start, steps):
    found = tuple(offered_step(measure_id, sandhi_day(store, start, d)) for d in DAYS)
    assert found == steps


def test_the_step_is_frozen_with_its_words(store):
    built = build_set(
        "warmth_sweating", state="low_depletion", season_day=sandhi_day(store, VASANTA, 4)
    )
    record = store.offered_set(offer(store, built)).record
    anchor = record["members"][0]
    assert (anchor["step"], anchor["step_text"]) == (0.25, "a quarter of the usual")
    assert record["season"] == "shishira"
    assert record["season_source"] == "calendar"
    assert record["sandhi"] == {"outgoing": "shishira", "incoming": "vasanta", "day": 4}


def test_a_mark_is_reported_as_the_season_source(store):
    at = datetime(2030, 3, 10, 6, tzinfo=UTC)
    store.record("season_mark", {"season": "vasanta"}, at, "exact", "manual", "UTC")
    found = season_on(store, date(2030, 3, 10))
    built = build_set("time_by_water", state="high", season_day=found)
    assert built.season_source == "mark"
    assert [u.signal for u in built.input_report.used] == ["season_mark"]


def test_outside_a_sandhi_and_with_a_bare_season_nothing_is_paced(store):
    mid = season_on(store, date(2030, 4, 15))
    assert mid.sandhi is None
    assert offered_step("warmth_sweating", mid) is None
    assert (
        build_set("warmth_sweating", state="low_depletion", season="shishira").anchor.step is None
    )
    with pytest.raises(ValueError, match="season_day"):
        build_set("time_by_water", state="high", season="grishma", season_day=mid)


def test_a_compensator_is_paced_or_left_out(store):
    measure = load_measures().by_id("warmth_sweating")
    rules = load_rules("rules_dosha_mapping")
    # Something already in the set lowers pitta, which warmth raises.
    cooling = Member("c", "c", "anchor", "G0", (Effect("pitta", "lowers", "ours", "t"),), True)
    early = sandhi_day(store, VASANTA, 2).sandhi
    found = find_compensator("vata", [cooling], [measure], rules, "shishira", sandhi=early)
    assert found.step == 0.5
    late = sandhi_day(store, VASANTA, 7).sandhi
    assert find_compensator("vata", [cooling], [measure], rules, "shishira", sandhi=late) is None
