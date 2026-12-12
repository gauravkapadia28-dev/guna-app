"""Every registered function returns a result and an honest input report (ADR-003)."""

from __future__ import annotations

import random
from collections.abc import Iterator
from contextlib import closing
from dataclasses import dataclass
from datetime import datetime, timedelta
from functools import cache

import pytest
from missing_data import INPUTS, TOLERANT, Tolerant, tolerates_missing
from synthetic_week import DAYS, START, Removed, drop, make_week, week_rows

from guna_engine.coverage import InputReport, coverage, entry_count
from guna_engine.kinds import PASSIVE_KINDS
from guna_engine.state_now import state_now
from guna_engine.store import Store, StoreView
from guna_engine.two_lows import classify_low

SEEDS = range(30)
# A day each side, so a night that starts or ends outside the week is still read.
FROM, TO = START - timedelta(days=1), START + timedelta(days=DAYS + 1)


@dataclass(frozen=True)
class Regularity:
    mean_start_hour: float | None
    input_report: InputReport


def sleep_regularity(view: StoreView, start: datetime, end: datetime) -> Regularity:
    """Reference function: mean sleep start hour (UTC) over the nights that are known."""
    nights = view.current("sleep", start, end)
    # Counted from noon, so that nights either side of midnight average correctly.
    offsets = [(n.occurred_start.hour + n.occurred_start.minute / 60 - 12) % 24 for n in nights]
    mean = (sum(offsets) / len(offsets) + 12) % 24 if offsets else None
    intervals = coverage(view, "sleep", start, end, [])
    report = InputReport.build(
        {"sleep": intervals},
        {"sleep": sorted({n.source for n in nights})},
        confidence=min(len(nights) / DAYS, 1.0),
        entries={"sleep": entry_count(view, "sleep", start, end)},
    )
    return Regularity(mean, report)


if not TOLERANT:
    tolerates_missing("sleep")(sleep_regularity)


@pytest.fixture(params=TOLERANT, ids=lambda f: f.__name__)
def function(request) -> Tolerant:
    return request.param


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:")) as s:
        yield s


def report_of(function: Tolerant, view: StoreView) -> InputReport:
    report = function(view, FROM, TO).input_report
    assert isinstance(report, InputReport)
    return report


# Weeks are built once and shared: registered functions only get to read them, and each
# further function then costs little.
@cache
def week(seed: int, *, manual: bool = True, passive: bool = True) -> Store:
    store = Store(":memory:")
    make_week(store, seed, manual=manual, passive=passive)
    return store


@cache
def gaps(seed: int) -> tuple[Store, Removed]:
    rng = random.Random(f"{seed}:size")
    return drop(":memory:", seed, signals=rng.randint(1, 4), ranges=rng.randint(1, 5))


@pytest.mark.parametrize("seed", SEEDS)
def test_full_week(function, seed):
    assert report_of(function, week(seed)).basis == "data"


@pytest.mark.parametrize("seed", SEEDS)
def test_dropped_signals_are_reported_missing(function, seed):
    store, removed = gaps(seed)
    report = report_of(function, store)
    missing = {m.signal for m in report.missing}
    complete = {u.signal for u in report.used if u.coverage == 1.0}
    dropped = removed.signals & INPUTS[function]
    assert dropped <= missing
    assert not dropped & complete


@pytest.mark.parametrize("passive", [False, True], ids=["manual-only", "passive-only"])
@pytest.mark.parametrize("seed", SEEDS)
def test_one_sided_week(function, seed, passive):
    report_of(function, week(seed, manual=not passive, passive=passive))


def test_empty_store_rests_on_the_prior(function, store):
    assert report_of(function, store).basis == "prior"


# Inputs ``state_now`` reads only when the band is low, through ``classify_low``.
TWO_LOWS_INPUTS = frozenset({"low_signs", "body_signs", "sleep"})


@pytest.mark.parametrize("seed", SEEDS)
def test_a_low_state_reading_reports_the_two_lows_inputs(seed):
    """In the low band ``state_now`` merges the two-lows report in (ADR-003 §4).

    The gappy week of ``seed`` gets one more synthetic rating, low and late on its last day,
    so the reading at the week's end falls in the low band and consults ``classify_low``.
    """
    rng = random.Random(f"{seed}:size")
    store, removed = drop(":memory:", seed, signals=rng.randint(1, 4), ranges=rng.randint(1, 5))
    end = START + timedelta(days=DAYS)
    late = end - timedelta(minutes=30)
    with closing(store):
        store.record("phase_rating", {"phase": -3}, (late, late), "exact", "manual", "UTC")
        reading = state_now(store, end)
        assert reading.band == "low"
        assert reading.low_kind == classify_low(store, end).label
    report = reading.input_report
    missing = {m.signal for m in report.missing}
    complete = {u.signal for u in report.used if u.coverage == 1.0}
    dropped = removed.signals & TWO_LOWS_INPUTS
    assert dropped <= missing
    assert not dropped & complete


# -- the harness itself -----------------------------------------------------------


def test_every_declared_input_gets_dropped_by_some_seed():
    dropped = set().union(*(gaps(seed)[1].signals for seed in SEEDS))
    generated = {r.kind for r in week_rows(0, manual=True, passive=True, start=START)}
    assert set().union(*INPUTS.values()) & generated <= dropped


def test_a_dropped_week_holds_nothing_that_was_removed():
    store, removed = drop(":memory:", 1, signals=2, ranges=3)
    with closing(store):
        entries = store.current()
    assert entries
    assert len(removed.signals) == 2 and len(removed.ranges) == 3
    for e in entries:
        assert e.kind not in removed.signals
        assert not any(a <= e.occurred_start < b for a, b in removed.ranges)


def test_the_same_seed_gives_the_same_week_and_groups_are_independent():
    both = week_rows(3, manual=True, passive=True, start=START)
    assert both == week_rows(3, manual=True, passive=True, start=START)
    manual = week_rows(3, manual=True, passive=False, start=START)
    passive = week_rows(3, manual=False, passive=True, start=START)
    assert manual == [r for r in both if not r.passive]
    assert passive == [r for r in both if r.passive]
    assert {r.kind for r in passive} <= PASSIVE_KINDS


def test_registering_needs_a_named_input():
    with pytest.raises(ValueError):
        tolerates_missing()
