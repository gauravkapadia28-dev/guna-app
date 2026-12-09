"""Prospective/retrospective split of claim evidence (ADR-006 §7). Synthetic dates."""

from datetime import UTC, datetime

import pytest

from guna_engine.analysis.claims import split_by_registration

REGISTERED = datetime(2026, 3, 1, 0, 0, tzinfo=UTC)


def at(month: int, day: int, hour: int = 0) -> datetime:
    return datetime(2026, month, day, hour, tzinfo=UTC)


def test_split_counts_values_and_unknowns() -> None:
    units = [
        (at(2, 27), 1.0),
        (at(2, 28), None),
        (at(3, 1), 2.0),
        (at(3, 2), 3.0),
        (at(3, 3), None),
    ]
    result = split_by_registration(units, REGISTERED)
    assert result["retrospective"] == {"values": [1.0], "n": 1, "unknown": 1}
    assert result["prospective"] == {"values": [2.0, 3.0], "n": 2, "unknown": 1}


def test_no_units_gives_empty_parts() -> None:
    result = split_by_registration([], REGISTERED)
    empty = {"values": [], "n": 0, "unknown": 0}
    assert result == {"prospective": empty, "retrospective": dict(empty)}


def test_input_order_is_kept() -> None:
    units = [(at(3, 3), 5.0), (at(3, 2), 4.0)]
    result = split_by_registration(units, REGISTERED)
    assert result["prospective"]["values"] == [5.0, 4.0]


def test_registration_instant_is_prospective() -> None:
    result = split_by_registration([(REGISTERED, 7.0)], REGISTERED)
    assert result["prospective"]["values"] == [7.0]
    assert result["retrospective"]["n"] == 0


def test_naive_registration_raises() -> None:
    with pytest.raises(ValueError):
        split_by_registration([], datetime(2026, 3, 1))  # noqa: DTZ001


def test_naive_unit_time_raises() -> None:
    with pytest.raises(ValueError):
        split_by_registration([(datetime(2026, 3, 2), 1.0)], REGISTERED)  # noqa: DTZ001
