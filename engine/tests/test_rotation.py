"""Method weights, promotion, retirement and the ensemble (#79, ADR-004 §3). Synthetic only."""

from __future__ import annotations

import json
import math
import random
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.analysis import ledger, rotation, scoring
from guna_engine.analysis.methods import CLIMATOLOGY, PERSISTENCE
from guna_engine.analysis.rotation import paired_test, weights
from guna_engine.store import Store

D0 = datetime(2031, 1, 1, 4, 0, tzinfo=UTC)
DAY = timedelta(days=1)
TARGET = "mood.next_day"


@dataclass
class Fake:
    """A method that only exists in the store's records, for rotation tests."""

    name: str
    version: str = "1"
    targets: tuple[str, ...] = (TARGET,)
    key_signals: tuple[str, ...] = ("mood_moment",)

    def forecast(self, view, origin, target):
        raise NotImplementedError


ROSTER = (CLIMATOLOGY, PERSISTENCE, Fake("good"), Fake("bad"))


class Clock:
    def __init__(self) -> None:
        self.now = D0

    def __call__(self) -> datetime:
        return self.now


@pytest.fixture
def clock() -> Clock:
    return Clock()


@pytest.fixture
def store(clock):
    s = Store(":memory:", clock=clock)
    yield s
    s.close()


def put(
    store: Store,
    method: str,
    day: int,
    log_score: float,
    mode: str = "prospective",
    version: str = "1",
) -> None:
    origin = D0 + day * DAY
    fid = store.put_forecast(
        method,
        version,
        TARGET,
        origin + DAY,
        origin + 2 * DAY,
        origin,
        mode,
        {"type": "gaussian", "mu": 0.0, "sigma": 1.0},
        {"used": [], "missing": [], "confidence": 1.0, "basis": "data"},
    )
    store.put_score(fid, 0.0, log_score, engine_version="test")


def simulate(
    seed: int, days: int, bias: float = 0.0, switch: int | None = None
) -> dict[str, list[float]]:
    """Daily log scores: truth y ~ N(m_t, 1) with m_t a random walk.

    ``good`` forecasts N(m_t + bias, 1); after ``switch`` it forecasts N(0, 1) instead.
    ``climatology`` forecasts N(0, 2.5); ``persistence`` N(m_{t-1}, 1.4).
    """
    rng = random.Random(seed)
    level, prev = 0.0, 0.0
    out: dict[str, list[float]] = {"climatology": [], "persistence": [], "good": []}
    for t in range(days):
        prev, level = level, max(-3.0, min(3.0, level + rng.gauss(0, 0.7)))
        y = level + rng.gauss(0, 1)
        mu = 0.0 if switch is not None and t >= switch else level + bias
        sigma = 2.5 if switch is not None and t >= switch else 1.0
        out["good"].append(scoring.gaussian_log_score(mu, sigma, y))
        out["climatology"].append(scoring.gaussian_log_score(0.0, 2.5, y))
        out["persistence"].append(scoring.gaussian_log_score(prev, 1.4, y))
    return out


def as_series(scores: dict[str, list[float]]) -> dict[str, dict[datetime, float]]:
    return {m: {D0 + i * DAY: v for i, v in enumerate(vals)} for m, vals in scores.items()}


def fill(
    store: Store,
    scores: dict[str, list[float]],
    name_map: dict[str, str] | None = None,
    mode: str = "prospective",
) -> None:
    for method, values in scores.items():
        for day, value in enumerate(values):
            put(store, (name_map or {}).get(method, method), day, value, mode)


def state(store: Store, method: str) -> str:
    return next(s.state for s in store.latest_method_states(TARGET) if s.method == method)


# -- weights and the paired test ---------------------------------------------------------


def test_a_good_method_gains_weight_over_climatology():
    w = weights(as_series(simulate(1, 60)))
    assert w["good"] > 0.9
    assert sum(w.values()) == pytest.approx(1.0)


def test_a_method_good_only_before_a_switch_loses_weight_after_it():
    series = as_series(simulate(2, 120, switch=60))
    before = weights(series, until=D0 + 59 * DAY)["good"]
    after = weights(series)["good"]
    assert before > 0.9
    assert after < before / 2


def test_no_overflow_with_a_thousand_days():
    series = {
        "a": {D0 + i * DAY: -1.0 for i in range(1000)},
        "b": {D0 + i * DAY: -50.0 for i in range(1000)},
    }
    w = weights(series)
    assert all(math.isfinite(v) for v in w.values())
    assert w["a"] == pytest.approx(1.0) and w["b"] >= 0.0


def test_weights_use_only_common_days_and_split_evenly_without_any():
    series = {"a": {D0: -1.0, D0 + DAY: -1.0}, "b": {D0 + DAY: -3.0}}
    assert weights(series)["a"] == pytest.approx(1 / (1 + math.exp(-2)))
    assert weights({"a": {D0: -1.0}, "b": {D0 + DAY: -1.0}}) == {"a": 0.5, "b": 0.5}


def test_paired_test_inflates_for_autocorrelation():
    rng = random.Random(4)
    values = [0.3 + rng.gauss(0, 1) for _ in range(60)]
    zero = dict.fromkeys(range(60), 0.0)
    shuffled = dict(enumerate(values))
    trending = dict(enumerate(sorted(values)))  # same values, strongly autocorrelated
    plain = paired_test(shuffled, zero)
    inflated = paired_test(trending, zero)
    assert plain.mean_diff == pytest.approx(inflated.mean_diff)
    assert 0.5 < inflated.confidence < plain.confidence
    assert paired_test({}, {}).confidence == 0.5


# -- states --------------------------------------------------------------------------------


def test_new_methods_start_in_shadow_and_baselines_are_active(store, clock):
    rotation.update(store, clock.now, [TARGET], ROSTER)
    assert state(store, "good") == "shadow" and state(store, "bad") == "shadow"
    assert state(store, "climatology") == "active" and state(store, "persistence") == "active"
    reasons = {s.method: s.reason for s in store.latest_method_states(TARGET)}
    assert reasons["good"].startswith("new method")


def test_a_good_method_is_promoted_and_a_biased_one_is_not(store, clock):
    rotation.update(store, clock.now, [TARGET], ROSTER)
    scores = simulate(5, 40)
    scores["bad"] = simulate(5, 40, bias=2.5)["good"]
    fill(store, scores)
    clock.now = D0 + 45 * DAY
    rotation.update(store, clock.now, [TARGET], ROSTER)
    assert state(store, "good") == "active"
    assert state(store, "bad") == "shadow"
    good = next(s for s in store.latest_method_states(TARGET) if s.method == "good")
    assert good.reason.startswith("promoted: beat climatology on 40 days (p=")
    w = {s.method: s.weight for s in store.latest_method_states(TARGET)}
    assert w["good"] > w["climatology"]
    assert w["bad"] == 0.0


def test_backtest_scores_alone_never_promote(store, clock):
    rotation.update(store, clock.now, [TARGET], ROSTER)
    fill(store, simulate(6, 30), mode="backtest")
    clock.now = D0 + 40 * DAY
    rotation.update(store, clock.now, [TARGET], ROSTER)
    assert state(store, "good") == "shadow"


def test_an_active_method_worse_than_climatology_retires(store, clock):
    rotation.update(store, clock.now, [TARGET], ROSTER)
    store.put_method_state("bad", "1", TARGET, "active", 0.3, "test: set active", "test")
    scores = simulate(7, 40)
    scores["bad"] = simulate(7, 40, bias=3.0)["good"]
    fill(store, scores)
    clock.now = D0 + 45 * DAY
    rotation.update(store, clock.now, [TARGET], ROSTER)
    assert state(store, "bad") == "retired"
    bad = next(s for s in store.latest_method_states(TARGET) if s.method == "bad")
    assert bad.reason.startswith("retired: below climatology")
    assert bad.weight == 0.0


def test_a_retired_method_can_return_to_shadow_after_a_week(store, clock):
    rotation.update(store, clock.now, [TARGET], ROSTER)
    store.put_method_state("good", "1", TARGET, "retired", 0.0, "test: retired", "test")
    scores = simulate(8, 30)
    for day in range(2, 30, 7):  # weekly forecasts after retiring
        put(store, "good", day, scores["good"][day])
        put(store, "climatology", day, scores["climatology"][day])
    clock.now = D0 + 3 * DAY
    rotation.update(store, clock.now, [TARGET], ROSTER)
    assert state(store, "good") == "retired"  # less than a week since retiring
    clock.now = D0 + 31 * DAY
    rotation.update(store, clock.now, [TARGET], ROSTER)
    assert state(store, "good") == "shadow"


def test_unchanged_decisions_write_no_rows(store, clock):
    rotation.update(store, clock.now, [TARGET], ROSTER)
    assert rotation.update(store, clock.now + DAY, [TARGET], ROSTER) == []


def test_the_ensemble_never_takes_part_in_its_own_weights(store, clock):
    rotation.update(store, clock.now, [TARGET], ROSTER)
    scores = simulate(9, 40)
    fill(store, {"climatology": scores["climatology"], "persistence": scores["persistence"]})
    fill(store, {"ensemble": [0.0] * 40})  # better than everything
    clock.now = D0 + 45 * DAY
    decisions = rotation.decide(store, TARGET, clock.now, (*ROSTER, Fake("ensemble")))
    assert "ensemble" not in {d.method for d in decisions}
    assert sum(d.weight for d in decisions) == pytest.approx(1.0)


# -- the ensemble in the ledger --------------------------------------------------------------


def mood(store: Store, day: int, value: int) -> None:
    at = D0 + day * DAY + timedelta(hours=6)
    store.record("mood_moment", {"mood": value, "energy": 0}, at, "exact", "manual", "UTC")


def test_make_forecasts_records_a_mixture_ensemble_and_scores_it(store, clock):
    for day, value in ((1, 1), (2, -1), (3, 2), (4, 0)):
        clock.now = D0 + day * DAY + timedelta(hours=8)
        mood(store, day, value)
    origin = D0 + 6 * DAY
    clock.now = origin + timedelta(hours=1)
    ledger.make_forecasts(store, origin)
    made = [f for f in store.forecasts(method="ensemble") if f.target == TARGET]
    assert len(made) == 1
    dist = made[0].distribution
    assert dist["type"] == "mixture"
    assert [c["w"] for c in dist["components"]] == [0.5, 0.5]
    assert made[0].input_report["basis"] == "data"
    phase = [f for f in store.forecasts(method="ensemble") if f.target == "phase.next_day"]
    assert sum(phase[0].distribution["probs"].values()) == pytest.approx(1.0)

    clock.now = origin + DAY + timedelta(hours=6)
    mood(store, 7, 1)
    clock.now = origin + 2 * DAY + timedelta(hours=1)
    ledger.score_due(store, clock.now)
    score = store.latest_score(made[0].forecast_id)
    expected = scoring.mixture_log_score(dist["components"], 1.0)
    assert score.log_score == pytest.approx(expected)
    assert score.crps is None


def test_retired_methods_forecast_once_a_week(store, clock):
    store.put_method_state("persistence", "1", TARGET, "retired", 0.0, "test", "test")
    counts = []
    for day in range(10):
        origin = D0 + day * DAY
        clock.now = origin + timedelta(hours=1)
        ledger.make_forecasts(store, origin)
        counts.append(len(store.forecasts(method="persistence", target=TARGET)))
    assert counts == [1, 1, 1, 1, 1, 1, 1, 2, 2, 2]


def test_mixture_log_score_matches_the_density():
    comps = [{"w": 0.25, "mu": 0.0, "sigma": 1.0}, {"w": 0.75, "mu": 2.0, "sigma": 0.5}]
    density = 0.25 * math.exp(scoring.gaussian_log_score(0, 1, 1.0)) + 0.75 * math.exp(
        scoring.gaussian_log_score(2, 0.5, 1.0)
    )
    assert scoring.mixture_log_score(comps, 1.0) == pytest.approx(math.log(density))
    far = [{"w": 0.5, "mu": 0.0, "sigma": 0.01}, {"w": 0.5, "mu": 100.0, "sigma": 0.01}]
    assert math.isfinite(scoring.mixture_log_score(far, 50.0))
    with pytest.raises(ValueError):
        scoring.mixture_log_score([{"w": 0.4, "mu": 0, "sigma": 1}], 0.0)


# -- bridge ops --------------------------------------------------------------------------------


def call(op: str, args: dict) -> dict:
    out = json.loads(bridge.handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))
    assert out["ok"], out
    return out["result"]


def test_bridge_ledger_and_forecast_today(store, clock, monkeypatch):
    monkeypatch.setattr(bridge, "_store", lambda: store)
    for day, value in ((1, 1), (2, -1), (3, 2)):
        clock.now = D0 + day * DAY + timedelta(hours=8)
        mood(store, day, value)
    origin = D0 + 5 * DAY
    clock.now = origin + timedelta(hours=1)
    ledger.make_forecasts(store, origin)
    rotation.update(store, clock.now)
    today = call("analysis.forecast_today", {"now": "2031-01-06T09:00:00Z"})["forecasts"]
    assert {f["target"] for f in today} == {
        "mood.next_day",
        "energy.next_day",
        "phase.next_day",
        "sleep_quality.night",
        "sleep_hours.night",
        "signs.vata.next_day",
        "signs.pitta.next_day",
        "signs.kapha.next_day",
        "meal_after.heavy.next_day",
        "bowel.next_day",
    }
    assert all(f["origin"] == "2031-01-06T04:00:00.000000Z" for f in today)
    rows = call("analysis.ledger", {"now": "2031-01-06T09:00:00Z"})["methods"]
    mood_rows = {r["method"]: r for r in rows if r["target"] == TARGET}
    assert mood_rows["climatology"]["state"] == "active"
    assert mood_rows["climatology"]["weight"] == pytest.approx(0.5)
    assert set(mood_rows["climatology"]) >= {
        "scored_prospective",
        "scored_backtest",
        "mean_log_score_60d",
        "reason",
    }
