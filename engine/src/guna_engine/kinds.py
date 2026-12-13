"""Validate entry payloads against the entry-kinds catalogue, so bad data never lands.

The catalogue is ``data/kinds/entry_kinds.json``. A copy ships as package data so the
phone bundle is self-contained; a test keeps the two identical.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
from collections.abc import Mapping
from functools import cache
from importlib import resources
from typing import Any

MAX_STRING = 2000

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
        # Samsung Health
        "skin_temp",
        # Phone signals
        "screen_session",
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
    elif kind == "string_list":
        if not isinstance(value, list) or not value or not all(_is_text(v) for v in value):
            raise PayloadError(name, f"{name} must be a non-empty list of text")
    else:
        raise PayloadError(name, f"{name} has an unknown field type {kind!r}")


def validate(kind: str, payload: dict[str, Any]) -> None:
    """Raise ``PayloadError`` unless ``payload`` matches ``kind`` in the catalogue.

    Whether an ``entry_ref`` names an existing entry is the store's check, not this one.
    """
    spec = _catalogue().get(kind)
    if spec is None:
        raise PayloadError("kind", f"unknown kind {kind!r}")
    if not isinstance(payload, dict):
        raise PayloadError("payload", "payload must be an object")
    fields = {field["name"]: field for field in spec["fields"]}
    for name in payload:
        if name not in fields:
            raise PayloadError(str(name), f"{kind} has no field {name!r}")
    for name, field in fields.items():
        if name in payload:
            _check_field(field, payload[name])
        elif field["required"]:
            raise PayloadError(name, f"{name} is required")
    if len(payload) < spec["min_fields"]:
        raise PayloadError("payload", f"{kind} needs at least {spec['min_fields']} field(s)")


def is_interval(kind: str) -> bool:
    """True for a kind he can enter by hand as a from-to interval (catalogue ``interval``)."""
    spec = _catalogue().get(kind)
    return spec is not None and spec.get("interval") is True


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
