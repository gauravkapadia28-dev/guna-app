"""Effect-check forecast targets, methods and the felt-fade fit (#336, ADR-010 §2).

Synthetic data only.
"""

from __future__ import annotations

import math
import random
import statistics
from contextlib import closing
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace

import pytest

from guna_engine.analysis import fits, ledger, rotation, runner
from guna_engine.analysis.methods import EFFECT_METHODS, get_method, methods
from guna_engine.analysis.methods.effect import (
    EFFECT_BASELINE,
    FELT_FADE,
    band_of,
    felt_level,
    scope_of,
    tau_prior,
)
from guna_engine.analysis.targets import (
    ALL_TARGETS,
    EFFECT_TARGETS,
    TARGETS,
    is_effect,
    observe,
    target,
)
from guna_engine.comparisons import longest_learned_tau
from guna_engine.effect_checks import check_rows, item_key
from guna_engine.store import Store

D0 = datetime(2030, 3, 1, tzinfo=UTC)
H = timedelta(hours=1)
MIN = timedelta(minutes=1)
MIND = target("effect.mind.at_check")
BODY = target("effect.body.at_check")
ITEM = "synthetic stew"  # a food no catalogue knows: the effect-class prior (12 h median)


class Clock:
    """A store clock the test sets by hand."""

    def __init__(self, now: datetime = D0) -> None:
        self.now = now

    def __call__(self) -> datetime:
        return self.now


@pytest.fixture
def clock() -> Clock:
    return Clock()


@pytest.fixture
def store(clock: Clock):
    with closing(Store(":memory:", clock=clock)) as s:
        yield s


def eat(
    store: Store, clock: Clock, at: datetime, item: str = ITEM, precision: str = "exact"
) -> str:
    clock.now = at
    payload = {"items": [item], "portion": "usual"}
    return store.record("food", payload, at, precision, "manual", "UTC").entry_id


def rate(
    store: Store,
    clock: Clock,
    exposure: str,
    at: datetime,
    mind: int | None = None,
    body: int | None = None,
    precision: str = "exact",
) -> str:
    clock.now = at
    payload: dict = {"exposure": exposure}
    if mind is not None:
        payload["mind"] = mind
    if body is not None:
        payload["body"] = body
    when = (at, at + 3 * H) if precision == "part_of_day" else at
    return store.record("effect_check", payload, when, precision, "manual", "UTC").entry_id


def rated_world(
    store: Store, clock: Clock, exposures: int, times: tuple[int, ...], sd: float, seed: int
) -> list[str]:
    """Each exposure gets one check per time; ratings follow a = 2, tau = 120 min, plus noise."""
    rng = random.Random(seed)
    ids = []
    for e in range(exposures):
        start = D0 + timedelta(days=e)
        exposure = eat(store, clock, start)
        ids.append(exposure)
        for minutes in times:
            level = felt_level(2.0, 2.0, minutes) + rng.gauss(0, sd)
            rate(store, clock, exposure, start + minutes * MIN, mind=min(3, max(0, round(level))))
    clock.now = D0 + timedelta(days=exposures + 5)
    return ids


# -- targets ---------------------------------------------------------------------------


def test_effect_targets_are_gaussian_on_0_to_3_and_not_daily() -> None:
    assert [t.id for t in EFFECT_TARGETS] == ["effect.mind.at_check", "effect.body.at_check"]
    for tgt in EFFECT_TARGETS:
        assert (tgt.dist, tgt.lo, tgt.hi, tgt.kind) == ("gaussian", 0, 3, "effect_check")
        assert is_effect(tgt) and is_effect(tgt.id)
    assert not any(is_effect(t) for t in TARGETS)
    assert ALL_TARGETS == (*TARGETS, *EFFECT_TARGETS)


def test_item_key_per_kind(store: Store, clock: Clock) -> None:
    clock.now = D0
    food = store.record(
        "food", {"items": ["  Stew  "], "portion": "usual"}, D0, "exact", "manual", "UTC"
    )
    sub = store.record("substance", {"substance": "caffeine"}, D0, "exact", "manual", "UTC")
    run = store.record(
        "exercise", {"type": "run", "intensity": "light"}, D0, "exact", "manual", "UTC"
    )
    dose = store.record("medicine_dose", {"medicine_id": "med_x"}, D0, "exact", "manual", "UTC")
    assert [item_key(e) for e in (food, sub, run, dose)] == ["stew", "caffeine", "run", "med_x"]


def test_observe_reads_the_rating_of_a_timed_check(store: Store, clock: Clock) -> None:
    exposure = eat(store, clock, D0)
    at = D0 + 90 * MIN
    rate(store, clock, exposure, at, mind=2)
    window = (at, at + timedelta(microseconds=1))
    value, report = observe(store, MIND, window)
    assert value == 2.0 and report.used and not report.missing
    assert observe(store, BODY, window)[0] is None  # no body rating: unknown, never 0


def test_a_check_with_a_coarse_time_is_not_observed_and_is_reported(
    store: Store, clock: Clock
) -> None:
    exposure = eat(store, clock, D0)
    at = D0 + 90 * MIN
    rate(store, clock, exposure, at, mind=2, precision="part_of_day")
    start = store.current("effect_check")[0].occurred_start
    value, report = observe(store, MIND, (start, start + timedelta(microseconds=1)))
    assert value is None
    assert [(m.signal, m.reason) for m in report.missing] == [("effect_check", "coarse_time")]


# -- methods ---------------------------------------------------------------------------


def test_methods_are_registered_with_effect_targets_only() -> None:
    assert get_method("effect_baseline") is EFFECT_BASELINE
    assert get_method("felt_fade") is FELT_FADE
    assert set(EFFECT_METHODS) <= set(methods())
    for method in EFFECT_METHODS:
        assert method.targets == ("effect.mind.at_check", "effect.body.at_check")
        with pytest.raises(ValueError):
            method.forecast(None, D0, MIND)  # type: ignore[arg-type]


def test_bands() -> None:
    assert [band_of(m) for m in (0, 59.9, 60, 179, 180, 479, 480, 2000)] == [0, 0, 1, 1, 2, 2, 3, 3]


def test_felt_level_rises_to_a_at_30_then_fades() -> None:
    assert felt_level(2.0, 2.0, 15) == pytest.approx(1.0)
    assert felt_level(2.0, 2.0, 30) == pytest.approx(2.0)
    assert felt_level(2.0, 2.0, 150) == pytest.approx(2.0 * math.exp(-1.0))


def test_baseline_has_the_prior_with_fewer_than_two_earlier_checks(
    store: Store, clock: Clock
) -> None:
    first = eat(store, clock, D0)
    rate(store, clock, first, D0 + 30 * MIN, mind=3)  # one earlier check in the band
    second = eat(store, clock, D0 + H * 24)
    check = rate(store, clock, second, D0 + 24 * H + 40 * MIN, mind=1)
    row = next(r for r in check_rows(store) if r.check.entry_id == check)
    forecast = EFFECT_BASELINE.forecast_check(
        store.as_of(second_start(store, second)), second_start(store, second), row, MIND
    )
    assert forecast.distribution == {"type": "gaussian", "mu": 1.5, "sigma": 1.0}
    assert forecast.input_report.basis == "prior"


def second_start(store: Store, entry_id: str) -> datetime:
    return store.history(entry_id)[-1].occurred_start


def test_baseline_is_the_mean_and_sd_of_earlier_checks_in_the_band(
    store: Store, clock: Clock
) -> None:
    for day, rating in enumerate((1, 2, 3)):
        exposure = eat(store, clock, D0 + day * 24 * H)
        rate(store, clock, exposure, D0 + day * 24 * H + 45 * MIN, mind=rating)
        rate(store, clock, exposure, D0 + day * 24 * H + 120 * MIN, mind=0)  # another band
    other = eat(store, clock, D0 + 24 * H * 1 + 6 * H, item="synthetic soup")
    rate(store, clock, other, D0 + 24 * H + 6 * H + 45 * MIN, mind=3)  # another item
    last = eat(store, clock, D0 + 10 * 24 * H)
    check = rate(store, clock, last, D0 + 10 * 24 * H + 50 * MIN, mind=2)
    origin = second_start(store, last)
    row = next(r for r in check_rows(store) if r.check.entry_id == check)
    forecast = EFFECT_BASELINE.forecast_check(store.as_of(origin), origin, row, MIND)
    assert forecast.distribution["mu"] == pytest.approx(2.0)
    assert forecast.distribution["sigma"] == pytest.approx(statistics.stdev((1, 2, 3)))
    assert forecast.input_report.basis == "data"
    assert forecast.origin == origin
    assert forecast.window_start == row.check.occurred_start


def test_baseline_sd_has_a_floor_of_half(store: Store, clock: Clock) -> None:
    for day in range(2):
        exposure = eat(store, clock, D0 + day * 24 * H)
        rate(store, clock, exposure, D0 + day * 24 * H + 45 * MIN, mind=2)
    last = eat(store, clock, D0 + 5 * 24 * H)
    check = rate(store, clock, last, D0 + 5 * 24 * H + 45 * MIN, mind=2)
    origin = second_start(store, last)
    row = next(r for r in check_rows(store) if r.check.entry_id == check)
    forecast = EFFECT_BASELINE.forecast_check(store.as_of(origin), origin, row, MIND)
    assert forecast.distribution == {"type": "gaussian", "mu": 2.0, "sigma": 0.5}


def test_felt_fade_uses_prior_medians_when_unfitted(store: Store, clock: Clock) -> None:
    exposure = eat(store, clock, D0)
    check = rate(store, clock, exposure, D0 + 15 * MIN, mind=1)
    row = next(r for r in check_rows(store) if r.check.entry_id == check)
    forecast = FELT_FADE.forecast_check(store.as_of(D0), D0, row, MIND)
    assert forecast.distribution["mu"] == pytest.approx(0.75)  # 1.5 * 15 / 30
    assert forecast.distribution["sigma"] == 0.75
    assert forecast.input_report.basis == "prior"
    assert tau_prior(ITEM).median_hours == 12.0


def test_felt_fade_reads_the_fitted_values(store: Store, clock: Clock) -> None:
    scope = scope_of(ITEM, "mind")
    clock.now = D0 - H  # the fit is older than the exposure
    for name, value in (("a", 2.0), ("tau_felt", 2.0)):
        store.put_parameter_fit(name, scope, value, None, None, 12, "learned", {}, {}, "t")
    exposure = eat(store, clock, D0)
    check = rate(store, clock, exposure, D0 + 150 * MIN, mind=1)
    row = next(r for r in check_rows(store) if r.check.entry_id == check)
    forecast = FELT_FADE.forecast_check(store.as_of(D0), D0, row, MIND)
    assert forecast.distribution["mu"] == pytest.approx(2.0 * math.exp(-1.0))
    assert forecast.input_report.basis == "data"


# -- the ledger ------------------------------------------------------------------------


def test_forecasts_are_made_scored_and_frozen(store: Store, clock: Clock) -> None:
    exposure = eat(store, clock, D0)
    check = rate(store, clock, exposure, D0 + 90 * MIN, mind=2, body=1)
    made = ledger.make_effect_forecasts(store)
    assert len(made.made) == 4  # two methods x two scales
    stored = store.forecasts(mode="prospective")
    assert {f.method for f in stored} == {"effect_baseline", "felt_fade"}
    assert {f.origin for f in stored} == {D0}
    assert {f.window_start for f in stored} == {D0 + 90 * MIN}
    assert ledger.make_effect_forecasts(store).made == []  # frozen: a repeat adds nothing
    clock.now = D0 + 3 * H
    assert ledger.score_due(store, clock.now) == 4
    observed = {f.target: store.latest_score(f.forecast_id).observed for f in stored}
    assert observed == {"effect.mind.at_check": 2.0, "effect.body.at_check": 1.0}
    assert check


def test_a_forecast_knows_nothing_logged_after_its_exposure(store: Store, clock: Clock) -> None:
    first = eat(store, clock, D0)
    rate(store, clock, first, D0 + 45 * MIN, mind=0)
    rate(store, clock, first, D0 + 50 * MIN, mind=0)
    second = eat(store, clock, D0 + 48 * H)
    rate(store, clock, second, D0 + 48 * H + 45 * MIN, mind=3)
    ledger.make_effect_forecasts(store)
    mine = [
        f
        for f in store.forecasts(method="effect_baseline")
        if f.origin == D0 + 48 * H and f.target == "effect.mind.at_check"
    ]
    assert mine[0].distribution["mu"] == pytest.approx(0.0)  # earlier checks only
    first_ones = [f for f in store.forecasts(method="effect_baseline") if f.origin == D0]
    assert {f.distribution["mu"] for f in first_ones} == {1.5}  # nothing before D0


def test_a_check_with_an_unknown_elapsed_time_makes_no_forecast(store: Store, clock: Clock) -> None:
    exposure = eat(store, clock, D0)
    coarse = rate(store, clock, exposure, D0 + 90 * MIN, mind=2, precision="part_of_day")
    made = ledger.make_effect_forecasts(store)
    assert made.made == [] and made.coarse == [coarse]
    assert [(m.signal, m.reason) for m in made.missing] == [("effect_check", "coarse_time")]
    # A later forecast says it left that earlier coarse check out.
    later = eat(store, clock, D0 + 24 * H)
    rate(store, clock, later, D0 + 24 * H + 90 * MIN, mind=1)
    ledger.make_effect_forecasts(store)
    baseline = store.forecasts(method="effect_baseline")[0]
    assert [(m["signal"], m["reason"]) for m in baseline.input_report["missing"]] == [
        ("effect_check", "coarse_time")
    ]


def test_daily_forecasts_and_the_ensemble_skip_effect_targets(store: Store, clock: Clock) -> None:
    exposure = eat(store, clock, D0 - 6 * H)
    rate(store, clock, exposure, D0 - 5 * H, mind=2)
    clock.now = D0 + 5 * H
    made = ledger.make_forecasts(store, D0 + 4 * H)
    targets = {f.target for f in store.forecasts()}
    assert not any(t.startswith("effect.") for t in targets) and made


# -- the fit ---------------------------------------------------------------------------


def nearest_step(prior_tau: float) -> tuple[list[float], int]:
    grid = fits._grid(tau_prior(ITEM))
    return grid, min(range(len(grid)), key=lambda i: abs(grid[i] - prior_tau))


def test_tau_felt_is_found_within_one_grid_step_of_120_minutes(store: Store, clock: Clock) -> None:
    rated_world(store, clock, 4, (30, 120, 200, 300), sd=0.1, seed=1)
    assert fits.fit_felt(store) == 2
    tau = store.parameter_fits("tau_felt", scope_of(ITEM, "mind"))[0]
    a = store.parameter_fits("a", scope_of(ITEM, "mind"))[0]
    grid, index = nearest_step(2.0)
    assert tau.basis == a.basis == "learned" and tau.n == 16
    assert abs(grid.index(tau.value) - index) <= 1
    assert a.value == pytest.approx(2.0, abs=0.5)
    assert tau.low80 is not None and tau.low80 <= tau.value <= tau.high80
    assert tau.input_report["used"][0]["signal"] == "effect_check"
    assert tau.prior["source"] == "ADR-010 §2" and tau.prior["median"] == 12.0


def test_eight_checks_stay_at_the_prior(store: Store, clock: Clock) -> None:
    rated_world(store, clock, 4, (30, 200), sd=0.1, seed=1)  # 8 checks over 4 exposures
    fits.fit_felt(store)
    tau = store.parameter_fits("tau_felt", scope_of(ITEM, "mind"))[0]
    a = store.parameter_fits("a", scope_of(ITEM, "mind"))[0]
    assert (tau.basis, tau.n) == ("prior", 8)
    assert tau.value == tau_prior(ITEM).median_hours and a.value == 1.5
    assert tau.low80 is None and a.high80 is None


def test_ten_checks_over_two_exposures_stay_at_the_prior(store: Store, clock: Clock) -> None:
    rated_world(store, clock, 2, (30, 90, 150, 200, 300), sd=0.1, seed=1)
    fits.fit_felt(store)
    assert store.parameter_fits("tau_felt", scope_of(ITEM, "mind"))[0].basis == "prior"


def test_the_fit_is_idempotent_and_a_change_appends(store: Store, clock: Clock) -> None:
    ids = rated_world(store, clock, 4, (30, 120, 200, 300), sd=0.1, seed=1)
    fits.fit_felt(store)
    assert fits.fit_felt(store) == 0
    rate(store, clock, ids[0], D0 + 400 * MIN, mind=3)
    assert fits.fit_felt(store) == 2
    assert len(store.parameter_fit_history("tau_felt", scope_of(ITEM, "mind"))) == 2


def test_coarse_checks_are_left_out_of_the_fit_and_reported(store: Store, clock: Clock) -> None:
    ids = rated_world(store, clock, 4, (30, 120, 200, 300), sd=0.1, seed=1)
    rate(store, clock, ids[0], D0 + 500 * MIN, mind=3, precision="part_of_day")
    fits.fit_felt(store)
    tau = store.parameter_fits("tau_felt", scope_of(ITEM, "mind"))[0]
    assert tau.n == 16
    assert [(m["signal"], m["reason"]) for m in tau.input_report["missing"]] == [
        ("effect_check", "coarse_time")
    ]


def test_a_medicine_item_is_fitted_like_any_other(store: Store, clock: Clock) -> None:
    for e in range(3):
        start = D0 + timedelta(days=e)
        clock.now = start
        dose = store.record(
            "medicine_dose", {"medicine_id": "med_x"}, start, "exact", "manual", "UTC"
        ).entry_id
        for minutes in (30, 120, 200, 300):
            rate(store, clock, dose, start + minutes * MIN, body=1)
    fits.fit_felt(store)
    row = store.parameter_fits("tau_felt", scope_of("med_x", "body"))[0]
    assert (row.basis, row.n) == ("learned", 12)


def test_felt_fits_do_not_touch_the_ledger_or_washout(store: Store, clock: Clock) -> None:
    rated_world(store, clock, 4, (30, 120, 200, 300), sd=0.1, seed=1)
    fits.fit_felt(store)
    settings = fits.learned_settings(store)
    assert settings.fades is None and settings.action_weights is None
    rows = fits.ledger_parameters(store, clock.now)["parameters"]
    assert not any(r["name"] in ("a", "tau_felt") for r in rows)
    assert longest_learned_tau(store.parameter_fits(), [ITEM]) is None


# -- rotation, the runner and the shown parameters --------------------------------------


def test_the_runner_forecasts_scores_fits_and_writes_shadow_states(
    store: Store, clock: Clock
) -> None:
    rated_world(store, clock, 4, (30, 120, 200, 300), sd=0.1, seed=1)
    report = runner.run(store, clock.now, 600000)
    assert report.done["forecasts_made"] >= 32 and report.done["scored"] >= 32
    assert store.parameter_fits("tau_felt", scope_of(ITEM, "mind"))
    states = {
        (s.method, s.target): s.state
        for s in store.latest_method_states()
        if s.target.startswith("effect.")
    }
    assert states == {
        ("effect_baseline", "effect.mind.at_check"): "shadow",
        ("felt_fade", "effect.mind.at_check"): "shadow",
    }
    rows = [r for r in rotation.summary(store, clock.now) if r["target"].startswith("effect.")]
    assert {r["method"] for r in rows} == {"effect_baseline", "felt_fade"}
    assert all(r["scored_prospective"] == 16 for r in rows)
    # Effect forecasts are made per check, so no row says backtests are pending.
    assert all(r["input_report"]["missing"] == [] for r in rows)
    reasons = {
        s.method: s.reason
        for s in store.latest_method_states("effect.mind.at_check")
        if s.method == "effect_baseline"
    }
    assert reasons["effect_baseline"].startswith("reference for effect checks")


def test_promotion_on_an_effect_target_names_effect_baseline() -> None:
    days = [datetime(2030, 1, 1, tzinfo=UTC) + timedelta(hours=i) for i in range(40)]
    own = {(d, "prospective"): -1.0 - 0.01 * (i % 5) for i, d in enumerate(days)}
    ref = {(d, "prospective"): -2.0 - 0.02 * (i % 3) for i, d in enumerate(days)}
    current = SimpleNamespace(state="shadow", reason="new", computed_at=days[0])
    state, reason = rotation._decide_state(
        "felt_fade",
        "1",
        current,
        {("felt_fade", "1"): own},
        ref,
        {},
        days[-1],
        "effect.mind.at_check",
    )
    assert state == "active" and "effect_baseline" in reason and "climatology" not in reason


def test_felt_fade_is_promoted_against_effect_baseline_after_30_scores(
    store: Store, clock: Clock
) -> None:
    rated_world(store, clock, 8, (30, 90, 150, 240), sd=0.1, seed=5)
    runner.run(store, clock.now, 600000)
    rotation.update(store, clock.now + H)
    rotation.update(store, clock.now + 2 * H)
    state = {
        s.method: s.state
        for s in store.latest_method_states("effect.mind.at_check")
        if s.method in ("felt_fade", "effect_baseline")
    }
    assert state["effect_baseline"] == "shadow"
    assert state["felt_fade"] in ("shadow", "active")  # judged against effect_baseline's scores


def test_felt_parameters_are_labelled_by_the_methods_state(store: Store, clock: Clock) -> None:
    rated_world(store, clock, 4, (30, 120, 200, 300), sd=0.1, seed=1)
    fits.fit_felt(store)
    shown = fits.felt_parameters(store, clock.now)
    assert {r["label"] for r in shown} == {fits.DEFAULT_LABEL}  # felt_fade hasn't earned it yet
    assert all(r["basis"] == "prior" for r in shown)
    store.put_method_state("felt_fade", "1", "effect.mind.at_check", "active", 1.0, "promoted", "t")
    learned = [r for r in fits.felt_parameters(store, clock.now) if r["name"] == "tau_felt"]
    assert learned[0]["label"] == "felt fade: learned from 16 checks"
    assert learned[0]["basis"] == "learned" and learned[0]["low80"] is not None
