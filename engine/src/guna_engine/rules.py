"""Reference rules (ADR-005 §6): loading, checking, and evaluating pair rules.

The rule files are ``rules_dosha_mapping.json`` (taste, post-digestive effect and potency to
doṣa, the override order and the exceptions to taste) and ``rules_incompatibility.json`` (the eighteen kinds of
incompatible food, named pairs and taste clashes). Both follow
``data/schemas/rule.schema.json``. Every rule is a prior to test, with its text and verse
(hard rule 6).

Evaluation follows ADR-003: a rule returns ``conflict``, ``clear`` or ``unknown``, and it
returns ``unknown`` whenever a missing input could change the answer. An untagged dish
matches nothing and is never read as "no conflict".

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

import json
import re
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from importlib import resources
from itertools import combinations
from typing import Any, Literal

Verdict = Literal["conflict", "clear", "unknown"]

KINDS = (
    "taste_dosha",
    "vipaka_dosha",
    "virya_dosha",
    "override_order",
    "incompatibility_kind",
    "pair",
    "taste_clash",
    "combination_exception",
    "taste_exception",
)
TASTES = ("sweet", "sour", "salty", "pungent", "bitter", "astringent")
DOSHAS = ("vata", "pitta", "kapha")
DIRECTIONS = ("lowers", "raises", "raises_in_excess")
MAPPING_VALUES = {
    "taste_dosha": TASTES,
    "vipaka_dosha": ("sweet", "sour", "pungent"),
    "virya_dosha": ("hot", "cold"),
}
ORDER_PROPERTIES = ("rasa", "vipaka", "virya", "prabhava")
RESPECTS = ("rasa", "virya", "vipaka")
EXCEPTION_CHANNELS = ("dosha", "potency", "action")
EXCEPTION_ACTIONS = ("avrsya", "stambhana", "eye_harm")
EXCEPTION_CONDITIONS = ("aged",)
_ID = re.compile(r"^[a-z][a-z0-9_]*$")


@dataclass(frozen=True)
class Rule:
    """One reference rule; ``data`` holds the full record as stored."""

    id: str
    kind: str
    mapping: str
    inputs_required: tuple[str, ...]
    data: Mapping[str, Any]


@dataclass(frozen=True)
class RuleSet:
    """A loaded rule file."""

    name: str
    source: str
    rules: tuple[Rule, ...]
    tag_vocabulary: Mapping[str, str]

    def of_kind(self, kind: str) -> tuple[Rule, ...]:
        """The rules of one kind, in file order."""
        return tuple(rule for rule in self.rules if rule.kind == kind)

    def by_id(self, rule_id: str) -> Rule:
        """The rule with this id; ``KeyError`` if there is none."""
        for rule in self.rules:
            if rule.id == rule_id:
                return rule
        raise KeyError(rule_id)


def load_rules(name: str) -> RuleSet:
    """Load a packaged rule file by name (without ``.json``) after checking it."""
    text = resources.files("guna_engine.data").joinpath(f"{name}.json").read_text("utf-8")
    data = json.loads(text)
    problems = validate_rules(data)
    if problems:
        raise ValueError(f"{name}.json: " + "; ".join(problems))
    rules = tuple(
        Rule(
            id=r["id"],
            kind=r["kind"],
            mapping=r["mapping"],
            inputs_required=tuple(r["inputs_required"]),
            data=r,
        )
        for r in data["rules"]
    )
    return RuleSet(
        name=name,
        source=data["source"],
        rules=rules,
        tag_vocabulary=dict(data.get("tag_vocabulary", {})),
    )


# --- Checking -----------------------------------------------------------------------------


def _text(value: object) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _tag_list(value: object) -> bool:
    return (
        isinstance(value, list)
        and bool(value)
        and len(set(value)) == len(value)
        and all(isinstance(t, str) and _ID.match(t) for t in value)
    )


def _pushes_problems(where: str, pushes: object) -> list[str]:
    if not isinstance(pushes, list) or not pushes:
        return [f"{where}: pushes must be a non-empty list"]
    problems = []
    for push in pushes:
        if not isinstance(push, dict) or set(push) != {"dosha", "direction"}:
            problems.append(f"{where}: each push has exactly dosha and direction")
        elif push["dosha"] not in DOSHAS or push["direction"] not in DIRECTIONS:
            problems.append(f"{where}: push {push} names an unknown doṣa or direction")
    return problems


def _kind_problems(where: str, rule: Mapping[str, Any], vocabulary: Mapping[str, str]) -> list[str]:
    kind = rule["kind"]
    problems: list[str] = []
    if kind in MAPPING_VALUES:
        if rule.get("value") not in MAPPING_VALUES[kind]:
            problems.append(f"{where}: value must be one of {', '.join(MAPPING_VALUES[kind])}")
        problems += _pushes_problems(where, rule.get("pushes"))
    elif kind == "override_order":
        order = rule.get("order")
        if not isinstance(order, list) or sorted(order) != sorted(ORDER_PROPERTIES):
            problems.append(f"{where}: order must list rasa, vipaka, virya and prabhava once each")
        weights = rule.get("starting_weights")
        if not isinstance(weights, dict) or not all(
            isinstance(w, (int, float)) and w >= 0 for w in weights.values()
        ):
            problems.append(f"{where}: starting_weights must map properties to numbers ≥ 0")
    elif kind == "incompatibility_kind":
        if not _text(rule.get("compares")):
            problems.append(f"{where}: compares is missing")
        examples = rule.get("examples")
        if not isinstance(examples, list) or not examples or not all(map(_text, examples)):
            problems.append(f"{where}: examples must list at least one textual example")
        if rule.get("testable_within_days") not in ("yes", "no", "partly"):
            problems.append(f"{where}: testable_within_days must be yes, no or partly")
        if not rule["inputs_required"]:
            problems.append(f"{where}: an incompatibility kind must list its required inputs")
    elif kind == "pair":
        for key in ("tags_a", "tags_b"):
            if not _tag_list(rule.get(key)):
                problems.append(f"{where}: {key} must be a non-empty list of distinct tags")
            elif vocabulary:
                unknown = [t for t in rule[key] if t not in vocabulary]
                if unknown:
                    problems.append(f"{where}: tags not in the vocabulary: {', '.join(unknown)}")
        if rule.get("relation") not in ("together", "after"):
            problems.append(f"{where}: relation must be together or after")
        if rule.get("pair_kind") not in ("combination", "order", "dose", "processing"):
            problems.append(f"{where}: pair_kind must be combination, order, dose or processing")
        if not isinstance(rule.get("severity_note"), bool):
            problems.append(f"{where}: severity_note must be true or false")
        if "ingredient_tags" not in rule["inputs_required"]:
            problems.append(f"{where}: a pair rule needs ingredient_tags among its inputs")
    elif kind == "taste_clash":
        tastes = rule.get("tastes")
        if (
            not isinstance(tastes, list)
            or len(tastes) != 2
            or len(set(tastes)) != 2
            or not set(tastes) <= set(TASTES)
        ):
            problems.append(f"{where}: tastes must name two different tastes")
        respects = rule.get("respects")
        if (
            not isinstance(respects, list)
            or not 1 <= len(respects) <= 3
            or len(set(respects)) != len(respects)
            or not set(respects) <= set(RESPECTS)
        ):
            problems.append(f"{where}: respects must list one to three of rasa, virya, vipaka")
        if rule.get("starting_weight") != 0:
            problems.append(f"{where}: a taste clash starts at weight 0")
    elif kind == "taste_exception":
        problems += _taste_exception_problems(where, rule, vocabulary)
    elif kind == "combination_exception":
        if not _tag_list(rule.get("tags")) or len(rule["tags"]) < 2:
            problems.append(f"{where}: tags must list at least two distinct tags")
        if not _text(rule.get("effect")):
            problems.append(f"{where}: effect is missing")
    return problems


def _cancel_problems(where: str, cancel: object) -> list[str]:
    if not isinstance(cancel, dict) or cancel.get("channel") not in EXCEPTION_CHANNELS:
        return [f"{where}: each cancel needs a channel: dosha, potency or action"]
    channel = cancel["channel"]
    if channel == "dosha":
        ok = (
            set(cancel) == {"channel", "dosha", "direction"}
            and cancel["dosha"] in DOSHAS
            and cancel["direction"] in DIRECTIONS
        )
        return [] if ok else [f"{where}: a dosha cancel has exactly a known doṣa and direction"]
    if channel == "potency":
        ok = set(cancel) == {"channel", "value"} and cancel["value"] in ("hot", "cold")
        return [] if ok else [f"{where}: a potency cancel has exactly a value, hot or cold"]
    ok = set(cancel) == {"channel", "action"} and cancel["action"] in EXCEPTION_ACTIONS
    actions = ", ".join(EXCEPTION_ACTIONS)
    return [] if ok else [f"{where}: an action cancel has exactly an action: {actions}"]


def _taste_exception_problems(
    where: str, rule: Mapping[str, Any], vocabulary: Mapping[str, str]
) -> list[str]:
    problems: list[str] = []
    tastes = rule.get("tastes")
    if (
        not isinstance(tastes, list)
        or not tastes
        or len(set(tastes)) != len(tastes)
        or not set(tastes) <= set(TASTES)
    ):
        problems.append(f"{where}: tastes must list one or more distinct tastes")
    cancels = rule.get("cancels")
    if not isinstance(cancels, list) or not cancels:
        problems.append(f"{where}: cancels must be a non-empty list")
    else:
        for cancel in cancels:
            problems += _cancel_problems(where, cancel)
    entries = rule.get("applies_to")
    if not isinstance(entries, list) or not entries:
        problems.append(f"{where}: applies_to must name at least one item")
        entries = []
    allowed = {"english", "sanskrit", "item_id", "tag", "condition"}
    for entry in entries:
        if (
            not isinstance(entry, dict)
            or not set(entry) <= allowed
            or not _text(entry.get("english"))
            or not _text(entry.get("sanskrit"))
        ):
            problems.append(f"{where}: each applies_to entry has english and sanskrit names")
            continue
        if "item_id" in entry and not (
            isinstance(entry["item_id"], str) and _ID.match(entry["item_id"])
        ):
            problems.append(f"{where}: item_id {entry['item_id']!r} is not an item id")
        if "tag" in entry:
            tag = entry["tag"]
            if not (isinstance(tag, str) and _ID.match(tag)):
                problems.append(f"{where}: tag {tag!r} is not a tag")
            elif vocabulary and tag not in vocabulary:
                problems.append(f"{where}: tags not in the vocabulary: {tag}")
        if "condition" in entry:
            if entry["condition"] not in EXCEPTION_CONDITIONS:
                problems.append(
                    f"{where}: condition must be one of {', '.join(EXCEPTION_CONDITIONS)}"
                )
            elif "item_id" not in entry and "tag" not in entry:
                problems.append(f"{where}: a condition needs an item_id or tag to qualify")
    if "item_identity" not in rule["inputs_required"]:
        problems.append(f"{where}: a taste exception needs item_identity among its inputs")
    return problems


def validate_rules(data: object) -> list[str]:
    """Plain-language problems with a rule file's content; empty when it is sound."""
    if not isinstance(data, dict):
        return ["the file must hold an object"]
    problems: list[str] = []
    allowed = {"version", "source", "tag_vocabulary", "rules"}
    if extra := sorted(set(data) - allowed):
        problems.append(f"unexpected top-level keys: {', '.join(extra)}")
    if data.get("version") != 1:
        problems.append("version must be 1")
    if not _text(data.get("source")):
        problems.append("source is missing")
    vocabulary = data.get("tag_vocabulary", {})
    if not isinstance(vocabulary, dict) or not all(
        isinstance(k, str) and _ID.match(k) and _text(v) for k, v in vocabulary.items()
    ):
        problems.append("tag_vocabulary must map tags to plain descriptions")
        vocabulary = {}
    rules = data.get("rules")
    if not isinstance(rules, list) or not rules:
        return [*problems, "rules must be a non-empty list"]
    seen: set[str] = set()
    for index, rule in enumerate(rules):
        where = f"rule {index}"
        if not isinstance(rule, dict):
            problems.append(f"{where}: must be an object")
            continue
        missing = [
            k for k in ("id", "kind", "source", "mapping", "inputs_required") if k not in rule
        ]
        if missing:
            problems.append(f"{where}: missing {', '.join(missing)}")
            continue
        where = f"rule {rule['id']!r}"
        if not isinstance(rule["id"], str) or not _ID.match(rule["id"]):
            problems.append(f"{where}: id must be lower-case letters, digits and underscores")
        if rule["id"] in seen:
            problems.append(f"{where}: duplicate id")
        seen.add(rule["id"])
        if rule["kind"] not in KINDS:
            problems.append(f"{where}: unknown kind {rule['kind']!r}")
            continue
        source = rule["source"]
        if (
            not isinstance(source, dict)
            or not _text(source.get("text"))
            or not _text(source.get("verse"))
            or not set(source) <= {"text", "verse", "checked_against"}
        ):
            problems.append(f"{where}: source needs text and verse (hard rule 6)")
        if rule["mapping"] not in ("classical", "ours"):
            problems.append(f"{where}: mapping must be classical or ours")
        inputs = rule["inputs_required"]
        if not isinstance(inputs, list) or not all(map(_text, inputs)):
            problems.append(f"{where}: inputs_required must be a list of input names")
            continue
        problems += _kind_problems(where, rule, vocabulary)
    return problems


# --- Evaluating pair rules ----------------------------------------------------------------


@dataclass(frozen=True)
class MealItem:
    """One item of a sitting, in the order it was taken.

    ``tags`` is ``None`` when the item carries no ingredient tags (an unmatched free-typed
    dish): it is unknown, not "matches nothing safely". Derived tags (``heated``,
    ``chilled``) are added by the caller from the food entry.
    """

    tags: frozenset[str] | None
    position: int = 0


@dataclass(frozen=True)
class PairResult:
    """A pair rule's verdict, the inputs it lacked and the item positions that matched."""

    rule_id: str
    verdict: Verdict
    missing: tuple[str, ...]
    matched: tuple[int, int] | None


def _match(rule: Rule, items: Sequence[MealItem]) -> tuple[int, int] | None:
    tags_a, tags_b = set(rule.data["tags_a"]), set(rule.data["tags_b"])
    tagged = [item for item in items if item.tags is not None]
    for first in tagged:
        if not first.tags & tags_a:  # type: ignore[operator]
            continue
        for second in tagged:
            if not second.tags & tags_b:  # type: ignore[operator]
                continue
            if rule.data["relation"] == "together" or second.position > first.position:
                return (first.position, second.position)
    return None


def evaluate_pair(
    rule: Rule,
    items: Sequence[MealItem],
    available_inputs: frozenset[str] = frozenset({"ingredient_tags"}),
) -> PairResult:
    """Evaluate a pair rule on one sitting (ADR-005 §6, ADR-003).

    ``together`` matches two items of the sitting, or one dish carrying both tags.
    ``after`` matches an item tagged ``tags_b`` taken after one tagged ``tags_a``. A match
    among tagged items is a conflict unless another required input (such as
    ``ingredient_amounts`` for the honey-and-ghee rule) is missing, which makes it unknown.
    With no match, any untagged item makes the result unknown; otherwise it is clear.
    """
    if rule.kind != "pair":
        raise ValueError(f"{rule.id} is a {rule.kind} rule, not a pair rule")
    untagged = any(item.tags is None for item in items)
    missing_other = tuple(
        name
        for name in rule.inputs_required
        if name != "ingredient_tags" and name not in available_inputs
    )
    matched = _match(rule, items)
    if matched is not None:
        verdict: Verdict = "unknown" if missing_other else "conflict"
        return PairResult(rule.id, verdict, missing_other, matched)
    if untagged:
        return PairResult(rule.id, "unknown", ("ingredient_tags",), None)
    return PairResult(rule.id, "clear", (), None)


def taste_pairs() -> tuple[tuple[str, str], ...]:
    """Every unordered pair of the six tastes, in the text's order (Su. Sū. 20.16)."""
    return tuple(combinations(TASTES, 2))


# --- Applying taste exceptions ------------------------------------------------------------


@dataclass(frozen=True)
class CancelledPushes:
    """The taste-to-doṣa pushes the exceptions drop for one item (ADR-005 §6, ADR-003).

    ``cancelled`` holds ``(taste, dosha, direction)`` triples, ``rule_ids`` the exceptions
    that applied, and ``missing`` the inputs that could have changed the answer (the item's
    identity, or a condition such as ``aged``). With an input missing, the general push
    stands and the caller reports the input as missing.
    """

    cancelled: tuple[tuple[str, str, str], ...]
    rule_ids: tuple[str, ...]
    missing: tuple[str, ...]


def _entry_applies(
    entry: Mapping[str, Any],
    item_id: str | None,
    tags: frozenset[str] | None,
    conditions: Mapping[str, bool],
) -> tuple[bool, tuple[str, ...]]:
    named = ("item_id" in entry and entry["item_id"] == item_id) or (
        "tag" in entry and tags is not None and entry["tag"] in tags
    )
    if not named:
        return False, ()
    condition = entry.get("condition")
    if condition is None:
        return True, ()
    if condition not in conditions:
        return False, (f"item_{condition}",)
    return bool(conditions[condition]), ()


def cancelled_taste_pushes(
    rules: RuleSet,
    tastes: Sequence[str],
    item_id: str | None = None,
    tags: frozenset[str] | None = None,
    conditions: Mapping[str, bool] | None = None,
) -> CancelledPushes:
    """The doṣa pushes of ``tastes`` that a ``taste_exception`` rule drops for this item.

    An exception names items by catalogue id or ingredient tag (A.H. Sū. 10.33–35½;
    Ca. Sū. 26.48–51). Only ``dosha`` cancels are returned; ``potency`` and ``action``
    cancels are descriptive. A cancelled push is dropped, never reversed: the texts say
    the item does not act as its taste generally does, not that it acts the other way.
    An item with neither an id nor tags matches nothing and reports ``item_identity`` as
    missing; a matched entry whose condition is unrecorded reports that condition.
    """
    conditions = conditions or {}
    cancelled: list[tuple[str, str, str]] = []
    rule_ids: list[str] = []
    missing: list[str] = []
    for rule in rules.of_kind("taste_exception"):
        shared = [t for t in rule.data["tastes"] if t in tastes]
        dosha_cancels = [c for c in rule.data["cancels"] if c["channel"] == "dosha"]
        if not shared or not dosha_cancels:
            continue
        if item_id is None and tags is None:
            missing.append("item_identity")
            continue
        applies = False
        for entry in rule.data["applies_to"]:
            hit, lacking = _entry_applies(entry, item_id, tags, conditions)
            missing.extend(lacking)
            applies = applies or hit
        if applies:
            rule_ids.append(rule.id)
            for taste in shared:
                for cancel in dosha_cancels:
                    triple = (taste, cancel["dosha"], cancel["direction"])
                    if triple not in cancelled:
                        cancelled.append(triple)
    return CancelledPushes(tuple(cancelled), tuple(rule_ids), tuple(dict.fromkeys(missing)))
