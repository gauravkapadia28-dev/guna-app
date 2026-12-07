"""Tests for the doṣa clock (Aṣṭāṅga Hṛdaya, Sūtrasthāna 1.8)."""

import json
from pathlib import Path

import pytest

from guna_engine.dosha_clock import ORDER, dosha_of_digestion, dosha_of_time

REPO_ROOT = Path(__file__).resolve().parents[2]
DATA_FILE = REPO_ROOT / "data" / "classical" / "dosha_clock.json"


def test_data_file_loads_and_matches_order() -> None:
    data = json.loads(DATA_FILE.read_text(encoding="utf-8"))
    assert data["version"] == 1
    assert data["order"] == list(ORDER)
    assert [cycle["id"] for cycle in data["cycles"]] == ["day", "night", "digestion", "life"]


@pytest.mark.parametrize(
    ("minute", "expected"),
    [
        (360, "kapha"),
        (599, "kapha"),
        (600, "pitta"),
        (839, "pitta"),
        (840, "vata"),
        (1079, "vata"),
        (1080, "kapha"),
        (1319, "kapha"),
        (1320, "pitta"),
        (1439, "pitta"),
        (0, "pitta"),
        (119, "pitta"),
        (120, "vata"),
        (359, "vata"),
    ],
)
def test_dosha_of_time_sunrise_360_sunset_1080(minute: int, expected: str) -> None:
    assert dosha_of_time(minute, 360, 1080) == expected


@pytest.mark.parametrize(
    ("minute", "expected"),
    [
        (633, "kapha"),
        (634, "pitta"),
        (1346, "kapha"),
        (1347, "pitta"),
        (153, "pitta"),
        (154, "vata"),
    ],
)
def test_dosha_of_time_sunrise_400_sunset_1100(minute: int, expected: str) -> None:
    assert dosha_of_time(minute, 400, 1100) == expected


def test_dosha_of_time_none_when_sunrise_or_sunset_unknown() -> None:
    assert dosha_of_time(700, None, 1080) is None
    assert dosha_of_time(700, 360, None) is None


@pytest.mark.parametrize(
    ("elapsed", "expected"),
    [
        (0, "kapha"),
        (79.9, "kapha"),
        (80, "pitta"),
        (160, "vata"),
        (239, "vata"),
        (240, None),
        (300, None),
    ],
)
def test_dosha_of_digestion_total_240(elapsed: float, expected: str | None) -> None:
    assert dosha_of_digestion(elapsed, 240) == expected


@pytest.mark.parametrize("minute", [1440, -1, float("nan")])
def test_dosha_of_time_rejects_bad_minute(minute: float) -> None:
    with pytest.raises(ValueError):
        dosha_of_time(minute, 360, 1080)


def test_dosha_of_time_rejects_sunrise_after_sunset() -> None:
    with pytest.raises(ValueError):
        dosha_of_time(700, 1080, 360)


def test_dosha_of_time_rejects_sunrise_equal_sunset() -> None:
    with pytest.raises(ValueError):
        dosha_of_time(700, 600, 600)


def test_dosha_of_time_rejects_out_of_range_sunrise() -> None:
    with pytest.raises(ValueError):
        dosha_of_time(700, -5, 1080)


def test_dosha_of_digestion_rejects_zero_total() -> None:
    with pytest.raises(ValueError):
        dosha_of_digestion(0, 0)


def test_dosha_of_digestion_rejects_negative_elapsed() -> None:
    with pytest.raises(ValueError):
        dosha_of_digestion(-1, 240)
