"""Item profiles (ADR-005 §1): loading and checking item files.

An item holds only the properties it has. A property the texts don't give is absent, never
empty or zero (ADR-003); ``validate_items`` refuses empty lists and zero strengths. Every
item has a source (hard rule 6) and fade priors that fit its class (ADR-005 §5).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

import json
import re
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from importlib import resources
from typing import Any

from guna_engine.fade_prior import from_record, wide_default_problems

ITEM_CLASSES = ("food", "drink", "applied", "measure", "action", "environment", "substance")
EATEN = ("food", "drink")
TASTES = ("sweet", "sour", "salty", "pungent", "bitter", "astringent")
DOSHAS = ("vata", "pitta", "kapha")
SOURCE_KINDS = ("classical", "other_text", "study", "own")
OPERATIONS = ("langhana", "brmhana", "ruksana", "snehana", "svedana", "stambhana")
EATEN_FADE = ("taste", "potency", "post_digestive")
#: Which classes may carry each property (ADR-005 §1).
ALLOWED_ON = {
    "rasa": EATEN,
    "vipaka": EATEN,
    "virya": ("food", "drink", "applied", "substance"),
    "guna": ITEM_CLASSES,
    "prabhava": ITEM_CLASSES,
    "dosha_action": ("measure", "action", "environment"),
}
REQUIRED = (
    "id",
    "english",
    "item_class",
    "properties",
    "dominant_property",
    "fade",
    "source_kind",
    "sources",
)
_ID = re.compile(r"^[a-z][a-z0-9_]*$")


@dataclass(frozen=True)
class Item:
    """One item profile; ``properties`` and ``fade`` are as stored."""

    id: str
    english: str
    item_class: str
    properties: Mapping[str, Any]
    dominant_property: str | None
    fade: Mapping[str, Any]
    source_kind: str
    sources: tuple[Mapping[str, Any], ...]
    ingredient_tags: tuple[str, ...] = ()
    sanskrit: str | None = None
    operation: str | None = None

    def has(self, prop: str) -> bool:
        """Whether the item carries this property."""
        return prop in self.properties


def _item(record: Mapping[str, Any]) -> Item:
    return Item(
        id=record["id"],
        english=record["english"],
        item_class=record["item_class"],
        properties=record["properties"],
        dominant_property=record["dominant_property"],
        fade=record["fade"],
        source_kind=record["source_kind"],
        sources=tuple(record["sources"]),
        ingredient_tags=tuple(record.get("ingredient_tags", ())),
        sanskrit=record.get("sanskrit"),
        operation=record.get("operation"),
    )


def load_items(name: str) -> list[Item]:
    """Load a packaged item file by name (without ``.json``) after checking it."""
    text = resources.files("guna_engine.data").joinpath(f"{name}.json").read_text("utf-8")
    data = json.loads(text)
    problems = validate_items(data)
    if problems:
        raise ValueError(f"{name}.json: " + "; ".join(problems))
    return [_item(record) for record in data["items"]]


def item_by_id(items: Sequence[Item], item_id: str) -> Item:
    """The item with this id; ``KeyError`` if there is none."""
    for item in items:
        if item.id == item_id:
            return item
    raise KeyError(item_id)


# --- Checking -----------------------------------------------------------------------------


def _text(value: object) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _strength_ok(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and 0 < value <= 1


def _list_problems(where: str, name: str, entries: object, check) -> list[str]:
    if not isinstance(entries, list) or not entries:
        return [f"{where}: {name} must be a non-empty list; leave the property out instead"]
    problems: list[str] = []
    for entry in entries:
        problems += check(entry)
    return problems


def _property_problems(where: str, prop: str, value: object) -> list[str]:
    if not isinstance(value, dict):
        return [f"{where}: {prop} must be an object"]
    problems: list[str] = []
    if not _text(value.get("source")):
        problems.append(f"{where}: {prop} needs its own source")
    if value.get("mapping") not in ("classical", "ours"):
        problems.append(f"{where}: {prop} mapping must be classical or ours")

    def strength(entry: Mapping[str, Any]) -> list[str]:
        if not _strength_ok(entry.get("strength")):
            return [f"{where}: {prop} strength must lie in (0, 1]; absent means absent, not zero"]
        return []

    if prop == "rasa":

        def taste(entry: Any) -> list[str]:
            if not isinstance(entry, dict) or entry.get("taste") not in TASTES:
                return [f"{where}: rasa names one of the six tastes"]
            return strength(entry)

        problems += _list_problems(where, "rasa.tastes", value.get("tastes"), taste)
    elif prop == "guna":

        def quality(entry: Any) -> list[str]:
            if not isinstance(entry, dict) or not isinstance(entry.get("axis"), str):
                return [f"{where}: guna entries need axis, pole and strength"]
            poles = entry["axis"].split("_")
            if len(poles) != 2 or entry.get("pole") not in poles:
                return [f"{where}: pole {entry.get('pole')!r} is not a pole of {entry['axis']}"]
            return strength(entry)

        problems += _list_problems(where, "guna.profile", value.get("profile"), quality)
    elif prop == "virya":
        if value.get("value") not in ("hot", "cold"):
            problems.append(f"{where}: virya is hot or cold")
        problems += strength(value)
    elif prop == "vipaka":
        if value.get("value") not in ("sweet", "sour", "pungent"):
            problems.append(f"{where}: vipaka is sweet, sour or pungent")
    elif prop in ("dosha_action", "prabhava"):

        def push(entry: Any) -> list[str]:
            if (
                not isinstance(entry, dict)
                or entry.get("dosha") not in DOSHAS
                or entry.get("direction") not in ("lowers", "raises")
            ):
                return [f"{where}: {prop} pushes name a doṣa and lowers or raises"]
            return strength(entry)

        problems += _list_problems(where, f"{prop}.actions", value.get("actions"), push)
        if prop == "prabhava" and not _text(value.get("note")):
            problems.append(f"{where}: prabhava needs a note naming the exception")
    return problems


def _fade_problems(where: str, item_class: str, fade: object) -> list[str]:
    if not isinstance(fade, dict) or not fade:
        return [f"{where}: fade must give at least one class"]
    allowed = EATEN_FADE if item_class in EATEN else ("effect",)
    problems: list[str] = []
    if wrong := sorted(set(fade) - set(allowed)):
        problems.append(f"{where}: fade class {', '.join(wrong)} doesn't fit a {item_class} item")
    for cls, prior in fade.items():
        if not isinstance(prior, dict) or prior.get("basis") not in (
            "wide_default",
            "modern",
            "profile",
        ):
            problems.append(f"{where}: fade {cls} needs a basis")
            continue
        try:
            from_record(prior)
        except (KeyError, TypeError, ValueError):
            problems.append(f"{where}: fade {cls} needs low_hours < median_hours < high_hours")
            continue
        if prior["basis"] == "wide_default":
            problems += [f"{where}: fade {cls}: {p}" for p in wide_default_problems(prior)]
    return problems


def _source_problems(where: str, sources: object) -> list[str]:
    if not isinstance(sources, list) or not sources:
        return [f"{where}: at least one source (hard rule 6)"]
    problems: list[str] = []
    for source in sources:
        if not isinstance(source, dict):
            problems.append(f"{where}: a source must be an object")
        elif _text(source.get("text")):
            if not _text(source.get("verse")):
                problems.append(f"{where}: a text source needs a verse")
        elif _text(source.get("study")):
            if not str(source.get("url", "")).startswith("https://"):
                problems.append(f"{where}: a study source needs an https url")
        else:
            problems.append(f"{where}: a source names a text and verse, or a study")
    return problems


def validate_item(record: object, where: str = "item") -> list[str]:
    """Plain-language problems with one item record."""
    if not isinstance(record, dict):
        return [f"{where}: must be an object"]
    if missing := [k for k in REQUIRED if k not in record]:
        return [f"{where}: missing {', '.join(missing)}"]
    problems: list[str] = []
    if not isinstance(record["id"], str) or not _ID.match(record["id"]):
        problems.append(f"{where}: id must be lower-case letters, digits and underscores")
    if not _text(record["english"]):
        problems.append(f"{where}: english name is missing")
    item_class = record["item_class"]
    if item_class not in ITEM_CLASSES:
        return [*problems, f"{where}: unknown item_class {item_class!r}"]
    properties = record["properties"]
    if not isinstance(properties, dict):
        return [*problems, f"{where}: properties must be an object"]
    if not properties and item_class != "measure":
        problems.append(f"{where}: a {item_class} item needs at least one property")
    for prop, value in properties.items():
        if prop not in ALLOWED_ON:
            problems.append(f"{where}: unknown property {prop!r}")
        elif item_class not in ALLOWED_ON[prop]:
            problems.append(f"{where}: {prop} is not allowed on a {item_class} item")
        else:
            problems += _property_problems(where, prop, value)
    dominant = record["dominant_property"]
    if dominant is not None and dominant not in properties:
        problems.append(f"{where}: dominant_property {dominant!r} names a property the item lacks")
    if record.get("operation") not in (None, *OPERATIONS):
        problems.append(f"{where}: operation must be one of the six of Ca. Sū. 22")
    problems += _fade_problems(where, item_class, record["fade"])
    if record["source_kind"] not in SOURCE_KINDS:
        problems.append(f"{where}: source_kind must be classical, other_text, study or own")
    problems += _source_problems(where, record["sources"])
    tags = record.get("ingredient_tags", [])
    if not isinstance(tags, list) or not all(isinstance(t, str) and _ID.match(t) for t in tags):
        problems.append(f"{where}: ingredient_tags must be tag names")
    return problems


def validate_items(data: object) -> list[str]:
    """Plain-language problems with an item file; empty when it is sound."""
    if not isinstance(data, dict):
        return ["the file must hold an object"]
    problems: list[str] = []
    if extra := sorted(set(data) - {"version", "source", "items"}):
        problems.append(f"unexpected top-level keys: {', '.join(extra)}")
    if data.get("version") != 1:
        problems.append("version must be 1")
    if not _text(data.get("source")):
        problems.append("source is missing")
    records = data.get("items")
    if not isinstance(records, list) or not records:
        return [*problems, "items must be a non-empty list"]
    seen: set[str] = set()
    for index, record in enumerate(records):
        name = record.get("id") if isinstance(record, dict) else None
        where = f"item {name!r}" if name else f"item {index}"
        if name in seen:
            problems.append(f"{where}: duplicate id")
        seen.add(name)
        problems += validate_item(record, where)
    return problems
