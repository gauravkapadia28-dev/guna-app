"""Reading the signs of accumulation (Su. Sū. 21) from synthetic entries."""

from __future__ import annotations

from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

import pytest

from guna_engine.kriyakala import SanchayaReading, sanchaya_signs
from guna_engine.store import Store

ROOT = Path(__file__).resolve().parents[2]
AT = datetime(2026, 3, 1, 12, tzinfo=UTC)


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:")) as s:
        yield s


def log(store: Store, kind: str, hours_ago: float, **payload: Any) -> str:
    entry = store.record(kind, payload, AT - timedelta(hours=hours_ago), "exact", "manual", "UTC")
    return entry.entry_id


def sign(reading: SanchayaReading, dosha: str, sign_id: str) -> dict[str, Any]:
    return next(s for s in reading.doshas[dosha]["signs"] if s["id"] == sign_id)


def baseline(store: Store, field: str, value: int, count: int = 5) -> None:
    for number in range(count):
        log(store, "cravings", 100 + 24 * number, **{field: value})


def aversions(reading: SanchayaReading) -> dict[str, str]:
    return {d: sign(reading, d, "aversion_to_causes")["status"] for d in reading.doshas}


def test_package_copy_is_identical() -> None:
    source = ROOT / "data" / "classical" / "kriyakala.json"
    copy = ROOT / "engine" / "src" / "guna_engine" / "data" / "kriyakala.json"
    assert copy.read_bytes() == source.read_bytes()


def test_empty_store_is_all_unknown_on_the_prior(store: Store) -> None:
    reading = sanchaya_signs(store, AT)
    for dosha in reading.doshas.values():
        assert dosha["flag"] == "unknown"
        assert (dosha["present"], dosha["known"]) == (0, 0)
        assert all(s["status"] == "unknown" and s["reason"] for s in dosha["signs"])
    assert reading.input_report.basis == "prior"
    assert reading.input_report.confidence == 0


def test_each_dosha_holds_its_signs_with_sources(store: Store) -> None:
    reading = sanchaya_signs(store, AT)
    assert {d: [s["id"] for s in v["signs"]] for d, v in reading.doshas.items()} == {
        "vata": ["stiff_full_abdomen", "aversion_to_causes"],
        "pitta": ["yellowish_tinge", "low_warmth", "aversion_to_causes"],
        "kapha": ["heavy_limbs", "lassitude", "aversion_to_causes"],
    }
    for value in reading.doshas.values():
        for item in value["signs"]:
            assert item["field_mapping"] == "ours"
            assert item["dosha_mapping"] in {"ours", "classical"}
            assert item["source"].startswith("Suśruta")
    assert sign(reading, "pitta", "yellowish_tinge")["reason"] == "not_asked"


@pytest.mark.parametrize(
    ("dosha", "sign_id", "kind", "payload", "expected"),
    [
        ("vata", "stiff_full_abdomen", "body_signs", {"bloating": 1}, "absent"),
        ("vata", "stiff_full_abdomen", "body_signs", {"bloating": 2}, "present"),
        ("pitta", "low_warmth", "body_signs", {"thermal": -1}, "absent"),
        ("pitta", "low_warmth", "body_signs", {"thermal": -2}, "present"),
        ("pitta", "low_warmth", "body_signs", {"thermal": 3}, "absent"),
        ("kapha", "heavy_limbs", "body_signs", {"heaviness": 1}, "absent"),
        ("kapha", "heavy_limbs", "body_signs", {"heaviness": 2}, "present"),
        ("kapha", "lassitude", "mood_moment", {"mood": 0, "energy": -1}, "absent"),
        ("kapha", "lassitude", "mood_moment", {"mood": 0, "energy": -2}, "present"),
    ],
)
def test_direct_signs_and_their_edges(
    store: Store, dosha: str, sign_id: str, kind: str, payload: dict[str, int], expected: str
) -> None:
    entry_id = log(store, kind, 5, **payload)
    found = sign(sanchaya_signs(store, AT), dosha, sign_id)
    assert found["status"] == expected
    assert [e["entry_id"] for e in found["evidence"]] == [entry_id]


def test_the_extreme_value_in_the_window_decides(store: Store) -> None:
    log(store, "body_signs", 5, bloating=3, thermal=-3)
    log(store, "body_signs", 4, bloating=0, thermal=2)
    reading = sanchaya_signs(store, AT)
    assert sign(reading, "vata", "stiff_full_abdomen")["status"] == "present"
    assert sign(reading, "pitta", "low_warmth")["status"] == "present"


def test_a_field_not_logged_is_unknown_not_absent(store: Store) -> None:
    log(store, "body_signs", 5, dryness=1)
    reading = sanchaya_signs(store, AT)
    assert sign(reading, "vata", "stiff_full_abdomen")["reason"] == "not_logged"
    assert sign(reading, "kapha", "lassitude")["status"] == "unknown"


def test_entries_outside_the_window_are_ignored(store: Store) -> None:
    log(store, "body_signs", 73, bloating=3)
    log(store, "body_signs", 0, bloating=3)  # at ``at`` itself: the window is half-open
    log(store, "body_signs", -1, bloating=3)
    found = sign(sanchaya_signs(store, AT), "vata", "stiff_full_abdomen")
    assert found["status"] == "unknown"
    log(store, "body_signs", 72, bloating=3)
    assert sign(sanchaya_signs(store, AT), "vata", "stiff_full_abdomen")["status"] == "present"


def test_drafts_are_ignored(store: Store) -> None:
    when = AT - timedelta(hours=3)
    store.record("body_signs", {"bloating": 3}, when, "exact", "draft", "UTC")
    reading = sanchaya_signs(store, AT)
    assert sign(reading, "vata", "stiff_full_abdomen")["status"] == "unknown"
    assert reading.input_report.basis == "prior"


@pytest.mark.parametrize(
    ("field", "value", "doshas"),
    [
        ("warm_cool", -2, {"vata", "kapha"}),
        ("warm_cool", 2, {"pitta"}),
        ("heavy_light", -2, {"vata"}),
        ("heavy_light", 2, {"kapha"}),
        ("oily_dry", -2, {"vata"}),
        ("oily_dry", 2, {"kapha"}),
        ("still_moving", -2, {"vata", "pitta"}),
        ("still_moving", 2, {"kapha"}),
    ],
)
def test_every_aversion_row(store: Store, field: str, value: int, doshas: set[str]) -> None:
    baseline(store, field, 0)
    log(store, "cravings", 5, **{field: value})
    found = aversions(sanchaya_signs(store, AT))
    assert {d for d, status in found.items() if status == "present"} == doshas


def test_company_solitude_is_ignored(store: Store) -> None:
    baseline(store, "company_solitude", 0)
    log(store, "cravings", 5, company_solitude=2)
    assert set(aversions(sanchaya_signs(store, AT)).values()) == {"unknown"}


@pytest.mark.parametrize(("count", "expected"), [(4, "unknown"), (5, "present")])
def test_the_baseline_needs_five_values(store: Store, count: int, expected: str) -> None:
    baseline(store, "warm_cool", 0, count)
    log(store, "cravings", 5, warm_cool=2)
    found = sign(sanchaya_signs(store, AT), "pitta", "aversion_to_causes")
    assert found["status"] == expected
    assert found["reason"] == ("short_baseline" if expected == "unknown" else None)


def test_values_older_than_31_days_are_not_baseline(store: Store) -> None:
    baseline(store, "warm_cool", 0, 4)
    log(store, "cravings", 32 * 24, warm_cool=0)
    log(store, "cravings", 5, warm_cool=2)
    assert aversions(sanchaya_signs(store, AT))["pitta"] == "unknown"


@pytest.mark.parametrize(
    ("usual", "recent", "expected"),
    [
        (2, [2], "absent"),  # a lasting preference is not new
        (1, [2], "present"),  # shifted by exactly 1
        (0, [1], "present"),  # level exactly 1
        (0, [1, 0], "absent"),  # level 0.5
        (-2, [0], "absent"),  # moved toward neutral, not to the other side
    ],
)
def test_only_a_new_lean_counts(store: Store, usual: int, recent: list[int], expected: str) -> None:
    baseline(store, "warm_cool", usual)
    for number, value in enumerate(recent):
        log(store, "cravings", 5 + number, warm_cool=value)
    assert aversions(sanchaya_signs(store, AT))["pitta"] == expected


def test_flags(store: Store) -> None:
    log(store, "body_signs", 5, heaviness=2, bloating=0)
    log(store, "mood_moment", 5, mood=0, energy=-2)
    reading = sanchaya_signs(store, AT)
    assert reading.doshas["kapha"]["flag"] == "watch"
    assert reading.doshas["vata"]["flag"] == "unknown"  # one known sign
    baseline(store, "heavy_light", 0)
    log(store, "cravings", 5, heavy_light=0)
    reading = sanchaya_signs(store, AT)
    assert reading.doshas["vata"]["flag"] == "quiet"
    # Known: vata 2, pitta 0, kapha 3, of 8 signs.
    assert reading.input_report.confidence == pytest.approx(5 / 8)
