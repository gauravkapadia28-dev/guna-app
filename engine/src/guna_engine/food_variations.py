"""Per-occurrence food variations: local retrieval and descriptive outcomes (G-MIG-3, W2-4).

Reads only stored meal payloads and their linked ``food_after`` entries. Every output is
descriptive: counts of what was recorded, answered denominators and missing follow-ups.
Nothing here adjusts scores, attributes a meal-level symptom to an ingredient, infers
causality, or treats a silent omission as a control (recording-and-intake-plan §2).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from typing import Any

from .kinds import ITEM_KEY_RE
from .store.store import Entry, StoreView

DIMENSION = "pungency"
COMPARISONS = ("less", "usual", "more")
ABSOLUTES = ("spicy",)
CATEGORIES = ("less", "usual", "more", "spicy")
FOOD_KIND = "food"
AFTER_KIND = "food_after"
HEAVY_EFFECT = "heavy"
KNOWN_EFFECTS = ("light", "fine", "heavy", "bloated", "sleepy", "wired")

#: Wording shown beside a meal in review, history and edit.
COMPARISON_TEXT = {
    "less": "less spicy than usual",
    "usual": "usual",
    "more": "spicier than usual",
}
ABSOLUTE_TEXT = {"spicy": "spicy"}
SUMMARY_NOTE = (
    "Descriptive counts of recorded meals and linked after-meal entries only; "
    "nothing here is causal or an ingredient effect."
)


@dataclass(frozen=True)
class Observation:
    """One validated per-occurrence observation on a meal."""

    item_key: str | None
    dimension: str
    comparison: str | None
    absolute: str | None
    scope: str

    @property
    def category(self) -> str:
        """``less``, ``usual``, ``more`` or ``spicy``."""
        return self.comparison if self.comparison is not None else str(self.absolute)


def _slot(payload: Mapping[str, Any], key: str) -> int | None:
    """Index of item key ``key`` when keys align with items, else ``None``."""
    items, keys = payload.get("items"), payload.get("item_keys")
    if not isinstance(items, list) or not isinstance(keys, list) or len(items) != len(keys):
        return None
    try:
        return keys.index(key)
    except ValueError:
        return None


def meal_observations(payload: Mapping[str, Any]) -> list[Observation]:
    """Parse the valid observations of a food payload, skipping malformed ones.

    Stored payloads are normally validated on write, but legacy, hand-edited or damaged
    rows can still be present. Unreadable parts are dropped rather than trusted.
    """
    raw = payload.get("variations")
    if not isinstance(raw, Mapping) or raw.get("version") != 1:
        return []
    entries = raw.get("observations")
    if not isinstance(entries, list):
        return []
    items, keys = payload.get("items"), payload.get("item_keys")
    aligned = (
        isinstance(items, list)
        and isinstance(keys, list)
        and len(items) == len(keys)
        and all(isinstance(k, str) and ITEM_KEY_RE.match(k) for k in keys)
        and len(set(keys)) == len(keys)
    )
    found: list[Observation] = []
    for entry in entries:
        if not isinstance(entry, Mapping):
            continue
        dimension, scope = entry.get("dimension"), entry.get("scope")
        if dimension != DIMENSION or scope not in ("item", "meal"):
            continue
        comparison, absolute = entry.get("comparison"), entry.get("absolute")
        if (comparison is None) == (absolute is None):
            continue
        if comparison is not None and comparison not in COMPARISONS:
            continue
        if absolute is not None and absolute not in ABSOLUTES:
            continue
        key = entry.get("item_key") if scope == "item" else None
        if scope == "item":
            if not isinstance(key, str) or key not in (keys if aligned else []):
                continue
        elif entry.get("item_key") is not None:
            continue
        found.append(
            Observation(
                item_key=key,
                dimension=dimension,
                comparison=comparison,
                absolute=absolute,
                scope=scope,
            )
        )
    return found


def _item_name(payload: Mapping[str, Any], key: str) -> str | None:
    slot = _slot(payload, key)
    items = payload.get("items")
    if slot is None or not isinstance(items, list) or not isinstance(items[slot], str):
        return None
    return items[slot].strip() or None


def describe_observation(payload: Mapping[str, Any], observation: Observation) -> str:
    """One short phrase such as ``Stew · spicier than usual`` or ``Whole meal · spicy``."""
    phrase = (
        COMPARISON_TEXT[observation.comparison]
        if observation.comparison is not None
        else ABSOLUTE_TEXT[str(observation.absolute)]
    )
    if observation.scope == "meal":
        return f"Whole meal · {phrase}"
    name = _item_name(payload, str(observation.item_key))
    return f"{name or 'Item'} · {phrase}"


def variation_lines(payload: Mapping[str, Any]) -> list[str]:
    """Plain-language lines for every readable observation, in stored order."""
    return [describe_observation(payload, obs) for obs in meal_observations(payload)]


def _label(observations: Sequence[Observation]) -> str | None:
    """A slot's label, or ``None`` when unanswered (never a default)."""
    return observations[0].category if observations else None


def dish_labels(payload: Mapping[str, Any]) -> tuple[dict[str, set[str | None]], bool, bool]:
    """Per-dish label sets for one meal, a mixed-meal flag and a mixed-label flag.

    Each dish name is casefolded. A repeated dish name whose servings carry different
    labels (including one labelled and one unanswered) is conflicting: its set holds
    more than one value and the caller excludes it. A meal-scope observation on a
    single-dish meal labels that dish; on a mixed meal it is not attributed to any dish.
    """
    items = payload.get("items")
    keys = payload.get("item_keys")
    if not isinstance(items, list) or not isinstance(keys, list) or len(items) != len(keys):
        return {}, False, False
    observations = meal_observations(payload)
    by_key: dict[str, list[Observation]] = {}
    meal_scope: list[Observation] = []
    for obs in observations:
        if obs.scope == "meal":
            meal_scope.append(obs)
        else:
            by_key.setdefault(str(obs.item_key), []).append(obs)
    names: list[str] = []
    sets: dict[str, set[str | None]] = {}
    for index, raw_item in enumerate(items):
        if not isinstance(raw_item, str) or not raw_item.strip():
            continue
        name = raw_item.strip().casefold()
        names.append(name)
        key = keys[index]
        label = _label(by_key.get(str(key), []))
        sets.setdefault(name, set()).add(label)
    distinct = set(names)
    mixed = len(distinct) > 1
    mixed_label = bool(meal_scope) and mixed
    if meal_scope and len(distinct) == 1:
        only = next(iter(distinct))
        existing = sets.get(only, set())
        if existing <= {None}:
            sets[only] = {meal_scope[0].category}
        else:
            sets.setdefault(only, set()).add(meal_scope[0].category)
    return sets, mixed, mixed_label


def _effects(entry: Entry) -> list[str] | None:
    """The readable effects of a ``food_after`` entry, or ``None`` when malformed."""
    raw = entry.payload.get("effects")
    if not isinstance(raw, list) or not raw:
        return None
    if not all(isinstance(effect, str) and effect in KNOWN_EFFECTS for effect in raw):
        return None
    return list(raw)


def _link_problem(view: StoreView, entry: Entry) -> str | None:
    """Why a ``food_after`` entry's ``meal`` link cannot be read, or ``None`` if fine."""
    meal_id = entry.payload.get("meal")
    if not isinstance(meal_id, str) or not meal_id:
        return "missing_meal"
    target = view.latest_entry(meal_id)
    if target is None:
        return "not_found"
    if target.kind != FOOD_KIND:
        return "wrong_kind"
    if target.retracted:
        return "retracted"
    if not target.confirmed:
        return "unconfirmed"
    if target.precision == "day_span":
        return "day_span"
    return None


def _follow_ups(
    view: StoreView,
) -> tuple[dict[str, list[list[str]]], list[dict[str, str]]]:
    """Map meal entry id -> clean effect lists, and the unclear links to report."""
    linked: dict[str, list[list[str]]] = {}
    unclear: list[dict[str, str]] = []
    for entry in view.current(AFTER_KIND):
        meal_ref = str(entry.payload.get("meal"))
        problem = _link_problem(view, entry)
        if problem is not None:
            unclear.append({"entry_id": entry.entry_id, "meal": meal_ref, "reason": problem})
            continue
        effects = _effects(entry)
        if effects is None:
            unclear.append({"entry_id": entry.entry_id, "meal": meal_ref, "reason": "bad_effects"})
            continue
        linked.setdefault(str(entry.payload["meal"]), []).append(effects)
    return linked, unclear


def _group() -> dict[str, Any]:
    return {
        "meals": 0,
        "answered": 0,
        "missing_follow_up": 0,
        "heavy": 0,
        "effects": {},
        "entry_ids": [],
    }


def variation_summary(view: StoreView, dish: str | None = None) -> dict[str, Any]:
    """Descriptive counts by dish and pungency comparison, with linked outcomes.

    One meal contributes once per dish and comparison however many follow-up entries
    it has. Meals with repeated dish names carrying different labels and mixed meals
    labelled only as a whole meal are excluded from per-dish counts and listed
    instead. Unclear or legacy-invalid links appear separately. A missing follow-up
    is counted as missing, never as "not heavy".
    """
    wanted = dish.strip().casefold() if isinstance(dish, str) and dish.strip() else None
    # Counts by dish need no clock time, so date-only meals count too (ADR-014).
    foods = view.current(FOOD_KIND, include_date_only=True)
    follow_ups, unclear = _follow_ups(view)
    display_name: dict[str, str] = {}
    groups: dict[str, dict[str, dict[str, Any]]] = {}
    conflicts: list[dict[str, str]] = []
    mixed_meals: list[dict[str, str]] = []

    for meal in foods:
        raw_items = meal.payload.get("items")
        meal_dishes: set[str] = set()
        if isinstance(raw_items, list):
            for raw in raw_items:
                if isinstance(raw, str) and raw.strip():
                    folded = raw.strip().casefold()
                    meal_dishes.add(folded)
                    display_name.setdefault(folded, raw.strip())
        raw_variations = meal.payload.get("variations")
        if isinstance(raw_variations, Mapping) and raw_variations.get("version") != 1:
            if wanted is None or wanted in meal_dishes:
                unclear.append(
                    {
                        "entry_id": meal.entry_id,
                        "meal": meal.entry_id,
                        "reason": "unsupported_variation_version",
                    }
                )
            continue
        sets, _mixed, mixed_label = dish_labels(meal.payload)
        if mixed_label and (wanted is None or wanted in meal_dishes):
            mixed_meals.append(
                {"entry_id": meal.entry_id, "label": "whole meal", "reason": "mixed_meal_label"}
            )
        for name, labels in sorted(sets.items()):
            if wanted is not None and name != wanted:
                continue
            if len(labels) > 1:
                conflicts.append(
                    {
                        "entry_id": meal.entry_id,
                        "dish": display_name.get(name, name),
                        "reason": "conflicting_repeated_labels",
                    }
                )
                continue
            label = next(iter(labels))
            if label is None:
                continue  # unanswered stays unknown, never a control
            bucket = groups.setdefault(name, {c: _group() for c in CATEGORIES})[label]
            bucket["meals"] += 1
            bucket["entry_ids"].append(meal.entry_id)
            effects = follow_ups.get(meal.entry_id)
            if effects:
                bucket["answered"] += 1
                flat = {effect for group in effects for effect in group}
                for effect in sorted(flat):
                    bucket["effects"][effect] = bucket["effects"].get(effect, 0) + 1
                if HEAVY_EFFECT in flat:
                    bucket["heavy"] += 1
            else:
                bucket["missing_follow_up"] += 1

    dishes: list[dict[str, Any]] = []
    for name in sorted(groups):
        by_category = groups[name]
        total = sum(by_category[c]["meals"] for c in CATEGORIES)
        dishes.append(
            {
                "dish": display_name.get(name, name),
                "comparisons": [{"category": c, **by_category[c]} for c in CATEGORIES],
                "labelled_meals": total,
                "sparse": total < 3,
            }
        )
    return {
        "version": 1,
        "dish": dish.strip() if isinstance(dish, str) and dish.strip() else None,
        "dishes": dishes,
        "mixed_meals": mixed_meals,
        "conflicting": conflicts,
        "unclear_links": unclear,
        "note": SUMMARY_NOTE,
    }
