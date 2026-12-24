"""Validate entry payloads against the entry-kinds catalogue, so bad data never lands.

The catalogue is ``data/kinds/entry_kinds.json``. A copy ships as package data so the
phone bundle is self-contained; a test keeps the two identical.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
import math
import re
from collections.abc import Mapping
from datetime import UTC, date, datetime
from functools import cache
from importlib import resources
from typing import Any

MAX_STRING = 2000

#: Where a wake bout came from (ADR-009 §3).
BOUT_SOURCES = ("phone", "health_connect", "manual")
#: The default most items of an ``interval_list`` field.
MAX_INTERVALS = 40
_INTERVAL_KEYS = frozenset({"start", "end", "from"})
#: The default most items of a ``set_list`` field.
MAX_SETS = 100
MAX_EXERCISE_NAME = 80
LOAD_UNITS = ("kg", "lb")
#: Numeric keys of one set: ``(integer only, lowest, highest)``.
_SET_NUMBERS: dict[str, tuple[bool, int, int]] = {
    "reps": (True, 0, 1000),
    "load": (False, 0, 1000),
    "seconds": (True, 1, 7200),
    "rest_seconds": (True, 0, 7200),
}
_SET_KEYS = frozenset({"exercise", "load_unit", *_SET_NUMBERS})

#: Meal-local item keys for per-occurrence food observations (G-MIG-3).
ITEM_KEY_RE = re.compile(r"^[A-Za-z0-9_-]{1,24}$")
MAX_VARIATIONS = 40
VARIATION_DIMENSIONS = ("pungency",)
VARIATION_COMPARISONS = ("less", "usual", "more")
VARIATION_ABSOLUTES = ("spicy",)
VARIATION_SCOPES = ("item", "meal")
_VARIATION_KEYS = frozenset({"version", "observations"})
_OBSERVATION_KEYS = frozenset({"item_key", "dimension", "comparison", "absolute", "scope"})

#: Kinds measured by the phone that are not in the catalogue and are not validated.
#: Collector issues add theirs here.
PASSIVE_KINDS: frozenset[str] = frozenset(
    {
        # Health Connect
        "steps",
        "heart_rate",
        "hrv",
        "skin_temp_delta",
        "spo2",
        # Phone signals
        "screen_session",
        "unlock",
        "app_use_day",
        "media_minutes_day",
        "barometer",
        "calendar_day",
        "calls_day",
    }
)


class PayloadError(ValueError):
    """A payload does not match its kind. ``field`` names the offending field."""

    def __init__(self, field: str, message: str) -> None:
        super().__init__(message)
        self.field = field
        self.message = message


@cache
def _catalogue() -> Mapping[str, Mapping[str, Any]]:
    source = resources.files("guna_engine.data").joinpath("entry_kinds.json")
    doc = json.loads(source.read_text(encoding="utf-8"))
    return {kind["id"]: kind for kind in doc["kinds"]}


def _is_text(value: Any) -> bool:
    return isinstance(value, str) and bool(value.strip()) and len(value) <= MAX_STRING


def _check_variations(spec: Mapping[str, Any], value: Any) -> None:
    """One versioned set of per-occurrence observations (G-MIG-3)."""
    name = spec["name"]
    dimensions = tuple(spec.get("dimensions", VARIATION_DIMENSIONS))
    comparisons = tuple(spec.get("comparisons", VARIATION_COMPARISONS))
    absolutes = tuple(spec.get("absolutes", VARIATION_ABSOLUTES))
    scopes = tuple(spec.get("scopes", VARIATION_SCOPES))
    max_items = spec.get("max_items", MAX_VARIATIONS)
    if not isinstance(value, Mapping) or set(value) != _VARIATION_KEYS:
        raise PayloadError(name, f"{name} must have exactly version and observations")
    version = value["version"]
    if isinstance(version, bool) or version != 1:
        raise PayloadError(name, f"{name}.version must be 1")
    observations = value["observations"]
    if not isinstance(observations, list) or not observations:
        raise PayloadError(name, f"{name}.observations must be a non-empty list")
    if len(observations) > max_items:
        raise PayloadError(name, f"{name} holds at most {max_items} observations")
    for idx, item in enumerate(observations):
        label = f"{name}.observations[{idx}]"
        if not isinstance(item, Mapping):
            raise PayloadError(name, f"{label} must be an object")
        extra = set(item) - _OBSERVATION_KEYS
        if extra:
            raise PayloadError(name, f"{label} has no key {min(extra)!r}")
        dimension = item.get("dimension")
        if not isinstance(dimension, str) or dimension not in dimensions:
            raise PayloadError(name, f"{label}.dimension must be one of {list(dimensions)}")
        scope = item.get("scope")
        if not isinstance(scope, str) or scope not in scopes:
            raise PayloadError(name, f"{label}.scope must be one of {list(scopes)}")
        has_comparison = "comparison" in item
        has_absolute = "absolute" in item
        if has_comparison == has_absolute:
            raise PayloadError(name, f"{label} needs exactly one of comparison or absolute")
        if has_comparison:
            comparison = item["comparison"]
            if not isinstance(comparison, str) or comparison not in comparisons:
                raise PayloadError(name, f"{label}.comparison must be one of {list(comparisons)}")
        if has_absolute:
            absolute = item["absolute"]
            if not isinstance(absolute, str) or absolute not in absolutes:
                raise PayloadError(name, f"{label}.absolute must be one of {list(absolutes)}")
        if scope == "item":
            key = item.get("item_key")
            if not isinstance(key, str) or not ITEM_KEY_RE.match(key):
                raise PayloadError(name, f"{label}.item_key must be a meal item key")
        elif item.get("item_key") is not None:
            raise PayloadError(name, f"{label}.item_key goes with item scope only")


def _check_sets(name: str, value: Any, max_items: int) -> None:
    """A ``set_list``: what was done, set by set, in the order done.

    Every key is optional, but a set says something was done, so ``rest_seconds`` alone is
    refused. Zero ``reps`` is an attempt that failed. Nothing is derived from the sets.
    """
    if not isinstance(value, list) or not value:
        raise PayloadError(name, f"{name} must be a non-empty list of sets")
    if len(value) > max_items:
        raise PayloadError(name, f"{name} holds at most {max_items} sets")
    for idx, item in enumerate(value):
        label = f"{name}[{idx}]"
        if not isinstance(item, dict) or not item:
            raise PayloadError(name, f"{label} must be a non-empty object")
        extra = set(item) - _SET_KEYS
        if extra:
            raise PayloadError(name, f"{label} has no key {min(map(str, extra))!r}")
        if "exercise" in item:
            text = item["exercise"]
            if not (_is_text(text) and len(text) <= MAX_EXERCISE_NAME):
                raise PayloadError(
                    name, f"{label}.exercise must be 1-{MAX_EXERCISE_NAME} characters of text"
                )
        for key, (whole, low, high) in _SET_NUMBERS.items():
            if key not in item:
                continue
            number = item[key]
            types = int if whole else (int, float)
            # The range check is written this way round so that NaN is refused too.
            if (
                isinstance(number, bool)
                or not isinstance(number, types)
                or not low <= number <= high
            ):
                kind = "an integer" if whole else "a number"
                raise PayloadError(name, f"{label}.{key} must be {kind} from {low} to {high}")
        if "load_unit" in item and item["load_unit"] not in LOAD_UNITS:
            raise PayloadError(name, f"{label}.load_unit must be one of {list(LOAD_UNITS)}")
        if ("load" in item) != ("load_unit" in item):
            raise PayloadError(name, f"{label} needs load and load_unit together")
        if set(item) == {"rest_seconds"}:
            raise PayloadError(name, f"{label} has a rest but nothing done")


def _check_field(spec: Mapping[str, Any], value: Any) -> None:
    name, kind = spec["name"], spec["type"]
    if kind in ("int", "number"):
        types = int if kind == "int" else (int, float)
        label = "an integer" if kind == "int" else "a number"
        if isinstance(value, bool) or not isinstance(value, types):
            raise PayloadError(name, f"{name} must be {label}")
        # Written this way round so that NaN is refused too.
        if not spec["min"] <= value <= spec["max"]:
            raise PayloadError(name, f"{name} must be between {spec['min']} and {spec['max']}")
    elif kind == "bool":
        if not isinstance(value, bool):
            raise PayloadError(name, f"{name} must be true or false")
    elif kind == "enum":
        if not isinstance(value, str) or value not in spec["values"]:
            raise PayloadError(name, f"{name} must be one of {spec['values']}")
    elif kind == "enum_list":
        if (
            not isinstance(value, list)
            or not all(isinstance(v, str) and v in spec["values"] for v in value)
            or len(set(value)) != len(value)
        ):
            raise PayloadError(
                name, f"{name} must be a list of unique values from {spec['values']}"
            )
    elif kind in ("string", "entry_ref"):
        if not _is_text(value):
            raise PayloadError(name, f"{name} must be 1-{MAX_STRING} characters of text")
    elif kind == "date":
        if parse_date(value) is None:
            raise PayloadError(name, f"{name} must be a date written YYYY-MM-DD")
    elif kind == "string_list":
        if not isinstance(value, list) or not value or not all(_is_text(v) for v in value):
            raise PayloadError(name, f"{name} must be a non-empty list of text")
    elif kind == "interval_list":
        _check_intervals(name, value, spec.get("max_items", MAX_INTERVALS))
    elif kind == "set_list":
        _check_sets(name, value, spec.get("max_items", MAX_SETS))
    elif kind == "variations":
        _check_variations(spec, value)
    else:
        raise PayloadError(name, f"{name} has an unknown field type {kind!r}")


def parse_utc(value: Any) -> datetime | None:
    """An ISO-8601 UTC time ending in ``Z`` as an aware datetime, or ``None`` if it isn't one."""
    if not isinstance(value, str) or not value.endswith("Z"):
        return None
    try:
        parsed = datetime.fromisoformat(value[:-1])
    except ValueError:
        return None
    if parsed.tzinfo is not None:
        return None
    return parsed.replace(tzinfo=UTC)


def _check_intervals(name: str, value: Any, max_items: int) -> None:
    """An ``interval_list``: sorted, non-overlapping ``{start, end, from}`` items (ADR-009 §3)."""
    if not isinstance(value, list):
        raise PayloadError(name, f"{name} must be a list of intervals")
    if len(value) > max_items:
        raise PayloadError(name, f"{name} holds at most {max_items} intervals")
    previous_end: datetime | None = None
    for item in value:
        if not isinstance(item, dict) or set(item) != _INTERVAL_KEYS:
            raise PayloadError(name, f"each {name} item has exactly start, end and from")
        start, end = parse_utc(item["start"]), parse_utc(item["end"])
        if start is None or end is None:
            raise PayloadError(name, f"{name} times are ISO-8601 UTC ending in Z")
        if not start < end:
            raise PayloadError(name, f"each {name} item ends after it starts")
        if item["from"] not in BOUT_SOURCES:
            raise PayloadError(name, f"{name} from must be one of {list(BOUT_SOURCES)}")
        if previous_end is not None and start < previous_end:
            raise PayloadError(name, f"{name} must be sorted by start and must not overlap")
        previous_end = end


def set_fields(kind: str) -> list[str]:
    """Names of ``kind``'s ``set_list`` fields, which belong to one session, not a span."""
    spec = _catalogue().get(kind)
    if spec is None:
        return []
    return [f["name"] for f in spec["fields"] if f["type"] == "set_list"]


def interval_fields(kind: str) -> list[str]:
    """Names of ``kind``'s ``interval_list`` fields."""
    spec = _catalogue().get(kind)
    if spec is None:
        return []
    return [f["name"] for f in spec["fields"] if f["type"] == "interval_list"]


def parse_date(value: Any) -> date | None:
    """A ``YYYY-MM-DD`` string as a ``date``, or ``None`` if it isn't exactly one (ADR-010)."""
    if not isinstance(value, str) or len(value) != 10:
        return None
    try:
        return date.fromisoformat(value)
    except ValueError:
        return None


def field_spec(kind: str, name: str) -> Mapping[str, Any] | None:
    """The catalogue spec of ``kind``'s field ``name``, or ``None`` if there is none."""
    spec = _catalogue().get(kind)
    if spec is None:
        return None
    return next((field for field in spec["fields"] if field["name"] == name), None)


def validate(kind: str, payload: dict[str, Any], *, manual: bool = False) -> None:
    """Raise ``PayloadError`` unless ``payload`` matches ``kind`` in the catalogue.

    With ``manual`` the fields under the kind's ``manual.optional`` may be left out: what he
    doesn't know stays unrecorded (ADR-003). Drafts, imports and AI intake stay strict.
    Whether an ``entry_ref`` names an existing entry is the store's check, not this one.
    """
    spec = _catalogue().get(kind)
    if spec is None:
        raise PayloadError("kind", f"unknown kind {kind!r}")
    if not isinstance(payload, dict):
        raise PayloadError("payload", "payload must be an object")
    relaxed: Mapping[str, Any] = spec.get("manual", {}) if manual else {}
    fields = {field["name"]: field for field in spec["fields"]}
    for name in payload:
        if name == SPAN_KEY and spec.get("span_modes"):
            continue  # checked with its days by ``validate_span`` (ADR-008 §2)
        if name not in fields:
            raise PayloadError(str(name), f"{kind} has no field {name!r}")
    for name, field in fields.items():
        if name in payload:
            _check_field(field, payload[name])
        elif field["required"] and name not in relaxed.get("optional", ()):
            raise PayloadError(name, f"{name} is required")
    needed = max(spec["min_fields"], relaxed.get("min_fields", 0))
    if len([name for name in payload if name != SPAN_KEY]) < needed:
        raise PayloadError("payload", f"{kind} needs at least {needed} field(s)")
    if kind == "food":
        check_food_variations(payload)
    if kind == "bowel":
        _check_bowel(payload)
    if kind == "substance":
        _check_strength(payload)
    if kind == "sleep" and "session" in payload and "quality" not in payload:
        raise PayloadError("quality", "only a restedness rating can name the sleep it is about")


def _check_strength(payload: Mapping[str, Any]) -> None:
    """A substance's known strength needs its unit, and alcohol uses ``abv_percent`` instead.

    Strength is only what the label says: no calculation reads it.
    """
    has_strength, has_unit = "strength" in payload, "strength_unit" in payload
    if has_strength and not has_unit:
        raise PayloadError("strength_unit", "strength needs its unit")
    if has_unit and not has_strength:
        raise PayloadError("strength", "strength_unit needs a strength")
    if not has_strength:
        return
    if payload.get("substance") == "alcohol":
        raise PayloadError("strength", "for alcohol, give the strength as abv_percent")
    if payload["strength_unit"] == "percent" and payload["strength"] > 100:
        raise PayloadError("strength", "a strength in percent is at most 100")


def _check_bowel(payload: Mapping[str, Any]) -> None:
    """An attempt has no stool form, and a second form needs a first."""
    if payload.get("attempt") is True and ("bristol" in payload or "bristol_2" in payload):
        raise PayloadError("attempt", "an attempt with nothing passed has no Bristol form")
    if "bristol_2" in payload and "bristol" not in payload:
        raise PayloadError("bristol_2", "a second form needs the first")


def validate_incomplete(kind: str, payload: dict[str, Any]) -> None:
    """Check the shape of a draft payload that may still lack required fields (G-MIG-1).

    Only a known kind, known fields with valid values, and the food variation links are
    checked here. Required fields may be absent while the draft is unconfirmed; strict
    ``validate`` runs on confirmation and merge.
    """
    spec = _catalogue().get(kind)
    if spec is None:
        raise PayloadError("kind", f"unknown kind {kind!r}")
    if not isinstance(payload, dict):
        raise PayloadError("payload", "payload must be an object")
    fields = {field["name"]: field for field in spec["fields"]}
    for name in payload:
        if name == SPAN_KEY and spec.get("span_modes"):
            continue
        if name not in fields:
            raise PayloadError(str(name), f"{kind} has no field {name!r}")
    for name, field in fields.items():
        if name in payload:
            _check_field(field, payload[name])
    if kind == "food":
        check_food_variations(payload)
    if kind == "substance":
        _check_strength(payload)


def validate_sparse_food(payload: dict[str, Any]) -> None:
    """Validate a deliberate manual sparse ``food`` payload (ADR-014 Option 2, Phase 1).

    Allows ``items``, ``portion``, and ``min_fields`` to be omitted (so ``{}`` is valid)
    while still rejecting unknown fields, invalid enums/values, and inconsistent
    ``item_keys``/``variations``. Called **only** by ``Store.save_manual_meal``; generic
    ``validate`` stays strict for ``store.record``, ``confirm_draft``, ``merge_draft``,
    and ``intake_commit``.
    """
    spec = _catalogue().get("food")
    if spec is None:
        raise PayloadError("kind", "unknown kind 'food'")
    if not isinstance(payload, dict):
        raise PayloadError("payload", "payload must be an object")
    fields = {field["name"]: field for field in spec["fields"]}
    for name in payload:
        if name not in fields:
            raise PayloadError(str(name), f"food has no field {name!r}")
    for name, field in fields.items():
        if name in payload:
            _check_field(field, payload[name])
    check_food_variations(payload)


def check_food_variations(payload: Mapping[str, Any]) -> None:
    """Validate meal item keys and observation links on a food payload (G-MIG-3).

    Keys are meal-local, align one-to-one with ``items`` and are unique. Repeated
    identical item names are fine because each position has its own key. Each
    observation names an existing key (item scope) or none (meal scope), and no
    item+dimension pair is labelled twice.
    """
    keys = payload.get("item_keys")
    variations = payload.get("variations")
    if keys is None and variations is None:
        return
    items = payload.get("items")
    if not isinstance(items, list) or not items or not all(_is_text(item) for item in items):
        raise PayloadError("items", "item_keys and variations need the meal's items")
    if keys is None:
        raise PayloadError("item_keys", "variations need item_keys")
    if not isinstance(keys, list) or not all(isinstance(key, str) for key in keys):
        raise PayloadError("item_keys", "item_keys must be a list of text")
    if len(keys) != len(items):
        raise PayloadError("item_keys", "item_keys must align one-to-one with items")
    if len(keys) > MAX_VARIATIONS:
        raise PayloadError("item_keys", f"item_keys holds at most {MAX_VARIATIONS} keys")
    for key in keys:
        if not ITEM_KEY_RE.match(key):
            raise PayloadError(
                "item_keys", f"item key {key!r} must be 1-24 letters, digits, _ or -"
            )
    if len(set(keys)) != len(keys):
        raise PayloadError("item_keys", "item_keys must be unique")
    if variations is None:
        return
    observations = variations.get("observations") if isinstance(variations, Mapping) else None
    if not isinstance(observations, list):
        return  # `_check_field` reports the shape
    key_set = set(keys)
    seen: set[tuple[str, str | None, str]] = set()
    for item in observations:
        if not isinstance(item, Mapping):
            continue
        scope, dimension = item.get("scope"), item.get("dimension")
        item_key = item.get("item_key")
        if scope == "item":
            if item_key not in key_set:
                raise PayloadError("variations", f"unknown item_key {item_key!r}")
        elif scope == "meal":
            item_key = None
        else:
            continue  # `_check_field` reports the scope
        if not isinstance(dimension, str):
            continue  # `_check_field` reports the dimension
        ident = (scope, item_key, dimension)
        if ident in seen:
            raise PayloadError("variations", "an item and dimension is labelled twice")
        seen.add(ident)


def check_food_edit(
    previous: Mapping[str, Any],
    edited: Mapping[str, Any],
    *,
    allow_clear_variations: bool = False,
) -> None:
    """Refuse edits that drop keys/variations, rebind keys silently, or alter unknown versions.

    Protects stored meal-local observations against silent omission, reordering with static
    keys, same-length replacement, and mutating unsupported future ``variations.version``
    schemas (A1-1, G-MIG-3). Explicit clearing of v1 variations requires
    ``allow_clear_variations=True``.
    """
    prev_var = previous.get("variations")
    edited_var = edited.get("variations")
    if isinstance(prev_var, Mapping) and prev_var.get("version") != 1:
        if (
            edited_var != prev_var
            or previous.get("item_keys") != edited.get("item_keys")
            or previous.get("items") != edited.get("items")
        ):
            raise PayloadError(
                "variations",
                f"variations version {prev_var.get('version')!r} is read-only and cannot be changed",
            )
        return
    if "item_keys" in previous and "item_keys" not in edited:
        raise PayloadError("item_keys", "an edit must keep item_keys once the meal has them")
    if prev_var is not None and edited_var is None and not allow_clear_variations:
        raise PayloadError(
            "variations",
            "an edit cannot silently drop variations; pass clear_variations=true to remove them",
        )
    # Any removed observation is explicit only with clear_variations=true (A2/A3-1).
    if isinstance(prev_var, Mapping) and isinstance(edited_var, Mapping):
        prev_obs, edited_obs = prev_var.get("observations"), edited_var.get("observations")
        if isinstance(prev_obs, list) and isinstance(edited_obs, list):

            def _identities(items: list[Any]) -> set[tuple[Any, Any, Any]]:
                found: set[tuple[Any, Any, Any]] = set()
                for obs in items:
                    if isinstance(obs, Mapping) and obs.get("scope") in ("item", "meal"):
                        key = obs.get("item_key") if obs.get("scope") == "item" else None
                        found.add((obs.get("scope"), key, obs.get("dimension")))
                return found

            if _identities(prev_obs) - _identities(edited_obs) and not allow_clear_variations:
                raise PayloadError(
                    "variations",
                    "an edit cannot silently drop an observation; "
                    "pass clear_variations=true to remove it",
                )
    # Guard against reordering items or replacing a dish while reusing the same item_key.
    prev_items, prev_keys = previous.get("items"), previous.get("item_keys")
    new_items, new_keys = edited.get("items"), edited.get("item_keys")
    if (
        isinstance(prev_items, list)
        and isinstance(prev_keys, list)
        and len(prev_items) == len(prev_keys)
        and isinstance(new_items, list)
        and isinstance(new_keys, list)
        and len(new_items) == len(new_keys)
    ):
        prev_by_key = {
            k: i.strip().casefold()
            for k, i in zip(prev_keys, prev_items, strict=True)
            if isinstance(k, str) and isinstance(i, str)
        }
        new_by_key = {
            k: i.strip().casefold()
            for k, i in zip(new_keys, new_items, strict=True)
            if isinstance(k, str) and isinstance(i, str)
        }
        bound_keys: set[str] = set()
        for src in (prev_var, edited_var):
            if isinstance(src, Mapping) and isinstance(src.get("observations"), list):
                for obs in src["observations"]:
                    if (
                        isinstance(obs, Mapping)
                        and obs.get("scope") == "item"
                        and isinstance(obs.get("item_key"), str)
                    ):
                        bound_keys.add(obs["item_key"])
        for key in bound_keys:
            if key in prev_by_key and key in new_by_key and prev_by_key[key] != new_by_key[key]:
                raise PayloadError(
                    "item_keys",
                    f"item_key {key!r} cannot be reassigned to a different dish",
                )


#: The reserved payload key of a stretch or period summary (ADR-008 §2).
SPAN_KEY = "span"
SPAN_CONFIDENCE = ("sure", "rough")
_SPAN_KEYS = frozenset({"mode", "low", "high", "days_off", "except_days", "confidence"})


def span_modes(kind: str) -> tuple[str, ...]:
    """The span modes a kind allows (``holds``, ``typical``); empty when it takes no spans."""
    spec = _catalogue().get(kind)
    return tuple(spec.get("span_modes") or ()) if spec else ()


def _is_amount(value: Any) -> bool:
    return (
        isinstance(value, (int, float))
        and not isinstance(value, bool)
        and math.isfinite(value)
        and value >= 0
    )


def validate_span(kind: str, span: Any, first_day: date, last_day: date) -> None:
    """Raise ``PayloadError(field="span")`` unless ``span`` is valid for ``kind`` (ADR-008 §2).

    ``first_day`` and ``last_day`` are the local dates the span covers, both included.
    ``mode`` must be one of the kind's ``span_modes``. ``low``/``high`` (numbers >= 0,
    ``low <= high``, both or neither) and ``days_off`` (0 to the number of days) go with
    ``typical`` only. ``except_days`` is a sorted list of unique ``YYYY-MM-DD`` dates inside
    the span; ``confidence`` is ``sure`` or ``rough``. Any other key is refused.
    """

    def bad(message: str) -> PayloadError:
        return PayloadError(SPAN_KEY, message)

    modes = span_modes(kind)
    if not modes:
        raise bad(f"{kind} takes no spans")
    if not isinstance(span, dict):
        raise bad("span must be an object")
    extra = set(span) - _SPAN_KEYS
    if extra:
        raise bad(f"span has no field {min(extra)!r}")
    mode = span.get("mode")
    if mode not in modes:
        raise bad(f"span mode must be one of {list(modes)}")
    typical_only = [k for k in ("low", "high", "days_off") if k in span]
    if mode != "typical" and typical_only:
        raise bad(f"{typical_only[0]} goes with a typical span only")
    if ("low" in span) != ("high" in span):
        raise bad("low and high go together")
    if "low" in span:
        if not (_is_amount(span["low"]) and _is_amount(span["high"])):
            raise bad("low and high must be numbers of at least 0")
        if span["low"] > span["high"]:
            raise bad("low must not be above high")
        kind_spec = _catalogue().get(kind) or {}
        amount_field = kind_spec.get("span_amount_field")
        if amount_field is None:
            raise bad(f"{kind} spans take no low or high amounts")
        f_spec = field_spec(kind, amount_field) or {}
        if "min" in f_spec and span["low"] < f_spec["min"]:
            raise bad(f"low must be at least {f_spec['min']}")
        if "max" in f_spec and span["high"] > f_spec["max"]:
            raise bad(f"high must be at most {f_spec['max']}")
    days = (last_day - first_day).days + 1
    if "days_off" in span:
        off = span["days_off"]
        if isinstance(off, bool) or not isinstance(off, int) or not 0 <= off <= days:
            raise bad(f"days_off must be a whole number from 0 to {days}")
    if "except_days" in span:
        listed = span["except_days"]
        if not isinstance(listed, list) or not all(isinstance(d, str) for d in listed):
            raise bad("except_days must be a list of dates")
        try:
            parsed = [date.fromisoformat(d) for d in listed]
        except ValueError:
            raise bad("except_days must be YYYY-MM-DD dates") from None
        if any(len(d) != 10 for d in listed):
            raise bad("except_days must be YYYY-MM-DD dates")
        if parsed != sorted(set(parsed)):
            raise bad("except_days must be sorted and unique")
        if any(not first_day <= d <= last_day for d in parsed):
            raise bad("except_days must lie inside the span")
    if "confidence" in span and span["confidence"] not in SPAN_CONFIDENCE:
        raise bad(f"confidence must be one of {list(SPAN_CONFIDENCE)}")


def is_interval(kind: str) -> bool:
    """True for a kind he can enter by hand as a from-to interval (catalogue ``interval``)."""
    spec = _catalogue().get(kind)
    return spec is not None and spec.get("interval") is True


def date_fields(kind: str) -> list[Mapping[str, Any]]:
    """Specs of ``kind``'s ``date`` fields (their ``min_days_after``/``max_days_after``)."""
    spec = _catalogue().get(kind)
    if spec is None:
        return []
    return [field for field in spec["fields"] if field["type"] == "date"]


def entry_refs(kind: str, payload: Mapping[str, Any]) -> list[tuple[str, str]]:
    """The ``(field, entry_id)`` pairs a validated payload points at."""
    spec = _catalogue().get(kind)
    if spec is None:
        return []
    return [
        (field["name"], payload[field["name"]])
        for field in spec["fields"]
        if field["type"] == "entry_ref" and field["name"] in payload
    ]
