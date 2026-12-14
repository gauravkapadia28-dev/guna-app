"""Exposure curves and expected effects. Synthetic medicines only."""

import json
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta, timezone
from typing import Any

import pytest

from guna_engine.medicine import Exposure, exposure, medicine_state
from guna_engine.store import Store

T0 = datetime(2020, 1, 10, 8, tzinfo=UTC)
MINUTE = timedelta(minutes=1)
CURVE = {"onset_min": 60, "peak_min": 180, "duration_min": 480}


class Clock:
    now = datetime(2020, 1, 1, tzinfo=UTC)

    def __call__(self) -> datetime:
        return self.now


@pytest.fixture
def clock() -> Clock:
    return Clock()


@pytest.fixture
def store(clock: Clock) -> Iterator[Store]:
    with closing(Store(":memory:", clock=clock)) as s:
        yield s


def medicine(store: Store, medicine_id: str = "med-a", **changes: Any) -> None:
    data = {
        "id": medicine_id,
        "name": "Synthetic",
        "classes": ["other"],
        "doses": [{"amount": 10, "unit": "mg"}],
        "curve": dict(CURVE),
        **changes,
    }
    store.put_profile_item("medicines", medicine_id, data)


def dose(
    store: Store,
    at: datetime = T0,
    medicine_id: str = "med-a",
    source: str = "manual",
    **payload: Any,
) -> None:
    data = {"medicine_id": medicine_id, **payload}
    store.record("medicine_dose", data, at, "exact", source, "UTC")


@pytest.mark.parametrize(
    ("minutes", "level", "status"),
    [
        (30, 0.0, "zero"),
        (60, 0.0, "zero"),
        (120, 0.5, "known"),
        (180, 1.0, "known"),
        (330, 0.5, "known"),
        (480, 0.0, "zero"),
        (481, None, "not_logged"),
    ],
)
def test_curve(store: Store, minutes: int, level: float | None, status: str) -> None:
    medicine(store)
    dose(store)
    assert exposure(store, "med-a", T0 + minutes * MINUTE) == Exposure("med-a", level, status)


def test_a_dose_logged_later_than_the_moment_is_not_seen(store: Store) -> None:
    medicine(store)
    dose(store)
    assert exposure(store, "med-a", T0 - MINUTE).status == "not_logged"


def test_onset_at_peak_is_a_step(store: Store) -> None:
    medicine(store, curve={"onset_min": 60, "peak_min": 60, "duration_min": 120})
    dose(store)
    assert exposure(store, "med-a", T0 + 60 * MINUTE).level == 1.0
    assert exposure(store, "med-a", T0 + 90 * MINUTE).level == 0.5


def test_doses_add(store: Store) -> None:
    medicine(store)
    dose(store)
    dose(store, T0 + 60 * MINUTE)
    assert exposure(store, "med-a", T0 + 180 * MINUTE).level == 1.5


@pytest.mark.parametrize(
    ("payload", "level"),
    [
        ({"amount": 5, "unit": "mg"}, 0.5),
        ({"amount": 20, "unit": "mg"}, 2.0),
        ({"amount": 0, "unit": "mg"}, 0.0),
        ({"amount": 5, "unit": "ml"}, 1.0),
        ({"amount": 5}, 1.0),
        ({"unit": "mg"}, 1.0),
    ],
)
def test_relative_amount(store: Store, payload: dict[str, Any], level: float) -> None:
    medicine(store)
    dose(store, **payload)
    assert exposure(store, "med-a", T0 + 180 * MINUTE).level == level


def test_a_skipped_dose_is_a_logged_zero(store: Store) -> None:
    medicine(store)
    dose(store, taken=False)
    assert exposure(store, "med-a", T0 + 180 * MINUTE) == Exposure("med-a", 0.0, "zero")


def test_a_skipped_dose_keeps_its_reason_out_of_the_level(store: Store) -> None:
    medicine(store)
    dose(store, taken=False, skip_reason="forgot")
    assert exposure(store, "med-a", T0 + 180 * MINUTE).status == "zero"


def test_a_taken_dose_is_unaffected_by_the_new_fields(store: Store) -> None:
    medicine(store)
    dose(store, taken=True)
    assert exposure(store, "med-a", T0 + 180 * MINUTE).level == 1.0


def test_an_amount_of_zero_is_a_logged_zero(store: Store) -> None:
    medicine(store)
    dose(store, amount=0, unit="mg")
    assert exposure(store, "med-a", T0 + 180 * MINUTE) == Exposure("med-a", 0.0, "zero")


def test_profile_without_doses_counts_one(store: Store) -> None:
    medicine(store, doses=[])
    dose(store, amount=5, unit="mg")
    assert exposure(store, "med-a", T0 + 180 * MINUTE).level == 1.0


def test_dose_time_is_the_midpoint(store: Store) -> None:
    medicine(store)
    span = (T0 - 60 * MINUTE, T0 + 60 * MINUTE)
    store.record("medicine_dose", {"medicine_id": "med-a"}, span, "part_of_day", "manual", "UTC")
    assert exposure(store, "med-a", T0 + 180 * MINUTE).level == 1.0


@pytest.mark.parametrize(
    "curve",
    [
        None,
        {"onset_min": 60, "peak_min": 30, "duration_min": 120},
        {"onset_min": 0, "peak_min": 120, "duration_min": 120},
    ],
)
def test_no_valid_curve(store: Store, curve: dict[str, int] | None) -> None:
    medicine(store, curve=curve)
    dose(store)
    assert exposure(store, "med-a", T0) == Exposure("med-a", None, "no_curve")


def test_unknown_medicine(store: Store) -> None:
    dose(store, medicine_id="med-z")
    assert exposure(store, "med-z", T0) == Exposure("med-z", None, "unknown_medicine")


def test_another_medicines_dose_does_not_count(store: Store) -> None:
    medicine(store)
    medicine(store, "med-b")
    dose(store, medicine_id="med-b")
    assert exposure(store, "med-a", T0 + 180 * MINUTE).status == "not_logged"


def test_a_draft_dose_is_ignored(store: Store) -> None:
    medicine(store)
    dose(store, source="draft")
    assert store.drafts()
    state = medicine_state(store, T0 + 180 * MINUTE)
    assert state.exposures == [Exposure("med-a", None, "not_logged")]
    assert state.input_report.basis == "prior"


def test_naive_moment_is_refused(store: Store) -> None:
    naive = T0.replace(tzinfo=None)
    with pytest.raises(ValueError):
        exposure(store, "med-a", naive)
    with pytest.raises(ValueError):
        medicine_state(store, naive)


def test_only_medicines_in_use_on_the_date_are_listed_by_id(store: Store) -> None:
    medicine(store, "med-d")
    medicine(store, "med-a", started="2020-01-10", ended="2020-01-10")
    medicine(store, "med-b", started="2020-01-11")
    medicine(store, "med-c", ended="2020-01-09")
    assert [e.medicine_id for e in medicine_state(store, T0).exposures] == ["med-a", "med-d"]
    # 20:00 UTC is already the next day at +05:00.
    later = datetime(2020, 1, 10, 20, tzinfo=UTC).astimezone(timezone(timedelta(hours=5)))
    assert [e.medicine_id for e in medicine_state(store, later).exposures] == ["med-b", "med-d"]


def test_expected_effects_are_weighted_by_size(store: Store) -> None:
    effects = [
        {"signal": "sleepiness", "direction": "up", "size": "small"},
        {"signal": "appetite", "direction": "up", "size": "medium"},
        {"signal": "heart_rate", "direction": "down", "size": "large"},
        {"signal": "thirst", "direction": "up"},
    ]
    medicine(store, effects=effects)
    medicine(store, "med-b", effects=effects)  # nothing logged: no effects expected
    dose(store)
    state = medicine_state(store, T0 + 120 * MINUTE)
    assert [e["weight"] for e in state.expected_effects] == [0.25, 0.5, 0.75, 0.5]
    assert state.expected_effects[3] == {
        "medicine_id": "med-a",
        "signal": "thirst",
        "direction": "up",
        "size": None,
        "weight": 0.5,
    }
    assert state.input_report.confidence == 0.5
    assert state.input_report.basis == "data"
    assert [u.signal for u in state.input_report.used] == ["medicine_dose"]
    json.dumps(state.to_json())


def test_a_worn_off_dose_expects_nothing(store: Store) -> None:
    medicine(store, effects=[{"signal": "sleepiness", "direction": "up"}])
    dose(store)
    state = medicine_state(store, T0 + 30 * MINUTE)
    assert state.exposures == [Exposure("med-a", 0.0, "zero")]
    assert state.expected_effects == []
    assert state.input_report.confidence == 1.0


def test_as_of_view_sees_the_old_curve(store: Store, clock: Clock) -> None:
    medicine(store)
    dose(store)
    clock.now = datetime(2020, 2, 1, tzinfo=UTC)
    medicine(store, curve={"onset_min": 0, "peak_min": 60, "duration_min": 300})
    at = T0 + 180 * MINUTE
    assert exposure(store.as_of(datetime(2020, 1, 20, tzinfo=UTC)), "med-a", at).level == 1.0
    assert exposure(store, "med-a", at).level == 0.5


def test_empty_store(store: Store) -> None:
    state = medicine_state(store, T0)
    assert state.exposures == []
    assert state.expected_effects == []
    assert state.input_report.basis == "prior"
    assert state.input_report.confidence == 1.0
