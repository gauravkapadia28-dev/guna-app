"""Selective repeat/vary expansion (W2-5): one ordinary, one exception, one ambiguous case
per area, checked against the real engine readers. Synthetic data only."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from guna_engine import agni, exposures, night_hr, quality_ledger, seasons
from guna_engine.kinds import PayloadError, validate
from guna_engine.sleep_bouts import sleep_awakenings
from guna_engine.store import Store

REPO_ROOT = Path(__file__).resolve().parents[2]
START = datetime(2030, 1, 5, 12, 0, tzinfo=UTC)


def _store(tmp_path: Path, name: str = "x.db") -> Store:
    return Store(str(tmp_path / name))


def _record(store: Store, kind: str, payload: dict, at: datetime = START):
    return store.record(kind, payload, at, "exact", "manual", "UTC")


def test_other_food_differences_use_existing_fields(tmp_path) -> None:
    ordinary = {
        "items": ["Dish 1"],
        "portion": "usual",
        "temperature": "warm",
        "processing": ["boiled"],
        "ingredient_tags": ["milk"],
    }
    exception = ordinary | {"portion": "large", "temperature": "cold"}
    ambiguous = {"items": ["Dish 1"], "portion": "usual", "amount": "oilier"}
    validate("food", ordinary)
    validate("food", exception)
    validate("food", ambiguous)
    assert "processing" not in ambiguous
    assert quality_ledger._portion_weight(ordinary) == 1.0
    assert quality_ledger._portion_weight(exception) == 1.5

    with _store(tmp_path) as store:
        meal = _record(store, "food", exception)
        rows = exposures.exposures(
            store, START - timedelta(hours=1), START + timedelta(hours=1), "UTC"
        ).rows
        assert [r.dose for r in rows if r.kind == "food" and r.name == "Dish 1"] == [1.5]
        assert meal.payload["temperature"] == "cold"


def test_exercise_effort_is_explicit_never_inferred(tmp_path) -> None:
    ordinary = {"type": "walk", "intensity": "light", "minutes": 25}
    exception = {"type": "walk", "intensity": "vigorous"}
    validate("exercise", ordinary)
    validate("exercise", exception)
    with pytest.raises(PayloadError):
        validate("exercise", {"type": "walk", "intensity": "harder than usual"})
    with pytest.raises(PayloadError):
        validate("exercise", {"type": "walk"})

    with _store(tmp_path, "light.db") as light, _store(tmp_path, "hard.db") as hard:
        _record(light, "exercise", ordinary)
        _record(hard, "exercise", exception)
        at = START + timedelta(hours=1)
        light_reading = quality_ledger.quality_reading(light, at)
        hard_reading = quality_ledger.quality_reading(hard, at)
        assert any(
            str(c.get("input", "")).startswith("exercise") for c in light_reading.contributions
        )
        assert light_reading.loads != hard_reading.loads


def test_short_practice_amount_does_not_alter_habits(tmp_path) -> None:
    done = {"measure_id": "practice-1", "status": "done", "amount": 10, "unit": "min"}
    skipped = {"measure_id": "practice-1", "status": "skipped"}
    validate("measure_log", done)
    validate("measure_log", skipped)
    from guna_engine.habituation import counts_as_done

    with _store(tmp_path) as store:
        a = _record(store, "measure_log", done)
        b = _record(store, "measure_log", skipped, START + timedelta(days=1))
        assert counts_as_done(a) and not counts_as_done(b)
        rows = exposures.exposures(
            store, START - timedelta(hours=1), START + timedelta(days=2), "UTC"
        ).rows
        measure_rows = [r for r in rows if r.kind == "measure"]
        assert len(measure_rows) == 1 and measure_rows[0].dose in (1.0,)
        assert measure_rows[0].item_id == "practice-1"


def test_sleep_keeps_interval_quality_and_bouts_separate(tmp_path) -> None:
    start, end = START - timedelta(hours=8), START
    bout = (START - timedelta(hours=4), START - timedelta(hours=3, minutes=50))
    payload = {
        "quality": 4,
        "nap": False,
        "awakenings": 2,
        "wake_bouts": [
            {
                "start": bout[0].strftime("%Y-%m-%dT%H:%M:%SZ"),
                "end": bout[1].strftime("%Y-%m-%dT%H:%M:%SZ"),
                "from": "manual",
            }
        ],
    }
    validate("sleep", payload)
    validate("sleep", {"quality": 3})  # "restless" alone leaves awakenings/bouts absent
    with _store(tmp_path) as store:
        entry = store.record("sleep", payload, (start, end), "exact", "manual", "UTC")
        assert sleep_awakenings(entry) == 2
        assert night_hr._wake_minutes(entry) == 10
        plain = _record(store, "sleep", {"quality": 3}, START + timedelta(hours=1))
        assert plain.payload.get("awakenings") is None
        assert night_hr._wake_minutes(plain) == 0


def test_mood_mind_body_and_bowel_use_anchored_fields(tmp_path) -> None:
    validate("mood_moment", {"mood": 1, "energy": -1})
    with pytest.raises(PayloadError):
        validate("mood_moment", {"mood": 1})
    with pytest.raises(PayloadError):
        validate("body_signs", {})
    validate("bowel", {"bristol": 6, "strain": True})
    validate("note", {"text": "Restless and a bit foggy"})

    with _store(tmp_path) as store:
        body = _record(store, "body_signs", {"heaviness": 2, "thirst": 3})
        bowel = _record(store, "bowel", {"bristol": 2, "gas": True}, START + timedelta(hours=1))
        note = _record(
            store, "note", {"text": "Restless and a bit foggy"}, START + timedelta(hours=2)
        )
        window = {"food": [], "food_after": [], "bowel": [bowel], "body_signs": [body]}
        assert agni._body(window, "heaviness") == [2]
        assert agni._hard_or_gas(window)[1]["vishama"] > 0
        assert note.kind == "note" and note.payload == {"text": "Restless and a bit foggy"}
        assert not store.current("mood_moment")


def test_substances_and_medicines_keep_units_and_confirmation(tmp_path) -> None:
    alcohol = {"substance": "alcohol", "volume_ml": 330, "abv_percent": 5, "stomach": "empty"}
    coffee = {"substance": "caffeine", "amount": 1, "unit": "cup"}
    validate("substance", alcohol)
    validate("substance", coffee)
    assert exposures.alcohol_grams(alcohol) == pytest.approx(330 * 5 / 100 * 0.789)
    assert exposures.alcohol_grams({"substance": "alcohol"}) is None  # unknown, not zero
    assert "caffeine_mg" not in coffee
    skipped = {"medicine_id": "med-1", "taken": False, "skip_reason": "forgot"}
    validate("medicine_dose", skipped)
    with _store(tmp_path) as store:
        _record(store, "medicine_dose", {"medicine_id": "med-1", "taken": True, "amount": 1})
        _record(store, "substance", coffee, START + timedelta(hours=1))
        assert store.profile_items("medicines") == []  # a dose never edits the profile
        rows = exposures.exposures(
            store, START - timedelta(hours=1), START + timedelta(hours=2), "UTC"
        ).rows
        assert any(r.kind == "substance" and r.item_id == "caffeine" and r.dose == 1 for r in rows)


def test_environment_stays_and_seasons_keep_scope(tmp_path) -> None:
    validate("fresh_air", {"source": "walk", "minutes": 20})
    validate("company", {"with": "friends", "minutes": 45})
    validate("stay", {"land": "dry", "company": "alone"})
    validate("body_signs", {"thermal": 2})
    validate("ac_fan", {"device": "ac", "setting_c": 24})
    day = datetime(2030, 1, 5, tzinfo=UTC).date()
    with _store(tmp_path) as store:
        _record(store, "season_mark", {"season": "grishma"}, START)
        on_day = seasons.season_on(store, day)
        assert on_day.season == "grishma" and on_day.source == "mark"


def test_links_and_private_events_are_resolved_locally(tmp_path) -> None:
    public = json.loads(
        (
            REPO_ROOT / "data" / "generated" / "recording" / "public_extraction_schema.json"
        ).read_text(encoding="utf-8")
    )
    ids = {k["id"] for k in public["kinds"]}
    assert {"sexual_activity", "libido", "note"}.isdisjoint(ids)
    with _store(tmp_path) as store:
        note = _record(store, "note", {"text": "Not a meal"})
        with pytest.raises(PayloadError):
            _record(store, "food_after", {"meal": note.entry_id, "effects": ["heavy"]})
        with pytest.raises(PayloadError):
            _record(store, "food_after", {"meal": "missing", "effects": ["heavy"]})
        meal = _record(store, "food", {"items": ["Dish 1"], "portion": "usual"})
        _record(store, "food_after", {"meal": meal.entry_id, "effects": ["heavy"]})
        hunch = _record(
            store,
            "hunch",
            {"target": "other_sign", "confidence": 2, "check_by": "2030-01-06"},
            START + timedelta(hours=1),
        )
        outcome = _record(
            store,
            "hunch_outcome",
            {"hunch": hunch.entry_id, "happened": True},
            START + timedelta(days=2),
        )
        assert outcome.payload["hunch"] == hunch.entry_id
