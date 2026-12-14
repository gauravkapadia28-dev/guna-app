"""Validate entry payloads against the entry-kinds catalogue, so bad data never lands.

The catalogue is ``data/kinds/entry_kinds.json``. A copy ships as package data so the
phone bundle is self-contained; a test keeps the two identical.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
from collections.abc import Mapping
from datetime import date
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
        if name == SPAN_KEY and spec.get("span_modes"):
            continue  # checked with its days by ``validate_span`` (ADR-008 §2)
        if name not in fields:
            raise PayloadError(str(name), f"{kind} has no field {name!r}")
    for name, field in fields.items():
        if name in payload:
            _check_field(field, payload[name])
        elif field["required"]:
            raise PayloadError(name, f"{name} is required")
    if len([name for name in payload if name != SPAN_KEY]) < spec["min_fields"]:
        raise PayloadError("payload", f"{kind} needs at least {spec['min_fields']} field(s)")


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
        and value == value  # not NaN
        and value >= 0
        and value != float("inf")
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
        raise bad(f"span has no field {sorted(extra)[0]!r}")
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
