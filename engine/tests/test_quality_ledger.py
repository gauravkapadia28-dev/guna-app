"""The quality ledger, read from synthetic entries and a synthetic pack."""

from __future__ import annotations

import json
import math
import sys
import zoneinfo
from collections.abc import Iterator
from contextlib import closing
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

import pytest

from guna_engine import quality_ledger as ledger_module
from guna_engine.coverage import MissingInput
from guna_engine.items import Item, action_profile, fade_of
from guna_engine.quality_ledger import quality_reading
from guna_engine.rules import RuleSet, load_rules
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


def span(
    store: Store,
    kind: str,
    start: datetime,
    end: datetime,
    tz: str = "UTC",
    precision: str = "exact",
    **p: Any,
) -> str:
    return store.record(kind, p, (start, end), precision, "manual", tz).entry_id


def missing(reading: Any) -> set[tuple[str, str]]:
    return {(m.signal, m.reason) for m in reading.input_report.missing}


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
    log(store, "fresh_air", source="walk", minutes=30)
    log(store, "fresh_air", source="window", minutes=90)
    eat(store, "wheat", portion="overfull")
    span(store, "ac_fan", AT - timedelta(minutes=15), AT, device="fan")
    weights = sorted(c["weight_now"] for c in quality_reading(store, AT).contributions)
    assert weights == [0.25, 0.5, 1.5, 2.0]


@pytest.mark.parametrize(
    ("kind", "payload", "length", "precision", "reason"),
    [
        ("ac_fan", {"device": "ac"}, 0, "exact", "amount_unknown"),
        ("ac_fan", {"device": "ac"}, 30, "within_30min", "amount_unknown"),
        ("ac_fan", {"device": "ac"}, 300, "part_of_day", "amount_unknown"),
        ("ac_fan", {"device": "ac", "use": "on_and_off"}, 300, "exact", "amount_unknown"),
        ("fresh_air", {"source": "walk"}, 0, "exact", "amount_unknown"),
        ("sleep", {"nap": True}, 0, "exact", "amount_unknown"),
        ("sleep", {"nap": True}, 300, "part_of_day", "amount_unknown"),
        ("sleep", {"quality": 2}, 300, "part_of_day", "bedtime_unknown"),
        ("sleep", {"quality": 2}, 0, "exact", "bedtime_unknown"),
    ],
)
def test_an_unknown_amount_stays_unknown_and_the_entry_is_kept(
    store: Store,
    kind: str,
    payload: dict[str, Any],
    length: int,
    precision: str,
    reason: str,
) -> None:
    start = AT - timedelta(minutes=length)
    entry_id = span(store, kind, start, AT, precision=precision, **payload)
    reading = quality_reading(store, AT)
    assert reading.contributions == []
    assert set(reading.ledger.values()) == {0.0}
    assert reading.unquantified == [{"entry_id": entry_id, "kind": kind, "reason": reason}]
    assert (kind, reason) in missing(reading)


def test_a_from_to_with_approximate_ends_has_a_length(store: Store) -> None:
    span(store, "ac_fan", AT - 2 * HOUR, AT, precision="within_30min", device="ac")
    reading = quality_reading(store, AT)
    assert reading.ledger["cold_hot"] == 2.0
    assert reading.unquantified == []


def test_an_explicit_zero_is_an_answer_not_a_gap(store: Store) -> None:
    log(store, "fresh_air", source="walk", minutes=0)
    reading = quality_reading(store, AT)
    assert reading.contributions == []
    assert reading.unquantified == []
    assert ("fresh_air", "amount_unknown") not in missing(reading)


def test_a_rating_of_a_timed_night_does_not_ask_for_its_bedtime(store: Store) -> None:
    span(store, "sleep", AT - 8 * HOUR, AT)
    span(store, "sleep", AT - 8 * HOUR, AT, precision="part_of_day", quality=2)
    reading = quality_reading(store, AT)
    assert inputs_used(store) == ["late_night_awake"]
    assert reading.unquantified == []


def test_adding_the_length_later_restores_the_amount(store: Store) -> None:
    entry_id = log(store, "fresh_air", source="walk")
    assert quality_reading(store, AT).contributions == []
    store.edit(entry_id, {"payload": {"source": "walk", "minutes": 60}}, expected_version=1)
    reading = quality_reading(store, AT)
    assert [c["weight_now"] for c in reading.contributions] == [1.0]
    assert reading.unquantified == []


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


# --- The doṣa-action channel (ADR-005) ----------------------------------------------------


def synthetic_item(dominant: str | None = None, item_class: str = "food", **props: Any) -> Item:
    return Item("wheat", "Synthetic", item_class, props, dominant, {}, "own", ())


def tastes(*names: str) -> dict[str, Any]:
    return {"tastes": [{"taste": name, "strength": 1.0} for name in names]}


def push(dosha: str, direction: str) -> dict[str, Any]:
    return {"actions": [{"dosha": dosha, "direction": direction, "strength": 1.0}]}


def pushes(item: Item, rules: RuleSet | None = None) -> dict[tuple[str, str], float]:
    profile = action_profile(item, rules or load_rules("rules_dosha_mapping"))
    return {(p.prop, p.dosha): p.push for p in profile.pushes}


def use_item(monkeypatch: pytest.MonkeyPatch, item: Item | None = None, **tables: Any) -> None:
    changed = replace(ledger_module._tables(), **tables)
    if item:
        changed = replace(changed, items={item.id: item})
    monkeypatch.setattr(ledger_module, "_tables", lambda: changed)


def test_sweet_food_lowers_vata_and_pitta_and_raises_kapha(store: Store) -> None:
    eat(store, "cow_milk")  # sweet, with no taste exception
    reading = quality_reading(store, AT)
    assert reading.action == {"vata": -1.0, "pitta": -1.0, "kapha": 1.0}
    quality_only = quality_reading(store, AT, beta=0.0).loads
    for dosha, value in reading.action.items():
        assert reading.loads[dosha] == pytest.approx(quality_only[dosha] + value)
    assert {r["fade_class"] for r in reading.action_contributions} == {"taste"}
    assert {r["fade_basis"] for r in reading.action_contributions} == {"wide_default"}
    assert [c["fade_basis"] for c in reading.contributions] == ["wide_default"]


def test_starting_weights_come_from_the_override_order() -> None:
    item = synthetic_item(
        rasa=tastes("sweet"),
        vipaka={"value": "sweet"},
        virya={"value": "hot", "strength": 0.5},
    )
    got = pushes(item)
    assert got["rasa", "kapha"] == 1.0
    assert got["vipaka", "kapha"] == 1.5
    assert got["virya", "pitta"] == 1.0  # 2.0 at strength 0.5
    measure = synthetic_item(item_class="measure", dosha_action=push("vata", "lowers"))
    (only,) = action_profile(measure, load_rules("rules_dosha_mapping")).pushes
    assert (only.push, only.fade_class) == (-1.0, "effect")


def test_prabhava_replaces_other_pushes_on_the_doshas_it_names() -> None:
    item = synthetic_item(rasa=tastes("sweet"), prabhava=push("kapha", "lowers"))
    assert pushes(item) == {
        ("rasa", "vata"): -1.0,
        ("rasa", "pitta"): -1.0,
        ("prabhava", "kapha"): -1.0,
    }


def test_dominant_property_doubles_its_weight() -> None:
    item = synthetic_item("rasa", rasa=tastes("sweet"), vipaka={"value": "sweet"})
    assert pushes(item)["rasa", "kapha"] == 2.0
    assert pushes(item)["vipaka", "kapha"] == 1.5


def test_vipaka_fades_slower_than_rasa(store: Store, monkeypatch: pytest.MonkeyPatch) -> None:
    item = synthetic_item(rasa=tastes("sweet"), vipaka={"value": "sweet"})
    use_item(monkeypatch, replace(item, id="cow_milk"))  # no taste exception
    eat(store, "cow_milk")
    now = quality_reading(store, AT).action["kapha"]
    assert now == pytest.approx(2.5)
    later = quality_reading(store, AT + 12 * HOUR).action["kapha"]
    assert later == pytest.approx(math.exp(-4) + 1.5 * math.exp(-0.25))
    # Taste stops counting after 15 h; the post-digestive effect lasts to 240 h.
    last = quality_reading(store, AT + 240 * HOUR)
    assert [r["property"] for r in last.action_contributions] == ["vipaka"]
    assert quality_reading(store, AT + 241 * HOUR).action["kapha"] == 0.0


def test_fade_of_uses_the_prior_median_or_the_class_default() -> None:
    assert fade_of(synthetic_item(), "taste") == (3.0, "wide_default")
    prior = {"basis": "modern", "median_hours": 7, "low_hours": 2, "high_hours": 14}
    assert fade_of(replace(synthetic_item(), fade={"taste": prior}), "taste") == (7.0, "modern")


def test_food_without_ten_axis_qualities_can_still_push(store: Store) -> None:
    eat(store, "rock salt")
    reading = quality_reading(store, AT)
    assert reading.unprofiled == {"rock salt": 1}
    assert reading.action["pitta"] > 0


def test_missing_properties_are_listed(store: Store) -> None:
    eat(store, "wheat", "moon dust")
    reading = quality_reading(store, AT)
    assert reading.missing_properties == {"wheat": ["vipaka", "virya"]}
    assert reading.missing_rules == []
    assert "moon dust" in reading.unprofiled


def test_missing_rules_are_listed_not_zeroed(store: Store, monkeypatch: pytest.MonkeyPatch) -> None:
    eat(store, "wheat")
    log(store, "substance", substance="caffeine")
    full = load_rules("rules_dosha_mapping")
    no_taste = replace(full, rules=tuple(r for r in full.rules if r.kind != "taste_dosha"))
    use_item(monkeypatch, rules=no_taste, priors={})
    reading = quality_reading(store, AT)
    assert reading.missing_rules == ["fade_prior:caffeine", "taste_dosha:sweet"]
    assert reading.action_contributions == []
    use_item(monkeypatch, rules=None)
    assert "override_order" in quality_reading(store, AT).missing_rules


@pytest.mark.parametrize(("substance", "tau"), [("caffeine", 7), ("alcohol", 6)])
def test_substances_fade_by_the_modern_prior(store: Store, substance: str, tau: float) -> None:
    log(store, "substance", substance=substance)
    (row,) = quality_reading(store, AT + tau * HOUR).contributions
    assert row["weight_now"] == pytest.approx(math.exp(-1))
    assert row["fade_basis"] == "modern"


@pytest.fixture
def no_zone_data(monkeypatch: pytest.MonkeyPatch) -> Iterator[None]:
    """No system zone files and no ``tzdata`` package, as on the phone."""
    for name in ("tzdata", "tzdata.zoneinfo", "tzdata.zoneinfo.Asia"):
        monkeypatch.setitem(sys.modules, name, None)
    zoneinfo.reset_tzpath(to=[])
    zoneinfo.ZoneInfo.clear_cache()
    try:
        yield
    finally:
        zoneinfo.reset_tzpath()
        zoneinfo.ZoneInfo.clear_cache()


def test_unreadable_time_zone_is_unknown_not_zero(store: Store, no_zone_data: None) -> None:
    start = datetime(2026, 2, 28, 20, tzinfo=UTC)  # 01:30 in Asia/Kolkata
    for days_back in (0, 1):
        began = start - timedelta(days=days_back)
        span(store, "sleep", began, began + 6 * HOUR, "Asia/Kolkata")
    eat(store, "wheat", hours_ago=1)
    reading = quality_reading(store, AT)
    assert "late_night_awake" not in [c["input"] for c in reading.contributions]
    report = reading.input_report
    assert [m.reason for m in report.missing if m.reason == "tz_unreadable"] == ["tz_unreadable"]
    assert MissingInput("sleep", "tz_unreadable", 0.0) in report.missing
    assert report.confidence == pytest.approx(0.5)


def test_unreadable_time_zone_matters_only_for_late_nights(
    store: Store, no_zone_data: None
) -> None:
    span(store, "sleep", AT - 3 * HOUR, AT - 2 * HOUR, "Asia/Kolkata", nap=True)
    eat(store, "wheat", hours_ago=1)
    report = quality_reading(store, AT).input_report
    assert all(m.reason != "tz_unreadable" for m in report.missing)
    assert report.confidence == 1.0


def test_late_night_fades_as_sleep_loss(store: Store) -> None:
    span(store, "sleep", AT - 8 * HOUR, AT)  # starts 04:00 UTC: six hours past 22:00
    (row,) = quality_reading(store, AT + 48 * HOUR).contributions
    assert row["weight_now"] == pytest.approx(6 * math.exp(-1))
    assert row["fade_basis"] == "modern"


def taste_pushes(store: Store) -> dict[str, float]:
    """Doṣa -> the summed taste push of the reading."""
    totals: dict[str, float] = {}
    for row in quality_reading(store, AT).action_contributions:
        if row["property"] == "rasa":
            totals[row["dosha"]] = totals.get(row["dosha"], 0.0) + row["push_now"]
    return totals


def lacked(store: Store) -> set[str]:
    missing = quality_reading(store, AT).input_report.missing
    return {m.signal for m in missing if m.signal.startswith("item_")}


def test_taste_exception_drops_only_the_named_push(store: Store) -> None:
    eat(store, "wheat")
    reading = quality_reading(store, AT)
    assert taste_pushes(store) == {"vata": -1.0, "pitta": -1.0}
    assert reading.action["kapha"] == 0
    assert reading.rules_used == ["taste_exception_sweet_kapha"]
    assert reading.to_json()["rules_used"] == reading.rules_used


def test_cows_milk_keeps_its_kapha_push(store: Store) -> None:
    eat(store, "cow_milk")
    assert taste_pushes(store)["kapha"] > 0
    assert quality_reading(store, AT).rules_used == []
    assert lacked(store) == set()


def test_another_tastes_push_on_the_same_dosha_stays(store: Store) -> None:
    eat(store, "green_gram")
    # Astringent still lowers kapha; the dropped sweet push is not reversed.
    assert taste_pushes(store)["kapha"] == -1.0


def test_unrecorded_age_keeps_the_push(store: Store) -> None:
    eat(store, "barley")
    # Sweet raises kapha and astringent lowers it: both stand.
    assert taste_pushes(store)["kapha"] == 0
    assert quality_reading(store, AT).rules_used == []
    assert lacked(store) == {"item_aged"}


def test_unaged_shali_rice_keeps_the_kapha_push(store: Store) -> None:
    # Ca. Sū. 27.10: śītā rase vipāke ca madhurāḥ, sweet in taste.
    eat(store, "shali_rice")
    assert taste_pushes(store)["kapha"] > 0
    assert lacked(store) == {"item_aged"}


def test_unmatched_untagged_food_reports_identity(store: Store) -> None:
    eat(store, "wheat", "mystery stew")
    assert lacked(store) == {"item_identity"}
    assert quality_reading(store, AT).rules_used == ["taste_exception_sweet_kapha"]


def test_entry_tags_count_for_a_single_item(store: Store) -> None:
    eat(store, "cow_milk", ingredient_tags=["sugar"])
    assert "kapha" not in taste_pushes(store)


def test_entry_tags_are_not_spread_over_several_items(store: Store) -> None:
    eat(store, "cow_milk", "mystery stew", ingredient_tags=["sugar"])
    assert taste_pushes(store)["kapha"] > 0


def test_faded_taste_applies_no_exception(store: Store) -> None:
    eat(store, "barley", "wheat", "mystery stew", hours_ago=40)
    assert quality_reading(store, AT).rules_used == []
    assert lacked(store) == set()


# --- Malformed legacy food history (Review B) ---------------------------------------------


def _seed_legacy_food(
    store: Store, entry_id: str, payload: dict[str, Any], hours_ago: float = 1
) -> None:
    from guna_engine.store.common import fmt

    when = fmt(AT - hours_ago * HOUR)
    store._conn.execute(
        "INSERT INTO entry_versions ("
        "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
        "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
        "source_modified_at, source_origin, draft_incomplete, retract_reason"
        ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            entry_id,
            1,
            "food",
            json.dumps(payload, separators=(",", ":")),
            when,
            when,
            "exact",
            "UTC",
            when,
            None,
            0,
            "passive",
            1,
            0,
            None,
            None,
            None,
            0,
            None,
        ),
    )


def test_malformed_legacy_food_null_item_and_bogus_portion_is_skipped(store: Store) -> None:
    _seed_legacy_food(store, "legacy-null-bogus", {"items": [None], "portion": "bogus"})
    reading = quality_reading(store, AT)
    assert reading.contributions == []
    assert reading.action_contributions == []
    assert reading.unprofiled == {}
    assert set(reading.loads.values()) == {0.0}
    assert reading.input_report.confidence == pytest.approx(ledger_module.NO_FOOD_FACTOR)
    assert all(u.signal != "food" for u in reading.input_report.used)


@pytest.mark.parametrize(
    "payload",
    [
        {},
        {"items": "not-a-list", "portion": 123},
        {"items": [], "portion": "usual"},
        {"items": ["   "], "portion": "usual"},
        {"items": ["wheat", 42], "portion": "usual"},
        {"items": ["wheat"], "portion": "bogus"},
        {"items": ["wheat"], "portion": None},
        {"items": ["wheat"]},
        {"items": ["shali_rice"]},
        {"items": [None], "portion": "bogus", "temperature": "hot"},
    ],
)
def test_malformed_legacy_food_variants_are_skipped(store: Store, payload: dict[str, Any]) -> None:
    _seed_legacy_food(store, "legacy-bad", payload)
    reading = quality_reading(store, AT)
    assert reading.contributions == []
    assert reading.action_contributions == []
    assert reading.unprofiled == {}
    assert set(reading.loads.values()) == {0.0}
    assert reading.input_report.confidence == pytest.approx(ledger_module.NO_FOOD_FACTOR)


def test_malformed_legacy_food_missing_portion_leaves_ledger_and_confidence_unchanged(
    store: Store,
) -> None:
    eat(store, "shali_rice", hours_ago=2, portion="usual")
    clean = quality_reading(store, AT)

    _seed_legacy_food(store, "legacy-omitted", {"items": ["shali_rice"]}, hours_ago=1)
    actual = quality_reading(store, AT)
    assert actual.ledger == clean.ledger
    assert actual.loads == clean.loads
    assert actual.action == clean.action
    assert actual.contributions == clean.contributions
    assert actual.action_contributions == clean.action_contributions
    assert actual.unprofiled == clean.unprofiled
    assert actual.input_report.confidence == pytest.approx(clean.input_report.confidence)
    assert actual.input_report == clean.input_report


def test_malformed_legacy_food_mixed_with_valid_manual_meal(store: Store) -> None:
    _seed_legacy_food(store, "legacy-1", {"items": [None], "portion": "bogus"}, hours_ago=1)
    _seed_legacy_food(store, "legacy-2", {}, hours_ago=1)
    _seed_legacy_food(store, "legacy-3", {"items": "not-a-list", "portion": 123}, hours_ago=1)
    eat(store, "wheat", hours_ago=2, portion="large")

    with closing(Store(":memory:")) as clean:
        eat(clean, "wheat", hours_ago=2, portion="large")
        expected = quality_reading(clean, AT)

    actual = quality_reading(store, AT)
    assert actual.ledger == expected.ledger
    assert actual.loads == expected.loads
    assert actual.action == expected.action
    assert [(c["input"], c["weight_now"], c["fade_basis"]) for c in actual.contributions] == [
        (c["input"], c["weight_now"], c["fade_basis"]) for c in expected.contributions
    ]
    assert [
        (r["input"], r["property"], r["dosha"], r["push_now"], r["fade_class"], r["fade_basis"])
        for r in actual.action_contributions
    ] == [
        (r["input"], r["property"], r["dosha"], r["push_now"], r["fade_class"], r["fade_basis"])
        for r in expected.action_contributions
    ]
    assert actual.unprofiled == expected.unprofiled
    assert actual.input_report.confidence == pytest.approx(expected.input_report.confidence)


# --- Meal precision rules before ledger/confidence (Review C §3) --------------------------


def test_imprecise_food_entries_contribute_zero_to_ledger_action_and_confidence(
    store: Store,
) -> None:
    store.record(
        "food",
        {"items": ["shali_rice", "moon dust"], "portion": "large", "processing": ["fried"]},
        (AT - 3 * HOUR, AT),
        "part_of_day",
        "manual",
        "UTC",
    )
    store.record(
        "food",
        {"items": ["cow_milk"], "portion": "overfull", "processing": ["fried"]},
        (AT - timedelta(minutes=30), AT),
        "within_30min",
        "manual",
        "UTC",
    )
    reading = quality_reading(store, AT)
    assert reading.contributions == []
    assert reading.action_contributions == []
    assert reading.unprofiled == {}
    assert reading.missing_properties == {}
    assert reading.rules_used == []
    assert set(reading.loads.values()) == {0.0}
    assert set(reading.action.values()) == {0.0}
    assert reading.input_report.confidence == pytest.approx(ledger_module.NO_FOOD_FACTOR)
    assert all(u.signal != "food" for u in reading.input_report.used)
    assert any(
        m.signal == "food" and m.reason == "not_logged" for m in reading.input_report.missing
    )
    assert reading.input_report.basis == "prior"

    # Another kind with a known length still contributes normally.
    span(store, "ac_fan", AT - 2 * HOUR, AT, device="ac")
    with_ac = quality_reading(store, AT)
    assert with_ac.ledger["cold_hot"] == pytest.approx(2.0)
    assert all(u.signal != "food" for u in with_ac.input_report.used)
    assert with_ac.input_report.confidence == pytest.approx(ledger_module.NO_FOOD_FACTOR)

    # Exact food control contributes normally alongside imprecise entries.
    eat(store, "cow_milk", hours_ago=1, portion="usual")
    with_exact = quality_reading(store, AT)
    assert any(c["input"] == "cow_milk" for c in with_exact.contributions)
    assert any(r["input"] == "cow_milk" for r in with_exact.action_contributions)
    assert with_exact.action["kapha"] > 0
    assert any(u.signal == "food" for u in with_exact.input_report.used)
    assert with_exact.input_report.confidence == pytest.approx(1.0)
