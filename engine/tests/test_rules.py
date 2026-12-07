"""Reference rule files and the pair evaluator (ADR-005 §6, #111)."""

from __future__ import annotations

import copy
import json
from pathlib import Path

import pytest

from guna_engine.rules import (
    TASTES,
    MealItem,
    cancelled_taste_pushes,
    evaluate_pair,
    load_rules,
    taste_pairs,
    validate_rules,
)

ROOT = Path(__file__).resolve().parents[2]
NAMES = ("rules_dosha_mapping", "rules_incompatibility")


def _raw(name: str) -> dict:
    return json.loads((ROOT / "data" / "classical" / f"{name}.json").read_text(encoding="utf-8"))


@pytest.fixture(scope="module")
def mapping():
    return load_rules("rules_dosha_mapping")


@pytest.fixture(scope="module")
def incompat():
    return load_rules("rules_incompatibility")


# --- The files ----------------------------------------------------------------------------


@pytest.mark.parametrize("name", NAMES)
def test_file_is_valid(name: str) -> None:
    assert validate_rules(_raw(name)) == []


@pytest.mark.parametrize("name", NAMES)
def test_package_copy_is_identical(name: str) -> None:
    source = ROOT / "data" / "classical" / f"{name}.json"
    copy_ = ROOT / "engine" / "src" / "guna_engine" / "data" / f"{name}.json"
    assert source.read_bytes() == copy_.read_bytes()


@pytest.mark.parametrize("name", NAMES)
def test_every_rule_has_a_source_with_text_and_verse(name: str) -> None:
    for rule in load_rules(name).rules:
        source = rule.data["source"]
        assert source["text"].strip() and source["verse"].strip(), rule.id


@pytest.mark.parametrize("name", NAMES)
def test_every_classical_rule_names_what_it_was_checked_against(name: str) -> None:
    for rule in load_rules(name).rules:
        if rule.mapping == "classical":
            assert rule.data["source"].get("checked_against"), rule.id


def test_taste_dosha_three_raise_and_three_lower_each_dosha(mapping) -> None:
    rules = mapping.of_kind("taste_dosha")
    assert sorted(r.data["value"] for r in rules) == sorted(TASTES)
    for dosha in ("vata", "pitta", "kapha"):
        raise_ = {
            r.data["value"]
            for r in rules
            for p in r.data["pushes"]
            if p == {"dosha": dosha, "direction": "raises"}
        }
        lower = {
            r.data["value"]
            for r in rules
            for p in r.data["pushes"]
            if p == {"dosha": dosha, "direction": "lowers"}
        }
        assert len(raise_) == 3 and len(lower) == 3 and not raise_ & lower, dosha


def test_taste_dosha_follows_ca_vi_1_6(mapping) -> None:
    def pushes(taste: str, direction: str) -> set[str]:
        rule = mapping.by_id(f"taste_dosha_{taste}")
        return {p["dosha"] for p in rule.data["pushes"] if p["direction"] == direction}

    assert pushes("sweet", "lowers") == {"vata", "pitta"}
    assert pushes("sweet", "raises") == {"kapha"}
    assert pushes("pungent", "raises") == {"vata", "pitta"}
    assert pushes("sour", "raises") == {"pitta", "kapha"}
    assert pushes("astringent", "lowers") == {"pitta", "kapha"}


def test_each_post_digestive_effect_raises_one_dosha(mapping) -> None:
    rules = mapping.of_kind("vipaka_dosha")
    raised = {r.data["value"]: [p["dosha"] for p in r.data["pushes"]] for r in rules}
    assert raised == {"pungent": ["vata"], "sweet": ["kapha"], "sour": ["pitta"]}
    assert all(p["direction"] == "raises" for r in rules for p in r.data["pushes"])


def test_potency_mapping_is_labelled_ours(mapping) -> None:
    rules = mapping.of_kind("virya_dosha")
    assert {r.data["value"] for r in rules} == {"hot", "cold"}
    assert all(r.mapping == "ours" for r in rules)


def test_override_order_matches_adr_005(mapping) -> None:
    (rule,) = mapping.of_kind("override_order")
    assert rule.data["order"] == ["rasa", "vipaka", "virya", "prabhava"]
    assert rule.data["starting_weights"] == {
        "rasa": 1.0,
        "vipaka": 1.5,
        "virya": 2.0,
        "dosha_action": 1.0,
    }
    assert rule.data["dominant_multiplier"] == 2.0
    assert rule.mapping == "ours"


def test_eighteen_kinds_match_viruddha_table_and_list_inputs(incompat) -> None:
    kinds = incompat.of_kind("incompatibility_kind")
    table = json.loads((ROOT / "data" / "classical" / "viruddha.json").read_text("utf-8"))
    assert [r.id for r in kinds] == [f"viruddha_{k['id']}" for k in table["kinds"]]
    assert len(kinds) == 18
    for rule in kinds:
        assert rule.inputs_required, rule.id
        assert rule.data["examples"], rule.id


def test_every_pair_tag_is_in_the_vocabulary(incompat) -> None:
    for rule in incompat.of_kind("pair"):
        for tag in rule.data["tags_a"] + rule.data["tags_b"]:
            assert tag in incompat.tag_vocabulary, (rule.id, tag)


def test_adr_005_starting_tags_are_all_in_the_vocabulary(incompat) -> None:
    starting = {
        "milk", "curd", "buttermilk", "fish", "meat_domestic", "meat_marsh", "meat_water",
        "pork", "honey", "jaggery", "radish", "banana", "sour_fruit", "black_gram",
        "sprouted_grain", "ghee", "hot_water",
    }  # fmt: skip
    assert starting <= set(incompat.tag_vocabulary)


def test_severe_pairs_are_flagged(incompat) -> None:
    severe = {r.id for r in incompat.of_kind("pair") if r.data["severity_note"]}
    assert severe == {"pair_heated_honey", "pair_black_nightshade_honey"}


def test_taste_clashes_cover_every_pair_and_always_include_taste(incompat) -> None:
    rules = incompat.of_kind("taste_clash")
    assert [tuple(r.data["tastes"]) for r in rules] == list(taste_pairs())
    for rule in rules:
        assert "rasa" in rule.data["respects"], rule.id
        assert rule.data["starting_weight"] == 0


def test_taste_clash_respects_follow_su_su_20_16(incompat) -> None:
    def respects(a: str, b: str) -> set[str]:
        return set(incompat.by_id(f"taste_clash_{a}_{b}").data["respects"])

    assert respects("sweet", "sour") == {"rasa", "virya"}
    assert respects("sweet", "pungent") == {"rasa", "virya", "vipaka"}
    assert respects("sweet", "bitter") == {"rasa", "vipaka"}
    assert respects("sour", "salty") == {"rasa"}
    assert respects("pungent", "astringent") == {"rasa", "virya"}
    assert respects("bitter", "astringent") == {"rasa"}


def test_no_combination_exception_is_encoded(incompat) -> None:
    assert incompat.of_kind("combination_exception") == ()


# --- validate_rules refuses broken content ------------------------------------------------


def _first(data: dict, kind: str) -> dict:
    return next(r for r in data["rules"] if r["kind"] == kind)


@pytest.mark.parametrize(
    ("change", "message"),
    [
        (lambda d: _first(d, "pair")["source"].pop("verse"), "hard rule 6"),
        (lambda d: _first(d, "pair").update(kind="hunch"), "unknown kind"),
        (lambda d: _first(d, "pair").update(inputs_required=[]), "ingredient_tags"),
        (lambda d: _first(d, "pair")["tags_b"].append("durian"), "not in the vocabulary"),
        (lambda d: _first(d, "taste_clash").update(starting_weight=1), "weight 0"),
        (lambda d: _first(d, "taste_clash").update(respects=[]), "one to three"),
        (lambda d: _first(d, "incompatibility_kind").update(inputs_required=[]), "required inputs"),
        (lambda d: _first(d, "incompatibility_kind").update(examples=[]), "example"),
        (lambda d: d["rules"].append(copy.deepcopy(d["rules"][0])), "duplicate id"),
        (lambda d: _first(d, "pair").update(mapping="probably"), "classical or ours"),
        (lambda d: d.update(extra=1), "unexpected top-level"),
    ],
)
def test_validate_rules_names_the_problem(change, message: str) -> None:
    data = copy.deepcopy(_raw("rules_incompatibility"))
    change(data)
    problems = validate_rules(data)
    assert any(message in p for p in problems), problems


def test_validate_rules_refuses_a_bad_override_order() -> None:
    data = copy.deepcopy(_raw("rules_dosha_mapping"))
    _first(data, "override_order")["order"] = ["rasa", "rasa", "virya", "prabhava"]
    assert any("order must list" in p for p in validate_rules(data))


def test_validate_rules_refuses_a_bad_push() -> None:
    data = copy.deepcopy(_raw("rules_dosha_mapping"))
    _first(data, "taste_dosha")["pushes"] = [{"dosha": "ether", "direction": "raises"}]
    assert any("unknown doṣa" in p for p in validate_rules(data))


# --- evaluate_pair ------------------------------------------------------------------------


def _items(*tag_sets: set[str] | None) -> list[MealItem]:
    return [
        MealItem(tags=None if tags is None else frozenset(tags), position=i)
        for i, tags in enumerate(tag_sets)
    ]


def test_together_conflicts_across_items_and_within_one_dish(incompat) -> None:
    rule = incompat.by_id("pair_fish_milk")
    across = evaluate_pair(rule, _items({"fish"}, {"rice"}, {"milk"}))
    assert across.verdict == "conflict" and across.matched == (0, 2)
    within = evaluate_pair(rule, _items({"fish", "milk"}))
    assert within.verdict == "conflict" and within.matched == (0, 0)


def test_all_tagged_without_a_match_is_clear(incompat) -> None:
    result = evaluate_pair(incompat.by_id("pair_fish_milk"), _items({"fish"}, {"rice"}))
    assert result.verdict == "clear" and result.missing == ()


def test_an_untagged_item_makes_no_match_unknown(incompat) -> None:
    result = evaluate_pair(incompat.by_id("pair_fish_milk"), _items({"fish"}, None))
    assert result.verdict == "unknown"
    assert result.missing == ("ingredient_tags",)


def test_a_match_among_tagged_items_stands_despite_an_untagged_one(incompat) -> None:
    result = evaluate_pair(incompat.by_id("pair_fish_milk"), _items({"fish"}, None, {"milk"}))
    assert result.verdict == "conflict"


def test_after_needs_the_second_tag_later(incompat) -> None:
    rule = incompat.by_id("pair_hot_water_after_honey")
    assert evaluate_pair(rule, _items({"honey"}, {"hot_water"})).verdict == "conflict"
    assert evaluate_pair(rule, _items({"hot_water"}, {"honey"})).verdict == "clear"
    assert evaluate_pair(rule, _items({"honey", "hot_water"})).verdict == "clear"


def test_missing_amounts_make_a_honey_ghee_match_unknown(incompat) -> None:
    rule = incompat.by_id("pair_honey_ghee_equal")
    matched = evaluate_pair(rule, _items({"honey"}, {"ghee"}))
    assert matched.verdict == "unknown"
    assert matched.missing == ("ingredient_amounts",)
    with_amounts = evaluate_pair(
        rule,
        _items({"honey"}, {"ghee"}),
        available_inputs=frozenset({"ingredient_tags", "ingredient_amounts"}),
    )
    assert with_amounts.verdict == "conflict"
    assert evaluate_pair(rule, _items({"ghee"}, {"rice"})).verdict == "clear"


def test_an_empty_sitting_is_clear(incompat) -> None:
    assert evaluate_pair(incompat.by_id("pair_fish_milk"), []).verdict == "clear"


def test_evaluate_pair_refuses_other_kinds(mapping) -> None:
    with pytest.raises(ValueError, match="not a pair rule"):
        evaluate_pair(mapping.by_id("override_order"), _items({"milk"}))


def test_by_id_raises_for_an_unknown_rule(incompat) -> None:
    with pytest.raises(KeyError):
        incompat.by_id("pair_durian_milk")


# --- Taste exceptions (A.H. Sū. 10.33–35½; Ca. Sū. 26.48–51; #140) --------------------------


def _exceptions(mapping) -> dict:
    return {r.id: r.data for r in mapping.of_kind("taste_exception")}


def test_every_dosha_cancel_names_a_push_of_its_taste(mapping) -> None:
    pushes = {r.data["value"]: r.data["pushes"] for r in mapping.of_kind("taste_dosha")}
    for rule_id, rule in _exceptions(mapping).items():
        for cancel in rule["cancels"]:
            if cancel["channel"] != "dosha":
                continue
            push = {"dosha": cancel["dosha"], "direction": cancel["direction"]}
            for taste in rule["tastes"]:
                assert push in pushes[taste], (rule_id, taste)


def test_exception_item_ids_are_catalogued(mapping) -> None:
    items = json.loads(
        (ROOT / "data" / "classical" / "items_ca_su_27.json").read_text(encoding="utf-8")
    )
    ids = {item["id"] for item in items["items"]}
    for rule_id, rule in _exceptions(mapping).items():
        for entry in rule["applies_to"]:
            if "item_id" in entry:
                assert entry["item_id"] in ids, (rule_id, entry["item_id"])


def test_exception_tags_are_in_the_shared_vocabulary(mapping, incompat) -> None:
    for rule_id, rule in _exceptions(mapping).items():
        for entry in rule["applies_to"]:
            if "tag" in entry:
                assert entry["tag"] in incompat.tag_vocabulary, (rule_id, entry["tag"])


def test_ashtanga_hridaya_exceptions_are_encoded(mapping) -> None:
    rules = _exceptions(mapping)
    sweet = rules["taste_exception_sweet_kapha"]
    assert sweet["cancels"] == [{"channel": "dosha", "dosha": "kapha", "direction": "raises"}]
    assert [e["sanskrit"] for e in sweet["applies_to"]] == [
        "jīrṇa śāli",
        "jīrṇa yava",
        "mudga",
        "godhūma",
        "kṣaudra",
        "sitā",
        "jāṅgala āmiṣa",
    ]
    sour = rules["taste_exception_sour_pitta"]
    assert [e["sanskrit"] for e in sour["applies_to"]] == ["dāḍima", "āmalaka"]
    bitter = rules["taste_exception_bitter_pungent_vata"]
    assert bitter["tastes"] == ["bitter", "pungent"]
    assert len(bitter["applies_to"]) == 5
    assert rules["taste_exception_astringent_cold_binding"]["applies_to"][0]["sanskrit"] == "abhayā"
    for rule in rules.values():
        assert rule["source"]["checked_against"]


def test_only_aha_10_cancels_dosha_pushes(mapping) -> None:
    with_dosha = {
        rule_id
        for rule_id, rule in _exceptions(mapping).items()
        if any(c["channel"] == "dosha" for c in rule["cancels"])
    }
    assert with_dosha == {
        "taste_exception_sweet_kapha",
        "taste_exception_sour_pitta",
        "taste_exception_bitter_pungent_vata",
    }


def test_wheat_drops_the_sweet_kapha_push(mapping) -> None:
    result = cancelled_taste_pushes(mapping, ["sweet"], item_id="wheat")
    assert result.cancelled == (("sweet", "kapha", "raises"),)
    assert result.rule_ids == ("taste_exception_sweet_kapha",)
    assert result.missing == ()


def test_a_tag_matches_an_exception(mapping) -> None:
    result = cancelled_taste_pushes(mapping, ["sweet"], tags=frozenset({"meat_dryland"}))
    assert result.cancelled == (("sweet", "kapha", "raises"),)


def test_old_rice_needs_its_age(mapping) -> None:
    unknown = cancelled_taste_pushes(mapping, ["sweet"], item_id="shali_rice")
    assert unknown.cancelled == ()
    assert unknown.missing == ("item_aged",)
    old = cancelled_taste_pushes(
        mapping, ["sweet"], item_id="shali_rice", conditions={"aged": True}
    )
    assert old.cancelled == (("sweet", "kapha", "raises"),)
    new = cancelled_taste_pushes(
        mapping, ["sweet"], item_id="shali_rice", conditions={"aged": False}
    )
    assert new.cancelled == () and new.missing == ()


def test_an_unidentified_item_reports_its_identity_missing(mapping) -> None:
    result = cancelled_taste_pushes(mapping, ["sweet"])
    assert result.cancelled == ()
    assert result.missing == ("item_identity",)


def test_an_unlisted_item_keeps_every_push(mapping) -> None:
    result = cancelled_taste_pushes(
        mapping, ["sweet"], item_id="cow_milk", tags=frozenset({"milk"})
    )
    assert result == type(result)((), (), ())


def test_only_the_shared_taste_is_cancelled(mapping) -> None:
    result = cancelled_taste_pushes(mapping, ["pungent", "sweet"], item_id="dry_ginger")
    assert result.cancelled == (("pungent", "vata", "raises"),)


def test_descriptive_cancels_change_no_push(mapping) -> None:
    result = cancelled_taste_pushes(mapping, ["salty", "astringent"], item_id="rock_salt")
    assert result.cancelled == ()


@pytest.mark.parametrize(
    ("change", "message"),
    [
        (lambda r: r.update(tastes=["umami"]), "distinct tastes"),
        (lambda r: r.update(cancels=[]), "non-empty"),
        (lambda r: r.update(cancels=[{"channel": "mood"}]), "needs a channel"),
        (
            lambda r: r.update(
                cancels=[{"channel": "dosha", "dosha": "ether", "direction": "raises"}]
            ),
            "known doṣa",
        ),
        (lambda r: r.update(cancels=[{"channel": "potency", "value": "warm"}]), "hot or cold"),
        (
            lambda r: r.update(cancels=[{"channel": "action", "action": "laxative"}]),
            "action cancel",
        ),
        (lambda r: r.update(applies_to=[]), "at least one item"),
        (lambda r: r["applies_to"].append({"english": "Mango"}), "english and sanskrit"),
        (
            lambda r: r["applies_to"].append(
                {"english": "X", "sanskrit": "x", "item_id": "Bad Id"}
            ),
            "not an item id",
        ),
        (
            lambda r: r["applies_to"].append(
                {"english": "X", "sanskrit": "x", "condition": "fresh"}
            ),
            "condition must be",
        ),
        (
            lambda r: r["applies_to"].append(
                {"english": "X", "sanskrit": "x", "condition": "aged"}
            ),
            "needs an item_id or tag",
        ),
        (lambda r: r.update(inputs_required=["item_rasa"]), "item_identity"),
    ],
)
def test_validate_rules_refuses_a_broken_taste_exception(change, message: str) -> None:
    data = copy.deepcopy(_raw("rules_dosha_mapping"))
    change(_first(data, "taste_exception"))
    problems = validate_rules(data)
    assert any(message in p for p in problems), problems


def test_validate_rules_checks_exception_tags_against_a_vocabulary() -> None:
    data = copy.deepcopy(_raw("rules_dosha_mapping"))
    data["tag_vocabulary"] = {"honey": "Honey"}
    problems = validate_rules(data)
    assert any("not in the vocabulary: sugar" in p for p in problems), problems
