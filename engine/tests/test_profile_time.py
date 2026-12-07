"""Profile changes in ``as_of`` views and recomputation. Synthetic data only."""

import copy
import json
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

import pytest

from guna_engine.pack import import_pack
from guna_engine.store import Store

EXAMPLE_PATH = Path(__file__).resolve().parents[2] / "data" / "examples"
EXAMPLE = json.loads((EXAMPLE_PATH / "personal_pack.example.json").read_text(encoding="utf-8"))


def day(n: int) -> datetime:
    return datetime(2020, 1, 1, tzinfo=UTC) + timedelta(days=n)


class Clock:
    now = day(0)

    def __call__(self) -> datetime:
        return self.now


@pytest.fixture
def clock() -> Clock:
    return Clock()


@pytest.fixture
def store(clock: Clock) -> Store:
    return Store(":memory:", clock=clock)


def example() -> dict[str, Any]:
    return copy.deepcopy(EXAMPLE)


def reimport(store: Store, clock: Clock, data: dict[str, Any]) -> datetime:
    """Import ``data`` later on; returns a moment between the last write and this one."""
    clock.now = day(20)
    import_pack(store, data)
    return day(10)


def test_as_of_shows_the_profile_as_it_stood(store: Store, clock: Clock) -> None:
    import_pack(store, example())
    changed = example()
    changed["medicines"][0]["doses"][0]["amount"] = 20
    between = reimport(store, clock, changed)

    def dose(items: list[dict[str, Any]]) -> int:
        return items[0]["doses"][0]["amount"]

    assert dose(store.as_of(between).profile_items("medicines")) == 10
    assert dose(store.as_of(day(21)).profile_items("medicines")) == 20
    assert dose(store.profile_items("medicines")) == 20
    assert len(store.as_of(between).profile_history("medicines", "med-a")) == 1
    assert len(store.profile_history("medicines", "med-a")) == 2
    assert store.as_of(day(-1)).profile_items("medicines") == []
    assert store.as_of(day(-1)).profile_history("medicines", "med-a") == []


@pytest.mark.parametrize(
    ("before", "after", "expected"),
    [
        # Start days are local dates; the bound is 14 hours before their UTC midnight.
        ("2019-06-01", "2019-06-01", datetime(2019, 5, 31, 10, tzinfo=UTC)),
        ("2019-06-01", "2019-08-01", datetime(2019, 5, 31, 10, tzinfo=UTC)),
        ("2019-08-01", "2019-06-01", datetime(2019, 5, 31, 10, tzinfo=UTC)),
        # A version without a start may have applied to all time: earliest entry.
        (None, "2019-08-01", datetime(2019, 1, 1, tzinfo=UTC)),
        ("2019-08-01", None, datetime(2019, 1, 1, tzinfo=UTC)),
    ],
)
def test_changed_medicine_touches_its_start_day(
    store: Store, clock: Clock, before: str | None, after: str | None, expected: datetime
) -> None:
    def pack(started: str | None, amount: int) -> dict[str, Any]:
        data = example()
        med = data["medicines"][0]
        med["doses"][0]["amount"] = amount
        med.pop("started")
        if started is not None:
            med["started"] = started
        return data

    import_pack(store, pack(before, 10))
    between = reimport(store, clock, pack(after, 20))
    assert store.earliest_change_since(between) == expected


def test_changed_medicine_without_start_touches_everything(store: Store, clock: Clock) -> None:
    import_pack(store, example())
    changed = example()
    changed["medicines"][1]["doses"][0]["amount"] = 2
    between = reimport(store, clock, changed)
    # The earliest entry is the first imported phase row.
    assert store.earliest_change_since(between) == datetime(2019, 1, 1, tzinfo=UTC)


def test_new_medicine_with_start_touches_its_start_day(store: Store, clock: Clock) -> None:
    import_pack(store, example())
    changed = example()
    added = copy.deepcopy(changed["medicines"][0])
    added["id"] = "med-new"
    added["started"] = "2019-09-01"
    changed["medicines"].append(added)
    between = reimport(store, clock, changed)
    assert store.earliest_change_since(between) == datetime(2019, 8, 31, 10, tzinfo=UTC)


def test_change_marks_entries_before_utc_midnight_east_of_utc(store: Store, clock: Clock) -> None:
    # Local day D in UTC+05:00 starts at 19:00 UTC on D-1; an entry at 23:00 UTC on D-1 is
    # on local day D, so the change must reach it.
    def pack(started: str | None, amount: int) -> dict[str, Any]:
        data = example()
        med = data["medicines"][0]
        med["doses"][0]["amount"] = amount
        med["started"] = started
        return data

    import_pack(store, pack("2019-06-01", 10))
    between = reimport(store, clock, pack("2019-06-02", 20))
    marked = store.earliest_change_since(between)
    assert marked is not None
    assert marked <= datetime(2019, 5, 31, 23, tzinfo=UTC)


def test_empty_store_has_no_change(store: Store) -> None:
    assert store.earliest_change_since(day(-1)) is None


def test_medicine_without_start_and_no_entries_touches_nothing(store: Store) -> None:
    store.put_profile_item("medicines", "med-b", example()["medicines"][1])
    assert store.earliest_change_since(day(-1)) is None


@pytest.mark.parametrize("section", ["dishes", "phase_history"])
def test_dish_or_phase_note_change_marks_nothing(store: Store, clock: Clock, section: str) -> None:
    import_pack(store, example())
    changed = example()
    key = "name" if section == "dishes" else "note"
    changed[section][0][key] = "changed"
    between = reimport(store, clock, changed)
    assert store.profile_history(section, changed[section][0]["id"])[-1][key] == "changed"
    assert store.earliest_change_since(between) is None
