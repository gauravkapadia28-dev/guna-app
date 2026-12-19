"""Tests for `measure_log.status == 'skipped'` across catalogue and engine modules (I3).

Every value is synthetic (hard rule 2).
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

from guna_engine import comparisons_analysis, exposures, residual
from guna_engine.comparisons_analysis import analyse_schedule, plain_words
from guna_engine.store import ComparisonUnitIn, Store

NOW = datetime(2030, 5, 1, 10, tzinfo=UTC)


def _at(day: int, hour: int = 8) -> datetime:
    return datetime(2030, 4, day, hour, tzinfo=UTC)


def test_skipped_measure_log_is_accepted_and_unknown_in_exposures() -> None:
    store = Store(":memory:", clock=lambda: NOW)
    entry = store.record(
        "measure_log",
        {"measure_id": "slow-walk", "status": "skipped"},
        _at(10, 9),
        "exact",
        "manual",
        "UTC",
    )
    assert entry.payload["status"] == "skipped"
    out = exposures.exposures(store, _at(10, 0), _at(11, 0), "UTC")
    assert all(r.item_id != "slow-walk" for r in out.rows)
    store.close()


def test_skipped_adherence_is_unknown_never_followed() -> None:
    store = Store(":memory:", clock=lambda: NOW)
    store.record(
        "measure_log",
        {"measure_id": "arm-a", "status": "skipped"},
        _at(1, 10),
        "exact",
        "manual",
        "UTC",
    )
    unit = ComparisonUnitIn(0, 0, _at(1, 0), _at(2, 0), "arm-a")
    logs = store.current("measure_log", _at(1, 0), _at(2, 0))
    assert comparisons_analysis.adherence(store, unit, ["arm-a", "arm-b"], logs) == "unknown"
    store.close()


def test_plain_words_flags_early_data_under_15_units() -> None:
    store = Store(":memory:", clock=lambda: NOW)
    units = []
    for i in range(6):
        arm = "arm-a" if i % 2 == 0 else "arm-b"
        day = i + 1
        store.record(
            "mood_moment",
            {"mood": 2 if arm == "arm-a" else 0, "energy": 1},
            _at(day, 12),
            "exact",
            "manual",
            "UTC",
        )
        units.append(ComparisonUnitIn(i, i // 2, _at(day, 0), _at(day + 1, 0), arm))
    spec = {
        "arms": ["arm-a", "arm-b"],
        "target_blocks": 3,
        "washout_hours": 0,
        "outcomes": [
            {"kind": "mood_moment", "field": "mood", "role": "primary", "better": "higher"}
        ],
        "seed": 1,
    }
    result = analyse_schedule(store, "c1", spec, "active", units, NOW, draws=10)
    words = plain_words(result, "mood")
    assert "Early data — fewer than 15 paired units." in words
    store.close()


def test_residual_does_not_treat_skipped_as_not_done() -> None:
    store = Store(":memory:", clock=lambda: NOW)
    store.record(
        "measure_log",
        {"measure_id": "slow-walk", "status": "skipped"},
        NOW - timedelta(hours=1),
        "exact",
        "manual",
        "UTC",
    )
    out = residual.check(store, NOW)
    assert out.warnings == ()
    store.close()
