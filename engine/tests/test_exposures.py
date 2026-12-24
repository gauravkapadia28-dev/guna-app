"""Per-item daily exposures (#169). Synthetic data only."""

from datetime import UTC, date, datetime, timedelta
from types import SimpleNamespace

import pytest

from guna_engine.exposures import FED, alcohol_grams, exposures, stomach_reading
from guna_engine.habituation import start_change
from guna_engine.option_sets import build_set, offer
from guna_engine.store import Store

T0 = datetime(2030, 3, 1, 8, tzinfo=UTC)
END = T0 + timedelta(days=3)
HOUR = timedelta(hours=1)
DAY = timedelta(days=1)


@pytest.fixture
def clock():
    return [T0 - 2 * DAY]


@pytest.fixture
def store(tmp_path, clock):
    found = Store(str(tmp_path / "g.db"), clock=lambda: clock[0])
    yield found
    found.close()


def log(store, measure_id, status="done", at=T0 + HOUR, **extra):
    payload = {"measure_id": measure_id, "status": status, **extra}
    return store.record("measure_log", payload, at, "exact", "manual", "UTC")


def eat(store, *items, portion="usual", at=T0 + 4 * HOUR):
    payload = {"items": list(items), "portion": portion}
    return store.record("food", payload, at, "exact", "manual", "UTC")


def substance(store, name="caffeine", at=T0 + HOUR, **extra):
    return store.record("substance", {"substance": name, **extra}, at, "exact", "manual", "UTC")


def rows(store, **kw):
    return exposures(store, T0, END, **kw).rows


def test_done_not_done_and_unlogged(store):
    log(store, "abhyanga")
    log(store, "snana", "not_done")
    found = {r.item_id: r for r in rows(store)}
    assert found["abhyanga"].dose == 1.0
    assert found["snana"].dose == 0.0
    assert found["abhyanga"].source == "self_started"
    assert found["abhyanga"].state_at_offer is None
    assert "other" not in found
    assert all(r.day == date(2030, 3, 1) for r in found.values())


def test_no_log_means_no_row(store):
    result = exposures(store, T0, END)
    assert result.rows == []
    assert result.input_report.basis == "prior"


def test_later_log_outranks_earlier_one_on_a_day(store):
    log(store, "abhyanga", "not_done", at=T0 + HOUR)
    log(store, "abhyanga", "done", at=T0 + 3 * HOUR)
    (row,) = rows(store)
    assert row.dose == 1.0


def test_paced_quarter_step(store):
    start_change(store, "abhyanga", date(2030, 3, 1))
    log(store, "abhyanga")
    log(store, "abhyanga", at=T0 + DAY + HOUR)
    first, second = rows(store)
    assert (first.dose, first.paced_share) == (0.25, 0.25)
    assert (second.dose, second.paced_share) == (0.5, 0.5)


def test_not_done_on_a_paced_day_is_zero(store):
    start_change(store, "abhyanga", date(2030, 3, 1))
    log(store, "abhyanga", "not_done")
    (row,) = rows(store)
    assert (row.dose, row.paced_share) == (0.0, None)


def test_food_portions_and_unknown_name(store):
    eat(store, "wheat", "a dish nobody catalogued")
    eat(store, "wheat", portion="small", at=T0 + 8 * HOUR)
    found = {(r.item_id, r.name): r for r in rows(store)}
    usual = eat_weight(store, "usual")
    small = eat_weight(store, "small")
    assert found[("wheat", None)].dose == pytest.approx(usual + small)
    unknown = found[(None, "a dish nobody catalogued")]
    assert unknown.kind == "food" and unknown.dose == pytest.approx(usual)


def eat_weight(store, portion):
    from guna_engine.quality_ledger import _portion_weight

    return _portion_weight({"portion": portion})


def test_dish_gives_each_ingredient_its_share(store):
    store.put_profile_item(
        "dishes",
        "d1",
        {
            "id": "d1",
            "name": "test dish",
            "ingredients": [{"item": "wheat", "share": 0.75}, {"item": "barley", "share": 0.25}],
        },
    )
    eat(store, "test dish")
    found = {r.item_id: r.dose for r in rows(store)}
    weight = eat_weight(store, "usual")
    assert found["wheat"] == pytest.approx(0.75 * weight)
    assert found["barley"] == pytest.approx(0.25 * weight)


def offered(store, clock, anchor="abhyanga", state="low_depletion"):
    built = build_set(anchor, state=state)
    clock[0] = T0
    offer(store, built)
    return built


def test_partly_followed_set_gives_each_member_a_row(store, clock):
    built = offered(store, clock)
    partner = next(m.id for m in built.members if m.role == "compensator")
    log(store, "abhyanga")
    log(store, "abhyanga", at=T0 + DAY + HOUR)
    found = rows(store)
    first = next(r for r in found if r.item_id == "abhyanga" and r.day == date(2030, 3, 1))
    assert first.source == "offered_set"
    assert first.set_id is not None and first.state_at_offer == "low_depletion"
    assert first.others_done == ()
    log(store, partner, at=T0 + 2 * HOUR)
    found = {(r.day, r.item_id): r for r in rows(store)}
    assert found[(date(2030, 3, 1), "abhyanga")].others_done == (partner,)
    assert found[(date(2030, 3, 1), partner)].others_done == ("abhyanga",)
    # Done a day and a half after the offer: self-started.
    assert found[(date(2030, 3, 2), "abhyanga")].source == "self_started"


def test_unlogged_offered_member_is_reported(store, clock):
    built = offered(store, clock)
    partner = next(m.id for m in built.members if m.role == "compensator")
    log(store, "abhyanga")
    result = exposures(store, T0, END)
    assert f"measure_log:{partner}" in [m.signal for m in result.input_report.missing]
    assert all(r.item_id != partner for r in result.rows)
    assert result.input_report.confidence < 1


def test_retracting_a_log_removes_its_row(store):
    entry = log(store, "abhyanga")
    assert len(rows(store)) == 1
    store.retract(entry.entry_id)
    assert rows(store) == []


def test_habit_level_is_read_before_the_day(store):
    for n in range(1, 8):
        log(store, "abhyanga", at=T0 - n * DAY + HOUR)
    log(store, "abhyanga")
    (row,) = rows(store)
    assert row.habit_level == pytest.approx(7 / 28)


def test_alcohol_grams_needs_volume_and_abv():
    assert alcohol_grams({"volume_ml": 330, "abv_percent": 5}) == pytest.approx(
        330 * 5 / 100 * 0.789
    )
    assert alcohol_grams({"volume_ml": 330}) is None
    assert alcohol_grams({"abv_percent": 5}) is None
    assert alcohol_grams({}) is None


def test_alcohol_grams_zero_abv_is_a_known_zero():
    assert alcohol_grams({"volume_ml": 500, "abv_percent": 0}) == 0.0


def test_alcohol_entry_gives_grams_not_the_raw_unit(store):
    store.record(
        "substance",
        {"substance": "alcohol", "volume_ml": 330, "abv_percent": 5},
        T0 + HOUR,
        "exact",
        "manual",
        "UTC",
    )
    (row,) = rows(store)
    assert (row.kind, row.item_id) == ("substance", "alcohol")
    assert row.dose == pytest.approx(330 * 5 / 100 * 0.789)


def test_alcohol_without_strength_has_an_unknown_dose(store):
    store.record(
        "substance",
        {"substance": "alcohol", "amount": 2, "unit": "drinks"},
        T0 + HOUR,
        "exact",
        "manual",
        "UTC",
    )
    (row,) = rows(store)
    assert row.dose is None


def test_cannabis_entry_becomes_a_row(store):
    store.record(
        "substance",
        {"substance": "cannabis", "form": "joint_mixed", "share": 1.5},
        T0 + HOUR,
        "exact",
        "manual",
        "UTC",
    )
    (row,) = rows(store)
    assert (row.kind, row.item_id) == ("substance", "cannabis")


def test_logged_stomach_wins_over_food(store):
    eat(store, "rice", portion="large", at=T0)
    substance(store, "caffeine", at=T0 + HOUR, stomach="empty")
    (row,) = [r for r in rows(store) if r.kind == "substance"]
    assert row.stomach == "empty"
    assert row.stomach_inferred is False


def test_stomach_inferred_from_a_large_meal(store):
    eat(store, "rice", portion="large", at=T0)
    substance(store, "caffeine", at=T0 + HOUR)
    (row,) = [r for r in rows(store) if r.kind == "substance"]
    assert row.stomach == "full"
    assert row.stomach_inferred is True


def test_stomach_inferred_from_a_small_meal(store):
    eat(store, "fruit", portion="small", at=T0)
    substance(store, "caffeine", at=T0 + HOUR)
    (row,) = [r for r in rows(store) if r.kind == "substance"]
    assert row.stomach == "light"


def test_stomach_unknown_without_food(store):
    substance(store, "caffeine")
    (row,) = [r for r in rows(store) if r.kind == "substance"]
    assert row.stomach is None
    assert row.stomach_inferred is False


def test_food_outside_the_three_hour_window_is_ignored(store):
    eat(store, "rice", portion="large", at=T0 - timedelta(hours=4))
    substance(store, "caffeine", at=T0)
    (row,) = [r for r in rows(store) if r.kind == "substance"]
    assert row.stomach is None


def test_stomach_reading_window_and_unknown():
    assert stomach_reading(T0, []) == (None, False)
    late = SimpleNamespace(occurred_start=T0 - timedelta(hours=4), payload={"portion": "large"})
    assert stomach_reading(T0, [late]) == (None, False)
    near = SimpleNamespace(occurred_start=T0 - timedelta(hours=1), payload={"portion": "large"})
    assert stomach_reading(T0, [near]) == ("full", True)


def test_stomach_reading_fed_without_a_size():
    food = [SimpleNamespace(occurred_start=T0 - timedelta(hours=1), payload={"items": ["rice"]})]
    assert stomach_reading(T0, food) == (FED, True)


def test_inferred_stomach_is_reported(store):
    eat(store, "rice", portion="large", at=T0)
    substance(store, "caffeine", at=T0 + HOUR)
    report = exposures(store, T0, END).input_report
    assert any(u.signal == "stomach" for u in report.used)
    assert all(m.signal != "stomach" for m in report.missing)


def test_unknown_stomach_is_reported(store):
    substance(store, "caffeine")
    report = exposures(store, T0, END).input_report
    assert any(m.signal == "stomach" for m in report.missing)


S0 = datetime(2030, 3, 1, tzinfo=UTC)  # span days start at local midnight


def span_measure(store, measure_id, days_off=2, start=S0, days=7, status="done"):
    span = {"mode": "typical"}
    if days_off is not None:
        span["days_off"] = days_off
    payload = {"measure_id": measure_id, "status": status, "span": span}
    return store.record(
        "measure_log",
        payload,
        (start, start + days * DAY),
        "day_span",
        "manual",
        "UTC",
    )


def test_typical_measure_span_gives_weighted_rows(store, clock):
    clock[0] = S0 + 10 * DAY  # a typical span can't end after today
    span_measure(store, "abhyanga", days_off=2)
    result = exposures(store, S0, S0 + 7 * DAY)
    span_rows = [r for r in result.rows if r.kind == "measure"]
    assert len(span_rows) == 7
    assert all(r.from_span and r.weight == 0.5 for r in span_rows)
    assert all(r.dose == pytest.approx(5 / 7) for r in span_rows)
    assert all(r.source == "self_started" for r in span_rows)


def test_typical_not_done_span_gives_no_rows(store, clock):
    clock[0] = S0 + 10 * DAY  # a typical span can't end after today
    span_measure(store, "abhyanga", days_off=2, status="not_done")
    result = exposures(store, S0, S0 + 7 * DAY)
    assert not [r for r in result.rows if r.from_span]


def test_span_without_days_off_reports_span_p_on_unknown(store, clock):
    clock[0] = S0 + 10 * DAY  # a typical span can't end after today
    span_measure(store, "abhyanga", days_off=None)
    result = exposures(store, S0, S0 + 7 * DAY)
    assert not [r for r in result.rows if r.from_span]
    assert any(
        m.signal == "measure_log" and m.reason == "span_p_on_unknown"
        for m in result.input_report.missing
    )


# --- Malformed legacy food history (Review B) ---------------------------------------------


def _seed_legacy_food(store, entry_id, payload, at=T0 + 2 * HOUR):
    import json

    from guna_engine.store.common import fmt

    when = fmt(at)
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


@pytest.mark.parametrize(
    "payload",
    [
        {"items": [None], "portion": "bogus"},
        {},
        {"items": "not-a-list", "portion": 123},
        {"items": [], "portion": "large"},
        {"items": ["   "], "portion": "large"},
        {"items": ["rice"], "portion": "bogus"},
        {"items": ["rice"], "portion": None},
    ],
)
def test_malformed_legacy_food_is_skipped_by_exposures_and_stomach(store, payload):
    bad_food = [SimpleNamespace(occurred_start=T0 + HOUR, payload=payload)]
    assert stomach_reading(T0 + 2 * HOUR, bad_food) == (None, False)

    _seed_legacy_food(store, "legacy-bad", payload, at=T0 + HOUR)
    substance(store, "caffeine", at=T0 + 2 * HOUR)
    result = exposures(store, T0, END)
    assert [r for r in result.rows if r.kind == "food"] == []
    (sub,) = [r for r in result.rows if r.kind == "substance"]
    assert sub.stomach is None
    assert sub.stomach_inferred is False
    assert all(u.signal != "food" for u in result.input_report.used)
    assert any(m.signal == "food" and m.reason == "not_logged" for m in result.input_report.missing)


@pytest.mark.parametrize(
    ("portion", "expected"),
    [("small", "light"), ("usual", "full"), ("large", "full"), ("overfull", "full")],
)
def test_malformed_legacy_food_mixed_with_valid_manual_food(store, portion, expected):
    eat(store, "shali_rice", portion=portion, at=T0 + HOUR)
    # Newer malformed passive rows must not override the valid meal or pollute food exposures.
    _seed_legacy_food(
        store, "legacy-1", {"items": [None], "portion": "bogus"}, at=T0 + 90 * timedelta(minutes=1)
    )
    _seed_legacy_food(store, "legacy-2", {}, at=T0 + 95 * timedelta(minutes=1))
    _seed_legacy_food(
        store,
        "legacy-3",
        {"items": "not-a-list", "portion": 123},
        at=T0 + 100 * timedelta(minutes=1),
    )
    substance(store, "caffeine", at=T0 + 2 * HOUR)
    found = rows(store)
    food_rows = [r for r in found if r.kind == "food"]
    assert len(food_rows) == 1
    assert food_rows[0].item_id == "shali_rice"
    (sub,) = [r for r in found if r.kind == "substance"]
    assert sub.stomach == expected
    assert sub.stomach_inferred is True


def test_legacy_food_missing_portion_emits_no_dose_but_direct_stomach_stays_fed(store):
    # Direct stomach_reading keeps evidence of eating separate from dose eligibility.
    fed_food = [SimpleNamespace(occurred_start=T0 + HOUR, payload={"items": ["shali_rice"]})]
    assert stomach_reading(T0 + 2 * HOUR, fed_food) == (FED, True)

    _seed_legacy_food(store, "legacy-omitted", {"items": ["shali_rice"]}, at=T0 + HOUR)
    _seed_legacy_food(
        store, "legacy-null", {"items": ["shali_rice"], "portion": None}, at=T0 + HOUR
    )
    result = exposures(store, T0, END)
    assert [r for r in result.rows if r.kind == "food"] == []
    assert all(u.signal != "food" for u in result.input_report.used)
    assert any(m.signal == "food" and m.reason == "not_logged" for m in result.input_report.missing)

    eat(store, "shali_rice", portion="usual", at=T0 + 3 * HOUR)
    food_rows = [r for r in rows(store) if r.kind == "food"]
    assert len(food_rows) == 1
    assert food_rows[0].item_id == "shali_rice"
    assert food_rows[0].dose == pytest.approx(eat_weight(store, "usual"))


# --- Meal precision rules before exposures/stomach (Review C §3) --------------------------


def test_imprecise_food_entries_emit_no_exposure_and_no_stomach(store):
    noon = datetime(2030, 3, 1, 12, 0, tzinfo=UTC)
    pod = store.record(
        "food",
        {"items": ["shali_rice"], "portion": "usual"},
        (noon - 3 * HOUR, noon + HOUR),
        "part_of_day",
        "manual",
        "UTC",
    )
    w30 = store.record(
        "food",
        {"items": ["barley"], "portion": "large"},
        (noon - timedelta(minutes=30), noon),
        "within_30min",
        "manual",
        "UTC",
    )
    assert stomach_reading(noon, [pod, w30]) == (None, False)
    substance(store, "caffeine", at=noon)

    result = exposures(store, T0, END)
    assert [r for r in result.rows if r.kind == "food"] == []
    (sub,) = [r for r in result.rows if r.kind == "substance"]
    assert sub.stomach is None
    assert sub.stomach_inferred is False
    assert all(u.signal != "food" for u in result.input_report.used)

    # Exact control emits both a food exposure row and inferred stomach.
    exact_meal = eat(store, "wheat", portion="small", at=noon - HOUR)
    assert stomach_reading(noon, [pod, w30, exact_meal]) == ("light", True)
    result2 = exposures(store, T0, END)
    food_rows = [r for r in result2.rows if r.kind == "food"]
    assert len(food_rows) == 1
    assert food_rows[0].item_id == "wheat"
    assert food_rows[0].dose == pytest.approx(eat_weight(store, "small"))
    (sub2,) = [r for r in result2.rows if r.kind == "substance"]
    assert sub2.stomach == "light"
    assert sub2.stomach_inferred is True


def test_typical_food_day_span_remains_unaffected(store, clock):
    clock[0] = S0 + 10 * DAY
    store.record(
        "food",
        {"items": ["shali_rice"], "portion": "usual", "span": {"mode": "typical", "days_off": 2}},
        (S0, S0 + 7 * DAY),
        "day_span",
        "manual",
        "UTC",
    )
    result = exposures(store, S0, S0 + 7 * DAY)
    span_rows = [r for r in result.rows if r.kind == "food" and r.from_span]
    assert len(span_rows) == 7
    assert all(r.item_id == "shali_rice" and r.weight == 0.5 for r in span_rows)
    assert all(r.dose == pytest.approx(5 / 7) for r in span_rows)
