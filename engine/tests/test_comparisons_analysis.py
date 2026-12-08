"""Analysis of randomised comparisons (#78, ADR-004 §2). Synthetic data only."""

from __future__ import annotations

import json
import random
import statistics
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace

import pytest

from guna_engine import bridge, comparisons
from guna_engine.comparisons import MeasureRef
from guna_engine.comparisons_analysis import (
    MIN_SUM_COVERAGE,
    UnitObservation,
    adherence,
    analyse,
    carry_over_check,
    effect,
    plain_words,
    randomisation_check,
)
from guna_engine.store import ComparisonUnitIn, Store

A, B = "measure-a", "measure-b"
CATALOGUE = {
    m.id: m for m in (MeasureRef(A, "G0"), MeasureRef(B, "G0"), MeasureRef("measure-c", "G0"))
}
REGISTERED = datetime(2030, 1, 2, 9, 0, tzinfo=UTC)
START = datetime(2030, 1, 3, tzinfo=UTC)
DAY = timedelta(days=1)
H = timedelta(hours=1)
ENERGY = {"kind": "mood_moment", "field": "energy", "better": "higher", "role": "primary"}
STEPS = {"kind": "steps", "agg": "sum", "better": "higher", "role": "secondary"}
BANNED = ("prove", "works", "cause")


# -- simulations on unit data ---------------------------------------------------------


def simulate(
    seed: int, effect_size: float, blocks: int = 20, ar: float = 0.0, carry: float = 0.0
) -> list[UnitObservation]:
    """AB/BA blocks; outcome = effect·[arm B] + carry·[previous arm B] + AR(1) noise."""
    rng = random.Random(seed)
    units, noise, prev = [], 0.0, None
    for block in range(blocks):
        order = [A, B]
        rng.shuffle(order)
        for position, arm in enumerate(order):
            noise = ar * noise + rng.gauss(0, 1) * (1 - ar**2) ** 0.5
            value = effect_size * (arm == B) + carry * (prev == B) + noise
            units.append(UnitObservation(block * 2 + position, block, arm, prev, value, "followed"))
            prev = arm
    return units


def test_ci95_covers_the_true_effect():
    truth = 0.8
    covered = sum(
        effect(simulate(seed, truth), B, A, "higher").ci95[0]
        <= truth
        <= effect(simulate(seed, truth), B, A, "higher").ci95[1]
        for seed in range(100)
    )
    assert covered >= 90


def test_no_effect_rarely_looks_certain():
    calm = sum(
        0.1 <= effect(simulate(seed, 0.0), B, A, "higher").p_better <= 0.9 for seed in range(100)
    )
    assert calm >= 80


def test_autocorrelation_widens_intervals():
    def width(ar: float) -> float:
        spans = []
        for seed in range(60):
            low, high = effect(simulate(seed, 0.5, ar=ar), B, A, "higher").ci95
            spans.append(high - low)
        return statistics.fmean(spans)

    assert width(0.6) > width(0.0) * 1.1


def test_lower_is_better_flips_p_better():
    units = simulate(3, 1.0)
    higher = effect(units, B, A, "higher").p_better
    assert effect(units, B, A, "lower").p_better == pytest.approx(1 - higher)


def test_too_few_units_gives_the_prior():
    units = simulate(1, 1.0)[:3]
    result = effect(units, B, A, "higher")
    assert result.basis == "prior"
    assert result.diff == 0.0 and result.p_better == 0.5


def test_carry_over_is_flagged_when_present_and_mostly_not_otherwise():
    flagged = sum(
        carry_over_check(simulate(s, 0.5, carry=1.5), [A, B]).possible_carry_over for s in range(50)
    )
    false = sum(carry_over_check(simulate(s, 0.5), [A, B]).possible_carry_over for s in range(50))
    assert flagged >= 40
    assert false <= 17


def test_carry_over_is_skipped_for_three_arms():
    check = carry_over_check(simulate(1, 0.0), [A, B, "measure-c"])
    assert not check.checked and "two arms" in check.note


def test_randomisation_check_is_reproducible_and_sensible():
    strong = simulate(5, 3.0)
    p = randomisation_check(strong, [A, B], B, A, seed=11, draws=500)
    assert p == randomisation_check(strong, [A, B], B, A, seed=11, draws=500)
    assert p < 0.05
    null = randomisation_check(simulate(5, 0.0), [A, B], B, A, seed=11, draws=500)
    assert 0.0 <= null <= 1.0


# -- stored comparisons -----------------------------------------------------------------


class Clock:
    def __init__(self) -> None:
        self.now = REGISTERED

    def __call__(self) -> datetime:
        return self.now


@pytest.fixture(autouse=True)
def synthetic_catalogue():
    comparisons.set_catalogue(CATALOGUE)
    yield
    comparisons.set_catalogue({})


@pytest.fixture
def clock() -> Clock:
    return Clock()


@pytest.fixture
def store(clock):
    s = Store(":memory:", clock=clock)
    yield s
    s.close()


def register(store: Store, **changes) -> str:
    spec = {
        "arms": [A, B],
        "unit": {"type": "day"},
        "start": "2030-01-03",
        "tz": "UTC",
        "outcomes": [ENERGY, STEPS],
        "target_blocks": 4,
        **changes,
    }
    return comparisons.register(store, spec, CATALOGUE)


def energy(store: Store, at: datetime, value: int) -> None:
    store.record("mood_moment", {"mood": 0, "energy": value}, at, "exact", "manual", "UTC")


def log(store: Store, at: datetime, measure: str, status: str) -> None:
    payload = {"measure_id": measure, "status": status}
    store.record("measure_log", payload, at, "exact", "manual", "UTC")


def test_unknown_outcomes_are_counted_never_zero(store, clock):
    cid = register(store)
    units = store.comparison_units(cid)
    clock.now = START + 10 * DAY
    for unit in units[:6]:
        if unit.unit_index in (1, 4):
            continue  # no outcome on these units
        energy(store, unit.unit_start + 12 * H, 2 if unit.arm == B else 0)
    result = analyse(store, cid, clock.now)
    primary = result.outcomes[0]
    assert result.units_elapsed == 8
    assert primary.n_unknown == 4  # units 1, 4, 6 and 7
    assert primary.unknown_units == [1, 4, 6, 7]
    itt = primary.itt[0]
    assert sum(itt.n_by_arm.values()) == 4
    known_b = [u for u in units[:6] if u.arm == B and u.unit_index not in (1, 4)]
    known_a = [u for u in units[:6] if u.arm == A and u.unit_index not in (1, 4)]
    assert itt.n_by_arm == {B: len(known_b), A: len(known_a)}
    assert not result.interim and not result.stopped_early  # all 8 planned units ended
    assert result.input_report.confidence == pytest.approx(0.5)


def test_adherence_reads_measure_log_and_defaults_to_unknown(store, clock):
    cid = register(store)
    units = store.comparison_units(cid)
    clock.now = START + 10 * DAY
    first, second, third = units[0], units[1], units[2]
    log(store, first.unit_start + 9 * H, first.arm, "done")
    log(store, second.unit_start + 9 * H, second.arm, "not_done")
    log(store, third.unit_start + 9 * H, B if third.arm == A else A, "done")
    assert adherence(store, first, [A, B]) == "followed"
    assert adherence(store, second, [A, B]) == "not_followed"
    assert adherence(store, third, [A, B]) == "not_followed"
    assert adherence(store, units[3], [A, B]) == "unknown"
    # Skipping the other arm's measure says nothing about the assigned one.
    log(store, units[3].unit_start + 9 * H, B if units[3].arm == A else A, "not_done")
    assert adherence(store, units[3], [A, B]) == "unknown"


def test_adherence_for_the_none_arm():
    unit = ComparisonUnitIn(0, 0, START, START + DAY, "none")

    class View:
        def __init__(self, logs):
            self.logs = logs

        def current(self, kind, start, end):
            return self.logs

    def entry(status: str) -> SimpleNamespace:
        at = START + 9 * H
        payload = {"measure_id": A, "status": status}
        return SimpleNamespace(occurred_start=at, occurred_end=at, payload=payload)

    assert adherence(View([]), unit, [A, "none"]) == "unknown"
    assert adherence(View([entry("not_done")]), unit, [A, "none"]) == "followed"
    assert adherence(View([entry("done")]), unit, [A, "none"]) == "not_followed"


def test_washout_ignores_the_first_hours_after_a_switch(store, clock):
    cid = register(store, washout_hours=6)
    units = store.comparison_units(cid)
    switched = next(u for u in units[1:] if u.arm != units[u.unit_index - 1].arm)
    clock.now = START + 10 * DAY
    energy(store, switched.unit_start + 2 * H, 3)  # inside the washout
    result = analyse(store, cid, clock.now)
    assert switched.unit_index in result.outcomes[0].unknown_units
    energy(store, switched.unit_start + 8 * H, 1)
    result = analyse(store, cid, clock.now)
    assert switched.unit_index not in result.outcomes[0].unknown_units


def test_no_data_rests_on_the_prior(store, clock):
    cid = register(store)
    clock.now = START + 3 * DAY
    result = analyse(store, cid, clock.now)
    assert result.input_report.basis == "prior"
    assert result.outcomes[0].itt[0].basis == "prior"
    assert result.outcomes[1].exploratory and not result.outcomes[0].exploratory


def test_before_any_unit_ends_nothing_counts(store, clock):
    cid = register(store)
    result = analyse(store, cid, START + 12 * H)
    assert result.units_elapsed == 0
    assert result.input_report.confidence == 0.0


def test_stopped_early_counts_only_units_ended_by_the_stop(store, clock):
    cid = register(store)
    clock.now = START + 3 * DAY + 5 * H
    comparisons.stop(store, cid)
    result = analyse(store, cid, START + 30 * DAY)
    assert result.units_elapsed == 3
    assert result.stopped_early


def test_a_full_comparison_is_not_interim(store, clock):
    cid = register(store, target_blocks=2)
    clock.now = START + 5 * DAY
    for unit in store.comparison_units(cid):
        energy(store, unit.unit_start + 12 * H, 1 if unit.arm == A else 0)
        energy(store, unit.unit_start + 15 * H, 2 if unit.arm == A else -1)
    result = analyse(store, cid, clock.now)
    assert not result.interim
    assert result.input_report.basis == "data"
    assert 0.0 <= result.outcomes[0].randomisation_p[B] <= 1.0


def steps(store: Store, start: datetime, hours: int, count: int = 100) -> None:
    for n in range(hours):
        at = start + n * H
        key = f"s:{at.isoformat()}"
        store.record_passive("steps", {"count": count}, (at, at + H), key, at + H, "UTC")


def test_a_barely_covered_sum_unit_is_dropped_and_counted(store, clock):
    cid = register(store)
    units = store.comparison_units(cid)
    clock.now = START + 10 * DAY
    steps(store, units[0].unit_start + 8 * H, 2)
    for unit in units[1:]:
        steps(store, unit.unit_start, 24)
    result = analyse(store, cid, clock.now)
    outcome = result.outcomes[1]
    assert outcome.unknown_units == [0]
    assert outcome.low_coverage_units == [0]
    assert outcome.n_unknown == 1
    assert outcome.covered[0].covered == pytest.approx(2 / 24)
    assert sum(outcome.itt[0].n_by_arm.values()) == 7
    assert sum(outcome.per_protocol[0].n_by_arm.values()) == 0  # no measure logged
    words = plain_words(result, "steps (sum)", 1)
    assert "8 units, 0 without data, 1 dropped for too little coverage." in words
    assert result.to_json()["outcomes"][1]["covered"][0]["unit_index"] == 0


def test_dropped_units_leave_per_protocol_too(store, clock):
    cid = register(store)
    units = store.comparison_units(cid)
    clock.now = START + 10 * DAY
    for unit in units:
        log(store, unit.unit_start + 9 * H, unit.arm, "done")
        steps(store, unit.unit_start, 2 if unit.unit_index == 0 else 24)
    outcome = analyse(store, cid, clock.now).outcomes[1]
    assert sum(outcome.per_protocol[0].n_by_arm.values()) == 7


def test_fully_covered_units_give_the_plain_sum_estimate(store, clock):
    cid = register(store)
    units = store.comparison_units(cid)
    clock.now = START + 10 * DAY
    observations = []
    for unit in units:
        count = 100 + 10 * unit.unit_index
        steps(store, unit.unit_start, 24, count)
        prev = units[unit.unit_index - 1].arm if unit.unit_index else None
        observations.append(
            UnitObservation(
                unit.unit_index, unit.block_index, unit.arm, prev, 24.0 * count, "unknown"
            )
        )
    outcome = analyse(store, cid, clock.now).outcomes[1]
    assert outcome.low_coverage_units == []
    assert outcome.itt == [effect(observations, B, A, "higher")]
    assert [c.covered for c in outcome.covered] == [pytest.approx(1.0)] * 8


@pytest.mark.parametrize(("hours", "dropped"), [(int(24 * MIN_SUM_COVERAGE), True), (20, False)])
def test_sum_coverage_threshold(store, clock, hours, dropped):
    cid = register(store)
    unit = store.comparison_units(cid)[0]
    clock.now = START + 10 * DAY
    steps(store, unit.unit_start, hours)
    outcome = analyse(store, cid, clock.now).outcomes[1]
    assert (unit.unit_index in outcome.low_coverage_units) is dropped
    assert (unit.unit_index in outcome.unknown_units) is dropped


def test_mean_outcomes_keep_partial_units_and_report_coverage(store, clock):
    mean = {"kind": "steps", "agg": "mean", "better": "higher", "role": "secondary"}
    cid = register(store, outcomes=[ENERGY, mean])
    unit = store.comparison_units(cid)[0]
    clock.now = START + 10 * DAY
    steps(store, unit.unit_start + 8 * H, 2)
    result = analyse(store, cid, clock.now)
    outcome = result.outcomes[1]
    assert unit.unit_index not in outcome.unknown_units
    assert outcome.low_coverage_units == []
    assert outcome.covered[0].covered == pytest.approx(2 / 24)
    assert result.outcomes[0].covered == []


# -- plain words and the bridge ---------------------------------------------------------


def test_plain_words_carry_the_labels(store, clock):
    cid = register(store, target_blocks=3)
    clock.now = START + 10 * DAY
    for unit in store.comparison_units(cid):
        energy(store, unit.unit_start + 12 * H, 2 if unit.arm == B else 0)
        energy(store, unit.unit_start + 14 * H, 1 if unit.arm == B else -1)
    full = analyse(store, cid, clock.now)
    text = plain_words(full, "energy")
    assert text.startswith(f"On units with {B}, energy was")
    assert "higher" in text and "(likely" in text
    assert "6 units, 0 without data." in text
    assert "Interim" not in text and text.endswith("Not certain.")
    interim = analyse(store, cid, START + 3 * DAY)
    assert "Interim." in plain_words(interim, "energy")
    assert "Exploratory." in plain_words(full, "steps (sum)", 1)
    clock.now = START + 2 * DAY
    for words in (plain_words(full, "energy"), plain_words(interim, "energy")):
        assert not any(b in words.lower() for b in BANNED)


def test_plain_words_when_stopped_early(store, clock):
    cid = register(store)
    clock.now = START + 2 * DAY + H
    comparisons.stop(store, cid)
    text = plain_words(analyse(store, cid, START + 9 * DAY), "energy")
    assert "Stopped early." in text and "Interim" not in text
    assert "Not enough units yet" in text


def test_bridge_returns_the_result_and_plain_words(store, clock, monkeypatch):
    cid = register(store)
    monkeypatch.setattr(bridge, "_store", lambda: store)
    out = json.loads(
        bridge.handle(
            json.dumps(
                {
                    "v": 1,
                    "op": "comparison.result",
                    "args": {"comparison_id": cid, "now": "2030-01-20T00:00:00Z"},
                }
            )
        )
    )
    assert out["ok"], out
    assert out["result"]["result"]["units_elapsed"] == 8
    assert len(out["result"]["plain_words"]) == 2
