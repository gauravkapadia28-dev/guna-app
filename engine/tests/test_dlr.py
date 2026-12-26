"""The distributed-lag regression method (#170, ADR-006 §5). Synthetic data only."""

from __future__ import annotations

import random
from contextlib import closing
from datetime import UTC, date, datetime, timedelta

import pytest

from guna_engine.analysis.methods.dlr import (
    DLR,
    DistributedLag,
    fit_dlr,
    item_directions,
    predict_dlr,
)
from guna_engine.analysis.targets import target
from guna_engine.store import Store

D0 = date(2030, 3, 1)


def make_days(n: int, back: int = 3) -> list[date]:
    return [D0 + timedelta(days=i) for i in range(n)]


def world(n=120, effect=1.0, noise=0.3, seed=1, lag=1):
    """Item ``a`` has a known effect at the given lag; item ``b`` has none."""
    rng = random.Random(seed)
    days = [D0 + timedelta(days=i) for i in range(-3, n)]
    doses = {
        "a": {d: float(rng.random() < 0.5) for d in days},
        "b": {d: float(rng.random() < 0.5) for d in days},
    }
    outcome = {}
    for d in days[3:]:
        outcome[d] = effect * doses["a"][d - timedelta(days=lag)] + 1.0 + rng.gauss(0, noise)
    return days[3:], outcome, doses


def effect_of(fit, item):
    return next(e for e in fit["effects"] if e["item"] == item)


def test_interval_contains_known_lag_one_effect():
    days, outcome, doses = world()
    fit = fit_dlr(days, outcome, doses, target_sd=1.0)
    assert fit["status"] == "ok"
    a = effect_of(fit, "a")
    lo, hi = a["interval80"]
    assert lo <= 1.0 <= hi
    assert a["tier"] == "C"
    assert a["n"] == fit["n"] > 0
    lo95, hi95 = a["interval95"]
    assert lo95 <= lo and hi <= hi95
    b = effect_of(fit, "b")
    assert b["interval95"][0] <= 0.0 <= b["interval95"][1]


def test_text_direction_prior_pulls_then_is_overwhelmed():
    rng = random.Random(2)
    days = [D0 + timedelta(days=i) for i in range(-3, 30)]
    doses = {"a": {d: float(rng.random() < 0.5) for d in days}}
    flat = {d: 0.0 for d in days[3:]}
    few = days[3:]
    plain = fit_dlr(few, {d: flat[d] for d in few}, doses, target_sd=1.0, max_lag=0)
    up = fit_dlr(
        few, {d: flat[d] for d in few}, doses, target_sd=1.0, directions={"a": 1}, max_lag=0
    )
    assert effect_of(up, "a")["effect"] > effect_of(plain, "a")["effect"]
    # With many days of contrary data the prior is overwhelmed.
    many, outcome, many_doses = world(n=300, effect=-1.0, lag=0, seed=3)
    contrary = fit_dlr(many, outcome, many_doses, target_sd=1.0, directions={"a": 1})
    assert effect_of(contrary, "a")["effect"] < -0.7


def test_guard_drops_lags_as_documented():
    days, outcome, doses = world(n=90)
    fit = fit_dlr(days, outcome, doses, target_sd=1.0)
    # 2 items, 1 + 2*(L+1) parameters, 10 per parameter: 90 days carry lag 3 only if <= 9 params
    assert fit["lag"] == 3 or fit["lags_dropped"] == 3 - fit["lag"]
    short_days, short_outcome, short_doses = world(n=40)
    short = fit_dlr(short_days, short_outcome, short_doses, target_sd=1.0)
    assert short["lag"] < 3
    assert short["lags_dropped"] == 3 - short["lag"]
    assert all(c.count(":lag") == 0 or int(c[-1]) <= short["lag"] for c in short["columns"])


def test_too_little_data_is_reported():
    days, outcome, doses = world(n=10)
    fit = fit_dlr(days, outcome, doses, target_sd=1.0)
    assert fit["status"] == "too_little_data"
    assert fit["effects"] == []


def test_sparse_items_are_pooled():
    days, outcome, doses = world(n=120)
    doses["rare"] = {days[0]: 1.0, days[1]: 0.0}
    fit = fit_dlr(days, outcome, doses, target_sd=1.0)
    assert fit["pooled"] == ["rare"]
    assert "other_unknown_days" in fit["missing"]
    assert {e["item"] for e in fit["effects"]} == {"a", "b", "other"}
    assert any(c.startswith("known:other:lag") for c in fit["columns"])


def test_unknown_pooled_days_are_not_read_as_zero_dose():
    """Days with no pooled log sit 3 higher; ``other`` itself does nothing, so its effect stays near 0."""
    days, outcome, doses = world(n=120, lag=0, effect=0.0, noise=0.1)
    rare = {d: float(i % 2) for i, d in enumerate(days[10:16])}
    shifted = {d: (v if d in rare else v + 3.0) for d, v in outcome.items()}
    fit = fit_dlr(days, shifted, {**doses, "rare": rare}, target_sd=1.0, max_lag=0)
    assert fit["status"] == "ok"
    assert abs(effect_of(fit, "other")["effect"]) < 1.0


def test_unknown_dose_days_are_left_out_not_zeroed():
    days, outcome, doses = world(n=120)
    full = fit_dlr(days, outcome, doses, target_sd=1.0)
    holes = dict(doses["a"])
    for d in days[::5]:
        holes[d] = None
    thin = fit_dlr(days, outcome, {**doses, "a": holes}, target_sd=1.0)
    assert thin["n"] < full["n"]
    assert thin["dropped"] > 0
    assert thin["unknown_dose_days"]["a"] == len(days[::5])


def test_every_covariate_missing_still_gives_a_result():
    days, outcome, doses = world()
    nothing = {d: None for d in days}
    fit = fit_dlr(
        days,
        outcome,
        doses,
        target_sd=1.0,
        numeric={"phase": nothing, "away": nothing},
        categorical={"season": {d: None for d in days}},
    )
    assert fit["status"] == "ok"
    assert set(fit["missing"]) == {"phase", "away", "season"}
    assert effect_of(fit, "a")["interval80"][0] <= 1.0 <= effect_of(fit, "a")["interval80"][1]


def test_covariates_and_habit_terms_enter_the_columns():
    days, outcome, doses = world(n=200)
    rng = random.Random(7)
    phase = {d: float(rng.randint(-2, 2)) for d in days}
    season = {d: "hemanta" if i < 100 else "sisira" for i, d in enumerate(days)}
    habit = {"a": {d: 0.5 for d in days}}
    fit = fit_dlr(
        days,
        outcome,
        doses,
        target_sd=1.0,
        habit=habit,
        numeric={"phase": phase},
        categorical={"season": season},
    )
    assert "cov:phase" in fit["columns"]
    assert "cat:season=sisira" in fit["columns"]
    assert "habit:a" in fit["columns"]
    excluded = fit_dlr(
        days, outcome, doses, target_sd=1.0, numeric={"phase": phase}, exclude=["phase"]
    )
    assert excluded["missing"] == ["phase"]


def test_predict_uses_every_column():
    days, outcome, doses = world()
    fit = fit_dlr(days, outcome, doses, target_sd=1.0)
    values = {c: 1.0 for c in fit["columns"][1:]}
    mu, sigma = predict_dlr(fit, values)
    assert sigma >= 1.0
    assert isinstance(mu, float)
    values.pop(fit["columns"][1])
    with pytest.raises(ValueError):
        predict_dlr(fit, values)


@pytest.mark.parametrize("sd", [0, -1.0, float("inf")])
def test_bad_target_sd_is_refused(sd):
    days, outcome, doses = world()
    with pytest.raises(ValueError):
        fit_dlr(days, outcome, doses, target_sd=sd)


def test_max_lag_is_checked():
    days, outcome, doses = world()
    with pytest.raises(ValueError):
        fit_dlr(days, outcome, doses, target_sd=1.0, max_lag=4)


def test_item_directions_map_known_doshas():
    found = item_directions("kapha")
    assert found
    assert set(found.values()) <= {1, -1, None}


def test_method_shape_and_empty_store_gives_the_prior():
    assert isinstance(DLR, DistributedLag)
    assert DLR.name == "dlr"
    assert set(DLR.targets) == {f"signs.{d}.next_day" for d in ("vata", "pitta", "kapha")}
    tgt = target("signs.kapha.next_day")
    with closing(Store(":memory:")) as store:
        origin = datetime(2030, 3, 1, 4, tzinfo=UTC)
        got = DLR.forecast(store, origin, tgt)
    assert got.input_report.basis == "prior"
    assert got.distribution["type"] == "gaussian"
    assert got.method == "dlr"


def test_method_forecasts_from_logged_data():
    tgt = target("signs.kapha.next_day")
    rng = random.Random(5)
    day0 = datetime(2030, 1, 1, tzinfo=UTC)
    with closing(Store(":memory:")) as store:
        for i in range(60):
            at = day0 + timedelta(days=i)
            done = rng.random() < 0.5
            store.record(
                "measure_log",
                {"measure_id": "abhyanga", "status": "done" if done else "not_done"},
                at + timedelta(hours=9),
                "exact",
                "manual",
                "UTC",
            )
            store.record(
                "body_signs",
                {"heaviness": min(3, int(done) + rng.choice((0, 1)))},
                at + timedelta(days=0, hours=14),
                "exact",
                "manual",
                "UTC",
            )
        origin = day0 + timedelta(days=60, hours=6)
        got = DLR.forecast(store, origin, tgt)
    assert got.distribution["type"] == "gaussian"
    assert got.distribution["sigma"] > 0
    assert got.window_start < got.window_end


def test_span_row_weight_changes_the_fit(monkeypatch):
    """Day-scale DLR uses each span row's weight (ADR-008 §5)."""
    import guna_engine.exposures as exposures_module

    tgt = target("signs.kapha.next_day")
    rng = random.Random(7)
    day0 = datetime(2030, 1, 1, tzinfo=UTC)
    origin = day0 + timedelta(days=63, hours=6)
    with closing(Store(":memory:", clock=lambda: origin)) as store:
        for week in range(9):
            start = day0 + timedelta(days=7 * week)
            store.record(
                "measure_log",
                {
                    "measure_id": "abhyanga",
                    "status": "done",
                    "span": {"mode": "typical", "days_off": week % 7},
                },
                (start, start + timedelta(days=7)),
                "day_span",
                "manual",
                "UTC",
            )
            for i in range(7):
                at = start + timedelta(days=i, hours=14)
                store.record(
                    "body_signs",
                    {"heaviness": min(3, (7 - week % 7) // 3 + rng.choice((0, 1)))},
                    at,
                    "exact",
                    "manual",
                    "UTC",
                )
        got = {}
        for weight in (0.5, 1.0):
            monkeypatch.setattr(exposures_module, "SPAN_WEIGHT", weight)
            got[weight] = DLR.forecast(store, origin, tgt).distribution
    assert got[0.5] != got[1.0]
