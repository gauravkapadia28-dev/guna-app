"""Learned pair effects (#172, ADR-006 §4). Synthetic data only."""

from __future__ import annotations

import random
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine.analysis import claims
from guna_engine.analysis.pairs import PairUnit, fit_pair, pair_effects, record_pair_claims
from guna_engine.store import Store

T0 = datetime(2030, 3, 1, 8, tzinfo=UTC)


def units(n, interaction=0.0, seed=1, binary=True, phase=None):
    rng = random.Random(seed)
    found = []
    for i in range(n):
        a, b = float(rng.random() < 0.5), float(rng.random() < 0.5)
        if binary:
            p = 0.2 + interaction * a * b
            y = float(rng.random() < p)
        else:
            y = 1.0 + interaction * a * b + rng.gauss(0, 0.3)
        found.append(PairUnit(T0 + timedelta(days=i), y, a, b, a * b, phase))
    return found


@pytest.mark.parametrize("binary", [True, False])
def test_a_real_interaction_excludes_zero_after_enough_co_occurrences(binary):
    fit = fit_pair(units(600, interaction=0.7, binary=binary), binary)
    assert fit["status"] == "ok"
    assert fit["low80"] > 0
    assert fit["together"] > 100


def test_no_estimate_before_eight_co_occurrences():
    rows = [PairUnit(T0, 1.0, 1.0, 1.0, 1.0)] * 7
    rows += [PairUnit(T0, 0.0, 1.0, 0.0, 0.0), PairUnit(T0, 0.0, 0.0, 1.0, 0.0)] * 40
    fit = fit_pair(rows, binary=True)
    assert fit["status"] == "too_few_together"
    assert fit["estimate"] is None and fit["together"] == 7


@pytest.mark.parametrize("binary", [True, False])
def test_no_interaction_stays_near_zero(binary):
    fit = fit_pair(units(600, binary=binary, seed=4), binary)
    assert abs(fit["estimate"]) < (0.4 if binary else 0.1)
    assert fit["low80"] < 0.1 and fit["high80"] > -0.1


def test_unknown_outcomes_and_verdicts_are_skipped_and_counted():
    rows = units(100)
    rows += [PairUnit(T0, None, 1.0, 1.0, 1.0)] * 5 + [PairUnit(T0, 1.0, 1.0, 1.0, None)] * 3
    fit = fit_pair(rows, binary=True)
    assert (fit["unknown_outcome"], fit["unknown_inputs"], fit["n"]) == (5, 3, 100)


def test_the_guard_drops_covariates_then_the_whole_fit():
    assert fit_pair(units(39, seed=2), binary=True)["status"] != "ok"
    fit = fit_pair(units(45, seed=2, phase=1.0), binary=False)
    assert fit["missing"] == ["phase:guard"]
    assert fit_pair(units(60), binary=True)["missing"] == ["phase"]


def eat(store, day, items, effects):
    meal = store.record(
        "food",
        {"items": items, "portion": "usual"},
        T0 + timedelta(days=day),
        "exact",
        "manual",
        "UTC",
    )
    if effects:
        store.record(
            "food_after",
            {"meal": meal.entry_id, "effects": effects},
            T0 + timedelta(days=day, hours=2),
            "exact",
            "manual",
            "UTC",
        )


def fill(store, first, n=90, seed=5):
    """Milk and banana: heavy mostly when eaten together."""
    rng = random.Random(seed)
    for i in range(first, first + n):
        items = [["cow_milk", "banana"], ["cow_milk"], ["banana"]][i % 3]
        heavy = rng.random() < (0.9 if len(items) == 2 else 0.15)
        eat(store, i, items, ["heavy" if heavy else "light"])


def test_pair_effects_and_claims_end_to_end():
    now = [T0 + timedelta(days=100)]
    with_store = Store(":memory:", clock=lambda: now[0])
    try:
        fill(with_store, 0)
        eat(with_store, 95, ["cow_milk", "banana"], [])
        found = pair_effects(with_store, now[0])
        classical = [r for r in found["results"] if r["source"] == "classical"]
        assert any(r["status"] == "ok" for r in classical)
        assert found["input_report"].basis == "data"

        states = record_pair_claims(with_store, now[0])
        assert any(c.startswith("pair:taste_clash_") for c in states)
        assert states["pair:banana+cow_milk"] == "holding"
        assert states["pair:pair_banana_milk_curd_buttermilk"] == "holding"
        history = with_store.claim_history("pair:banana+cow_milk")
        assert history[0].spec["direction"] is None
        assert history[-1].evidence["prospective"]["n"] == 0
        assert history[-1].evidence["basis"] == "retrospective"
        assert claims.list_claims(with_store, "holding")
    finally:
        with_store.close()


def test_measure_pairs_need_logged_not_done_days():
    store = Store(":memory:")
    try:
        found = pair_effects(store, T0)
        assert [r for r in found["results"] if r["source"] == "measure"] == []
        assert found["input_report"].basis == "prior"
    finally:
        store.close()


def test_naive_now_is_refused():
    store = Store(":memory:")
    try:
        with pytest.raises(ValueError):
            pair_effects(store, datetime(2030, 1, 1))
        with pytest.raises(ValueError):
            record_pair_claims(store, datetime(2030, 1, 1))
    finally:
        store.close()


def test_measure_span_rows_are_dropped_and_reported():
    start = datetime(2030, 3, 1, tzinfo=UTC)  # span days start at local midnight
    store = Store(":memory:", clock=lambda: start + timedelta(days=30))
    try:
        store.record(
            "measure_log",
            {
                "measure_id": "abhyanga",
                "status": "done",
                "span": {"mode": "typical", "days_off": 2},
            },
            (start, start + timedelta(days=7)),
            "day_span",
            "manual",
            "UTC",
        )
        found = pair_effects(store, start + timedelta(days=30))
    finally:
        store.close()
    assert any(
        m.signal == "exposures" and m.reason == "span_no_time" and m.unknown_hours == 24.0 * 7
        for m in found["input_report"].missing
    )
    assert all(r["source"] != "measure" for r in found["results"])
