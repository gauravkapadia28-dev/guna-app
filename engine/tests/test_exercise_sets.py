"""Optional workout sets on ``exercise`` entries. All movements and numbers are synthetic."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from typing import Any

import pytest

from guna_engine.kinds import PayloadError, set_fields, validate
from guna_engine.quality_ledger import quality_reading
from guna_engine.store import SpanError, Store

START = datetime(2026, 3, 2, 9, 0, tzinfo=UTC)
BASE: dict[str, Any] = {"type": "strength", "intensity": "moderate"}
SETS: list[dict[str, Any]] = [
    {"exercise": "Example lift", "reps": 8, "load": 40, "load_unit": "kg", "rest_seconds": 90},
    {"reps": 0, "load": 42.5, "load_unit": "lb"},
    {"seconds": 30},
    {"exercise": "Example hold"},
]


def test_exercise_has_one_set_field() -> None:
    assert set_fields("exercise") == ["sets"]
    assert set_fields("sleep") == [] == set_fields("nothing")


def test_sparse_sets_are_valid_and_optional() -> None:
    validate("exercise", BASE)
    validate("exercise", {**BASE, "sets": SETS})
    validate("exercise", {**BASE, "sets": [{"reps": 1}] * 100})


@pytest.mark.parametrize(
    "sets",
    [
        [],
        {},
        "8 reps",
        [{"reps": 1}] * 101,
        [{}],
        [8],
        [{"rest_seconds": 60}],
        [{"reps": 1, "weight": 2}],
        [{"exercise": "  "}],
        [{"exercise": "x" * 81}],
        [{"exercise": 3}],
        [{"reps": -1}],
        [{"reps": 1001}],
        [{"reps": 1.5}],
        [{"reps": True}],
        [{"reps": "8"}],
        [{"load": 5}],
        [{"load_unit": "kg"}],
        [{"reps": 1, "load_unit": "kg"}],
        [{"load": 5, "load_unit": "stone"}],
        [{"load": float("nan"), "load_unit": "kg"}],
        [{"load": float("inf"), "load_unit": "kg"}],
        [{"load": False, "load_unit": "kg"}],
        [{"load": 1000.5, "load_unit": "kg"}],
        [{"seconds": 0}],
        [{"seconds": 7201}],
        [{"reps": 1, "rest_seconds": -1}],
        [{"reps": 1, "rest_seconds": 7201}],
    ],
)
def test_bad_sets_are_refused(sets: Any) -> None:
    with pytest.raises(PayloadError) as err:
        validate("exercise", {**BASE, "sets": sets})
    assert err.value.field == "sets"


def test_record_edit_and_history_round_trip() -> None:
    with Store(":memory:") as store:
        first = store.record("exercise", {**BASE, "sets": SETS}, START, "exact", "manual", "UTC")
        changed = store.edit(first.entry_id, {"payload": {**BASE, "sets": SETS[1:2]}})
        cleared = store.edit(first.entry_id, {"payload": dict(BASE)})
        history = store.history(first.entry_id)
    assert history[0].payload["sets"] == SETS
    assert history[0].payload["sets"][1]["reps"] == 0
    assert history[1].payload == changed.payload
    assert "sets" not in cleared.payload


def test_a_day_span_takes_no_sets() -> None:
    payload = {**BASE, "span": {"mode": "typical"}}
    end = START.replace(hour=0) + timedelta(days=3)
    days = (START.replace(hour=0), end)
    with Store(":memory:") as store:
        store.record("exercise", payload, days, "day_span", "manual", "UTC")
        with pytest.raises(SpanError) as err:
            store.record("exercise", {**payload, "sets": SETS}, days, "day_span", "manual", "UTC")
    assert err.value.field == "sets"


def test_sets_change_nothing_in_the_quality_reading() -> None:
    readings = []
    for payload in (BASE, {**BASE, "sets": SETS}):
        with Store(":memory:") as store:
            store.record("exercise", payload, START, "exact", "manual", "UTC")
            readings.append(quality_reading(store, START + timedelta(hours=2)))
    with_sets, without = readings[1], readings[0]
    assert with_sets.loads == without.loads
    assert with_sets.ledger == without.ledger
