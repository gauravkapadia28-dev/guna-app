"""The kshaya portfolio method: climatology shifted down for a low doṣa. Synthetic data only."""

from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest

from guna_engine.analysis import ledger
from guna_engine.analysis.methods import KSHAYA, get_method, methods
from guna_engine.analysis.methods.baselines import CLIMATOLOGY
from guna_engine.analysis.methods.kshaya import low_shift
from guna_engine.analysis.targets import TARGETS
from guna_engine.pack import import_pack
from guna_engine.store import Store

NOW = datetime(2030, 3, 20, 6, 0, tzinfo=UTC)
KAPHA, VATA = "signs.kapha.next_day", "signs.vata.next_day"
TARGET = {t.id: t for t in TARGETS}


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:", clock=lambda: NOW + timedelta(days=1))) as s:
        yield s


def put(store: Store, kind: str, payload: dict[str, Any], days_ago: float) -> None:
    at = NOW - timedelta(days=days_ago)
    store.record(kind, payload, (at, at), "exact", "manual", "UTC")


def history(store: Store, days: int = 10) -> None:
    """Ten days of body signs that feed the kapha and vāta sign targets."""
    for day in range(1, days + 1):
        put(store, "body_signs", {"heaviness": 1 + day % 2, "bloating": day % 3}, day + 0.5)


def baseline(store: Store, *doshas: str) -> None:
    import_pack(
        store,
        {
            "pack_version": 1,
            "created": "2030-03-01",
            "baseline": {"low_doshas": {"doshas": list(doshas)}},
        },
    )


def pair(store: Store, tgt: str) -> tuple[Any, Any]:
    return CLIMATOLOGY.forecast(store, NOW, TARGET[tgt]), KSHAYA.forecast(store, NOW, TARGET[tgt])


def test_registered_with_its_targets():
    assert get_method("kshaya") is KSHAYA and KSHAYA in methods()
    assert KSHAYA.targets == ("signs.vata.next_day", "signs.pitta.next_day", KAPHA)
    assert low_shift() == -0.3


def test_kapha_low_shifts_kapha_mu_down(store):
    history(store)
    baseline(store, "kapha")
    base, got = pair(store, KAPHA)
    assert base.input_report.basis == "data"
    assert got.method == "kshaya" and got.input_report.basis == "data"
    assert got.distribution["mu"] == pytest.approx(base.distribution["mu"] - 0.3)
    assert got.distribution["sigma"] == base.distribution["sigma"]
    assert "pack.baseline" in {u.signal for u in got.input_report.used}


def test_a_doshas_not_read_low_is_climatology_with_prior_basis(store):
    history(store)
    baseline(store, "kapha")
    base, got = pair(store, VATA)
    assert got.distribution == base.distribution
    assert got.input_report.basis == "prior"


def test_not_low_kapha_is_climatology_with_prior_basis(store):
    history(store)
    put(store, "body_signs", {"dryness": 0}, 0.3)
    put(store, "low_signs", {"weakness": 0}, 0.2)
    put(store, "mind", {"irritation": 0}, 0.1)
    base, got = pair(store, KAPHA)
    assert got.distribution == base.distribution and got.input_report.basis == "prior"


def test_mu_is_clipped_to_the_range(store):
    for day in range(1, 11):
        put(store, "body_signs", {"heaviness": 0}, day + 0.5)
    baseline(store, "kapha")
    base, got = pair(store, KAPHA)
    assert base.distribution["mu"] == pytest.approx(0.0)
    assert got.distribution["mu"] == 0.0


def test_climatology_prior_is_returned_as_is(store):
    baseline(store, "kapha")
    base, got = pair(store, KAPHA)
    assert base.input_report.basis == "prior"
    assert got.method == "kshaya" and got.input_report == base.input_report


def test_other_targets_are_refused(store):
    with pytest.raises(ValueError):
        KSHAYA.forecast(store, NOW, TARGET["energy.next_day"])


def test_the_runner_stores_and_scores_it(store):
    history(store)
    baseline(store, "kapha")
    assert ledger.backtest(store, "kshaya", NOW, NOW)
    ledger.score_forecasts(store, store.forecasts(method="kshaya", mode="backtest"))
    assert {f.target for f in store.forecasts(method="kshaya", mode="backtest")} == set(
        KSHAYA.targets
    )
