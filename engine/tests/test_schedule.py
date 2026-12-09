"""Tests for the monthly claim-check schedule (ADR-006 §7). Synthetic dates only."""

from __future__ import annotations

from datetime import UTC, date, datetime

import pytest

from guna_engine.analysis.schedule import month_key, monthly_due


@pytest.mark.parametrize(
    ("last_check", "today", "due"),
    [
        (None, date(2030, 5, 17), True),
        (date(2030, 5, 1), date(2030, 5, 31), False),
        (date(2030, 5, 31), date(2030, 6, 1), True),
        (date(2030, 5, 20), date(2030, 7, 3), True),
        (date(2030, 12, 15), date(2031, 1, 1), True),
        (date(2030, 12, 15), date(2030, 12, 15), False),
        (date(2030, 6, 2), date(2030, 5, 30), False),
        (date(2031, 1, 5), date(2030, 12, 31), False),
    ],
)
def test_monthly_due_cases(last_check: date | None, today: date, due: bool) -> None:
    assert monthly_due(last_check, today) is due


def test_month_key_is_zero_padded() -> None:
    assert month_key(date(2030, 3, 9)) == "2030-03"
    assert month_key(date(2031, 12, 1)) == "2031-12"


def test_datetime_arguments_are_rejected() -> None:
    with pytest.raises(TypeError):
        monthly_due(datetime(2030, 5, 1, 9, 0, tzinfo=UTC), date(2030, 6, 1))
    with pytest.raises(TypeError):
        monthly_due(None, datetime(2030, 6, 1, tzinfo=UTC))
    with pytest.raises(TypeError):
        month_key(datetime(2030, 3, 9, 12, 0, tzinfo=UTC))
