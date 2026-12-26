"""Incompatibility checks on logged sittings (#139). All entries are synthetic."""

import sqlite3
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace

import pytest

from guna_engine.incompatibility import _attenuators, check_sittings, group_sittings, recompute
from guna_engine.store import Store
from guna_engine.store.schema import MIGRATIONS, SCHEMA_VERSION

T0 = datetime(2030, 3, 4, 8, 0, tzinfo=UTC)


@pytest.fixture
def store():
    s = Store(":memory:")
    yield s
    s.close()


def eat(store, minutes, items, precision="exact", occurred=None, **fields):
    payload = {"items": items, "portion": "usual", **fields}
    when = occurred or T0 + timedelta(minutes=minutes)
    return store.record("food", payload, when, precision, "manual", "UTC")


def only(store):
    found = check_sittings(store)
    assert len(found) == 1
    return found[0][1]


def row(result, key, rule_id):
    return next(r for r in result[key] if r["rule_id"] == rule_id)


def test_the_window_includes_45_minutes_and_chains(store):
    for minutes in (0, 45, 90, 136):
        eat(store, minutes, ["Dish 1"])
    sizes = [len(s) for s in group_sittings(store.current("food"))]
    assert sizes == [3, 1]


def test_items_are_ordered_by_entry_time_then_list_order(store):
    later = eat(store, 20, ["Dish 3"], eaten_with=["Dish 4"])
    early = eat(store, 0, ["Dish 1", "Dish 2"])
    result = only(store)
    ids = [i["entry_id"] for i in result["items"]]
    assert ids == [early.entry_id] * 2 + [later.entry_id] * 2
    assert [i["position"] for i in result["items"]] == [0, 1, 2, 3]
    assert result["settings"] == {"sitting_window_minutes": 45, "mapping": "ours"}


def test_untagged_items_make_a_check_unknown(store):
    eat(store, 0, ["Dish 1"])
    result = only(store)
    assert result["items"][0]["tags"] is None
    pair = row(result, "pairs", "pair_fish_milk")
    assert (pair["verdict"], pair["missing"]) == ("unknown", ["ingredient_tags"])


def test_tags_come_from_the_catalogue_and_dishes(store):
    store.put_profile_item(
        "dishes",
        "d1",
        {
            "id": "d1",
            "name": "Dish 1",
            "ingredients": [{"item": "x", "share": 1}],
            "tags": ["fish"],
        },
    )
    eat(store, 0, ["Dish 1", "Cow's milk"])
    result = only(store)
    assert [i["tags"] for i in result["items"]] == [["fish"], ["milk"]]
    pair = row(result, "pairs", "pair_fish_milk")
    assert (pair["verdict"], pair["matched"]) == ("conflict", [0, 1])
    assert row(result, "kinds", "viruddha_combination")["verdict"] == "conflict"
    assert row(result, "pairs", "pair_pork_milk")["verdict"] == "clear"


@pytest.mark.parametrize(
    ("fields", "tags"),
    [
        ({"temperature": "warm"}, ["heated", "honey"]),
        ({"processing": ["reheated"]}, ["heated", "honey"]),
        ({"temperature": "cold", "processing": ["raw"]}, ["chilled", "honey"]),
        ({"temperature": "room", "processing": ["raw"]}, ["honey"]),
    ],
)
def test_derived_tags(store, fields, tags):
    eat(store, 0, ["Honey"], **fields)
    assert only(store)["items"][0]["tags"] == tags


def test_unrecorded_temperature_is_unknown_not_clear(store):
    eat(store, 0, ["Ghee"], temperature="room", processing=["raw"])
    eat(store, 20, ["Dish 2"], ingredient_tags=["milk"])
    pair = row(only(store), "pairs", "pair_cold_after_ghee")
    assert (pair["verdict"], pair["missing"]) == ("unknown", ["food.temperature"])


def test_heated_honey_means_the_honey_itself(store):
    eat(store, 0, ["Honey"], temperature="room", processing=["raw"])
    eat(store, 10, ["Dish 2"], temperature="hot", ingredient_tags=["milk"])
    pair = row(only(store), "pairs", "pair_heated_honey")
    assert (pair["verdict"], pair["caution_only"]) == ("clear", True)
    eat(store, 20, ["Honey"], temperature="hot")
    assert row(only(store), "pairs", "pair_heated_honey")["verdict"] == "conflict"


def test_entry_level_tags_give_no_order_inside_an_entry(store):
    eat(store, 0, ["Dish 1", "Dish 2"], ingredient_tags=["radish", "milk"])
    result = only(store)
    after = row(result, "pairs", "pair_milk_after_radish_garlic_drumstick_basil")
    assert (after["verdict"], after["missing"]) == ("unknown", ["meal_sequence"])
    assert row(result, "pairs", "pair_radish_milk")["verdict"] == "conflict"


def test_after_pairs_follow_entry_order(store):
    eat(store, 0, ["Dish 1"], ingredient_tags=["radish"])
    eat(store, 30, ["Dish 2"], ingredient_tags=["milk"])
    result = only(store)
    assert row(result, "kinds", "viruddha_prohibition")["verdict"] == "conflict"
    pair = row(result, "pairs", "pair_milk_after_radish_garlic_drumstick_basil")
    assert pair["matched"] == [0, 1]


def test_overlapping_part_of_day_entries_have_no_order(store):
    for start, tag in ((0, "radish"), (30, "milk")):
        span = (T0 + timedelta(minutes=start), T0 + timedelta(minutes=start + 120))
        eat(store, 0, ["Dish 1"], "part_of_day", span, ingredient_tags=[tag])
    # Imprecise part_of_day ranges form no sitting, while staying in the diary.
    assert check_sittings(store) == []
    assert group_sittings(store.current("food")) == []
    assert len(store.current("food")) == 2


def test_within_30min_and_part_of_day_food_excluded_from_sittings(store):
    first_at = datetime(2030, 3, 4, 12, 0, tzinfo=UTC)
    second_at = datetime(2030, 3, 4, 13, 20, tzinfo=UTC)

    e1 = eat(store, 0, ["Honey"], occurred=first_at, temperature="room", processing=["raw"])
    e2 = eat(store, 0, ["Cow's milk"], occurred=second_at, temperature="room", processing=["raw"])
    pod = eat(
        store,
        0,
        ["Dish 1"],
        "part_of_day",
        occurred=(first_at - timedelta(hours=3), first_at + timedelta(hours=1)),
    )
    w30 = eat(
        store,
        0,
        ["Dish 2"],
        "within_30min",
        occurred=(first_at + timedelta(minutes=25), first_at + timedelta(minutes=55)),
    )
    sittings = group_sittings(store.current("food"))
    assert [[e.entry_id for e in s] for s in sittings] == [[e1.entry_id], [e2.entry_id]]
    assert len(check_sittings(store)) == 2
    assert {e.entry_id for e in store.current("food")} >= {pod.entry_id, w30.entry_id}


def test_kinds_read_from_the_entry(store):
    eat(
        store,
        0,
        ["Dish 1"],
        liking=0,
        hunger_before=0,
        place="outside",
        company="with_people",
    )
    result = only(store)
    for kind in ("viruddha_palatability", "viruddha_order"):
        assert row(result, "kinds", kind)["verdict"] == "conflict"
    assert "urination_log" in row(result, "kinds", "viruddha_order")["missing"]


@pytest.mark.parametrize("place", [None, "home", "outside"])
@pytest.mark.parametrize("company", [None, "alone", "with_people"])
def test_where_and_with_whom_he_ate_give_no_verdict(store, place, company):
    context = {"place": place, "company": company}
    eat(store, 0, ["Dish 1"], **{k: v for k, v in context.items() if v is not None})
    found = row(only(store), "kinds", "viruddha_rules")
    assert (found["verdict"], found["missing"]) == ("unknown", ["eating_conduct"])


def test_a_synthetic_week_gives_all_three_verdicts_and_names_the_gaps(store):
    for day in range(7):
        eat(store, day * 1440, ["Dish 1"], liking=2, place="home")
    eat(store, 7 * 1440, ["Dish 2"], ingredient_tags=["fish", "milk"])
    found = check_sittings(store)
    assert len(found) == 8
    first, last = found[0][1], found[-1][1]
    assert len(first["kinds"]) == 18
    assert row(first, "kinds", "viruddha_palatability")["verdict"] == "clear"
    assert row(last, "pairs", "pair_fish_milk")["verdict"] == "conflict"
    assert row(first, "kinds", "viruddha_place")["missing"] == [
        "meal_guna_profile",
        "local_humidity",
    ]
    assert all(k["verdict"] != "clear" or not k["missing"] for k in first["kinds"])
    report = found[0][2]
    assert report["confidence"] == 0.0
    assert "ingredient_tags" in [m["signal"] for m in report["missing"]]


def test_attenuators_never_change_a_verdict(store):
    entry = eat(store, 0, ["Dish 1"], ingredient_tags=["fish", "milk"])
    usual = only(store)
    store.edit(entry.entry_id, {"payload": {**entry.payload, "portion": "small"}})
    small = only(store)
    assert small["attenuators"]["present"] == ["small_quantity"]
    assert usual["attenuators"]["absent"] == ["small_quantity"]
    assert "habituation" in small["attenuators"]["unknown"]
    assert small["pairs"] == usual["pairs"]
    assert small["kinds"] == usual["kinds"]


def test_taste_clashes_are_stored_at_weight_zero(store):
    eat(store, 0, ["Dish 1"])
    clashes = only(store)["taste_clashes"]
    assert len(clashes) == 15
    assert {(c["verdict"], c["weight"]) for c in clashes} == {("unknown", 0)}


def test_drafts_count_for_nothing(store):
    store.record_passive(
        "food", {"items": ["Dish 1"], "portion": "usual"}, T0, "ref-1", T0, "UTC", source="draft"
    )
    assert check_sittings(store) == []


def test_edits_add_versions_and_keep_the_old_ones(store):
    first = eat(store, 0, ["Dish 1"], ingredient_tags=["fish"])
    second = eat(store, 20, ["Dish 2"], ingredient_tags=["ghee"])
    assert recompute(store)["added"] == 1
    assert recompute(store)["unchanged"] == 1

    store.edit(second.entry_id, {"payload": {**second.payload, "ingredient_tags": ["milk"]}})
    assert recompute(store)["updated"] == 1
    old, new = store.sitting_result_history(first.entry_id)
    assert row(old.result, "pairs", "pair_fish_milk")["verdict"] == "clear"
    assert row(new.result, "pairs", "pair_fish_milk")["verdict"] == "conflict"

    # Moving the second entry away splits the sitting; retracting it withdraws its own.
    store.edit(second.entry_id, {"occurred": T0 + timedelta(hours=6)})
    assert recompute(store) == {"added": 1, "updated": 1, "withdrawn": 0, "unchanged": 0}
    store.retract(second.entry_id)
    assert recompute(store)["withdrawn"] == 1
    assert [s.sitting_key for s in store.sitting_results()] == [first.entry_id]
    assert store.sitting_result_history(second.entry_id)[-1].withdrawn

    # A frozen view still shows what was stored then.
    assert store.as_of(old.computed_at).sitting_results() == [old]


def test_stored_results_are_append_only(store):
    eat(store, 0, ["Dish 1"])
    recompute(store)
    for sql in ("UPDATE sitting_results SET version = 9", "DELETE FROM sitting_results"):
        with pytest.raises(sqlite3.IntegrityError, match="append-only"):
            store.connection.execute(sql)


def test_a_version_7_database_gains_the_table(tmp_path):
    path = str(tmp_path / "v7.db")
    raw = sqlite3.connect(path)
    raw.executescript("\n".join(MIGRATIONS[:7]) + "\nPRAGMA user_version = 7;")
    raw.close()
    store = Store(path)
    assert store.connection.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
    assert store.sitting_results() == []
    store.close()


def test_a_catalogue_item_without_pair_tags_is_described(store):
    eat(store, 0, ["Wheat"], temperature="room", processing=["boiled"])
    result = only(store)
    assert result["items"][0]["complete"] is True
    assert row(result, "pairs", "pair_fish_milk")["verdict"] == "clear"


def test_a_name_the_catalogue_does_not_know_stays_undescribed(store):
    eat(store, 0, ["Something new"], temperature="room", processing=["boiled"])
    pair = row(only(store), "pairs", "pair_fish_milk")
    assert (pair["verdict"], pair["missing"]) == ("unknown", ["ingredient_tags"])


@pytest.mark.parametrize(
    ("portions", "present", "absent", "small_unknown"),
    [
        (["small", "small"], ["small_quantity"], [], False),
        (["small", None], [], [], True),
        (["large", None], [], ["small_quantity"], False),
    ],
)
def test_an_unrecorded_portion_leaves_small_quantity_unknown(
    portions, present, absent, small_unknown
):
    # Portion is required on new entries; older or imported ones may lack it.
    sitting = [SimpleNamespace(payload={} if p is None else {"portion": p}) for p in portions]
    found = _attenuators(sitting)
    assert (found["present"], found["absent"]) == (present, absent)
    assert ("small_quantity" in found["unknown"]) is small_unknown


def used(store, day, name):
    eat(store, 0, [name], occurred=T0 - timedelta(days=day))


def habituation_of(store):
    found = check_sittings(store, start=T0)
    assert len(found) == 1
    result = found[0][1]
    attenuators = result["attenuators"]
    label = next(k for k, v in attenuators.items() if "habituation" in v)
    return label, result


def test_habituation_is_present_when_both_foods_are_established(store):
    eat(store, 0, ["Curd", "Cow's milk"])
    label, before = habituation_of(store)
    assert label == "unknown"
    assert [i["item_id"] for i in before["items"]] == ["curd", "cow_milk"]
    for day in range(1, 15):
        used(store, day, "Curd")
        used(store, day, "Cow's milk")
    label, after = habituation_of(store)
    assert label == "present"
    assert (after["pairs"], after["kinds"]) == (before["pairs"], before["kinds"])


def test_one_habitual_food_of_a_pair_is_not_enough(store):
    eat(store, 0, ["Curd", "Cow's milk"])
    for day in range(1, 15):
        used(store, day, "Curd")
    assert habituation_of(store)[0] == "unknown"


def test_habituation_is_absent_only_on_logged_skips(store):
    eat(store, 0, ["Dish 9", "Cow's milk"])
    eat(store, 0, ["Curd"])
    for day in range(1, 16):
        for item_id in ("curd", "cow_milk"):
            store.record(
                "measure_log",
                {"measure_id": item_id, "status": "not_done"},
                T0 - timedelta(days=day),
                "exact",
                "manual",
                "UTC",
            )
    # The meal itself is one use of each, far below an established habit.
    assert habituation_of(store)[0] == "absent"


def test_a_tag_picked_for_the_whole_entry_names_no_food(store):
    eat(store, 0, ["Wheat", "Cow's milk"], ingredient_tags=["fish"])
    for day in range(1, 15):
        used(store, day, "Wheat")
        used(store, day, "Cow's milk")
    label, result = habituation_of(store)
    assert row(result, "pairs", "pair_fish_milk")["verdict"] == "conflict"
    assert label == "unknown"


def prior(store, kind, payload, days_ago):
    at = T0 - timedelta(days=days_ago)
    return store.record(kind, payload, (at, at), "exact", "manual", "UTC")


def seed_agni(store, label):
    """Prior entries that read as ``manda`` or ``tikshna`` (the signs of test_agni.py)."""
    hungers, extra = {"manda": ([0, 1, 0, 1, 0], "yes"), "tikshna": ([3, 3, 2, 3, 3], "yes")}[label]
    for number, hunger in enumerate(hungers):
        fields = {"items": ["Dish 9"], "portion": "usual", "hunger_before": hunger}
        if label == "manda":
            fields["previous_digested"] = "not_yet" if number < 3 else extra
        else:
            fields["since_last_meal"] = "1h_to_3h"
        prior(store, "food", fields, 1 + number * 0.1)
    if label == "manda":
        meal = prior(store, "food", {"items": ["Dish 9"], "portion": "usual"}, 3).entry_id
        for number in range(3):
            prior(store, "food_after", {"meal": meal, "effects": ["heavy"]}, 0.5 + number * 0.1)
    else:
        for number in range(3):
            prior(store, "bowel", {"bristol": 6}, 0.5 + number * 0.1)


def sitting_at_t0(store):
    found = check_sittings(store, start=T0)
    assert len(found) == 1
    return found[0][1]


def test_large_meal_with_manda_agni_is_a_conflict_and_not_strong(store):
    seed_agni(store, "manda")
    eat(store, 0, ["Dish 1"], portion="large")
    result = sitting_at_t0(store)
    kind = row(result, "kinds", "viruddha_digestion")
    assert (kind["verdict"], kind["missing"], kind["mapping"]) == ("conflict", [], "ours")
    assert "strong_digestion" in result["attenuators"]["absent"]


def test_light_usual_meal_with_tikshna_agni_is_clear_and_strong(store):
    seed_agni(store, "tikshna")
    eat(store, 0, ["Barley"], portion="usual")
    result = sitting_at_t0(store)
    kind = row(result, "kinds", "viruddha_digestion")
    assert (kind["verdict"], kind["missing"]) == ("clear", [])
    assert "strong_digestion" in result["attenuators"]["present"]
    report = check_sittings(store, start=T0)[0][2]
    assert "agni_estimate" in [u["signal"] for u in report["used"]]


def test_heavy_catalogue_item_with_manda_agni_is_a_conflict(store):
    seed_agni(store, "manda")
    eat(store, 0, ["Cow's milk"], portion="usual")
    kind = row(sitting_at_t0(store), "kinds", "viruddha_digestion")
    assert kind["verdict"] == "conflict"


def test_heavy_meal_with_strong_agni_is_not_a_conflict(store):
    seed_agni(store, "tikshna")
    eat(store, 0, ["Cow's milk"], portion="large")
    kind = row(sitting_at_t0(store), "kinds", "viruddha_digestion")
    assert kind["verdict"] == "clear"


def test_too_few_signs_is_unknown_never_clear(store):
    eat(store, 0, ["Barley"], portion="usual")
    result = only(store)
    kind = row(result, "kinds", "viruddha_digestion")
    assert (kind["verdict"], kind["missing"]) == ("unknown", ["agni_estimate"])
    assert "strong_digestion" in result["attenuators"]["unknown"]
    report = check_sittings(store)[0][2]
    assert "agni_estimate" in [m["signal"] for m in report["missing"]]
    assert "agni_estimate" not in [u["signal"] for u in report["used"]]


def test_unresolved_item_or_missing_portion_is_unknown_with_what_is_missing(store):
    seed_agni(store, "tikshna")
    eat(store, 0, ["Dish 1"], portion="usual")
    kind = row(sitting_at_t0(store), "kinds", "viruddha_digestion")
    assert (kind["verdict"], kind["missing"]) == ("unknown", ["item_properties"])


def test_missing_portion_leaves_digestion_unknown():
    from guna_engine.incompatibility import _digestion

    reading = SimpleNamespace(label="sama")
    sitting = [SimpleNamespace(payload={"items": []})]
    assert _digestion(sitting, reading, [], []) == ("unknown", ["food.portion"])


def test_strong_digestion_attenuator_reads_the_flag():
    sitting = [SimpleNamespace(payload={"portion": "usual"})]
    for strong, label in ((True, "present"), (False, "absent"), (None, "unknown")):
        assert "strong_digestion" in _attenuators(sitting, None, strong)[label]


# --- Malformed legacy food history (Review B) ---------------------------------------------


def _seed_legacy_food(store, entry_id, payload, occurred):
    import json

    from guna_engine.store.common import fmt

    when = fmt(occurred)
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
        {"items": 123, "portion": "usual"},
        {"items": [None], "portion": "bogus"},
        {"items": ["milk"]},
        {"items": ["milk"], "portion": "bogus"},
        {"items": ["milk"], "portion": None},
        {},
        {"items": [], "portion": "usual"},
        {"items": "milk", "portion": "usual"},
        {"items": ["   "], "portion": "usual"},
        {"items": ["milk", 42], "portion": "usual"},
    ],
)
def test_malformed_legacy_food_forms_no_sitting(store, payload):
    _seed_legacy_food(store, "legacy-bad", payload, T0)
    assert group_sittings(store.current("food")) == []
    assert check_sittings(store) == []


@pytest.mark.parametrize(
    "payload",
    [
        {"items": 123, "portion": "usual"},
        {"items": [None], "portion": "bogus"},
        {"items": ["milk"]},
        {"items": ["milk"], "portion": "bogus"},
    ],
)
def test_invalid_legacy_row_does_not_bridge_valid_sittings(store, payload):
    first_at = datetime(2030, 3, 4, 12, 0, tzinfo=UTC)
    mid_at = datetime(2030, 3, 4, 12, 40, tzinfo=UTC)
    second_at = datetime(2030, 3, 4, 13, 20, tzinfo=UTC)

    eat(store, 0, ["Honey"], occurred=first_at, temperature="room", processing=["raw"])
    eat(store, 0, ["Cow's milk"], occurred=second_at, temperature="room", processing=["raw"])
    expected_sittings = [[e.entry_id for e in s] for s in group_sittings(store.current("food"))]
    expected_checks = check_sittings(store)
    assert len(expected_sittings) == 2

    _seed_legacy_food(store, "legacy-bridge", payload, mid_at)
    actual_sittings = [[e.entry_id for e in s] for s in group_sittings(store.current("food"))]
    actual_checks = check_sittings(store)
    assert actual_sittings == expected_sittings
    assert actual_checks == expected_checks
