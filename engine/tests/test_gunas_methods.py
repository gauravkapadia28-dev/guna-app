"""The gunas and high_pitta portfolio methods: climatology shifted by readings. Synthetic only."""

from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest

from guna_engine.analysis import ledger
from guna_engine.analysis.methods import GUNAS, HIGH_PITTA, get_method, methods
from guna_engine.analysis.methods.baselines import CLIMATOLOGY
from guna_engine.analysis.methods.gunas import forecast_shift, guna_shift
from guna_engine.analysis.targets import TARGETS
from guna_engine.gunas import guna_reading
from guna_engine.store import Store

NOW = datetime(2020, 3, 20, 6, 0, tzinfo=UTC)
ENERGY, MOOD = "energy.next_day", "mood.next_day"
VATA, PITTA = "signs.vata.next_day", "signs.pitta.next_day"
TARGET = {t.id: t for t in TARGETS}


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:", clock=lambda: NOW + timedelta(days=1))) as s:
        yield s


def put(store: Store, kind: str, payload: dict[str, Any], hours_ago: float) -> Any:
    at = NOW - timedelta(hours=hours_ago)
    return store.record(kind, payload, (at, at), "exact", "manual", "UTC")


def history(store: Store, days: int = 8) -> None:
    """Daily mood and body signs over past days, enough for climatology."""
    for day in range(1, days + 1):
        put(store, "mood_moment", {"mood": day % 3 - 1, "energy": day % 2}, 24.0 * day + 30)
        put(store, "body_signs", {"bloating": day % 3, "thermal": day % 3}, 24.0 * day + 31)


def phases(store: Store, *ratings: int) -> None:
    """Phase ratings on consecutive days, oldest first, the last one today."""
    for days_ago, phase in enumerate(reversed(ratings)):
        put(store, "phase_rating", {"phase": phase}, 24.0 * days_ago + 1)


def pair(store: Store, method: Any, tgt: str) -> tuple[Any, Any]:
    return CLIMATOLOGY.forecast(store, NOW, TARGET[tgt]), method.forecast(store, NOW, TARGET[tgt])


def test_both_registered_with_their_targets():
    assert get_method("gunas") is GUNAS and get_method("high_pitta") is HIGH_PITTA
    assert {GUNAS, HIGH_PITTA} <= set(methods())
    assert GUNAS.targets == (MOOD, ENERGY, VATA, PITTA)
    assert HIGH_PITTA.targets == (VATA, PITTA)


def test_rajas_shifts_energy_by_plus_point_three(store):
    history(store)
    put(store, "mind", {"racing": 3, "racing_object": "about_something", "wanting": 2}, 1)
    assert guna_reading(store, NOW).label == "rajas"
    base, got = pair(store, GUNAS, ENERGY)
    assert got.method == "gunas" and got.input_report.basis == "data"
    assert got.distribution["mu"] == pytest.approx(base.distribution["mu"] + 0.3)
    assert got.distribution["sigma"] == base.distribution["sigma"]
    base, got = pair(store, GUNAS, MOOD)
    assert got.distribution == base.distribution and got.input_report.basis == "data"


def test_tamas_shifts_energy_down(store):
    history(store)
    put(store, "mind", {"inertia": 3}, 1)
    put(store, "low_signs", {"fog": 2}, 1)
    assert guna_reading(store, NOW).label == "tamas"
    base, got = pair(store, GUNAS, ENERGY)
    assert got.distribution["mu"] == pytest.approx(base.distribution["mu"] - 0.3)


def test_channel_scores_shift_the_sign_targets(store):
    history(store)
    put(store, "mind", {"inertia": 0, "wanting": 0}, 1)
    put(store, "body_signs", {"dryness": 3, "thirst": 0}, 1)
    reading = guna_reading(store, NOW)
    vata, pitta = reading.channels["vata"], reading.channels["pitta"]
    assert vata is not None and pitta is not None
    for tgt, score in ((VATA, vata), (PITTA, pitta)):
        base, got = pair(store, GUNAS, tgt)
        expected = min(max(base.distribution["mu"] + 0.5 * (score - 0.33), 0), 3)
        assert got.distribution["mu"] == pytest.approx(expected)


def test_unknown_channel_gives_no_shift():
    assert guna_shift(VATA, "rajas", {"vata": None, "pitta": None}) == 0.0
    assert guna_shift(ENERGY, "mixed", {}) == 0.0
    assert forecast_shift()["mapping"] == "ours"


def test_unknown_reading_is_climatology_with_prior_basis(store):
    history(store)
    base, got = pair(store, GUNAS, ENERGY)
    assert base.input_report.basis == "data"
    assert got.method == "gunas"
    assert got.distribution == base.distribution
    assert got.input_report.basis == "prior"


def test_climatology_prior_is_returned_as_is(store):
    base, got = pair(store, GUNAS, ENERGY)
    assert base.input_report.basis == "prior"
    assert got.distribution == base.distribution and got.input_report == base.input_report
    base, got = pair(store, HIGH_PITTA, PITTA)
    assert got.method == "high_pitta" and got.input_report == base.input_report


def test_high_band_shifts_pitta_and_leaves_vata(store):
    history(store)
    phases(store, 3, 3)
    base, got = pair(store, HIGH_PITTA, PITTA)
    assert got.input_report.basis == "data"
    assert got.distribution["mu"] == pytest.approx(base.distribution["mu"] + 0.3)
    base, got = pair(store, HIGH_PITTA, VATA)
    assert got.distribution == base.distribution and got.input_report.basis == "data"
    assert "phase_rating" in {u.signal for u in got.input_report.used}


def test_steady_band_is_climatology_with_prior_basis(store):
    history(store)
    phases(store, 0, 0)
    base, got = pair(store, HIGH_PITTA, PITTA)
    assert got.distribution == base.distribution
    assert got.input_report.basis == "prior"


def test_input_report_merges_climatology_and_reading(store):
    history(store)
    put(store, "mind", {"racing": 3, "racing_object": "about_something", "wanting": 2}, 1)
    base, got = pair(store, GUNAS, ENERGY)
    signals = {u.signal for u in got.input_report.used}
    assert {u.signal for u in base.input_report.used} | {"mind"} <= signals
    assert got.input_report.confidence <= base.input_report.confidence


def test_other_targets_are_refused(store):
    with pytest.raises(ValueError):
        GUNAS.forecast(store, NOW, TARGET["bowel.next_day"])
    with pytest.raises(ValueError):
        HIGH_PITTA.forecast(store, NOW, TARGET[ENERGY])


def test_the_runner_stores_and_scores_both(store):
    history(store)
    phases(store, 3, 3)
    put(store, "mind", {"racing": 3, "racing_object": "about_something", "wanting": 2}, 1)
    for name, targets in (("gunas", GUNAS.targets), ("high_pitta", HIGH_PITTA.targets)):
        assert ledger.backtest(store, name, NOW, NOW)
        ledger.score_forecasts(store, store.forecasts(method=name, mode="backtest"))
        assert {f.target for f in store.forecasts(method=name, mode="backtest")} == set(targets)
