"""The effect_check kind and elapsed_minutes (#334, ADR-010 §1). Synthetic data only."""

from __future__ import annotations

from datetime import UTC, datetime
from types import SimpleNamespace

import pytest

from guna_engine.effect_checks import elapsed_minutes
from guna_engine.kinds import PayloadError, validate
from guna_engine.store import Store

NOW = datetime(2030, 1, 1, 12, tzinfo=UTC)


@pytest.fixture
def db() -> Store:
    return Store(":memory:", clock=lambda: NOW)


def record(db: Store, kind: str, payload: dict, when: datetime = NOW):
    return db.record(kind, payload, when, "exact", "manual", "Etc/UTC")


def moment(hour: int, minute: int = 0) -> datetime:
    return datetime(2030, 1, 1, hour, minute, tzinfo=UTC)


def test_exposure_and_mind_validate() -> None:
    validate("effect_check", {"exposure": "abc", "mind": 2})


def test_exposure_only_is_refused_by_min_fields() -> None:
    with pytest.raises(PayloadError) as caught:
        validate("effect_check", {"exposure": "abc"})
    assert caught.value.field == "payload"


def test_mind_above_three_is_refused() -> None:
    with pytest.raises(PayloadError) as caught:
        validate("effect_check", {"exposure": "abc", "mind": 4})
    assert caught.value.field == "mind"


def test_reference_to_a_note_is_refused(db: Store) -> None:
    note = record(db, "note", {"text": "x"})
    with pytest.raises(PayloadError) as caught:
        record(db, "effect_check", {"exposure": note.entry_id, "mind": 1})
    assert caught.value.field == "exposure"


def test_reference_to_a_substance_is_accepted(db: Store) -> None:
    substance = record(db, "substance", {"substance": "caffeine"})
    entry = record(db, "effect_check", {"exposure": substance.entry_id, "mind": 1})
    assert entry.kind == "effect_check"


def test_elapsed_minutes_exact() -> None:
    exposure = SimpleNamespace(occurred_start=moment(20), precision="exact")
    check = SimpleNamespace(occurred_start=moment(21, 30), precision="exact")
    assert elapsed_minutes(check, exposure) == 90


def test_elapsed_minutes_within_30min() -> None:
    exposure = SimpleNamespace(occurred_start=moment(20), precision="within_30min")
    check = SimpleNamespace(occurred_start=moment(20, 45), precision="within_30min")
    assert elapsed_minutes(check, exposure) == 45


def test_elapsed_minutes_part_of_day_is_unknown() -> None:
    exposure = SimpleNamespace(occurred_start=moment(20), precision="part_of_day")
    check = SimpleNamespace(occurred_start=moment(21, 30), precision="exact")
    assert elapsed_minutes(check, exposure) is None


def test_elapsed_minutes_check_before_exposure_is_unknown() -> None:
    exposure = SimpleNamespace(occurred_start=moment(21), precision="exact")
    check = SimpleNamespace(occurred_start=moment(20), precision="exact")
    assert elapsed_minutes(check, exposure) is None
