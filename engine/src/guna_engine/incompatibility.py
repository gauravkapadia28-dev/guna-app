"""Incompatibility checks on logged sittings (#139; ADR-005 §6, ADR-003).

Food entries are grouped into sittings, and every pair rule and all eighteen kinds of
incompatible food (Ca. Sū. 26.86-101) are run on each. A verdict is ``conflict``,
``clear`` or ``unknown``; whatever a gap could change is ``unknown``. Results are derived
data: ``recompute`` appends a new version when an edit changes a sitting, and never
overwrites one (hard rule 4). Taste clashes (Su. Sū. 20.16) are stored for the learner
at weight 0 and are not warnings.

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from datetime import datetime, timedelta
from itertools import pairwise
from typing import Any

from . import __version__, habituation
from .agni import AgniReading, agni_estimate
from .coverage import InputReport, MissingInput, UsedInput
from .items import Item, load_items
from .quality_ledger import _find, _is_exact_food, _is_valid_food_payload
from .rules import MealItem, Rule, RuleSet, evaluate_pair, load_rules
from .store import Entry, Store, StoreView
from .store.common import fmt

#: Entries whose midpoints are this close are one sitting. Ours, not from the texts.
SITTING_WINDOW = timedelta(minutes=45)

HEATING_TEMPERATURES = ("hot", "warm")
HEATING_PROCESSES = ("boiled", "fried", "roasted", "reheated")
DERIVED_TAGS = ("heated", "chilled")

#: Inputs the engine cannot supply yet (the table in engine/docs/rules.md).
UNSUPPLIED = frozenset(
    {
        "ingredient_amounts",
        "item_rasa",
        "item_vipaka",
        "item_virya",
        "item_properties",
        "meal_guna_profile",
        "meal_rasa",
        "meal_dosha_push",
        "food.freshness",
        "cooking_quality",
        "local_humidity",
        "local_temperature",
        "state_estimate",
    }
)

#: Things that weaken an incompatibility (Ca. Sū. 26.106; Su. Sū. 20.22). Context only:
#: none of them ever turns a conflict into clear.
ATTENUATORS = (
    "habituation",
    "small_quantity",
    "strong_digestion",
    "youth",
    "oleation",
    "exercise_and_strength",
)

_WORST = {"clear": 0, "unknown": 1, "conflict": 2}


def _midpoint(entry: Entry) -> datetime:
    return entry.occurred_start + (entry.occurred_end - entry.occurred_start) / 2


def group_sittings(
    entries: Sequence[Entry], window: timedelta = SITTING_WINDOW
) -> list[list[Entry]]:
    """Food entries grouped into sittings, each in entry-time order.

    An entry joins the sitting when its ``occurred_at`` midpoint is within ``window`` of
    the one before it, so a long, unbroken meal stays one sitting (our reading).
    """
    ordered = sorted(
        (e for e in entries if _is_exact_food(e) and _is_valid_food_payload(e.payload)),
        key=lambda e: (_midpoint(e), e.occurred_start, e.entry_id),
    )
    sittings = [[ordered[0]]] if ordered else []
    for before, entry in pairwise(ordered):
        if _midpoint(entry) - _midpoint(before) <= window:
            sittings[-1].append(entry)
        else:
            sittings.append([entry])
    return sittings


@dataclass(frozen=True)
class _Tag:
    """One tag in a sitting: where it sits, and what is unrecorded if it is only possible.

    ``item`` is ``None`` for an entry-level tag that could belong to any of several items.
    """

    tag: str
    entry: int
    item: int | None
    position: int
    doubt: tuple[str, ...] = ()


@dataclass(frozen=True)
class _Plate:
    """A sitting's items: their tags, tastes and which of them are not fully described."""

    items: tuple[dict[str, Any], ...]
    tags: tuple[_Tag, ...]
    tastes: frozenset[str]
    untagged: bool
    tasteless: bool


def _names(entry: Entry) -> list[str]:
    return [
        name
        for key in ("items", "eaten_with")
        for name in entry.payload.get(key) or ()
        if isinstance(name, str) and name.strip()
    ]


def _describe(
    name: str,
    dishes: Sequence[Mapping[str, Any]],
    catalogue: Sequence[Mapping[str, Any]],
    vocabulary: frozenset[str],
) -> tuple[set[str], bool, set[str], bool]:
    """``(tags, tags complete, tastes, tastes complete)`` of one item name.

    A catalogue item is fully described even with no tags: its record lists every tag of
    the vocabulary it carries, so rice with none carries none. A name the catalogue
    doesn't know is undescribed unless its dish declares tags (ADR-003).
    """
    dish = _find(name, dishes, ("name",))
    parts = [name] if dish is None else [p["item"] for p in dish["ingredients"]]
    declared = set() if dish is None else set(dish.get("tags", ())) & vocabulary
    tags, tastes = set(declared), set()
    tagged = tasted = True
    for part in parts:
        row = _find(part, catalogue, ("id", "english", "sanskrit"))
        record: Item | None = row["record"] if row else None
        own = set(record.ingredient_tags) if record else set()
        rasa = record.properties.get("rasa", {}).get("tastes", ()) if record else ()
        tags |= own
        tastes |= {t["taste"] for t in rasa}
        tagged = tagged and record is not None
        tasted = tasted and bool(rasa)
    return tags, tagged or bool(declared), tastes, tasted


def _item_id(
    name: str,
    dishes: Sequence[Mapping[str, Any]],
    catalogue: Sequence[Mapping[str, Any]],
) -> str | None:
    """The catalogue id of one item name; ``None`` for a dish or a name it doesn't know."""
    if _find(name, dishes, ("name",)) is not None:
        return None
    row = _find(name, catalogue, ("id", "english", "sanskrit"))
    return row["id"] if row else None


def _derived(payload: Mapping[str, Any]) -> list[tuple[str, tuple[str, ...]]]:
    """``heated`` and ``chilled`` for an entry, with the unrecorded fields if only possible."""
    temperature = payload.get("temperature")
    processing = payload.get("processing")
    found: list[tuple[str, tuple[str, ...]]] = []
    if temperature in HEATING_TEMPERATURES or set(processing or ()) & set(HEATING_PROCESSES):
        found.append(("heated", ()))
    else:
        doubt = (() if temperature else ("food.temperature",)) + (
            () if processing else ("food.processing",)
        )
        if doubt:
            found.append(("heated", doubt))
    if temperature == "cold":
        found.append(("chilled", ()))
    elif not temperature:
        found.append(("chilled", ("food.temperature",)))
    return found


def _plate(
    sitting: Sequence[Entry],
    dishes: Sequence[Mapping[str, Any]],
    catalogue: Sequence[Mapping[str, Any]],
    vocabulary: frozenset[str],
) -> _Plate:
    items: list[dict[str, Any]] = []
    tags: list[_Tag] = []
    tastes: set[str] = set()
    untagged = tasteless = False
    for index, entry in enumerate(sitting):
        names = _names(entry)
        chosen = set(entry.payload.get("ingredient_tags") or ()) & vocabulary
        derived = _derived(entry.payload)
        first = len(items)
        attributed: set[str] = set()
        for number, name in enumerate(names):
            position = len(items)
            own, complete, item_tastes, tasted = _describe(name, dishes, catalogue, vocabulary)
            if len(names) == 1:
                own |= chosen
            attributed |= own
            # The entry's own picks cover all its items (#115).
            complete = complete or bool(chosen)
            tastes |= item_tastes
            tasteless = tasteless or not tasted
            untagged = untagged or not complete
            sure = own | {tag for tag, doubt in derived if not doubt}
            items.append(
                {
                    "position": position,
                    "entry_id": entry.entry_id,
                    "item_id": _item_id(name, dishes, catalogue),
                    "tags": sorted(sure) if complete or own else None,
                    "complete": complete,
                }
            )
            tags += [_Tag(tag, index, number, position) for tag in sorted(own)]
            tags += [_Tag(tag, index, number, position, doubt) for tag, doubt in derived]
        tags += [_Tag(tag, index, None, first) for tag in sorted(chosen - attributed)]
    return _Plate(tuple(items), tuple(tags), frozenset(tastes), untagged, tasteless)


def _order(sitting: Sequence[Entry], first: _Tag, second: _Tag) -> str:
    """Whether ``second`` was taken after ``first``: ``yes``, ``maybe`` or ``no``."""
    if first.entry == second.entry:
        if first.item is None or second.item is None:
            return "maybe"
        return "yes" if second.item > first.item else "no"
    a, b = sitting[first.entry], sitting[second.entry]
    # Overlapping part-of-day ranges, or equal midpoints, don't say which came first.
    coarse = "part_of_day" in (a.precision, b.precision)
    overlap = a.occurred_start < b.occurred_end and b.occurred_start < a.occurred_end
    if _midpoint(a) == _midpoint(b) or (coarse and overlap):
        return "maybe"
    return "yes" if second.entry > first.entry else "no"


def _pair(rule: Rule, sitting: Sequence[Entry], plate: _Plate) -> dict[str, Any]:
    """One pair rule on one sitting; ``evaluate_pair`` gives the verdict (ADR-005 §6)."""
    after = rule.data["relation"] == "after"
    # A processing pair is about one item: heated honey, not honey beside a hot dish.
    one_item = rule.data["pair_kind"] == "processing"
    sure: tuple[_Tag, _Tag] | None = None
    doubts: list[str] = []
    for first in (t for t in plate.tags if t.tag in rule.data["tags_a"]):
        for second in (t for t in plate.tags if t.tag in rule.data["tags_b"]):
            order = _order(sitting, first, second) if after else "yes"
            if one_item:
                if first.entry != second.entry:
                    continue
                if first.item is None or second.item is None:
                    order = "maybe"
                elif first.item != second.item:
                    continue
            if order == "no":
                continue
            doubt = [*first.doubt, *second.doubt]
            if order == "maybe":
                doubt.append("meal_sequence")
            if doubt:
                doubts += doubt
            elif sure is None:
                sure = (first, second)
    matched: list[int] | None = None
    if sure:
        found = evaluate_pair(
            rule, [MealItem(frozenset({t.tag}), number) for number, t in enumerate(sure)]
        )
        verdict, missing = found.verdict, list(found.missing)
        matched = [sure[0].position, sure[1].position]
    else:
        found = evaluate_pair(rule, [MealItem(None)] if plate.untagged else [])
        verdict, missing = found.verdict, list(found.missing)
        if doubts:
            verdict = "unknown"
            missing += doubts
    return {
        "rule_id": rule.id,
        "verdict": verdict,
        "missing": sorted(set(missing)),
        "matched": matched,
        "caution_only": rule.data["severity_note"],
    }


def _pair_rules_of(kind_id: str, rules: RuleSet) -> list[str] | None:
    """The pair rules a kind is read from, or ``None`` for a kind with none.

    The split of the order pairs is ours: cold after ghee is the text's example of
    ``viruddha_regimen``, and the other "after" pairs are read as prohibitions (26.98).
    """
    pairs = rules.of_kind("pair")
    order = [
        r.id for r in pairs if r.data["pair_kind"] == "order" and r.data["relation"] == "after"
    ]
    regimen = "pair_cold_after_ghee"
    if kind_id in ("viruddha_combination", "viruddha_dose"):
        wanted = kind_id.removeprefix("viruddha_")
        return [r.id for r in pairs if r.data["pair_kind"] == wanted]
    if kind_id == "viruddha_prohibition":
        return [i for i in order if i != regimen]
    if kind_id == "viruddha_regimen":
        return [i for i in order if i == regimen]
    return None


def _palatability(sitting: Sequence[Entry]) -> tuple[str, list[str]]:
    liking = [e.payload.get("liking") for e in sitting]
    if 0 in liking:
        return "conflict", []
    if None in liking:
        return "unknown", ["food.liking"]
    return "clear", []


def _meal_order(sitting: Sequence[Entry]) -> tuple[str, list[str]]:
    """Hunger and digestion as recorded when the sitting began (Ca. Sū. 26.97).

    Urination is never logged, so without a conflict the answer stays unknown.
    """
    first = sitting[0].payload
    hunger, digested = first.get("hunger_before"), first.get("previous_digested")
    missing = ["urination_log"]
    if hunger is None:
        missing.append("food.hunger_before")
    if digested in (None, "unsure"):
        missing.append("food.previous_digested")
    conflict = hunger == 0 or digested == "not_yet"
    return ("conflict" if conflict else "unknown"), missing


def _eating_rules(sitting: Sequence[Entry]) -> tuple[str, list[str]]:
    """Eating out with people, read as breaking the rules of eating (ours; 26.100)."""
    missing: set[str] = set()
    for entry in sitting:
        place, company = entry.payload.get("place"), entry.payload.get("company")
        if place == "outside" and company == "with_people":
            return "conflict", []
        if place in (None, "outside") and company in (None, "with_people"):
            missing |= {
                name
                for name, value in (("food.place", place), ("food.company", company))
                if value is None
            }
    return ("unknown" if missing else "clear"), sorted(missing)


HEAVY_PORTIONS = ("large", "overfull")
HEAVY_PROFILE = {"axis": "heavy_light", "pole": "heavy"}
LOW_AGNI = ("manda", "vishama")
READABLE_AGNI = ("sama", "tikshna", "manda", "vishama")


def _is_heavy(record: Item) -> bool:
    profile = record.properties.get("guna", {}).get("profile") or ()
    return any(
        all(entry.get(k) == v for k, v in HEAVY_PROFILE.items())
        for entry in profile
        if isinstance(entry, Mapping)
    )


def _digestion(
    sitting: Sequence[Entry],
    reading: AgniReading,
    dishes: Sequence[Mapping[str, Any]],
    catalogue: Sequence[Mapping[str, Any]],
) -> tuple[str, list[str]]:
    """A heavy or large meal against the agni estimate (Ca. Sū. 26.90; the reading is ours).

    Heavy: a large or overfull portion, or an eaten catalogue item whose guna profile has
    heavy. ``conflict`` when heavy and agni is manda or vishama; ``clear`` only when agni
    reads, nothing conflicts, every entry has a portion and every item resolved.
    """
    portions = [e.payload.get("portion") for e in sitting]
    heavy = any(p in HEAVY_PORTIONS for p in portions)
    resolved = True
    for entry in sitting:
        for name in _names(entry):
            dish = _find(name, dishes, ("name",))
            parts = [name] if dish is None else [p["item"] for p in dish["ingredients"]]
            for part in parts:
                row = _find(part, catalogue, ("id", "english", "sanskrit"))
                if row is None:
                    resolved = False
                else:
                    heavy = heavy or _is_heavy(row["record"])
    if heavy and reading.label in LOW_AGNI:
        return "conflict", []
    missing = []
    if reading.label not in READABLE_AGNI:
        missing.append("agni_estimate")
    if None in portions:
        missing.append("food.portion")
    if not resolved:
        missing.append("item_properties")
    return ("unknown" if missing else "clear"), missing


_FROM_ENTRIES = {
    "viruddha_palatability": _palatability,
    "viruddha_order": _meal_order,
    "viruddha_rules": _eating_rules,
}


def _kind(
    rule: Rule,
    rules: RuleSet,
    sitting: Sequence[Entry],
    pairs: Mapping[str, Mapping[str, Any]],
    digestion: tuple[str, list[str]] | None = None,
) -> dict[str, Any]:
    via = _pair_rules_of(rule.id, rules)
    reading = rule.mapping
    if rule.id == "viruddha_digestion" and digestion is not None:
        verdict, missing = digestion
        reading = "ours"
    elif via:
        found = [pairs[i] for i in via]
        verdict = max((p["verdict"] for p in found), key=_WORST.__getitem__)
        missing = sorted({name for p in found for name in p["missing"]})
    elif rule.id in _FROM_ENTRIES:
        verdict, missing = _FROM_ENTRIES[rule.id](sitting)
        reading = "ours" if rule.id == "viruddha_rules" else reading
    else:
        verdict = "unknown"
        # With every input there but no check written yet, say that instead.
        missing = [n for n in rule.inputs_required if n in UNSUPPLIED] or ["kind_check"]
    return {
        "rule_id": rule.id,
        "verdict": verdict,
        "missing": list(missing),
        "mapping": reading,
        "pair_rules": via or [],
    }


def _clash(rule: Rule, plate: _Plate) -> dict[str, Any]:
    if set(rule.data["tastes"]) <= plate.tastes:
        verdict, missing = "conflict", []
    elif plate.tasteless:
        verdict, missing = "unknown", ["item_rasa"]
    else:
        verdict, missing = "clear", []
    return {
        "rule_id": rule.id,
        "verdict": verdict,
        "missing": missing,
        "weight": rule.data["starting_weight"],
    }


def _habituation(
    view: StoreView,
    began: datetime,
    items: Sequence[Mapping[str, Any]],
    pairs: Mapping[str, Mapping[str, Any]],
    rules: RuleSet,
) -> bool | None:
    """Whether he is used to the foods that conflict (Ca. Sū. 26.106).

    True if every item of some conflicting pair is an established habit when the sitting
    began; False if every conflicting item's habit is known and none is established;
    otherwise None, including with no conflict and for an item with no catalogue id or
    no habit data (ADR-003). A tag picked for a whole entry names no item, so its pair
    is unknown too.
    """
    habits: dict[str, bool | None] = {}
    seen: list[bool | None] = []
    for rule in rules.of_kind("pair"):
        found = pairs[rule.id]
        if found["verdict"] != "conflict":
            continue
        members: list[bool | None] = []
        for position, side in zip(found["matched"], ("tags_a", "tags_b"), strict=True):
            item = items[position]
            item_id = item["item_id"]
            if item_id is None or not set(item["tags"] or ()) & set(rule.data[side]):
                members.append(None)
                continue
            if item_id not in habits:
                habits[item_id] = habituation.habit(view, item_id, began).established
            members.append(habits[item_id])
        if all(m is True for m in members):
            return True
        seen += members
    return False if seen and all(m is False for m in seen) else None


def _attenuators(
    sitting: Sequence[Entry], habitual: bool | None = None, strong: bool | None = None
) -> dict[str, list[str]]:
    """Which attenuators were there: the amount, the habit and the agni can be read today.

    ``strong`` is the agni estimate's ``strong`` flag at the sitting's start (ADR-011).

    A sitting is small only when every entry says so; an unrecorded portion leaves it
    unknown unless another entry already rules it out (ADR-003).
    """
    portions = [e.payload.get("portion") for e in sitting]
    if any(p not in (None, "small") for p in portions):
        small: bool | None = False
    elif None in portions:
        small = None
    else:
        small = True
    state: dict[str, bool | None] = dict.fromkeys(ATTENUATORS)
    state.update(habituation=habitual, small_quantity=small, strong_digestion=strong)
    return {
        label: [name for name in ATTENUATORS if state[name] is value]
        for label, value in (("present", True), ("absent", False), ("unknown", None))
    }


def _input_report(
    sitting: Sequence[Entry],
    plate: _Plate,
    result: Mapping[str, Any],
    agni: AgniReading | None = None,
) -> InputReport:
    """What the sitting's checks used and lacked; a readable agni estimate counts as used."""
    described = sum(item["complete"] for item in plate.items)
    share = described / len(plate.items) if plate.items else 0.0
    lacked = sorted(
        {name for key in ("pairs", "kinds") for row in result[key] for name in row["missing"]}
    )
    used = [UsedInput("food", sorted({e.source for e in sitting}), share)]
    if agni is not None and agni.label in READABLE_AGNI:
        used.append(UsedInput("agni_estimate", ["engine"], 1.0))
    return InputReport(
        used=used,
        missing=[MissingInput(name, "not_logged", 0.0) for name in lacked],
        confidence=share,
        basis="data",
    )


def check_sittings(
    view: StoreView,
    window: timedelta = SITTING_WINDOW,
    start: datetime | None = None,
    end: datetime | None = None,
) -> list[tuple[str, dict[str, Any], dict[str, Any]]]:
    """``(sitting key, result, input report)`` for every sitting of the view's food entries.

    The key is the id of the sitting's first entry. Drafts count for nothing (hard rule 3).
    ``start`` and ``end`` keep only entries whose occurred range overlaps them; a caller
    that wants whole sittings near ``start`` reaches back by ``window``.
    """
    rules = load_rules("rules_incompatibility")
    vocabulary = frozenset(rules.tag_vocabulary) - set(DERIVED_TAGS)
    catalogue = [
        {"id": r.id, "english": r.english, "sanskrit": r.sanskrit or r.english, "record": r}
        for r in load_items("items_ca_su_27")
    ]
    dishes = view.profile_items("dishes")
    found = []
    for sitting in group_sittings(view.current("food", start, end), window):
        plate = _plate(sitting, dishes, catalogue, vocabulary)
        pairs = {r.id: _pair(r, sitting, plate) for r in rules.of_kind("pair")}
        began = min(e.occurred_start for e in sitting)
        habitual = _habituation(view, began, plate.items, pairs, rules)
        agni = agni_estimate(view, sitting[0].occurred_start)
        digestion = _digestion(sitting, agni, dishes, catalogue)
        result = {
            "start": fmt(began),
            "end": fmt(max(e.occurred_end for e in sitting)),
            "entry_ids": [e.entry_id for e in sitting],
            "items": list(plate.items),
            "pairs": list(pairs.values()),
            "kinds": [
                _kind(r, rules, sitting, pairs, digestion)
                for r in rules.of_kind("incompatibility_kind")
            ],
            "taste_clashes": [_clash(r, plate) for r in rules.of_kind("taste_clash")],
            "attenuators": _attenuators(sitting, habitual, agni.strong),
            "settings": {
                "sitting_window_minutes": window / timedelta(minutes=1),
                "mapping": "ours",
            },
        }
        report = _input_report(sitting, plate, result, agni).to_json()
        found.append((sitting[0].entry_id, result, report))
    return found


def recompute(store: Store, window: timedelta = SITTING_WINDOW) -> dict[str, int]:
    """Bring the stored checks up to date with the entries and dishes as they are now.

    A sitting whose result changed gets a new version, and one that an edit removed or
    merged away gets a withdrawn version. Earlier versions stay (hard rule 4). Returns how
    many were ``added``, ``updated``, ``withdrawn`` and ``unchanged``.
    """
    counts = dict.fromkeys(("added", "updated", "withdrawn", "unchanged"), 0)
    with store.transaction():
        stored = {s.sitting_key: s for s in store.sitting_results()}
        for key, result, report in check_sittings(store, window):
            old = stored.pop(key, None)
            if old and (old.result, old.input_report) == (result, report):
                counts["unchanged"] += 1
                continue
            version = store.put_sitting_result(key, result, report, __version__)
            counts["added" if version == 1 else "updated"] += 1
        for key, old in stored.items():
            store.put_sitting_result(key, old.result, old.input_report, __version__, withdrawn=True)
            counts["withdrawn"] += 1
    return counts
