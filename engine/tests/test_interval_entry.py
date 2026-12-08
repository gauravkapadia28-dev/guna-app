"""From-to entry of interval kinds by hand (build issue #127). Synthetic data only."""

from datetime import UTC, datetime, timedelta

import pytest

from guna_engine.analysis.targets import target, value_in
from guna_engine.kinds import is_interval
from guna_engine.store.store import Store

BED = datetime(2020, 1, 1, 23, 10, tzinfo=UTC)
WAKE = datetime(2020, 1, 2, 6, 40, tzinfo=UTC)


@pytest.fixture
def store(tmp_path):
    with_store = Store(tmp_path / "s.db")
    yield with_store
    with_store.close()


def test_is_interval() -> None:
    assert is_interval("sleep") and is_interval("exercise")
    assert not is_interval("bowel")
    assert not is_interval("steps")


def test_manual_sleep_range_is_stored_and_observed(store) -> None:
    entry = store.record("sleep", {}, (BED, WAKE), "exact", "manual", "Etc/UTC")
    assert (entry.occurred_start, entry.occurred_end) == (BED, WAKE)
    night = target("sleep_hours.night")
    assert value_in(night, [entry], BED - timedelta(hours=3), WAKE + timedelta(hours=6)) == 7.5


def test_approximate_range_keeps_its_ends_and_gives_no_duration(store) -> None:
    entry = store.record("sleep", {}, (BED, WAKE), "within_30min", "manual", "Etc/UTC")
    assert (entry.occurred_start, entry.occurred_end) == (BED, WAKE)
    night = target("sleep_hours.night")
    assert value_in(night, [entry], BED - timedelta(hours=3), WAKE + timedelta(hours=6)) is None


def test_edit_can_set_a_range_on_an_interval_kind(store) -> None:
    entry = store.record("sleep", {}, WAKE, "exact", "manual", "Etc/UTC")
    edited = store.edit(entry.entry_id, {"occurred": (BED, WAKE)})
    assert (edited.occurred_start, edited.occurred_end) == (BED, WAKE)


@pytest.mark.parametrize("precision", ["exact", "within_30min"])
def test_long_ranges_are_refused_on_other_kinds(store, precision) -> None:
    with pytest.raises(ValueError):
        store.record("bowel", {"bristol": 4}, (BED, WAKE), precision, "manual", "Etc/UTC")
    entry = store.record("bowel", {"bristol": 4}, BED, "exact", "manual", "Etc/UTC")
    with pytest.raises(ValueError):
        store.edit(entry.entry_id, {"occurred": (BED, WAKE), "precision": precision})
