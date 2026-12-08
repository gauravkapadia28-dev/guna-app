"""Habituation counts and the quarter-step pace (#114). Synthetic data only."""

from datetime import UTC, date, datetime, timedelta

import pytest

from guna_engine.habituation import (
    counts_as_done,
    current_step,
    habit,
    set_touch_ceiling,
    start_change,
    taste_habit,
    touch_use,
)
from guna_engine.items import load_items
from guna_engine.store import Store

NOW = datetime(2030, 3, 1, 12, tzinfo=UTC)
DAY = timedelta(days=1)
ITEM = "abhyanga"


@pytest.fixture
def store(tmp_path):
    found = Store(str(tmp_path / "g.db"))
    yield found
    found.close()


def log(store, days_ago, status="done", measure_id=ITEM, **extra):
    payload = {"measure_id": measure_id, "status": status, **extra}
    return store.record("measure_log", payload, NOW - days_ago * DAY, "exact", "manual", "UTC")


def eat(store, days_ago, *items):
    payload = {"items": list(items), "portion": "usual"}
    return store.record("food", payload, NOW - days_ago * DAY, "exact", "manual", "UTC")


def test_no_entries_is_unknown_and_loosens_nothing(store):
    found = habit(store, ITEM, NOW)
    assert (found.level, found.established, found.last) == (None, None, None)
    assert found.acute_penalty_factor == 1.0
    assert found.input_report.basis == "prior"
    assert found.input_report.missing[0].reason == "not_logged"


def test_use_lowers_the_acute_penalty_only(store):
    for day in range(14):
        log(store, day)
    found = habit(store, ITEM, NOW)
    assert (found.count, found.days, found.level, found.established) == (14, 14, 0.5, True)
    assert found.acute_penalty_factor == 0.75
    assert found.long_run_cost_factor == 1.0
    assert found.last == NOW


def test_only_logged_skips_show_it_is_not_a_habit(store):
    log(store, 1)
    assert habit(store, ITEM, NOW).established is None
    for day in range(2, 20):
        log(store, day, "not_done")
    assert habit(store, ITEM, NOW).established is False


def test_the_window_is_a_parameter(store):
    log(store, 10)
    assert habit(store, ITEM, NOW, 7).count == 0
    assert habit(store, ITEM, NOW, 14).count == 1
    with pytest.raises(ValueError, match="window"):
        habit(store, ITEM, NOW, 0)


def test_foods_count_by_id(store):
    eat(store, 1, "wheat", "something unlisted")
    assert habit(store, "wheat", NOW).count == 1


def test_an_edit_to_the_past_recomputes(store):
    entry = log(store, 3)
    assert habit(store, ITEM, NOW).count == 1
    store.edit(entry.entry_id, {"occurred": NOW - 40 * DAY})
    assert habit(store, ITEM, NOW).count == 0
    store.edit(entry.entry_id, {"occurred": NOW - 2 * DAY})
    store.retract(entry.entry_id)
    assert habit(store, ITEM, NOW).level is None


def test_taste_habit_grades_the_range(store):
    assert taste_habit(store, NOW).grade is None
    foods = load_items("items_ca_su_27")
    by_taste = {
        t["taste"]: f.id for f in foods for t in f.properties.get("rasa", {}).get("tastes", ())
    }
    first = next(iter(by_taste))
    for day in range(14):
        eat(store, day, by_taste[first])
    one = taste_habit(store, NOW)
    expected = {t["taste"] for f in foods if f.id == by_taste[first]
                for t in f.properties["rasa"]["tastes"]}  # fmt: skip
    assert set(one.tastes) == expected
    assert one.grade == ("inferior" if len(expected) == 1 else "medium")


def test_unlisted_food_is_reported(store):
    eat(store, 1, "something unlisted")
    found = taste_habit(store, NOW)
    assert found.grade is None
    assert [m.signal for m in found.input_report.missing] == ["item_rasa"]


@pytest.mark.parametrize(
    ("day", "fraction"),
    [(1, 0.25), (2, 0.5), (3, 0.5), (4, 0.75), (6, 0.75), (7, 1.0), (30, 1.0)],
)
def test_the_pace_schedule(store, day, fraction):
    start_change(store, ITEM, date(2030, 3, 1))
    step = current_step(store, ITEM, NOW + (day - 1) * DAY)
    assert (step.day, step.fraction, step.paced) == (day, fraction, True)


def test_no_change_or_not_started_gives_no_step(store):
    assert current_step(store, ITEM, NOW) is None
    start_change(store, ITEM, date(2030, 3, 5))
    assert current_step(store, ITEM, NOW) is None


def test_the_pace_is_dropped_only_on_evidence_and_edits_bring_it_back(store):
    skips = [log(store, day, "not_done") for day in range(1, 20)]
    start_change(store, ITEM, date(2030, 3, 1))
    assert current_step(store, ITEM, NOW).fraction == 1.0
    for entry in skips:
        store.retract(entry.entry_id)
    assert current_step(store, ITEM, NOW).fraction == 0.25


def test_a_quarter_step_counts_as_done(store):
    entry = log(store, 0, amount=0.25)
    assert counts_as_done(entry)
    assert habit(store, ITEM, NOW).days == 1


@pytest.mark.parametrize("item_id", ["fasting", "light_box_daily", "some_medicine"])
def test_gated_items_and_medicines_are_never_paced(store, item_id):
    with pytest.raises(ValueError):
        start_change(store, item_id, date(2030, 3, 1))


def test_touch_use_against_a_ceiling(store):
    for day in range(3):
        log(store, day)
    assert (touch_use(store, ITEM, NOW).count, touch_use(store, ITEM, NOW).over) == (3, None)
    set_touch_ceiling(store, ITEM, 2)
    assert touch_use(store, ITEM, NOW).over is True
    with pytest.raises(ValueError):
        set_touch_ceiling(store, ITEM, 0)
    with pytest.raises(ValueError, match="no touch ceiling"):
        touch_use(store, "time_by_water", NOW)
