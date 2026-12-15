"""The agni portfolio method: climatology shifted by the agni reading. Synthetic data only."""

from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest

from guna_engine.analysis import ledger
from guna_engine.analysis.methods import AGNI, get_method, methods
from guna_engine.analysis.methods.baselines import CLIMATOLOGY
from guna_engine.analysis.targets import TARGETS
from guna_engine.store import Store

NOW = datetime(2020, 3, 20, 6, 0, tzinfo=UTC)
HEAVY = "meal_after.heavy.next_day"
BOWEL = "bowel.next_day"
TARGET = {t.id: t for t in TARGETS}


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:", clock=lambda: NOW + timedelta(days=1))) as s:
        yield s


def put(store: Store, kind: str, payload: dict[str, Any], days_ago: float) -> Any:
    at = NOW - timedelta(days=days_ago)
    return store.record(kind, payload, (at, at), "exact", "manual", "UTC")


def history(store: Store, days: int = 10, heavy_days: int = 6, **meal: Any) -> None:
    """One meal a day with a rating (heavy on the first ``heavy_days`` days) and a bowel entry."""
    for day in range(days):
        eaten = put(
            store, "food", {"items": ["rice"], "portion": "usual", **meal}, 1.5 + day
        ).entry_id
        effects = ["heavy"] if day < heavy_days else ["fine"]
        put(store, "food_after", {"meal": eaten, "effects": effects}, 1.4 + day)
        put(store, "bowel", {"bristol": 3 + day % 3}, 1.3 + day)


def manda(store: Store, **kw: Any) -> None:
    history(store, hunger_before=0, previous_digested="not_yet", **kw)


def vishama(store: Store) -> None:
    for day in range(10):
        hunger = 0 if day % 2 else 3
        eaten = put(
            store,
            "food",
            {"items": ["rice"], "portion": "usual", "hunger_before": hunger},
            1.5 + day,
        ).entry_id
        put(store, "food_after", {"meal": eaten, "effects": ["bloated"]}, 1.4 + day)
        put(store, "bowel", {"bristol": 3 + day % 3, "gas": True}, 1.3 + day)


def pair(store: Store, tgt: str) -> tuple[Any, Any]:
    target = TARGET[tgt]
    return CLIMATOLOGY.forecast(store, NOW, target), AGNI.forecast(store, NOW, target)


def test_registered_with_its_targets():
    assert get_method("agni") is AGNI
    assert AGNI in methods()
    assert AGNI.targets == (HEAVY, BOWEL)


def test_manda_shifts_heavy_mu_and_keeps_sigma(store):
    manda(store)
    base, got = pair(store, HEAVY)
    assert got.method == "agni" and got.input_report.basis == "data"
    assert got.distribution["mu"] == pytest.approx(base.distribution["mu"] + 0.15)
    assert got.distribution["sigma"] == base.distribution["sigma"]
    assert (got.window_start, got.window_end, got.origin) == (
        base.window_start,
        base.window_end,
        base.origin,
    )


def test_mu_is_clipped_to_the_target_range(store):
    manda(store, heavy_days=10)  # climatology's mean is 1.0, the top of the range
    base, got = pair(store, HEAVY)
    assert base.distribution["mu"] == pytest.approx(1.0)
    assert got.distribution["mu"] == 1.0


def test_vishama_scales_bowel_sigma(store):
    vishama(store)
    base, got = pair(store, BOWEL)
    assert got.input_report.basis == "data"
    assert got.distribution["sigma"] == pytest.approx(base.distribution["sigma"] * 1.3)
    assert got.distribution["mu"] == pytest.approx(base.distribution["mu"] - 0.3)


def test_unknown_reading_is_climatology_with_prior_basis(store):
    for day in range(10):  # a bowel history gives two signs, short of the three a reading needs
        put(store, "bowel", {"bristol": 3 + day % 3}, 1.3 + day)
    base, got = pair(store, BOWEL)
    assert base.input_report.basis == "data"
    assert got.method == "agni"
    assert got.distribution == base.distribution
    assert got.input_report.basis == "prior"


def test_climatology_prior_is_returned_as_is(store):
    base, got = pair(store, BOWEL)
    assert base.input_report.basis == "prior"
    assert got.method == "agni"
    assert got.distribution == base.distribution
    assert got.input_report == base.input_report


def test_input_report_merges_climatology_and_reading(store):
    manda(store)
    base, got = pair(store, HEAVY)
    signals = {u.signal for u in got.input_report.used}
    assert {u.signal for u in base.input_report.used} <= signals
    assert "food" in signals
    assert got.input_report.confidence <= base.input_report.confidence


def test_other_targets_are_refused(store):
    other = next(t for t in TARGETS if t.id not in AGNI.targets)
    with pytest.raises(ValueError):
        AGNI.forecast(store, NOW, other)


def test_the_ledger_stores_and_scores_it_without_change(store):
    manda(store)
    made = ledger.backtest(store, "agni", NOW, NOW + timedelta(days=0))
    assert made
    ledger.score_forecasts(store, store.forecasts(method="agni", mode="backtest"))
    stored = store.forecasts(method="agni", mode="backtest")
    assert {f.target for f in stored} == {HEAVY, BOWEL}
    assert "agni" in {m.name for m in methods()}
