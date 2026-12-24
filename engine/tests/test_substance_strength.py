"""Optional strength on a substance entry: validated, stored, never used in a calculation.

Synthetic data only.
"""

from __future__ import annotations

from dataclasses import asdict
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest

from guna_engine.exposures import exposures
from guna_engine.kinds import PayloadError, validate
from guna_engine.similar import amount_of
from guna_engine.store import Store

T0 = datetime(2030, 3, 1, 8, tzinfo=UTC)
END = T0 + timedelta(days=3)


def substance_payload(**extra: Any) -> dict[str, Any]:
    return {"substance": "caffeine", "amount": 2, "unit": "mg", **extra}


def refused(payload: dict[str, Any], field: str) -> str:
    with pytest.raises(PayloadError) as caught:
        validate("substance", payload)
    assert caught.value.field == field
    return caught.value.message


def test_valid_pair_passes() -> None:
    validate("substance", substance_payload(strength=12, strength_unit="mg_per_ml"))
    validate("substance", substance_payload(strength=100, strength_unit="percent"))


def test_omitted_strength_is_fine() -> None:
    validate("substance", substance_payload())


def test_strength_needs_its_unit() -> None:
    message = refused(substance_payload(strength=12), "strength_unit")
    assert message == "strength needs its unit"


def test_unit_needs_a_strength() -> None:
    refused(substance_payload(strength_unit="percent"), "strength")


def test_percent_over_100_is_refused() -> None:
    refused(substance_payload(strength=101, strength_unit="percent"), "strength")


@pytest.mark.parametrize("unit", ["mg_each", "mg_per_ml", "mg_per_g"])
def test_other_units_may_exceed_100(unit: str) -> None:
    validate("substance", substance_payload(strength=500, strength_unit=unit))


def test_unknown_unit_is_refused() -> None:
    refused(substance_payload(strength=5, strength_unit="ppm"), "strength_unit")


def test_alcohol_points_to_abv_percent() -> None:
    payload = {"substance": "alcohol", "strength": 5, "strength_unit": "percent"}
    message = refused(payload, "strength")
    assert "abv_percent" in message


def test_alcohol_abv_percent_still_passes() -> None:
    validate("substance", {"substance": "alcohol", "abv_percent": 5})


@pytest.fixture
def store() -> Store:
    return Store(":memory:", clock=lambda: T0 + timedelta(days=5))


def test_record_and_edit_round_trip(store: Store) -> None:
    entry = store.record(
        "substance",
        substance_payload(strength=12, strength_unit="mg_per_ml"),
        T0,
        "exact",
        "manual",
        "UTC",
    )
    assert entry.payload["strength"] == 12
    assert entry.payload["strength_unit"] == "mg_per_ml"

    edited = store.edit(
        entry.entry_id,
        {"payload": substance_payload(strength=15, strength_unit="mg_per_ml")},
    )
    assert edited.version == 2
    assert edited.payload["strength"] == 15
    assert store.history(entry.entry_id)[0].payload.get("strength") == 12


def test_edit_refuses_a_lone_strength(store: Store) -> None:
    entry = store.record("substance", substance_payload(), T0, "exact", "manual", "UTC")
    with pytest.raises(PayloadError):
        store.edit(entry.entry_id, {"payload": substance_payload(strength=12)})


def test_amount_of_ignores_strength(store: Store) -> None:
    plain = store.record("substance", substance_payload(), T0, "exact", "manual", "UTC")
    with_strength = store.record(
        "substance",
        substance_payload(strength=12, strength_unit="mg_per_ml"),
        T0,
        "exact",
        "manual",
        "UTC",
    )
    assert amount_of(plain) == amount_of(with_strength)
    assert amount_of(with_strength) == {"value": 2, "unit": "mg"}


def _exposure_rows(payload: dict[str, Any]) -> list[dict[str, Any]]:
    with Store(":memory:", clock=lambda: T0 + timedelta(days=5)) as store:
        store.record("substance", payload, T0 + timedelta(hours=1), "exact", "manual", "UTC")
        return [asdict(row) for row in exposures(store, T0, END).rows]


def test_exposures_ignore_strength() -> None:
    without = _exposure_rows(substance_payload())
    with_strength = _exposure_rows(substance_payload(strength=12, strength_unit="mg_per_ml"))
    assert without
    assert with_strength == without
