"""Sign, meal-after and bowel targets (build issue #163). Synthetic data only."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import kriyakala
from guna_engine.analysis.methods import CLIMATOLOGY, PERSISTENCE
from guna_engine.analysis.targets import history, observe, target, window_for
from guna_engine.store import Store

D0 = datetime(2031, 1, 1, 4, 0, tzinfo=UTC)
DAY = timedelta(days=1)
FOOD = {"items": ["rice"], "portion": "usual"}
#: A window "next_day" for an origin on the evening before D0 + 1 day.
ORIGIN = D0 + timedelta(hours=14)
WINDOW = (D0 + DAY, D0 + 2 * DAY)


@pytest.fixture
def store(tmp_path):
    s = Store(tmp_path / "s.db")
    yield s
    s.close()


def at(hours: float) -> datetime:
    return WINDOW[0] + timedelta(hours=hours)


def signs(store: Store, hours: float, **fields: int):
    return store.record("body_signs", fields, at(hours), "exact", "manual", "UTC")


def meal(store: Store, hours: float):
    return store.record("food", FOOD, at(hours), "exact", "manual", "UTC")


def rate(store: Store, meal_entry, effects: list[str], hours: float = 1.0):
    payload = {"meal": meal_entry.entry_id, "effects": effects}
    return store.record("food_after", payload, at(hours), "exact", "manual", "UTC")


def value(store: Store, target_id: str):
    return observe(store, target(target_id), WINDOW)[0]


def test_the_sign_fields_come_from_kriyakala_not_a_copy():
    assert kriyakala.body_sign_fields("vata") == (("bloating", 1),)
    assert kriyakala.body_sign_fields("pitta") == (("thermal", -1),)
    assert kriyakala.body_sign_fields("kapha") == (("heaviness", 1),)


def test_sign_targets_are_gaussian_over_0_to_3_on_the_next_day():
    for dosha in ("vata", "pitta", "kapha"):
        tgt = target(f"signs.{dosha}.next_day")
        assert (tgt.kind, tgt.window, tgt.dist, tgt.lo, tgt.hi) == (
            "body_signs",
            "next_day",
            "gaussian",
            0,
            3,
        )


def test_sign_value_is_the_mean_of_the_mapped_field(store):
    signs(store, 2, bloating=1, heaviness=3)
    signs(store, 6, bloating=3)
    signs(store, 30, bloating=0)  # outside the window
    assert value(store, "signs.vata.next_day") == 2.0
    assert value(store, "signs.kapha.next_day") == 3.0


def test_thermal_counts_on_its_low_side(store):
    signs(store, 2, thermal=-3)
    signs(store, 4, thermal=2)  # warm: no sign of low warmth
    assert value(store, "signs.pitta.next_day") == 1.5


def test_sign_value_is_unknown_not_zero_without_the_field(store):
    assert value(store, "signs.vata.next_day") is None
    signs(store, 2, heaviness=2)
    assert value(store, "signs.vata.next_day") is None
    assert value(store, "signs.kapha.next_day") == 2.0


def test_retracted_and_edited_sign_entries(store):
    gone = signs(store, 2, bloating=3)
    keep = signs(store, 3, bloating=1)
    store.retract(gone.entry_id)
    assert value(store, "signs.vata.next_day") == 1.0
    store.edit(keep.entry_id, {"payload": {"bloating": 2}})
    assert value(store, "signs.vata.next_day") == 2.0


def test_meal_after_heavy_is_a_share_of_rated_meals(store):
    rate(store, meal(store, 2), ["heavy"])
    rate(store, meal(store, 5), ["bloated", "light"])
    rate(store, meal(store, 8), ["fine"])
    rate(store, meal(store, 11), ["light", "sleepy"])
    assert value(store, "meal_after.heavy.next_day") == 0.5


def test_sleepy_or_wired_only_counts_either_way(store):
    rate(store, meal(store, 2), ["sleepy"])
    rate(store, meal(store, 5), ["wired"])
    assert value(store, "meal_after.heavy.next_day") is None
    rate(store, meal(store, 8), ["heavy"])
    assert value(store, "meal_after.heavy.next_day") == 1.0


def test_unrated_meals_are_not_in_the_share(store):
    meal(store, 2)
    assert value(store, "meal_after.heavy.next_day") is None
    rate(store, meal(store, 5), ["fine"])
    assert value(store, "meal_after.heavy.next_day") == 0.0


def test_the_meals_own_time_decides_the_window(store):
    late = meal(store, 26)  # next window
    early = meal(store, 3)
    rate(store, late, ["heavy"], hours=30)
    rate(store, early, ["heavy"], hours=26)  # rated in the next window, meal in this one
    assert value(store, "meal_after.heavy.next_day") == 1.0
    rate(store, meal(store, 4), ["light"], hours=1)  # rated before the meal's own window starts
    assert value(store, "meal_after.heavy.next_day") == 0.5


def test_a_meal_rated_twice_counts_once_by_its_latest_rating(store):
    m = meal(store, 2)
    rate(store, m, ["heavy"], hours=3)
    rate(store, m, ["light"], hours=5)
    rate(store, m, ["sleepy"], hours=6)  # says nothing about heaviness
    assert value(store, "meal_after.heavy.next_day") == 0.0


def test_retracted_meal_or_rating_does_not_count(store):
    m = meal(store, 2)
    r = rate(store, m, ["heavy"])
    other = meal(store, 4)
    rate(store, other, ["light"])
    store.retract(r.entry_id)
    assert value(store, "meal_after.heavy.next_day") == 0.0
    store.retract(other.entry_id)
    assert value(store, "meal_after.heavy.next_day") is None


def test_an_edited_rating_uses_its_latest_version(store):
    m = meal(store, 2)
    r = rate(store, m, ["light"])
    store.edit(r.entry_id, {"payload": {"meal": m.entry_id, "effects": ["bloated"]}})
    assert value(store, "meal_after.heavy.next_day") == 1.0


def test_bowel_is_the_mean_bristol(store):
    for hours, bristol in ((3, 4), (9, 6)):
        store.record("bowel", {"bristol": bristol}, at(hours), "exact", "manual", "UTC")
    assert value(store, "bowel.next_day") == 5.0
    assert (target("bowel.next_day").lo, target("bowel.next_day").hi) == (1, 7)


def test_bowel_unknown_without_entries(store):
    assert value(store, "bowel.next_day") is None


IDS = (
    "signs.vata.next_day",
    "signs.pitta.next_day",
    "signs.kapha.next_day",
    "meal_after.heavy.next_day",
    "bowel.next_day",
)


def fill_history(store: Store) -> None:
    for day in range(10):
        base = D0 - 12 * DAY + day * DAY
        store.record(
            "body_signs",
            {"bloating": day % 4, "thermal": -(day % 4), "heaviness": 1},
            base + timedelta(hours=10),
            "exact",
            "manual",
            "UTC",
        )
        m = store.record("food", FOOD, base + timedelta(hours=12), "exact", "manual", "UTC")
        store.record(
            "food_after",
            {"meal": m.entry_id, "effects": ["heavy" if day % 2 else "fine"]},
            base + timedelta(hours=13),
            "exact",
            "manual",
            "UTC",
        )
        store.record(
            "bowel", {"bristol": 3 + day % 3}, base + timedelta(hours=9), "exact", "manual", "UTC"
        )


@pytest.mark.parametrize("target_id", IDS)
def test_baselines_forecast_each_new_target(store, target_id):
    fill_history(store)
    tgt = target(target_id)
    assert len(history(store, tgt, D0, days=14).days) >= 3
    for method in (CLIMATOLOGY, PERSISTENCE):
        forecast = method.forecast(store, D0, tgt)
        dist = forecast.distribution
        assert dist["type"] == "gaussian"
        assert dist["sigma"] >= 0.01 * tgt.span
        assert forecast.input_report.basis == "data"
        assert (forecast.window_start, forecast.window_end) == window_for(tgt, D0, UTC)


@pytest.mark.parametrize("target_id", IDS)
def test_baselines_give_the_prior_with_nothing_known(store, target_id):
    tgt = target(target_id)
    dist = CLIMATOLOGY.forecast(store, D0, tgt).distribution
    assert dist == {"type": "gaussian", "mu": tgt.lo + tgt.span / 2, "sigma": tgt.span / 4}
