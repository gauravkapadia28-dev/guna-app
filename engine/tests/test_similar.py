"""The past-exposure view (#337, ADR-010 §3). Synthetic data only."""

from __future__ import annotations

import json
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest

from guna_engine import bridge
from guna_engine.similar import amount_match, amount_of, same_item, similar_exposures
from guna_engine.store import NotFoundError, Store

NOW = datetime(2031, 1, 1, tzinfo=UTC)
DAY0 = datetime(2030, 3, 1, 9, tzinfo=UTC)
MIDNIGHT = datetime(2030, 3, 1, tzinfo=UTC)


@pytest.fixture
def db() -> Iterator[Store]:
    with closing(Store(":memory:", clock=lambda: NOW)) as store:
        yield store


def rec(db: Store, kind: str, payload: dict[str, Any], day: float = 0, hour: int = 9):
    at = DAY0 + timedelta(days=day, hours=hour - 9)
    return db.record(kind, payload, at, "exact", "manual", "UTC")


def caffeine(db: Store, day: float, amount: float | None, **extra: Any):
    payload: dict[str, Any] = {"substance": "caffeine", "unit": "mg", **extra}
    if amount is not None:
        payload["amount"] = amount
    return rec(db, "substance", payload, day)


def test_order_similar_then_unknown_then_different(db: Store) -> None:
    a = caffeine(db, 0, 100)
    b = caffeine(db, 1, 120)
    c = caffeine(db, 2, None)
    d = caffeine(db, 3, 200)
    current = caffeine(db, 5, 100)
    result = similar_exposures(db, current.entry_id)
    rows = result["rows"]
    assert [r["entry_id"] for r in rows] == [b.entry_id, a.entry_id, c.entry_id, d.entry_id]
    assert [r["amount_match"] for r in rows] == ["similar", "similar", "unknown", "different"]
    assert result["total"] == 4
    assert result["current"]["entry_id"] == current.entry_id
    assert result["current"]["amount_match"] is None


def test_limit_cuts_after_ordering(db: Store) -> None:
    for day in range(4):
        caffeine(db, day, 100)
    current = caffeine(db, 9, 100)
    result = similar_exposures(db, current.entry_id, 2)
    assert len(result["rows"]) == 2
    assert result["total"] == 4


def test_limit_out_of_range_is_refused(db: Store) -> None:
    current = caffeine(db, 0, 1)
    for limit in (0, 51):
        with pytest.raises(ValueError):
            similar_exposures(db, current.entry_id, limit)


def test_edge_of_tolerance_is_similar_and_zero_current_is_exact() -> None:
    assert amount_match({"value": 100, "unit": "mg"}, {"value": 125, "unit": "MG"}) == "similar"
    assert amount_match({"value": 100, "unit": "mg"}, {"value": 126, "unit": "mg"}) == "different"
    assert amount_match({"value": 0, "unit": "mg"}, {"value": 1, "unit": "mg"}) == "different"
    assert amount_match({"value": 100, "unit": "mg"}, {"value": 100, "unit": "ml"}) == "unknown"
    assert amount_match(None, {"value": 1, "unit": "mg"}) == "unknown"


def test_alcohol_grams_from_volume_and_abv(db: Store) -> None:
    first = rec(db, "substance", {"substance": "alcohol", "volume_ml": 330, "abv_percent": 5})
    second = rec(
        db, "substance", {"substance": "alcohol", "volume_ml": 500, "abv_percent": 5}, day=1
    )
    third = rec(db, "substance", {"substance": "alcohol", "volume_ml": 100}, day=2)
    current = rec(
        db, "substance", {"substance": "alcohol", "volume_ml": 330, "abv_percent": 5}, day=3
    )
    assert amount_of(first) == {"value": pytest.approx(330 * 5 / 100 * 0.789), "unit": "g_ethanol"}
    rows = {r["entry_id"]: r for r in similar_exposures(db, current.entry_id)["rows"]}
    assert rows[first.entry_id]["amount_match"] == "similar"
    assert rows[second.entry_id]["amount_match"] == "different"
    assert rows[third.entry_id]["amount_match"] == "unknown"


def test_days_since_previous_is_null_for_the_first(db: Store) -> None:
    first = caffeine(db, 0, 100)
    second = caffeine(db, 2.5, 100)
    current = caffeine(db, 6, 100)
    result = similar_exposures(db, current.entry_id)
    by_id = {r["entry_id"]: r for r in result["rows"]}
    assert by_id[first.entry_id]["days_since_previous"] is None
    assert by_id[second.entry_id]["days_since_previous"] == 2.5
    assert result["current"]["days_since_previous"] == 3.5


def test_other_substance_needs_the_same_unit(db: Store) -> None:
    a = rec(db, "substance", {"substance": "other", "unit": "Tab"})
    b = rec(db, "substance", {"substance": "other", "unit": "drops"})
    c = rec(db, "substance", {"substance": "caffeine"})
    assert same_item(a, a) and not same_item(a, b) and not same_item(a, c)


def test_food_items_in_common_measure_and_exercise(db: Store) -> None:
    f1 = rec(db, "food", {"items": ["Rice ", "dal"], "portion": "usual"})
    f2 = rec(db, "food", {"items": ["RICE"], "portion": "small"}, day=1)
    f3 = rec(db, "food", {"items": ["soup"], "portion": "small"}, day=1)
    assert same_item(f1, f2) and not same_item(f1, f3)
    m1 = rec(db, "measure_log", {"measure_id": "m", "status": "done"})
    m2 = rec(db, "measure_log", {"measure_id": "m", "status": "not_done"})
    m3 = rec(db, "measure_log", {"measure_id": "n", "status": "done"})
    assert not same_item(m1, m2) and not same_item(m1, m3) and same_item(m2, m1)
    e1 = rec(db, "exercise", {"type": "walk", "intensity": "light", "minutes": 30})
    e2 = rec(db, "exercise", {"type": "walk", "intensity": "vigorous"}, day=1)
    e3 = rec(db, "exercise", {"type": "run", "intensity": "light"}, day=1)
    assert same_item(e1, e2) and not same_item(e1, e3)
    assert amount_of(e1) == {"value": 30, "unit": "minutes"}
    assert amount_of(e2) is None
    assert amount_of(f1) is None


def test_failed_measure_logs_are_not_earlier_exposures(db: Store) -> None:
    rec(db, "measure_log", {"measure_id": "m", "status": "not_done"})
    done = rec(db, "measure_log", {"measure_id": "m", "status": "done"}, day=1)
    assert similar_exposures(db, done.entry_id)["rows"] == []


def test_row_context(db: Store) -> None:
    db.put_profile_item(
        "medicines",
        "med-a",
        {
            "id": "med-a",
            "name": "Synthetic",
            "classes": ["other"],
            "doses": [{"amount": 10, "unit": "mg"}],
            "curve": {"onset_min": 0, "peak_min": 60, "duration_min": 600},
        },
    )
    rec(db, "medicine_dose", {"medicine_id": "med-a"}, hour=8)
    rec(db, "phase_rating", {"phase": 1}, day=-2)
    rec(db, "phase_rating", {"phase": 2}, day=-1)
    rec(db, "phase_rating", {"phase": -3}, day=-5)
    rec(db, "food", {"items": ["x"], "portion": "small"}, hour=7)
    past = caffeine(db, 0, 100)
    check = rec(db, "effect_check", {"exposure": past.entry_id, "mind": 2}, hour=10)
    rec(db, "body_signs", {"dryness": 1}, hour=12)
    rec(db, "mood_moment", {"mood": 1, "energy": 0}, day=1)
    rec(db, "mood_moment", {"mood": 1, "energy": 0}, day=2, hour=10)
    rec(db, "low_signs", {"fog": 1}, day=1.5)
    night = db.record(
        "sleep",
        {},
        (DAY0 + timedelta(hours=13), DAY0 + timedelta(hours=21)),
        "exact",
        "manual",
        "UTC",
    )
    db.record(
        "sleep",
        {},
        (DAY0 + timedelta(hours=40), DAY0 + timedelta(hours=48)),
        "exact",
        "manual",
        "UTC",
    )
    current = caffeine(db, 10, 100)
    row = similar_exposures(db, current.entry_id)["rows"][0]
    assert row["stomach"] == "light" and row["stomach_source"] == "inferred"
    assert row["phase"]["phase"] == 2
    assert row["medicine_levels"][0]["medicine_id"] == "med-a"
    assert row["medicine_levels"][0]["status"] == "known"
    assert [c["entry_id"] for c in row["effect_checks"]] == [check.entry_id]
    assert row["effect_checks"][0]["elapsed_minutes"] == 60
    after = row["after_48h"]
    assert len(after["body_signs"]) == 1
    assert len(after["mood_moment"]) == 1  # the day-2 one is past 48 hours
    assert len(after["low_signs"]) == 1
    assert after["sleep"]["entry_id"] == night.entry_id
    assert "recommendation" not in json.dumps(row).lower()


def test_unknowns_are_unknown_not_zero(db: Store) -> None:
    caffeine(db, 0, None)
    current = caffeine(db, 1, 100)
    row = similar_exposures(db, current.entry_id)["rows"][0]
    assert row["amount"] is None and row["stomach"] == "unknown"
    assert row["phase"] is None and row["medicine_levels"] == []
    assert row["after_48h"]["sleep"] is None
    missing = {m["signal"] for m in row["input_report"]["missing"]}
    assert {"amount", "stomach", "phase", "medicine_levels", "after_48h"} <= missing
    assert row["input_report"]["basis"] == "prior"


def test_logged_stomach_wins(db: Store) -> None:
    rec(db, "food", {"items": ["x"], "portion": "large"}, hour=8)
    past = caffeine(db, 0, 100, stomach="empty")
    current = caffeine(db, 1, 100)
    row = similar_exposures(db, current.entry_id)["rows"][0]
    assert row["entry_id"] == past.entry_id
    assert (row["stomach"], row["stomach_source"]) == ("empty", "logged")


def test_edit_and_retract_flow_through(db: Store) -> None:
    past = caffeine(db, 0, 100)
    current = caffeine(db, 1, 100)
    db.edit(past.entry_id, {"payload": {"substance": "caffeine", "unit": "mg", "amount": 300}})
    assert similar_exposures(db, current.entry_id)["rows"][0]["amount_match"] == "different"
    db.retract(past.entry_id)
    assert similar_exposures(db, current.entry_id)["rows"] == []
    with pytest.raises(NotFoundError):
        similar_exposures(db, past.entry_id)


def test_wrong_kind_and_unknown_id(db: Store) -> None:
    note = rec(db, "note", {"text": "x"})
    with pytest.raises(ValueError):
        similar_exposures(db, note.entry_id)
    with pytest.raises(NotFoundError):
        similar_exposures(db, "nope")


def test_span_is_refused(db: Store) -> None:
    span = db.record(
        "substance",
        {"substance": "caffeine", "span": {"mode": "typical", "low": 100, "high": 200}},
        (MIDNIGHT, MIDNIGHT + timedelta(days=3)),
        "day_span",
        "manual",
        "UTC",
    )
    with pytest.raises(ValueError, match="span of days"):
        similar_exposures(db, span.entry_id)


# -- the bridge op -----------------------------------------------------------------


@pytest.fixture
def opened(db: Store) -> Iterator[Store]:
    previous = (bridge._engine.store, bridge._engine.path)
    bridge._engine.store = db
    yield db
    bridge._engine.store, bridge._engine.path = previous


def call(args: dict[str, Any]) -> dict[str, Any]:
    request = {"v": 1, "id": "s1", "op": "exposures.similar", "args": args}
    return json.loads(bridge.handle(json.dumps(request)))


def test_bridge_returns_rows(opened: Store) -> None:
    caffeine(opened, 0, 100)
    current = caffeine(opened, 1, 100)
    response = call({"entry_id": current.entry_id})
    assert response["ok"] and len(response["result"]["rows"]) == 1
    assert response["result"]["rows"][0]["occurred"]["start"].endswith("Z")


@pytest.mark.parametrize("limit", [0, 51, "x", True])
def test_bridge_limit_invalid(opened: Store, limit: Any) -> None:
    current = caffeine(opened, 1, 100)
    response = call({"entry_id": current.entry_id, "limit": limit})
    assert not response["ok"] and response["error"]["code"] == "invalid_args"
    assert response["error"]["detail"]["field"] == "limit"


def test_bridge_errors(opened: Store) -> None:
    note = rec(opened, "note", {"text": "x"})
    bad = call({"entry_id": note.entry_id})
    assert bad["error"]["code"] == "invalid_args" and bad["error"]["detail"]["field"] == "entry_id"
    assert call({"entry_id": "nope"})["error"]["code"] == "not_found"
    assert call({})["error"]["detail"]["field"] == "entry_id"
