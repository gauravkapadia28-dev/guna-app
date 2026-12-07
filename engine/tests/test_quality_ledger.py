"""The quality ledger, read from synthetic entries and a synthetic pack."""

from __future__ import annotations

import json
import math
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

import pytest

from guna_engine import quality_ledger as ledger_module
from guna_engine.quality_ledger import quality_reading
from guna_engine.store import Store

ROOT = Path(__file__).resolve().parents[2]
AT = datetime(2026, 3, 1, 12, tzinfo=UTC)
HOUR = timedelta(hours=1)


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:")) as s:
        yield s


def log(store: Store, kind: str, hours_ago: float = 0, **payload: Any) -> str:
    when = AT - hours_ago * HOUR
    return store.record(kind, payload, when, "exact", "manual", "UTC").entry_id


def span(store: Store, kind: str, start: datetime, end: datetime, tz: str = "UTC", **p: Any) -> str:
    return store.record(kind, p, (start, end), "part_of_day", "manual", tz).entry_id


def eat(store: Store, *items: str, hours_ago: float = 0, **payload: Any) -> str:
    payload.setdefault("portion", "usual")
    return log(store, "food", hours_ago, items=list(items), **payload)


def inputs_used(store: Store) -> list[str]:
    return [c["input"] for c in quality_reading(store, AT).contributions]


@pytest.mark.parametrize(
    "name", ["qualities", "dosha_qualities", "foods_ca_su_27", "input_qualities"]
)
def test_package_copy_is_identical(name: str) -> None:
    source = ROOT / "data" / "classical" / f"{name}.json"
    copy = ROOT / "engine" / "src" / "guna_engine" / "data" / f"{name}.json"
    assert copy.read_bytes() == source.read_bytes()


def test_signatures() -> None:
    assert len([v for v in ledger_module._raw_signature("vata").values() if v]) == 7
    pitta = ledger_module._raw_signature("pitta")
    assert abs(pitta["unctuous_dry"]) == 0.5 * abs(pitta["cold_hot"])
    for dosha in ledger_module.DOSHAS:
        assert math.hypot(*ledger_module._signature(dosha).values()) == pytest.approx(1)


def test_ac_hours_fade_and_cutoff(store: Store) -> None:
    span(store, "ac_fan", AT - 2 * HOUR, AT, device="ac")
    reading = quality_reading(store, AT)
    assert reading.ledger["cold_hot"] == 2.0
    # AC is cold 1, dry 0.5, mobile 0.5, and vāta has all three at 1 of 7 unit axes.
    assert reading.loads["vata"] == pytest.approx(4 / math.sqrt(7))
    later = quality_reading(store, AT + 6 * HOUR)
    assert later.ledger["cold_hot"] == pytest.approx(2 * math.exp(-1))
    assert quality_reading(store, AT + 30 * HOUR).ledger["cold_hot"] > 0
    assert quality_reading(store, AT + 30 * HOUR + timedelta(seconds=1)).ledger["cold_hot"] == 0
    assert quality_reading(store, AT - HOUR).ledger["cold_hot"] == 0


def test_when_matching(store: Store) -> None:
    span(store, "sleep", AT - 9 * HOUR, AT - HOUR)  # no nap field: counts as a night
    assert inputs_used(store) == ["late_night_awake"]
    log(store, "substance", substance="cannabis")
    eat(store, "moon dust", processing=["fried"])
    assert sorted(inputs_used(store)) == ["food_fried", "late_night_awake"]


@pytest.mark.parametrize(
    ("local_start", "hours"),
    [((1, 1, 30), 3.5), ((28, 23, 0), 1.0), ((28, 21, 0), 0.0)],
)
def test_hours_awake_after_uses_the_entry_time_zone(
    store: Store, local_start: tuple[int, int, int], hours: float
) -> None:
    day, hour, minute = local_start
    month = 3 if day == 1 else 2
    offset = timedelta(hours=5, minutes=30)  # Asia/Kolkata
    start = datetime(2026, month, day, hour, minute, tzinfo=UTC) - offset
    span(store, "sleep", start, start + 6 * HOUR, "Asia/Kolkata")
    reading = quality_reading(store, start + 6 * HOUR)
    assert [c["weight_now"] for c in reading.contributions] == ([hours] if hours else [])


def test_amounts(store: Store) -> None:
    log(store, "fresh_air", source="walk")
    log(store, "fresh_air", source="window", minutes=90)
    eat(store, "wheat", portion="overfull")
    span(store, "ac_fan", AT, AT, device="fan")
    weights = sorted(c["weight_now"] for c in quality_reading(store, AT).contributions)
    assert weights == [0.25, 0.5, 1.5, 2.0]


def test_food_items_share_the_portion(store: Store) -> None:
    eat(store, " WHEAT ", "sali", portion="large")  # "sali" matches śāli without marks
    reading = quality_reading(store, AT)
    assert {c["input"]: c["weight_now"] for c in reading.contributions} == {
        "wheat": 0.75,
        "shali_rice": 0.75,
    }
    assert reading.unprofiled == {}


def test_dish_splits_by_share(store: Store) -> None:
    dish = {
        "id": "synthetic-bowl",
        "name": "Synthetic Bowl",
        "ingredients": [
            {"item": "wheat", "share": 0.5},
            {"item": "ghee", "share": 0.25},
            {"item": "moon dust", "share": 0.25},
        ],
    }
    store.put_profile_item("dishes", dish["id"], dish)
    eat(store, "synthetic bowl")
    reading = quality_reading(store, AT)
    assert {c["input"]: c["weight_now"] for c in reading.contributions} == {
        "dish:synthetic-bowl/wheat": 0.5,
        "dish:synthetic-bowl/ghee": 0.25,
    }
    assert reading.ledger["heavy_light"] == 0.5
    assert reading.unprofiled == {"moon dust": 1}


def test_unprofiled_items_lower_confidence(store: Store) -> None:
    eat(store, "wheat", "moon dust", hours_ago=1)
    eat(store, "rock salt", hours_ago=2)  # named by Caraka, but on none of the ten axes
    reading = quality_reading(store, AT)
    assert reading.unprofiled == {"moon dust": 1, "rock salt": 1}
    assert reading.input_report.confidence == pytest.approx(0.25)


def test_no_food_halves_confidence(store: Store) -> None:
    log(store, "substance", 1, substance="caffeine")
    report = quality_reading(store, AT).input_report
    assert report.confidence == 0.5
    assert report.basis == "data"


def test_drafts_and_retracted_entries_are_ignored(store: Store) -> None:
    store.record("food", {"items": ["wheat"], "portion": "usual"}, AT, "exact", "draft", "UTC")
    store.retract(eat(store, "ghee"))
    reading = quality_reading(store, AT)
    assert reading.contributions == []
    assert set(reading.loads.values()) == {0.0}


def test_axis_weights_change_loads_not_the_ledger(store: Store) -> None:
    span(store, "ac_fan", AT - 2 * HOUR, AT, device="ac")
    plain = quality_reading(store, AT)
    weighted = quality_reading(store, AT, {"cold_hot": 0.0})
    assert weighted.ledger == plain.ledger
    assert weighted.loads["vata"] == pytest.approx(plain.loads["vata"] / 2)
    with pytest.raises(ValueError):
        quality_reading(store, AT, {"cold": 1.0})


def test_contributions_are_the_ten_largest(store: Store) -> None:
    for hours_ago in range(12):
        eat(store, "wheat", hours_ago=hours_ago)
    weights = [c["weight_now"] for c in quality_reading(store, AT).contributions]
    assert len(weights) == 10
    assert weights == sorted(weights, reverse=True)


def test_empty_store_is_the_prior(store: Store) -> None:
    reading = quality_reading(store, AT)
    assert set(reading.loads.values()) == {0.0}
    assert reading.input_report.basis == "prior"
    assert {m.signal for m in reading.input_report.missing} == set(ledger_module.INPUT_KINDS)
    assert json.loads(json.dumps(reading.to_json()))["at"] == AT.isoformat()


def test_at_must_be_aware(store: Store) -> None:
    with pytest.raises(ValueError):
        quality_reading(store, AT.replace(tzinfo=None))
