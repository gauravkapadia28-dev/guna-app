"""Telling Vāta's two lows apart (Ca. Ci. 28.59) from synthetic entries."""

from __future__ import annotations

from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

import pytest

from guna_engine.store import Store
from guna_engine.two_lows import (
    LOGGED_SIGNS,
    OVERSLEEPING,
    LowReading,
    _label,
    _lows,
    classify_low,
)

ROOT = Path(__file__).resolve().parents[2]
AT = datetime(2026, 3, 1, 12, tzinfo=UTC)


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:")) as s:
        yield s


def log(store: Store, kind: str, hours_ago: float = 1, **payload: Any) -> str:
    at = AT - timedelta(hours=hours_ago)
    return store.record(kind, payload, at, "exact", "manual", "UTC").entry_id


def sleep(
    store: Store, hours: float, days_ago: int = 0, source: str = "draft", **payload: Any
) -> str:
    """A confirmed, measured sleep ending six hours before ``AT``, ``days_ago`` days back."""
    end = AT - timedelta(days=days_ago, hours=6)
    _, entry = store.record_passive(
        "sleep",
        payload,
        (end - timedelta(hours=hours), end),
        f"synthetic:{days_ago}:{hours}:{payload}",
        end,
        "UTC",
        source,
    )
    store.confirm_draft(entry.entry_id)
    return entry.entry_id


def usual_nights(store: Store, count: int, hours: float = 7) -> list[str]:
    return [sleep(store, hours, days_ago=n) for n in range(1, count + 1)]


def sign(reading: LowReading, sign_id: str) -> dict[str, Any]:
    return next(s for s in reading.signs if s["id"] == sign_id)


def test_package_copy_is_identical() -> None:
    source = ROOT / "data" / "classical" / "two_lows.json"
    copy = ROOT / "engine" / "src" / "guna_engine" / "data" / "two_lows.json"
    assert copy.read_bytes() == source.read_bytes()


def test_every_sign_is_read_and_sits_under_the_right_low() -> None:
    table = {s["id"]: low["id"] for low in _lows() for s in low["signs"]}
    assert set(table) == set(LOGGED_SIGNS) | {OVERSLEEPING}
    depletion = {"fear", "weakness", "brooding", "dejection", "tired_but_wired", "dryness"}
    assert {i for i, low in table.items() if low == "dhatu_kshaya"} == depletion
    assert {i for i, low in table.items() if low == "avarana"} == set(table) - depletion


def test_empty_store_is_unclear_on_the_prior(store: Store) -> None:
    reading = classify_low(store, AT)
    assert reading.label == "unclear"
    assert reading.scores == {"dhatu_kshaya": None, "avarana": None}
    assert all(s["value"] is None and s["evidence"] == [] for s in reading.signs)
    assert reading.correction_class is None and reading.misread_cost is None
    assert reading.input_report.basis == "prior"
    assert reading.input_report.confidence == 0


@pytest.mark.parametrize(
    ("depleted", "obstructed", "label", "correction"),
    [
        (3, 0, "depletion", "nourish_rest"),
        (0, 3, "obstruction", "lighten_stimulate"),
        (2, 2, "mixed", None),
        (0, 0, "neither", None),
        (1, 0, "depletion", "nourish_rest"),
    ],
)
def test_each_label(
    store: Store, depleted: int, obstructed: int, label: str, correction: str | None
) -> None:
    log(store, "low_signs", fear=depleted, weakness=depleted, fog=obstructed)
    log(store, "low_signs", slow_start=obstructed)
    reading = classify_low(store, AT)
    assert reading.label == label
    got = reading.correction_class and reading.correction_class["id"]
    assert got == correction
    assert (reading.misread_cost is None) == (correction is None)
    assert reading.thresholds_mapping == "ours"
    assert reading.to_json()["at"] == AT.isoformat()


@pytest.mark.parametrize(
    ("depletion", "obstruction", "label"),
    [
        (None, 1.0, "unclear"),
        (1.0, None, "unclear"),
        (0.19, 0.19, "neither"),
        (0.2, 0.19, "unclear"),
        (0.33, 0.08, "depletion"),
        (0.32, 0.0, "unclear"),
        (0.33, 0.09, "unclear"),
        (0.08, 0.33, "obstruction"),
        (0.55, 0.3, "depletion"),
        (0.33, 0.33, "mixed"),
        (0.57, 0.33, "mixed"),
        (0.33, 0.32, "unclear"),
    ],
)
def test_threshold_edges(depletion: float | None, obstruction: float | None, label: str) -> None:
    assert _label(depletion, obstruction) == label


def test_value_is_the_window_maximum_with_its_evidence(store: Store) -> None:
    first = log(store, "low_signs", 5, fear=1)
    second = log(store, "low_signs", 2, fear=3)
    dry = log(store, "body_signs", dryness=2)
    log(store, "low_signs", 25, brooding=3)
    log(store, "low_signs", 0, dejection=3)
    reading = classify_low(store, AT)
    assert sign(reading, "fear") == {
        "id": "fear",
        "low": "dhatu_kshaya",
        "value": 1.0,
        "evidence": [first, second],
        "mapping": "ours",
    }
    assert sign(reading, "dryness")["value"] == pytest.approx(2 / 3)
    assert sign(reading, "dryness")["evidence"] == [dry]
    assert sign(reading, "brooding")["value"] is None
    assert sign(reading, "dejection")["value"] is None


def test_one_known_sign_gives_no_score_and_unknowns_lower_confidence(store: Store) -> None:
    log(store, "low_signs", fear=3)
    reading = classify_low(store, AT)
    assert reading.scores["dhatu_kshaya"] is None
    assert reading.input_report.confidence == pytest.approx(0.1)
    log(store, "low_signs", weakness=3)
    reading = classify_low(store, AT)
    assert reading.scores["dhatu_kshaya"] == 1.0
    assert reading.input_report.confidence == pytest.approx(0.2)
    assert {m.signal for m in reading.input_report.missing} == {
        "low_signs",
        "body_signs",
        "sleep",
    }


@pytest.mark.parametrize(("hours", "value"), [(6, 0.0), (7, 0.0), (8, 0.5), (9, 1.0), (11, 1.0)])
def test_oversleeping_against_the_usual_night(store: Store, hours: float, value: float) -> None:
    earlier = usual_nights(store, 7)
    last = sleep(store, hours)
    found = sign(classify_low(store, AT), "oversleeping")
    assert found["value"] == pytest.approx(value)
    assert found["evidence"][0] == last
    assert sorted(found["evidence"][1:]) == sorted(earlier)


def test_oversleeping_needs_seven_baseline_nights(store: Store) -> None:
    usual_nights(store, 6)
    sleep(store, 10)
    assert sign(classify_low(store, AT), "oversleeping")["value"] is None
    sleep(store, 7, days_ago=7)
    assert sign(classify_low(store, AT), "oversleeping")["value"] == 1.0


def test_days_without_sleep_are_skipped_and_old_nights_ignored(store: Store) -> None:
    for days_ago in (2, 5, 9, 13, 18, 22, 28):
        sleep(store, 8, days_ago=days_ago)
    sleep(store, 2, days_ago=29)
    sleep(store, 9)
    assert sign(classify_low(store, AT), "oversleeping")["value"] == pytest.approx(0.5)


def test_naps_and_unmeasured_ranges_give_no_duration(store: Store) -> None:
    usual_nights(store, 7)
    sleep(store, 12, nap=True)
    end = AT - timedelta(hours=2)
    store.record("sleep", {}, (end - timedelta(hours=11), end), "part_of_day", "manual", "UTC")
    log(store, "sleep", 3)
    assert sign(classify_low(store, AT), "oversleeping")["value"] is None


def test_oversleeping_is_unknown_without_a_night_in_the_window(store: Store) -> None:
    usual_nights(store, 8)
    assert sign(classify_low(store, AT), "oversleeping")["value"] is None


def test_drafts_and_retractions_are_ignored(store: Store) -> None:
    gone = log(store, "low_signs", fear=3, weakness=3)
    store.retract(gone)
    store.record("low_signs", {"fog": 3}, AT - timedelta(hours=1), "exact", "draft", "UTC")
    reading = classify_low(store, AT)
    assert all(s["value"] is None for s in reading.signs)
    assert reading.input_report.basis == "prior"


def test_at_must_be_aware(store: Store) -> None:
    with pytest.raises(ValueError):
        classify_low(store, datetime(2026, 3, 1))  # noqa: DTZ001
