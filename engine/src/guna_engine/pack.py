"""Import the personal pack, all or nothing (ADR-001 §6).

The pack is checked against ``personal_pack.schema.json`` (a copy ships as package
data; a test keeps it identical to ``data/schemas/``) before anything is written.
Medicines are profile data only: nothing here changes, skips or retimes one (G3).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
import math
import re
from collections.abc import Mapping
from datetime import UTC, date, datetime, time
from functools import cache
from importlib import resources
from typing import Any
from uuid import uuid4

from .store import Store, StoreView

SECTIONS = ("medicines", "phase_history", "dishes", "baseline")
PHASE_TZ = "Etc/UTC"
_OUTCOMES = ("added", "updated", "unchanged")


class PackError(ValueError):
    """The pack is invalid. ``path`` names the first bad field."""

    def __init__(self, path: str, message: str) -> None:
        super().__init__(f"{path}: {message}")
        self.path = path
        self.message = f"{path}: {message}"


@cache
def _schema() -> Mapping[str, Any]:
    source = resources.files("guna_engine.data").joinpath("personal_pack.schema.json")
    return json.loads(source.read_text(encoding="utf-8"))


def _join(path: str, key: str) -> str:
    return f"{path}.{key}" if path else key


def _is_date(value: str) -> bool:
    if not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", value):
        return False
    try:
        date.fromisoformat(value)
    except ValueError:
        return False
    return True


def _is_type(value: Any, kind: str) -> bool:
    if isinstance(value, bool):
        return False
    if kind == "integer":
        return isinstance(value, int)
    if kind == "number":
        return isinstance(value, int) or (isinstance(value, float) and math.isfinite(value))
    return isinstance(value, {"object": dict, "array": list, "string": str}[kind])


def _check(rule: Mapping[str, Any], value: Any, path: str) -> None:
    """Check ``value`` against the subset of JSON Schema that the pack schema uses."""
    where = path or "pack"
    if "$ref" in rule:
        rule = _schema()["$defs"][rule["$ref"].rsplit("/", 1)[1]]
    if "type" in rule and not _is_type(value, rule["type"]):
        raise PackError(where, f"must be of type {rule['type']}")
    if "const" in rule and (type(value) is not type(rule["const"]) or value != rule["const"]):
        raise PackError(where, f"must be {rule['const']}")
    if "enum" in rule and value not in rule["enum"]:
        raise PackError(where, f"must be one of {rule['enum']}")
    if "pattern" in rule and not re.fullmatch(rule["pattern"], value):
        raise PackError(where, "has the wrong format")
    if rule.get("format") == "date" and not _is_date(value):
        raise PackError(where, "must be a date (YYYY-MM-DD)")
    if "minimum" in rule and value < rule["minimum"]:
        raise PackError(where, f"must be at least {rule['minimum']}")
    if "maximum" in rule and value > rule["maximum"]:
        raise PackError(where, f"must be at most {rule['maximum']}")
    if "exclusiveMinimum" in rule and value <= rule["exclusiveMinimum"]:
        raise PackError(where, f"must be more than {rule['exclusiveMinimum']}")
    if rule.get("type") == "object":
        properties = rule["properties"]
        for key in rule.get("required", []):
            if key not in value:
                raise PackError(_join(path, key), "is required")
        for key, item in value.items():
            if key not in properties:
                raise PackError(_join(path, key), "is not a known field")
            _check(properties[key], item, _join(path, key))
    if rule.get("type") == "array":
        if len(value) < rule.get("minItems", 0):
            raise PackError(where, f"needs at least {rule['minItems']} item(s)")
        if rule.get("uniqueItems"):
            seen: list[Any] = []
            for item in value:
                if item in seen:
                    raise PackError(where, "must not repeat items")
                seen.append(item)
        for index, item in enumerate(value):
            _check(rule["items"], item, f"{path}[{index}]")


def validate_pack(data: Any) -> None:
    """Raise ``PackError`` unless ``data`` is a valid personal pack.

    Beyond the schema: ids are unique within a section, and a phase row does not
    end before it starts.
    """
    _check(_schema(), data, "")
    for section in SECTIONS:
        if section == "baseline":
            continue
        seen: set[str] = set()
        for index, item in enumerate(data.get(section, [])):
            if item["id"] in seen:
                raise PackError(f"{section}[{index}].id", "repeats an earlier id")
            seen.add(item["id"])
    for index, row in enumerate(data.get("phase_history", [])):
        if "end" in row and row["end"] < row["start"]:
            raise PackError(f"phase_history[{index}].end", "is before start")


def _phase_fields(row: Mapping[str, Any]) -> tuple[int, str, str]:
    """The parts of a phase row that its entry carries: phase, first day, last day."""
    return row["phase"], row["start"], row.get("end", row["start"])


def _write_phase_entry(store: Store, row: Mapping[str, Any]) -> None:
    """Record or version the back-filled ``phase_rating`` entry of a phase row."""
    phase, first, last = _phase_fields(row)
    occurred = (
        datetime.combine(date.fromisoformat(first), time.min, UTC),
        datetime.combine(date.fromisoformat(last), time.max, UTC),
    )
    ref = f"pack:phase:{row['id']}"
    entry = store.live_by_external_ref(ref)
    if entry is None:
        store.record(
            "phase_rating",
            {"phase": phase},
            occurred,
            "part_of_day",
            "import",
            PHASE_TZ,
            external_ref=ref,
            backfilled=True,
        )
    else:
        store.edit(
            entry.entry_id,
            {"payload": {"phase": phase}, "occurred": occurred, "tz": PHASE_TZ},
        )


def import_pack(store: Store, data: Any) -> dict[str, Any]:
    """Import a parsed pack and count what was added, updated and left unchanged.

    The whole pack is validated first and written in one transaction. Items absent
    from this pack stay as they are.
    """
    validate_pack(data)
    by_section = {section: dict.fromkeys(_OUTCOMES, 0) for section in SECTIONS}
    with store.transaction():
        for section in SECTIONS:
            if section == "baseline":
                for item_id, item in data.get("baseline", {}).items():
                    outcome = store.put_profile_item("baseline", item_id, item)
                    by_section["baseline"][outcome] += 1
                continue
            for item in data.get(section, []):
                previous = store.profile_history(section, item["id"])
                # An older file must not undo a change he made in the app: a medicine
                # record matching any earlier version is not written again.
                if section == "medicines" and item in previous:
                    by_section[section]["unchanged"] += 1
                    continue
                outcome = store.put_profile_item(section, item["id"], item)
                by_section[section][outcome] += 1
                if section != "phase_history" or outcome == "unchanged":
                    continue
                if not previous or _phase_fields(previous[-1]) != _phase_fields(item):
                    _write_phase_entry(store, item)
    totals = {name: sum(counts[name] for counts in by_section.values()) for name in _OUTCOMES}
    return {**totals, "by_section": by_section}


def baseline_agni(view: StoreView) -> str | None:
    """His usual agni state from the personal pack (ADR-011 §3), or None when unset."""
    for item in view.profile_items("baseline"):
        if "state" in item:
            return item["state"]
    return None


def baseline_low_doshas(view: StoreView) -> list[str]:
    """His known low doṣas from the personal pack (ADR-013 §3), or [] when unset."""
    for item in view.profile_items("baseline"):
        if "doshas" in item:
            return list(item["doshas"])
    return []


# -- medicines edited in the app (ADR-001 section 6; same schema and storage as import) --


def validate_medicine(data: Any) -> None:
    """Raise ``PackError`` unless ``data`` is one medicine record the pack schema accepts.

    Beyond the schema: a curve needs ``onset <= peak < duration`` (the exposure reader
    ignores any other curve), and ``ended`` is not before ``started``.
    """
    _check({"$ref": "#/$defs/medicine"}, data, "")
    curve = data.get("curve")
    if curve is not None and not (curve["onset_min"] <= curve["peak_min"] < curve["duration_min"]):
        raise PackError("curve", "needs onset_min <= peak_min < duration_min")
    if "started" in data and "ended" in data and data["ended"] < data["started"]:
        raise PackError("ended", "is before started")


def _latest_medicine(store: Store, medicine_id: str) -> dict[str, Any] | None:
    """The latest version of a medicine in the profile, or None when there is none."""
    return next((m for m in store.profile_items("medicines") if m["id"] == medicine_id), None)


def _new_medicine_id(store: Store) -> str:
    """An id no medicine has yet: ``med-`` and twelve hex digits."""
    while True:
        candidate = f"med-{uuid4().hex[:12]}"
        if _latest_medicine(store, candidate) is None:
            return candidate


def save_medicine(store: Store, data: Mapping[str, Any]) -> dict[str, Any]:
    """Add a medicine (no ``id`` given: one is minted) or record a new version of one.

    The whole record is checked first and nothing is written unless it passes. Earlier
    versions stay in the store; the stored record is exactly ``data`` (unknown fields
    are never added). Returns ``outcome`` (``added``, ``updated`` or ``unchanged``) and
    the ``medicine`` as stored.
    """
    record = dict(data)
    editing = "id" in record
    if not editing:
        record["id"] = _new_medicine_id(store)
    validate_medicine(record)
    if editing and _latest_medicine(store, record["id"]) is None:
        raise PackError("id", "is not a medicine in the profile")
    with store.transaction():
        outcome = store.put_profile_item("medicines", record["id"], record)
    return {"outcome": outcome, "medicine": record}


def stop_medicine(store: Store, medicine_id: str, ended: str) -> dict[str, Any]:
    """Set the last day of a medicine's use. Nothing is deleted; the record is versioned."""
    latest = _latest_medicine(store, medicine_id)
    if latest is None:
        raise PackError("id", "is not a medicine in the profile")
    record = {**latest, "ended": ended}
    validate_medicine(record)
    with store.transaction():
        outcome = store.put_profile_item("medicines", medicine_id, record)
    return {"outcome": outcome, "medicine": record}
