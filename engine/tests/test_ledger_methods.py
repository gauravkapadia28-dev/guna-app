"""The quality ledger as forecasting methods (#164, ADR-006 §2). Synthetic data only."""

from __future__ import annotations

import math
import random
import statistics
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine.analysis.methods import CLIMATOLOGY, get_method, methods
from guna_engine.analysis.methods.ledger import (
    LEDGER_METHODS,
    MIN_PAIRS,
    TARGET_DOSHA,
    LedgerMethod,
    _model,
    _Pair,
)
from guna_engine.analysis.scoring import gaussian_log_score
from guna_engine.analysis.targets import observe, target, window_for
from guna_engine.quality_ledger import ACTION_WEIGHT_KEYS, quality_reading
from guna_engine.store import Store

D0 = datetime(2030, 3, 1, tzinfo=UTC)
DAY = timedelta(days=1)
H = timedelta(hours=1)
KAPHA = target("signs.kapha.next_day")
VATA = target("signs.vata.next_day")
HEAVY = target("meal_after.heavy.next_day")
#: Wheat is the synthetic kapha raiser; barley adds none.
PORTIONS = ("small", "usual", "large", "overfull")


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:")) as s:
        yield s


def origin(day: int) -> datetime:
    return D0 + day * DAY + 4 * H


def eat(store: Store, day: int, item: str, portion: str) -> None:
    at = D0 + day * DAY + 19 * H
    store.record("food", {"items": [item], "portion": portion}, at, "exact", "manual", "UTC")


def heaviness(store: Store, day: int, value: int) -> None:
    at = D0 + day * DAY + 12 * H
    store.record("body_signs", {"heaviness": value}, at, "exact", "manual", "UTC")


def phase(store: Store, day: int, value: int) -> None:
    store.record("phase_rating", {"phase": value}, D0 + day * DAY + 8 * H, "exact", "manual", "UTC")


def kapha_world(store: Store, days: int, seed: int = 4) -> None:
    """Daily meals of varying size, and next-day heaviness that follows the kapha load."""
    rng = random.Random(seed)
    for day in range(days):
        if rng.random() < 0.25:
            eat(store, day, "barley", "usual")
        else:
            eat(store, day, "wheat", rng.choice(PORTIONS))
    for day in range(1, days):
        load = quality_reading(store, origin(day - 1)).loads["kapha"]
        sign = round(1.7 * load) + rng.choice((-1, 0, 0, 1))
        heaviness(store, day, max(0, min(3, sign)))


def log_score(method, store: Store, tgt, day: int) -> float:
    forecast = method.forecast(store, origin(day), tgt)
    observed, _ = observe(store, tgt, window_for(tgt, origin(day), UTC))
    assert observed is not None
    d = forecast.distribution
    return gaussian_log_score(d["mu"], d["sigma"], observed)


# -- quality_reading(action_weights=...) ---------------------------------------------------


def test_default_action_weights_change_nothing(store: Store) -> None:
    eat(store, 0, "wheat", "large")
    at = D0 + 21 * H
    plain = quality_reading(store, at)
    assert quality_reading(store, at, action_weights=None) == plain
    assert quality_reading(store, at, action_weights={}) == plain
    same = {"rasa": 1.0, "vipaka": 1.5, "virya": 2.0, "dosha_action": 1.0}
    assert quality_reading(store, at, action_weights=same).loads == pytest.approx(plain.loads)


def test_zero_weight_drops_a_property_and_nothing_else(store: Store) -> None:
    eat(store, 0, "wheat", "large")
    at = D0 + 21 * H
    plain = quality_reading(store, at)
    props = {row["property"] for row in plain.action_contributions}
    assert "rasa" in props
    without = quality_reading(store, at, action_weights={"rasa": 0})
    assert "rasa" not in {row["property"] for row in without.action_contributions}
    assert without.ledger == plain.ledger
    assert without.action["vata"] != plain.action["vata"]
    assert "taste_dosha:sweet" not in without.missing_rules


def test_one_property_kept(store: Store) -> None:
    eat(store, 0, "wheat", "large")
    only = {key: 0.0 for key in ACTION_WEIGHT_KEYS if key != "virya"}
    reading = quality_reading(store, D0 + 21 * H, action_weights=only)
    assert {row["property"] for row in reading.action_contributions} <= {"virya", "prabhava"}


def test_bad_action_weights_are_refused(store: Store) -> None:
    for bad in ({"prabhava": 1.0}, {"rasa": -1.0}, {"rasa": math.inf}):
        with pytest.raises(ValueError):
            quality_reading(store, D0 + 21 * H, action_weights=bad)


# -- the portfolio --------------------------------------------------------------------------


def test_five_variants_are_registered_for_four_targets() -> None:
    names = [m.name for m in LEDGER_METHODS]
    assert names == [
        "ledger_quality",
        "ledger_rasa",
        "ledger_vipaka",
        "ledger_virya",
        "ledger_texts",
        "ledger_fitted",
    ]
    assert {m.name for m in methods()} >= set(names)
    for method in LEDGER_METHODS:
        assert get_method(method.name) is method
        assert method.targets == tuple(TARGET_DOSHA)
    assert TARGET_DOSHA["meal_after.heavy.next_day"] == "kapha"
    assert get_method("ledger_quality").beta == 0.0


# -- forecasts ------------------------------------------------------------------------------


def test_texts_beats_climatology_when_signs_follow_kapha_load(store: Store) -> None:
    kapha_world(store, 80)
    texts = get_method("ledger_texts")
    scores = {"texts": [], "climatology": []}
    for day in range(60, 78):
        scores["texts"].append(log_score(texts, store, KAPHA, day))
        scores["climatology"].append(log_score(CLIMATOLOGY, store, KAPHA, day))
    assert statistics.fmean(scores["texts"]) > statistics.fmean(scores["climatology"])


def test_forecast_reports_the_ledger_and_the_model_inputs(store: Store) -> None:
    kapha_world(store, 40)
    forecast = get_method("ledger_texts").forecast(store, origin(35), KAPHA)
    assert forecast.distribution["type"] == "gaussian"
    assert forecast.input_report.basis == "data"
    used = {u.signal for u in forecast.input_report.used}
    assert {"food", "body_signs"} <= used
    assert "phase_rating" in {m.signal for m in forecast.input_report.missing}
    assert forecast.method == "ledger_texts" and forecast.target == KAPHA.id
    assert (forecast.window_start, forecast.window_end) == window_for(KAPHA, origin(35), UTC)


def test_phase_is_used_when_it_is_known(store: Store) -> None:
    kapha_world(store, 40)
    for day in range(0, 40, 2):
        phase(store, day, 1 if day % 4 else -1)
    forecast = get_method("ledger_texts").forecast(store, origin(35), KAPHA)
    assert "phase_rating" in {u.signal for u in forecast.input_report.used}
    assert "phase_rating" not in {m.signal for m in forecast.input_report.missing}
    assert forecast.input_report.basis == "data"


def test_few_pairs_give_the_prior_with_a_report(store: Store) -> None:
    kapha_world(store, MIN_PAIRS - 2)
    forecast = get_method("ledger_texts").forecast(store, origin(MIN_PAIRS - 3), KAPHA)
    assert forecast.distribution == {"type": "gaussian", "mu": 1.5, "sigma": 0.75}
    assert forecast.input_report.basis == "prior"
    assert {m.signal for m in forecast.input_report.missing} >= {"phase_rating"}


def test_no_signs_give_the_prior(store: Store) -> None:
    for day in range(30):
        eat(store, day, "wheat", "usual")
    forecast = get_method("ledger_texts").forecast(store, origin(29), KAPHA)
    assert forecast.distribution == {"type": "gaussian", "mu": 1.5, "sigma": 0.75}
    assert forecast.input_report.basis == "prior"
    assert "body_signs" in {m.signal for m in forecast.input_report.missing}


def test_an_unknown_load_is_not_zero(store: Store) -> None:
    kapha_world(store, 40)
    # Nothing was eaten in the last 5 days: the load now is unknown, so the prior stands.
    forecast = get_method("ledger_texts").forecast(store, origin(45), KAPHA)
    assert forecast.distribution == {"type": "gaussian", "mu": 1.5, "sigma": 0.75}
    assert forecast.input_report.basis == "prior"


def test_days_without_any_input_are_dropped_from_the_fit(store: Store) -> None:
    rng = random.Random(1)
    for day in range(60):
        if day % 3:  # every third day nothing is eaten: that day's load is unknown
            eat(store, day, "wheat", rng.choice(PORTIONS))
    for day in range(1, 60):
        heaviness(store, day, rng.choice((0, 1, 2)))
    forecast = get_method("ledger_texts").forecast(store, origin(55), KAPHA)
    assert forecast.distribution["type"] == "gaussian"
    assert math.isfinite(forecast.distribution["mu"])


def test_other_targets_forecast(store: Store) -> None:
    kapha_world(store, 40)
    for tgt in (VATA, HEAVY, target("signs.pitta.next_day")):
        forecast = get_method("ledger_quality").forecast(store, origin(35), tgt)
        assert forecast.target == tgt.id
        assert forecast.distribution["sigma"] >= 0.01 * tgt.span


def test_variant_names_and_versions() -> None:
    assert isinstance(get_method("ledger_rasa"), LedgerMethod)
    assert {m.version for m in LEDGER_METHODS} == {"1"}


# -- the measurement model ------------------------------------------------------------------


def pairs(slope: float, n: int = 40, seed: int = 2) -> list[_Pair]:
    rng = random.Random(seed)
    out = []
    for _ in range(n):
        load = rng.uniform(-1.5, 1.5)
        value = 1.5 + slope * load + rng.gauss(0, 0.2)
        out.append(_Pair(load, value, rng.choice((-1.0, 0.0, 1.0))))
    return out


def test_a_positive_slope_is_kept() -> None:
    fitted, sigma, n = _model(pairs(0.8), True, KAPHA)
    assert fitted["b"] > 0.3 and "c" in fitted
    assert n == 40 and sigma >= 0.01 * KAPHA.span


def test_a_negative_fit_is_refitted_at_zero() -> None:
    fitted, sigma, _ = _model(pairs(-0.8), True, KAPHA)
    assert fitted["b"] == 0.0
    mean = statistics.fmean(p.observed for p in pairs(-0.8))
    assert fitted["a"] == pytest.approx(mean, abs=0.1)
    assert sigma > 0.3  # the load explains nothing now, so the residual SD is the spread


def test_without_phase_there_is_no_c_term() -> None:
    fitted, _, _ = _model(pairs(0.8), False, KAPHA)
    assert set(fitted) == {"a", "b"}
    refit, _, _ = _model(pairs(-0.8), False, KAPHA)
    assert refit["b"] == 0.0 and set(refit) == {"a", "b"}
