"""Wake bouts on sleep entries: the interval_list type, the store's range check (#326)."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from types import SimpleNamespace

import pytest

from guna_engine.kinds import PayloadError, interval_fields, parse_utc, validate
from guna_engine.sleep_bouts import sleep_awakenings
from guna_engine.store import Store

BED = datetime(2025, 3, 1, 22, tzinfo=UTC)
RISE = BED + timedelta(hours=8)


def z(at: datetime) -> str:
    return at.strftime("%Y-%m-%dT%H:%M:%SZ")


def bout(hours: float, minutes: int = 10, source: str = "phone") -> dict[str, str]:
    start = BED + timedelta(hours=hours)
    return {"start": z(start), "end": z(start + timedelta(minutes=minutes)), "from": source}


@pytest.fixture
def store():
    found = Store(":memory:", clock=lambda: RISE + timedelta(hours=2))
    yield found
    found.close()


def record_sleep(store: Store, bouts: list[dict[str, str]]):
    return store.record("sleep", {"wake_bouts": bouts}, (BED, RISE), "exact", "manual", "UTC")


def test_sleep_has_one_interval_field():
    assert interval_fields("sleep") == ["wake_bouts"]
    assert interval_fields("food") == []
    assert interval_fields("no_such_kind") == []


def test_parse_utc_needs_a_z_time():
    assert parse_utc("2025-03-01T22:00:00Z") == BED
    assert parse_utc("2025-03-01T22:00:00+00:00") is None
    assert parse_utc("2025-03-01T22:00:00+00:00Z") is None
    assert parse_utc("late") is None
    assert parse_utc(5) is None


def test_valid_and_empty_lists_pass():
    validate(
        "sleep", {"wake_bouts": [bout(1), bout(3, source="health_connect"), bout(5, 5, "manual")]}
    )
    validate("sleep", {"wake_bouts": []})


def unsorted():
    return [bout(3), bout(1)]


def overlapping():
    return [bout(1, 30), bout(1.25)]


def backwards():
    item = bout(1)
    return [{**item, "end": item["start"]}]


def bad_from():
    return [bout(1, source="band")]


def extra_key():
    return [{**bout(1), "note": "x"}]


def missing_key():
    item = bout(1)
    del item["from"]
    return [item]


def too_many():
    return [bout(i * 0.15, 5) for i in range(41)]


def not_utc():
    return [{**bout(1), "start": "2025-03-01T23:00:00+01:00"}]


@pytest.mark.parametrize(
    "make", [unsorted, overlapping, backwards, bad_from, extra_key, missing_key, too_many, not_utc]
)
def test_bad_lists_are_refused_naming_the_field(make):
    with pytest.raises(PayloadError) as err:
        validate("sleep", {"wake_bouts": make()})
    assert err.value.field == "wake_bouts"


def test_not_a_list_is_refused():
    with pytest.raises(PayloadError) as err:
        validate("sleep", {"wake_bouts": "02:00-02:10"})
    assert err.value.field == "wake_bouts"


def test_forty_bouts_are_allowed():
    validate("sleep", {"wake_bouts": [bout(i * 0.15, 5) for i in range(40)]})


def test_touching_bouts_do_not_overlap():
    validate("sleep", {"wake_bouts": [bout(1, 15), bout(1.25)]})


def test_store_keeps_bouts_inside_the_sleep(store):
    entry = record_sleep(store, [bout(0, 10), bout(7, 60)])
    assert store.history(entry.entry_id)[-1].payload["wake_bouts"][1]["end"] == z(RISE)


def test_store_refuses_a_bout_outside_the_sleep(store):
    with pytest.raises(PayloadError) as err:
        record_sleep(store, [bout(7.9, 30)])
    assert err.value.field == "wake_bouts"
    with pytest.raises(PayloadError):
        record_sleep(store, [bout(-0.5, 10)])


def test_edit_that_shrinks_the_sleep_past_a_bout_is_refused(store):
    entry = record_sleep(store, [bout(7, 30)])
    with pytest.raises(PayloadError) as err:
        store.edit(entry.entry_id, {"occurred": (BED, BED + timedelta(hours=7))})
    assert err.value.field == "wake_bouts"
    assert [v.version for v in store.history(entry.entry_id)] == [1]


def test_valid_edit_makes_version_two(store):
    entry = record_sleep(store, [bout(1)])
    edited = store.edit(entry.entry_id, {"payload": {"wake_bouts": [bout(1), bout(4)]}})
    assert edited.version == 2
    assert len(edited.payload["wake_bouts"]) == 2


def test_sleep_without_bouts_is_unchanged(store):
    entry = store.record("sleep", {"awakenings": 2}, (BED, RISE), "exact", "manual", "UTC")
    assert "wake_bouts" not in entry.payload


def test_sleep_awakenings_prefers_what_he_entered():
    assert sleep_awakenings(SimpleNamespace(payload={"awakenings": 3, "wake_bouts": []})) == 3
    assert sleep_awakenings(SimpleNamespace(payload={"wake_bouts": [bout(1), bout(3)]})) == 2
    assert sleep_awakenings(SimpleNamespace(payload={"wake_bouts": []})) == 0
    assert sleep_awakenings(SimpleNamespace(payload={"quality": 4})) is None
