"""A walk that is also a practice (ADR-016). Synthetic data only."""

from datetime import UTC, datetime, timedelta

import pytest

from guna_engine.exposures import exposures
from guna_engine.habits import habit_summary, save_habit
from guna_engine.kinds import PayloadError
from guna_engine.quality_ledger import quality_reading
from guna_engine.store import Entry, Store

NOW = datetime(2030, 3, 9, 18, tzinfo=UTC)
START, END = NOW - timedelta(hours=2), NOW - timedelta(hours=1)


@pytest.fixture
def store():
    found = Store(":memory:", clock=lambda: NOW)
    yield found
    found.close()


def walk(store: Store, **extra) -> Entry:
    payload = {"type": "walk", "intensity": "moderate", **extra}
    return store.record("exercise", payload, (START, END), "exact", "manual", "UTC")


def practice(store: Store, key: str, exercise: Entry | None = None) -> Entry:
    payload = {"measure_id": key, "status": "done"}
    if exercise is not None:
        payload["exercise_entry"] = exercise.entry_id
    return store.record("measure_log", payload, END, "exact", "manual", "UTC")


def pulse(store: Store):
    reading = quality_reading(store, NOW)
    return reading.ledger, reading.loads, reading.contributions, reading.unquantified


def practices(store: Store) -> list[tuple[str | None, float | None]]:
    return [(r.item_id, r.dose) for r in exposures(store, NOW - timedelta(days=1), NOW).rows]


def done(store: Store, habit) -> int:
    return habit_summary(store, habit, NOW).done


@pytest.fixture
def habit(store: Store):
    return save_habit(store, label="Example practice")


def test_a_linked_walk_is_one_exposure_and_one_practice(store, habit):
    one = walk(store)
    before = pulse(store)
    practice(store, habit.log_key(), one)
    assert pulse(store) == before
    assert len(before[2]) == 1
    assert practices(store) == [(habit.log_key(), 1.0)]
    assert done(store, habit) == 1


def test_one_walk_as_two_practices_is_still_one_exposure(store, habit):
    one = walk(store)
    before = pulse(store)
    other = save_habit(store, label="Another practice")
    practice(store, habit.log_key(), one)
    practice(store, other.log_key(), one)
    assert pulse(store) == before
    assert (done(store, habit), done(store, other)) == (1, 1)


def test_linking_and_unlinking_change_no_count(store, habit):
    one, two = walk(store), practice(store, habit.log_key())
    before = pulse(store), practices(store)
    linked = store.edit(
        two.entry_id,
        {"payload": {**two.payload, "exercise_entry": one.entry_id}},
        expected_version=1,
    )
    assert (pulse(store), practices(store)) == before
    store.edit(two.entry_id, {"payload": two.payload}, expected_version=linked.version)
    assert (pulse(store), practices(store)) == before


def test_removing_the_walk_keeps_the_practice(store, habit):
    one = walk(store)
    two = practice(store, habit.log_key(), one)
    store.retract(one.entry_id)
    assert pulse(store)[2] == []
    assert practices(store) == [(habit.log_key(), 1.0)]
    # The practice can still be edited, with the reference or without it.
    edited = store.edit(
        two.entry_id, {"payload": {**two.payload, "status": "not_done"}}, expected_version=1
    )
    assert edited.payload["exercise_entry"] == one.entry_id
    bare = {"measure_id": habit.log_key(), "status": "done"}
    store.edit(two.entry_id, {"payload": bare}, expected_version=2)
    with pytest.raises(PayloadError):
        store.edit(two.entry_id, {"payload": two.payload}, expected_version=3)


def test_removing_the_practice_keeps_the_walk(store, habit):
    one = walk(store)
    before = pulse(store)
    two = practice(store, habit.log_key(), one)
    store.retract(two.entry_id)
    assert pulse(store) == before
    assert practices(store) == []
    assert store.get(one.entry_id).version == 1


def test_editing_the_walk_leaves_the_practice_alone(store, habit):
    one = walk(store)
    two = practice(store, habit.log_key(), one)
    store.edit(one.entry_id, {"payload": {"type": "walk"}}, expected_version=1)
    assert pulse(store)[3] == [
        {"entry_id": one.entry_id, "kind": "exercise", "reason": "intensity_unknown"}
    ]
    assert store.get(two.entry_id).version == 1
    assert practices(store) == [(habit.log_key(), 1.0)]


def test_only_a_recorded_exercise_can_be_named(store, habit):
    note = store.record("note", {"text": "Example"}, END, "exact", "manual", "UTC")
    gone = walk(store)
    store.retract(gone.entry_id)
    for wrong in (note, gone):
        with pytest.raises(PayloadError) as err:
            practice(store, habit.log_key(), wrong)
        assert err.value.field == "exercise_entry"
