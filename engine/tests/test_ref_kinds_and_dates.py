"""The ``date`` field type, ``ref_kinds`` on entry_ref fields and date bounds (#333)."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import kinds
from guna_engine.kinds import PayloadError, field_spec, parse_date, validate
from guna_engine.store import Store

AT = datetime(2025, 3, 5, 9, tzinfo=UTC)

CHECK = {
    "id": "test_check",
    "label": "Test check",
    "drafts_from": [],
    "min_fields": 0,
    "fields": [
        {"name": "target", "type": "entry_ref", "required": True, "ref_kinds": ["substance"]},
        {
            "name": "on",
            "type": "date",
            "required": False,
            "min_days_after": 0,
            "max_days_after": 7,
        },
    ],
}


OPEN_REF = {"name": "target", "type": "entry_ref", "required": True}


@pytest.fixture
def catalogue(monkeypatch):
    real = dict(kinds._catalogue())
    real["test_check"] = CHECK
    real["test_open"] = {**CHECK, "id": "test_open", "fields": [OPEN_REF]}
    monkeypatch.setattr(kinds, "_catalogue", lambda: real)


@pytest.fixture
def store():
    found = Store(":memory:", clock=lambda: AT + timedelta(days=30))
    yield found
    found.close()


def substance(store: Store):
    return store.record("substance", {"substance": "caffeine"}, AT, "exact", "manual", "UTC")


def check(store: Store, target: str, **extra):
    payload = {"target": target, **extra}
    return store.record("test_check", payload, AT, "exact", "manual", "UTC")


@pytest.mark.parametrize("good", ["2026-03-05", "2024-02-29"])
def test_date_accepts_real_dates(good):
    assert parse_date(good) is not None


@pytest.mark.parametrize("bad", ["2026-3-5", "2026-02-30", 20260305, "2026-03-05T00:00", "", None])
def test_date_refuses_anything_else(bad):
    assert parse_date(bad) is None


def test_date_field_is_validated(catalogue):
    with pytest.raises(PayloadError) as err:
        validate("test_check", {"target": "x", "on": "2026-3-5"})
    assert err.value.field == "on"
    validate("test_check", {"target": "x", "on": "2026-03-05"})


def test_field_spec(catalogue):
    assert field_spec("test_check", "target")["ref_kinds"] == ["substance"]
    assert field_spec("test_check", "missing") is None
    assert field_spec("no_such_kind", "target") is None
    assert field_spec("food_after", "meal")["type"] == "entry_ref"


def test_ref_to_a_listed_kind_is_accepted(catalogue, store):
    target = substance(store)
    assert check(store, target.entry_id).version == 1


def test_ref_to_another_kind_is_refused(catalogue, store):
    meal = store.record(
        "food", {"items": ["Dish 1"], "portion": "usual"}, AT, "exact", "manual", "UTC"
    )
    with pytest.raises(PayloadError) as err:
        check(store, meal.entry_id)
    assert err.value.field == "target"


def test_ref_to_a_retracted_entry_is_refused(catalogue, store):
    target = substance(store)
    store.retract(target.entry_id)
    with pytest.raises(PayloadError) as err:
        check(store, target.entry_id)
    assert err.value.field == "target"


def test_ref_to_nothing_is_refused_as_before(catalogue, store):
    with pytest.raises(PayloadError, match="no existing entry"):
        check(store, "missing-id")


def test_refs_without_ref_kinds_accept_any_kind_even_retracted(catalogue, store):
    other = substance(store)
    store.retract(other.entry_id)
    payload = {"target": other.entry_id}
    assert store.record("test_open", payload, AT, "exact", "manual", "UTC").version == 1


@pytest.mark.parametrize("on", ["2025-03-05", "2025-03-12"])
def test_date_inside_its_bounds_is_kept(catalogue, store, on):
    target = substance(store)
    assert check(store, target.entry_id, on=on).payload["on"] == on


@pytest.mark.parametrize("on", ["2025-03-04", "2025-03-13"])
def test_date_outside_its_bounds_is_refused(catalogue, store, on):
    target = substance(store)
    with pytest.raises(PayloadError) as err:
        check(store, target.entry_id, on=on)
    assert err.value.field == "on"


def test_bounds_count_from_the_local_occurred_date(catalogue, store):
    target = substance(store)
    late = datetime(2025, 3, 5, 20, tzinfo=UTC)  # 6 March in Kolkata (UTC+5:30)
    payload = {"target": target.entry_id, "on": "2025-03-05"}
    with pytest.raises(PayloadError):
        store.record("test_check", payload, late, "exact", "manual", "Asia/Kolkata")
    assert store.record("test_check", payload, late, "exact", "manual", "UTC").version == 1


def test_edit_that_moves_the_entry_rechecks_the_bounds(catalogue, store):
    target = substance(store)
    entry = check(store, target.entry_id, on="2025-03-06")
    with pytest.raises(PayloadError):
        store.edit(entry.entry_id, {"occurred": AT + timedelta(days=3)})
