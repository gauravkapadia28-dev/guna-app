"""The quality ledger: what recent inputs add up to on Vāgbhaṭa's ten axes.

The axes are the ten opposed pairs of Aṣṭāṅga Hṛdaya, Sūtrasthāna 1.18; each doṣa's
signature is Caraka, Sūtrasthāna 1.59-61; food profiles are Caraka, Sūtrasthāna 27.
Everything numeric is our mapping: strengths, fade times, amounts, the 0.5 for
"slightly" and normalising each signature to unit length so the three loads can be
compared. These are classical priors under test (CLAUDE.md hard rule 6), never a
diagnosis.

ADR-005 adds a second channel: an eaten item's taste, post-digestive effect, potency and
special action push the doṣas directly (see ``items.action_profile``), each fading with
its own class (Ca. Sū. 26.66 gives the order; the hours are ours). A taste push that a taste
exception cancels is dropped (A.H. Sū. 10.33-35½; ADR-005 §6).
See ``engine/docs/quality_ledger.md``.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
import math
import unicodedata
from collections.abc import Callable, Iterator, Mapping, Sequence
from dataclasses import asdict, dataclass, replace
from datetime import UTC, datetime, time, timedelta
from functools import cache
from importlib import resources
from itertools import pairwise
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .coverage import InputReport, Interval, MissingInput, coverage, entry_count
from .fade_prior import from_record
from .items import (
    ACTION_FADE_CLASS,
    CLASS_DEFAULT_HOURS,
    EATEN,
    Item,
    Push,
    action_profile,
    fade_of,
    load_items,
)
from .rules import Rule, RuleSet, cancelled_taste_pushes, load_rules
from .store.store import Entry, StoreView

DOSHAS = ("vata", "pitta", "kapha")
#: The entry kinds the ledger reads.
INPUT_KINDS = ("food", "ac_fan", "fresh_air", "exercise", "sleep", "substance")
#: The input report covers ``[at - REPORT_WINDOW, at)``.
REPORT_WINDOW = timedelta(hours=24)
#: Valid ``food`` portion values from ``entry_kinds.json`` / ``input_qualities.json``.
FOOD_PORTIONS = frozenset({"small", "usual", "large", "overfull"})
#: Fade time of a food item, in hours.
FOOD_FADE_HOURS = 24.0
#: An input counts until this many fade times have passed.
CUTOFF_FADES = 5
#: Shortest stretch an ``hours`` amount counts as.
#: A ``within_30min`` range up to this wide is one approximate moment, not a duration.
MOMENT = timedelta(minutes=30)
#: Why an entry's amount is unknown, by amount type. The entry still counts as logged.
AMOUNT_REASONS = {
    "hours": "amount_unknown",
    "minutes_field": "amount_unknown",
    "portion": "amount_unknown",
    "hours_awake_after": "bedtime_unknown",
}
#: Strength of a doṣa quality given as "slightly ...".
SLIGHT_STRENGTH = 0.5
MAX_CONTRIBUTIONS = 10
#: Weight of the action channel in a load (ADR-005 §2; ours, fitted at stage 5).
ACTION_BETA = 1.0
#: Ledger input -> its row in ``fade_priors.json`` (ADR-005 §5).
MODERN_PRIORS = {"caffeine": "caffeine", "alcohol": "alcohol", "late_night_awake": "sleep_loss"}
#: The action-channel weights ``action_weights`` may set (ADR-005 §3). ``prabhava`` isn't one:
#: it replaces the others and keeps its stated strength.
ACTION_WEIGHT_KEYS = ("rasa", "vipaka", "virya", "dosha_action")
#: The properties an eaten item is expected to carry; ``prabhava`` is an exception, so not one.
EXPECTED_ACTIONS = ("rasa", "vipaka", "virya")
#: Why each input a taste exception can lack is missing.
EXCEPTION_REASONS = {"item_identity": "no_data", "item_aged": "not_logged"}
#: Confidence factor when no food at all was logged in the report window.
NO_FOOD_FACTOR = 0.5
#: Confidence factor when a counted sleep's time zone can't be read (ours).
TZ_UNREADABLE_FACTOR = 0.5


@dataclass(frozen=True)
class QualityReading:
    """The ledger and doṣa loads at one moment, and what they rested on."""

    at: datetime
    ledger: dict[str, float]
    loads: dict[str, float]
    contributions: list[dict[str, Any]]
    unprofiled: dict[str, int]
    input_report: InputReport
    #: The action channel's sum per doṣa, before ``β``.
    action: dict[str, float]
    action_contributions: list[dict[str, Any]]
    #: Catalogue food -> the action properties the texts don't give it (ADR-003).
    missing_properties: dict[str, list[str]]
    #: Rules, tables and fade priors that were needed and absent.
    missing_rules: list[str]
    #: Ids of the taste exceptions that applied to a counted taste.
    rules_used: list[str]
    #: Entries that happened but whose amount he didn't give: they add nothing to the
    #: ledger and are listed here, so the exposure itself is not lost.
    unquantified: list[dict[str, str]]

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        data = asdict(self)
        data["at"] = self.at.isoformat()
        return data


@dataclass(frozen=True)
class _Tables:
    axes: tuple[str, ...]
    #: English pole -> (axis id, +1 for pole_a or -1 for pole_b).
    poles: Mapping[str, tuple[str, int]]
    doshas: Mapping[str, Sequence[Mapping[str, Any]]]
    inputs: Sequence[Mapping[str, Any]]
    portion_weights: Mapping[str, float]
    foods: Sequence[Mapping[str, Any]]
    #: Catalogue id -> item profile, for the action channel.
    items: Mapping[str, Item]
    rules: RuleSet | None
    #: ``fade_priors.json`` input -> its record.
    priors: Mapping[str, Mapping[str, Any]]


def _load(name: str) -> Any:
    return json.loads(resources.files("guna_engine.data").joinpath(name).read_text("utf-8"))


def _optional[T](load: Callable[[], T]) -> T | None:
    """What ``load`` returns, or ``None`` when its file isn't packaged (ADR-003)."""
    try:
        return load()
    except FileNotFoundError:
        return None


@cache
def _tables() -> _Tables:
    axes = _load("qualities.json")["axes"]
    poles: dict[str, tuple[str, int]] = {}
    for axis in axes:
        poles[axis["pole_a"]["english"]] = (axis["id"], 1)
        poles[axis["pole_b"]["english"]] = (axis["id"], -1)
    inputs = _load("input_qualities.json")
    return _Tables(
        tuple(a["id"] for a in axes),
        poles,
        {d["id"]: d["qualities"] for d in _load("dosha_qualities.json")["doshas"]},
        inputs["inputs"],
        inputs["portion_weights"],
        _load("foods_ca_su_27.json")["foods"],
        {i.id: i for i in _optional(lambda: load_items("items_ca_su_27")) or ()},
        _optional(lambda: load_rules("rules_dosha_mapping")),
        {
            p["input"]: p
            for p in (_optional(lambda: _load("fade_priors.json")) or {}).get("priors", ())
        },
    )


def _vector(profile: Sequence[Mapping[str, Any]]) -> dict[str, float]:
    """A profile as axis -> signed strength: ``pole_a`` is positive, ``pole_b`` negative."""
    vector: dict[str, float] = {}
    for part in profile:
        axis, sign = _tables().poles[part["pole"]]
        vector[axis] = vector.get(axis, 0.0) + sign * part.get("strength", 1.0)
    return vector


def _raw_signature(dosha: str) -> dict[str, float]:
    """A doṣa's qualities on the axes (Ca. Sū. 1.59-61). Tastes have no axis: skipped."""
    signature: dict[str, float] = {}
    for quality in _tables().doshas[dosha]:
        if quality["axis"] is None:
            continue
        strength = SLIGHT_STRENGTH if quality["english"].startswith("slightly") else 1.0
        sign = 1 if quality["pole"] == "pole_a" else -1
        signature[quality["axis"]] = signature.get(quality["axis"], 0.0) + sign * strength
    return signature


def _signature(dosha: str) -> dict[str, float]:
    """The signature scaled to unit length (our mapping)."""
    raw = _raw_signature(dosha)
    length = math.hypot(*raw.values())
    return {axis: value / length for axis, value in raw.items()}


def project(poles: Sequence[str]) -> dict[str, float]:
    """How far a set of qualities points along each doṣa's signature.

    Positive means like increasing like (Ca. Sū. 1.44), negative the opposite. The
    signatures are Ca. Sū. 1.59-61; scaling them to unit length is ours. ``poles`` are
    the English pole names of ``qualities.json``.
    """
    vector = _vector([{"pole": pole} for pole in poles])
    return {
        dosha: sum(vector.get(axis, 0.0) * value for axis, value in _signature(dosha).items())
        for dosha in DOSHAS
    }


def _matches(when: Mapping[str, Any] | None, payload: Mapping[str, Any]) -> bool:
    """An absent field never matches ``equals``/``contains``, always ``not_equals``."""
    if when is None:
        return True
    value = payload.get(when["field"])
    if "not_equals" in when:
        return value is None or value != when["not_equals"]
    if value is None:
        return False
    if "contains" in when:
        return when["contains"] in value
    return bool(value == when["equals"])


def _portion_weight(payload: Mapping[str, Any]) -> float:
    """The weight of a meal's portion. Callers check first that he gave one."""
    return _tables().portion_weights[payload["portion"]]


def _has_duration(entry: Entry) -> bool:
    """Whether the entry's range says how long it lasted.

    A part of day is when it happened, and a single moment has no length: neither is a
    duration (ADR-003).
    """
    width = entry.occurred_end - entry.occurred_start
    if entry.precision == "exact":
        return width > timedelta(0)
    return entry.precision == "within_30min" and width > MOMENT


def _hours_awake_after(entry: Entry, local_time: str) -> float | None:
    """Hours from ``local_time`` on the evening before the sleep to its start.

    A sleep starting before local noon belongs to the previous date's evening (our
    mapping). With an unreadable time zone the hours are unknown: ``None``, never zero
    (ADR-003).
    """
    try:
        zone = ZoneInfo(entry.tz)
    except (ZoneInfoNotFoundError, ValueError, OSError):
        return None
    local = entry.occurred_start.astimezone(zone)
    evening = local.date() if local.hour >= 12 else local.date() - timedelta(days=1)
    from_ = datetime.combine(evening, time.fromisoformat(local_time), tzinfo=zone)
    return max((entry.occurred_start - from_.astimezone(UTC)) / timedelta(hours=1), 0.0)


def _amount(amount: Mapping[str, Any], entry: Entry) -> float | None:
    """The input's amount ``w``; ``None`` when it can't be known."""
    kind = amount["type"]
    if kind == "per_entry":
        return 1.0
    if kind == "hours":
        if entry.payload.get("use") == "on_and_off" or not _has_duration(entry):
            return None
        return (entry.occurred_end - entry.occurred_start) / timedelta(hours=1)
    if kind == "minutes_field":
        minutes = entry.payload.get(amount["field"])
        return None if minutes is None else minutes / 60
    if kind == "portion":
        known = entry.payload.get("portion") in FOOD_PORTIONS
        return _portion_weight(entry.payload) if known else None
    if kind == "hours_awake_after":
        return _hours_awake_after(entry, amount["local_time"])
    raise ValueError(f"unknown amount type {kind}")


def _bedtime_known(view: StoreView, entry: Entry) -> bool:
    """Whether a sleep with a real start and end lies in the time ``entry`` is about."""
    return any(
        _has_duration(other)
        for other in view.current("sleep", entry.occurred_start, entry.occurred_end)
    )


def _exact(name: str) -> str:
    return name.strip().casefold()


def _plain(name: str) -> str:
    """Case-folded with diacritics removed, so "sali" finds "śāli"."""
    decomposed = unicodedata.normalize("NFKD", _exact(name))
    return "".join(c for c in decomposed if not unicodedata.combining(c))


def _find(
    name: str, rows: Sequence[Mapping[str, Any]], keys: tuple[str, ...]
) -> Mapping[str, Any] | None:
    """The first row with a matching name; an exact match beats a diacritic-free one."""
    for fold in (_exact, _plain):
        wanted = fold(name)
        for row in rows:
            if any(fold(row[key]) == wanted for key in keys):
                return row
    return None


def _food(name: str) -> Mapping[str, Any] | None:
    """The Caraka food of that name, if it says anything about the ten axes."""
    food = _find(name, _tables().foods, ("id", "english", "sanskrit"))
    return food if food and food["qualities"] else None


def _resolve_item(
    item: str, dishes: Sequence[Mapping[str, Any]]
) -> tuple[list[tuple[str, float, Mapping[str, Any]]], list[str], float]:
    """Split one item string into foods.

    Returns ``(input id, share of the item, food)`` for what resolved, the names that did
    not, and the share of the item that is profiled. A dish whose shares add up to less
    than 1 leaves the rest unknown.
    """
    dish = _find(item, dishes, ("name",))
    if dish is None:
        food = _food(item)
        return ([(food["id"], 1.0, food)], [], 1.0) if food else ([], [item], 0.0)
    found: list[tuple[str, float, Mapping[str, Any]]] = []
    unresolved: list[str] = []
    for part in dish["ingredients"]:
        food = _food(part["item"])
        if food:
            found.append((f"dish:{dish['id']}/{food['id']}", part["share"], food))
        else:
            unresolved.append(part["item"].strip())
    total = sum(part["share"] for part in dish["ingredients"])
    return found, unresolved, sum(share for _, share, _ in found) / max(total, 1.0)


def _eaten(item: str, dishes: Sequence[Mapping[str, Any]]) -> list[tuple[str, float, str]]:
    """``(input id, share of the item, catalogue id)`` for the action channel.

    Unlike ``_resolve_item`` this keeps a food with no quality on the ten axes: its taste
    or potency can still be known.
    """
    dish = _find(item, dishes, ("name",))
    parts = (
        [(item, 1.0)] if dish is None else [(p["item"], p["share"]) for p in dish["ingredients"]]
    )
    prefix = "" if dish is None else f"dish:{dish['id']}/"
    return [
        (f"{prefix}{food['id']}", share, food["id"])
        for name, share in parts
        if (food := _find(name, _tables().foods, ("id", "english", "sanskrit")))
    ]


def _unmatched(item: str, dishes: Sequence[Mapping[str, Any]]) -> bool:
    """Whether any part of a logged item string is no catalogue food."""
    dish = _find(item, dishes, ("name",))
    names = [item] if dish is None else [p["item"] for p in dish["ingredients"]]
    return any(_find(n, _tables().foods, ("id", "english", "sanskrit")) is None for n in names)


def _weighted_rules(
    rules: RuleSet | None, action_weights: Mapping[str, float] | None
) -> RuleSet | None:
    """``rules`` with the ``override_order`` starting weights replaced by ``action_weights``.

    A weight of 0 removes that property from the channel (it is neither pushed nor listed as
    missing). Unset keys keep the rule's starting weight (ADR-005 §3). With no overrides, or
    no ``override_order`` rule to override, ``rules`` comes back as it is.
    """
    if not action_weights:
        return rules
    if unknown := set(action_weights) - set(ACTION_WEIGHT_KEYS):
        raise ValueError(f"unknown action weights: {sorted(unknown)}")
    if any(not math.isfinite(w) or w < 0 for w in action_weights.values()):
        raise ValueError("action weights must be finite and not negative")
    order = next(iter(rules.of_kind("override_order")), None) if rules else None
    if rules is None or order is None:
        return rules
    merged = {**order.data["starting_weights"], **action_weights}
    kept = {name: weight for name, weight in merged.items() if weight != 0}
    changed = Rule(
        order.id,
        order.kind,
        order.mapping,
        order.inputs_required,
        {**order.data, "starting_weights": kept},
    )
    return replace(rules, rules=tuple(changed if r is order else r for r in rules.rules))


def _except_tastes(
    record: Item, food_id: str, entry_tags: frozenset[str], rules: RuleSet | None = None
) -> tuple[tuple[Push, ...], tuple[str, ...], tuple[str, ...], tuple[str, ...]]:
    """``(pushes, missing rules, exception ids, missing inputs)`` of an eaten item.

    The taste pushes that a taste exception cancels are dropped, never reversed (A.H. Sū.
    10.33-35½; ADR-005 §6). Other tastes' pushes on the same doṣa, and every other
    property, stay. No food field records age, so ``aged`` is never known.
    """
    profile = action_profile(record, rules)
    tastes = record.properties.get("rasa", {}).get("tastes", ())
    if rules is None or not tastes:
        return profile.pushes, profile.missing_rules, (), ()
    tags = frozenset(record.ingredient_tags) | entry_tags
    names = [t["taste"] for t in tastes]
    result = cancelled_taste_pushes(rules, names, food_id, tags or None, {})
    pushes = list(profile.pushes)
    for taste, dosha, direction in result.cancelled:
        # The item with this taste only, to find which of the pushes are that taste's.
        alone = {**record.properties["rasa"], "tastes": [t for t in tastes if t["taste"] == taste]}
        only = replace(record, properties={**record.properties, "rasa": alone})
        sign = 1 if direction == "raises" else -1
        for push in action_profile(only, rules).pushes:
            if push.prop == "rasa" and push.dosha == dosha and push.push * sign > 0:
                pushes.remove(push)
    return tuple(pushes), profile.missing_rules, result.rule_ids, result.missing


def eaten_food_ids(name: str, dishes: Sequence[Mapping[str, Any]]) -> list[str]:
    """The catalogue foods a logged item string stands for; a dish gives its ingredients."""
    return [food_id for _, _, food_id in _eaten(name, dishes)]


def _fade(spec: Mapping[str, Any]) -> tuple[float, str, str | None]:
    """``(τ, basis, missing)`` of a non-food input: the prior's median (ADR-005 §5)."""
    name = MODERN_PRIORS.get(spec["id"])
    if name is None:
        return spec["fade_hours"], "wide_default", None
    prior = _tables().priors.get(name)
    if prior is None:
        return spec["fade_hours"], "wide_default", f"fade_prior:{name}"
    return from_record(prior).median_hours, prior["basis"], None


def _action_horizon(fades: Mapping[str, float] | None = None) -> float:
    """The longest fade time an eaten item's push can have, learned ``fades`` included."""
    hours = [*CLASS_DEFAULT_HOURS.values(), *(fades or {}).values()]
    for item in _tables().items.values():
        hours += [fade_of(item, cls)[0] for cls in item.fade]
    return max(hours)


def starting_action_weights() -> dict[str, float]:
    """ADR-005 §3's starting weights of ``rasa``, ``vipaka``, ``virya`` and ``dosha_action``.

    Read from the ``override_order`` rule; without that rule each is 1.0 (ADR-003: the file
    is optional, and a missing weight is never 0).
    """
    rules = _tables().rules
    order = next(iter(rules.of_kind("override_order")), None) if rules else None
    stated = order.data["starting_weights"] if order else {}
    return {key: float(stated.get(key, 1.0)) for key in ACTION_WEIGHT_KEYS}


def catalogue_items() -> Mapping[str, Item]:
    """The item catalogue by id (empty when the file isn't packaged: ADR-003)."""
    return _tables().items


def modern_fade_priors() -> Mapping[str, Mapping[str, Any]]:
    """The ``fade_priors.json`` rows by input name (empty when the file isn't packaged)."""
    return _tables().priors


def main_fade_class(item: Item) -> str:
    """The fade class an item's own ``τ`` stands for (ours).

    Of the classes the item has action properties in (``items.ACTION_FADE_CLASS``; a
    property outside it is ``effect``), the one that fades slowest. An item with no action
    property stands for ``post_digestive``.
    """
    classes = {ACTION_FADE_CLASS.get(prop, "effect") for prop in item.properties if prop != "guna"}
    return max(classes or {"post_digestive"}, key=lambda cls: (fade_of(item, cls)[0], cls))


def _check_fades(fades: Mapping[str, float] | None) -> None:
    if not fades:
        return
    for key, hours in fades.items():
        if key not in CLASS_DEFAULT_HOURS and key not in _tables().items:
            raise ValueError(f"unknown fade key: {key}")
        if not math.isfinite(hours) or hours <= 0:
            raise ValueError("fade times must be finite and positive")


def _push_fade(
    record: Item, food_id: str, fade_class: str, fades: Mapping[str, float] | None
) -> tuple[float, str]:
    """``(τ, basis)`` of a push: a learned item ``τ``, then a learned class ``τ``, then the item's own.

    An item's ``τ`` stands for its slowest-fading class only (``main_fade_class``).
    """
    if fades:
        if food_id in fades and fade_class == main_fade_class(record):
            return fades[food_id], "learned"
        if fade_class in fades:
            return fades[fade_class], "learned"
    return fade_of(record, fade_class)


def _is_exact_food(entry: Entry) -> bool:
    """Whether a food entry is a confirmed, non-retracted exact instant."""
    return (
        entry.kind == "food"
        and entry.confirmed
        and not entry.retracted
        and entry.time_shape == "instant"
        and entry.precision == "exact"
    )


def _is_valid_food_payload(payload: Any) -> bool:
    """Whether a food payload has usable items and a known portion."""
    if not isinstance(payload, Mapping):
        return False
    items = payload.get("items")
    if not isinstance(items, list) or not items:
        return False
    if not all(isinstance(item, str) and item.strip() for item in items):
        return False
    portion = payload.get("portion")
    return isinstance(portion, str) and portion in FOOD_PORTIONS


def _items(entry: Entry) -> list[str]:
    if not _is_valid_food_payload(entry.payload):
        return []
    return [s for i in entry.payload["items"] if (s := i.strip())]


def _counted(view: StoreView, kind: str, at: datetime, fade_hours: float) -> Iterator[Entry]:
    """Entries of a kind that ended by ``at`` and no more than ``5 τ`` before it."""
    oldest = at - timedelta(hours=CUTOFF_FADES * fade_hours)
    for entry in view.current(kind, oldest, at):
        if kind == "food" and not _is_exact_food(entry):
            continue
        if oldest <= entry.occurred_end <= at:
            yield entry


def _decay(entry: Entry, at: datetime, fade_hours: float) -> float:
    return math.exp(-((at - entry.occurred_end) / timedelta(hours=fade_hours)))


def _in_report_window(view: StoreView, kind: str, at: datetime) -> list[Entry]:
    """The entries ``entry_count`` counts in the report window."""
    start = at - REPORT_WINDOW
    return [
        e
        for e in view.current(kind, start, at)
        if (kind != "food" or _is_exact_food(e))
        and e.occurred_start < at
        and (e.occurred_end > start or e.occurred_start >= start)
    ]


def _food_coverage(entries: Sequence[Entry], start: datetime, end: datetime) -> list[Interval]:
    """Coverage intervals for ``[start, end)`` using only filtered exact food entries."""
    spans = sorted(
        (max(e.occurred_start, start), min(e.occurred_end, end))
        for e in entries
        if max(e.occurred_start, start) < min(e.occurred_end, end)
    )
    if not spans:
        return [Interval(start, end, "unknown", "not_logged")] if start < end else []
    cuts = sorted({start, end, *(m for s in spans for m in s)})
    reach, nxt = start, 0
    found: list[Interval] = []
    for a, b in pairwise(cuts):
        while nxt < len(spans) and spans[nxt][0] <= a:
            reach = max(reach, spans[nxt][1])
            nxt += 1
        status, reason = ("known", None) if reach > a else ("unknown", "not_logged")
        if found and (found[-1].status, found[-1].reason) == (status, reason):
            found[-1] = Interval(found[-1].start, b, status, reason)
        else:
            found.append(Interval(a, b, status, reason))
    return found


def _report(view: StoreView, at: datetime) -> InputReport:
    start = at - REPORT_WINDOW
    window = {kind: _in_report_window(view, kind, at) for kind in INPUT_KINDS}
    window["food"] = [
        e for e in window["food"] if _is_exact_food(e) and _is_valid_food_payload(e.payload)
    ]
    dishes = view.profile_items("dishes")
    total = profiled = 0.0
    for entry in window["food"]:
        items = _items(entry)
        for item in items:
            weight = _portion_weight(entry.payload) / len(items)
            total += weight
            profiled += weight * _resolve_item(item, dishes)[2]
    confidence = min(profiled / total, 1.0) if total else 1.0
    if not window["food"]:
        confidence *= NO_FOOD_FACTOR
    return InputReport.build(
        {
            kind: (
                _food_coverage(window["food"], start, at)
                if kind == "food"
                else coverage(view, kind, start, at, [])
            )
            for kind in INPUT_KINDS
        },
        {kind: sorted({e.source for e in entries}) for kind, entries in window.items()},
        confidence=confidence,
        entries={
            kind: len(window["food"]) if kind == "food" else entry_count(view, kind, start, at)
            for kind in INPUT_KINDS
        },
    )


def quality_reading(
    view: StoreView,
    at: datetime,
    axis_weights: Mapping[str, float] | None = None,
    beta: float = ACTION_BETA,
    action_weights: Mapping[str, float] | None = None,
    fades: Mapping[str, float] | None = None,
) -> QualityReading:
    """The quality ledger and doṣa loads at ``at``.

    ``L_d = Σ w_i · exp(−(at − t_i)/τ_i) · (q_i · s_d) + β · A_d``, where ``A_d`` sums
    the faded pushes of the action channel (ADR-005 §2): ``q`` an input's profile on the
    ten axes (A.H. Sū. 1.18), ``s`` the doṣa's signature (Ca. Sū. 1.59-61), ``w`` the
    amount, ``τ`` the fade time and ``t`` the end of the entry. ``axis_weights``
    multiplies the ledger axis by axis before the dot product (default 1.0 each).
    Items with no quality profile add nothing to the ledger and are counted in
    ``unprofiled``; a property or rule that is absent is listed in ``missing_properties``
    or ``missing_rules`` (ADR-003).

    ``action_weights`` sets the weights of ``rasa``, ``vipaka``, ``virya`` and ``dosha_action``
    in the action channel; the default is ADR-005 §3's starting weights from the
    ``override_order`` rule. A weight of 0 drops that property; ``prabhava`` keeps its
    replace rule. Without it the result is unchanged.

    ``fades`` sets learned fade times ``τ`` in hours (ADR-006 §3): a key is a fade class
    (``taste``, ``potency``, ``post_digestive``, ``effect``) or a catalogue item id, which
    replaces the item's slowest-fading class only. An item's key beats its class's key, which
    beats the item's own fade prior. Without it the result is unchanged.
    """
    if at.tzinfo is None or at.utcoffset() is None:
        raise ValueError("at must be timezone-aware")
    at = at.astimezone(UTC)
    tables = _tables()
    rules = _weighted_rules(tables.rules, action_weights)
    _check_fades(fades)
    weights = dict(axis_weights or {})
    if unknown := set(weights) - set(tables.axes):
        raise ValueError(f"unknown axes: {sorted(unknown)}")

    ledger = dict.fromkeys(tables.axes, 0.0)
    contributions: dict[tuple[str, str], float] = {}
    unprofiled: dict[str, int] = {}

    bases: dict[tuple[str, str], str] = {}
    missing_rules: set[str] = set()
    tz_unreadable = False
    #: Entries that count for nothing here because he left a needed answer out.
    unquantified: dict[tuple[str, str], tuple[str, str]] = {}

    def add(
        entry: Entry, input_id: str, weight_now: float, vector: Mapping[str, float], basis: str
    ) -> None:
        if not weight_now:
            return
        key = entry.entry_id, input_id
        contributions[key] = contributions.get(key, 0.0) + weight_now
        bases[key] = basis
        for axis, value in vector.items():
            ledger[axis] += weight_now * value

    for spec in tables.inputs:
        fade, basis, lacking = _fade(spec)
        vector = _vector(spec["profile"])
        for entry in _counted(view, spec["kind"], at, fade):
            if spec["kind"] == "exercise" and entry.payload.get("intensity") is None:
                unquantified[entry.entry_id, "exercise"] = ("exercise", "intensity_unknown")
            if spec["kind"] == "food" and (
                not _is_exact_food(entry) or not _is_valid_food_payload(entry.payload)
            ):
                continue
            if _matches(spec["when"], entry.payload):
                kind_of_amount = spec["amount"]["type"]
                if kind_of_amount == "hours_awake_after" and not _has_duration(entry):
                    # A night with a real bedtime answers for the ratings and rough notes on it.
                    if not _bedtime_known(view, entry):
                        unquantified[entry.entry_id, spec["id"]] = ("sleep", "bedtime_unknown")
                    continue
                amount = _amount(spec["amount"], entry)
                if amount is None and kind_of_amount == "hours_awake_after":
                    tz_unreadable = True
                    continue
                if amount is None:
                    reason = AMOUNT_REASONS[kind_of_amount]
                    unquantified[entry.entry_id, spec["id"]] = (spec["kind"], reason)
                    continue
                add(entry, spec["id"], amount * _decay(entry, at, fade), vector, basis)
                if lacking:
                    missing_rules.add(lacking)

    dishes = view.profile_items("dishes")
    for entry in _counted(view, "food", at, FOOD_FADE_HOURS):
        if not _is_valid_food_payload(entry.payload):
            continue
        items = _items(entry)
        for item in items:
            weight = _portion_weight(entry.payload) / len(items)
            found, unresolved, _ = _resolve_item(item, dishes)
            for name in unresolved:
                unprofiled[name] = unprofiled.get(name, 0) + 1
            for input_id, share, food in found:
                now = weight * share * _decay(entry, at, FOOD_FADE_HOURS)
                add(entry, input_id, now, _vector(food["qualities"]), "wide_default")

    action = dict.fromkeys(DOSHAS, 0.0)
    pushed: dict[tuple[str, str, str, str], dict[str, Any]] = {}
    missing_properties: dict[str, list[str]] = {}
    rules_used: set[str] = set()
    lacked: set[str] = set()
    taste_horizon = timedelta(
        hours=CUTOFF_FADES * (fades or {}).get("taste", CLASS_DEFAULT_HOURS["taste"])
    )
    for entry in _counted(view, "food", at, _action_horizon(fades)):
        if not _is_valid_food_payload(entry.payload):
            continue
        items = _items(entry)
        chosen = frozenset(entry.payload.get("ingredient_tags") or ())
        for item in items:
            # Entry tags don't say which of several items or ingredients they belong to.
            alone = len(items) == 1 and _find(item, dishes, ("name",)) is None
            recent = at - entry.occurred_end <= taste_horizon
            if recent and not chosen and _unmatched(item, dishes):
                lacked.add("item_identity")
            weight = _portion_weight(entry.payload) / len(items)
            for input_id, share, food_id in _eaten(item, dishes):
                record = tables.items.get(food_id)
                if absent := [p for p in EXPECTED_ACTIONS if not (record and record.has(p))]:
                    missing_properties[food_id] = absent
                if record is None or record.item_class not in EATEN:
                    continue
                pushes, lacking_rules, applied, absent_inputs = _except_tastes(
                    record, food_id, chosen if alone else frozenset(), rules
                )
                missing_rules.update(lacking_rules)
                taste_cutoff = CUTOFF_FADES * _push_fade(record, food_id, "taste", fades)[0]
                if at - entry.occurred_end <= timedelta(hours=taste_cutoff):
                    rules_used.update(applied)
                    lacked.update(absent_inputs)
                for push in pushes:
                    fade, basis = _push_fade(record, food_id, push.fade_class, fades)
                    if at - entry.occurred_end > timedelta(hours=CUTOFF_FADES * fade):
                        continue
                    now = weight * share * push.push * _decay(entry, at, fade)
                    action[push.dosha] += now
                    key = entry.entry_id, input_id, push.prop, push.dosha
                    row = pushed.setdefault(
                        key,
                        {
                            "entry_id": entry.entry_id,
                            "input": input_id,
                            "property": push.prop,
                            "dosha": push.dosha,
                            "push_now": 0.0,
                            "fade_class": push.fade_class,
                            "fade_basis": basis,
                        },
                    )
                    row["push_now"] += now

    loads = {}
    for dosha in DOSHAS:
        signature = _signature(dosha)
        quality = sum(
            (ledger[axis] * weights.get(axis, 1.0) * value for axis, value in signature.items()),
            0.0,
        )
        loads[dosha] = quality + beta * action[dosha]
    ranked = sorted(contributions.items(), key=lambda c: (-abs(c[1]), c[0]))
    report = _report(view, at)
    extra = [MissingInput(name, EXCEPTION_REASONS[name], 0.0) for name in sorted(lacked)]
    extra += [
        MissingInput(kind, reason, 0.0) for kind, reason in sorted(set(unquantified.values()))
    ]
    confidence = report.confidence
    if tz_unreadable:
        extra.append(MissingInput("sleep", "tz_unreadable", 0.0))
        confidence *= TZ_UNREADABLE_FACTOR
    report = replace(report, missing=[*report.missing, *extra], confidence=confidence)
    return QualityReading(
        at,
        ledger,
        loads,
        [
            {
                "entry_id": entry_id,
                "input": input_id,
                "weight_now": weight,
                "fade_basis": bases[entry_id, input_id],
            }
            for (entry_id, input_id), weight in ranked[:MAX_CONTRIBUTIONS]
        ],
        unprofiled,
        report,
        action,
        [row for _, row in sorted(pushed.items(), key=lambda p: (-abs(p[1]["push_now"]), p[0]))][
            :MAX_CONTRIBUTIONS
        ],
        dict(sorted(missing_properties.items())),
        sorted(missing_rules),
        sorted(rules_used),
        [
            {"entry_id": entry_id, "kind": kind, "reason": reason}
            for (entry_id, _), (kind, reason) in sorted(unquantified.items())
        ],
    )
