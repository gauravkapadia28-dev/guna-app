"""Local AI intake extraction contract and validator (recording-and-intake-plan §5).

Pure validation and local resolution only — performs ZERO network calls, holds ZERO
credentials, and never writes to the store. Consumes only the minimal public extraction
schema generated from the recording map.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
import re
from collections.abc import Mapping
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from . import kinds
from .logical_day import logical_day

EXTRACTION_SCHEMA_VERSION = 1
MAX_SOURCE_TEXT_CHARS = 4000
MAX_RESPONSE_BYTES = 32_768
MAX_PROPOSALS = 20
MAX_SPANS_PER_PROPOSAL = 8
MAX_FRAGMENTS = 20
#: Evidence span offsets are Unicode code point indices into ``source_text`` (Python
#: ``len``/slicing), never UTF-16 code units or UTF-8 bytes (C2-1). The packaged public
#: schema states the same convention explicitly.
EVIDENCE_OFFSET_CONVENTION = "unicode_code_point"

EVENT_STATUSES = frozenset({"completed", "historical", "planned", "hypothetical", "negated"})
COMMITTABLE_STATUSES = frozenset({"completed", "historical"})
TEMP_REF_PREFIX = "$temp:"

_TOP_KEYS = frozenset({"schema_version", "proposals", "unassigned_fragments"})
_PROPOSAL_KEYS = frozenset(
    {
        "temp_id",
        "kind",
        "payload",
        "spans",
        "time_phrase",
        "uncertain_fields",
        "missing_fields",
        "event_status",
    }
)
_SPAN_KEYS = frozenset({"start", "end", "text"})
_TEMP_ID_RE = re.compile(r"^[a-zA-Z0-9_-]{1,24}$")

# Conservative local patterns that default text to manual-only handling before any preview.
_SENSITIVE_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    (
        "medicine",
        re.compile(r"\b(tablet|pill|capsule|dose|mg|mcg|prescription|meds?)\b", re.IGNORECASE),
    ),
    ("intimate", re.compile(r"\b(sex|sexual|intimate|libido|orgasm)\b", re.IGNORECASE)),
    ("identifier", re.compile(r"\b\d{3}[- ]?\d{2,4}[- ]?\d{4}\b|\S+@\S+\.\S+")),
)


class IntakeValidationError(ValueError):
    """A proposed extraction response violated the public contract or local rules."""

    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code
        self.message = message


@dataclass(frozen=True)
class ValidatedSpan:
    start: int
    end: int
    text: str


@dataclass(frozen=True)
class ValidatedProposal:
    temp_id: str
    kind: str
    payload: dict[str, Any]
    spans: tuple[ValidatedSpan, ...]
    time_phrase: str | None
    resolved_time: dict[str, Any] | None
    uncertain_fields: tuple[str, ...]
    missing_fields: tuple[str, ...]
    event_status: str
    committable: bool
    requires_local_confirmation: bool
    ready_to_commit: bool
    unresolved_refs: tuple[str, ...]


@dataclass(frozen=True)
class ValidatedExtraction:
    schema_version: int
    proposals: tuple[ValidatedProposal, ...]
    unassigned_fragments: tuple[ValidatedSpan, ...]
    sensitive_hints: tuple[str, ...]


def detect_sensitive_hints(text: str) -> tuple[str, ...]:
    """Flag text categories that should default to manual local entry without transmission."""
    return tuple(label for label, pattern in _SENSITIVE_PATTERNS if pattern.search(text))


def _check_span(raw: Any, source_text: str, label: str) -> ValidatedSpan:
    """Validate one evidence span using Unicode code point offsets (C2-1)."""
    if not isinstance(raw, Mapping) or set(raw) != _SPAN_KEYS:
        raise IntakeValidationError("bad_span", f"{label}: span must have start, end, text")
    start, end, text = raw["start"], raw["end"], raw["text"]
    if (
        isinstance(start, bool)
        or not isinstance(start, int)
        or isinstance(end, bool)
        or not isinstance(end, int)
        or not isinstance(text, str)
    ):
        raise IntakeValidationError("bad_span", f"{label}: invalid span field types")
    if start < 0 or end > len(source_text) or end <= start:
        raise IntakeValidationError("span_bounds", f"{label}: span out of bounds")
    if source_text[start:end] != text:
        raise IntakeValidationError("invented_evidence", f"{label}: span text does not match input")
    return ValidatedSpan(start=start, end=end, text=text)


def _check_field_names(value: Any, allowed: set[str], label: str) -> tuple[str, ...]:
    if not isinstance(value, list) or not all(isinstance(v, str) for v in value):
        raise IntakeValidationError("bad_field_list", f"{label}: must be a list of strings")
    unknown = sorted(set(value) - allowed)
    if unknown:
        raise IntakeValidationError("unknown_field", f"{label}: unknown fields {unknown}")
    return tuple(dict.fromkeys(value))


def resolve_time_phrase(
    phrase: str | None,
    now: datetime,
    tz: str,
    rollover_hour: int = 3,
) -> dict[str, Any] | None:
    """Resolve common relative phrases with honest approximate precision (never invents exact).

    Returns ``None`` when the phrase is absent or ambiguous (requiring user confirmation).
    """
    if not phrase:
        return None
    norm = phrase.strip().casefold()
    if not norm:
        return None
    zone = ZoneInfo(tz)
    today = logical_day(now, tz, rollover_hour)

    day: date | None = None
    if norm.startswith("yesterday"):
        day = today - timedelta(days=1)
    elif any(
        tok in norm for tok in ("today", "this ", "at lunch", "at breakfast", "at dinner")
    ) or norm in ("morning", "lunch", "midday", "afternoon", "evening", "tonight", "night"):
        day = today

    part_hours: tuple[int, int] | None = None
    if "breakfast" in norm or "morning" in norm:
        part_hours = (5, 12)
    elif "lunch" in norm or "midday" in norm or "afternoon" in norm:
        part_hours = (12, 16)
    elif "dinner" in norm or "evening" in norm:
        part_hours = (16, 21)
    elif "tonight" in norm or "night" in norm:
        part_hours = (21, 5)

    if day is None or part_hours is None:
        return {"phrase": phrase, "precision": "unresolved", "date": None, "part": None}

    start_h, end_h = part_hours
    start_dt = datetime(day.year, day.month, day.day, start_h, 0, tzinfo=zone)
    end_day = day + timedelta(days=1) if end_h < start_h else day
    end_dt = datetime(end_day.year, end_day.month, end_day.day, end_h, 0, tzinfo=zone)
    if start_dt > now.astimezone(zone):
        return {"phrase": phrase, "precision": "unresolved", "date": day.isoformat(), "part": None}
    return {
        "phrase": phrase,
        "precision": "part_of_day",
        "start": start_dt.astimezone(ZoneInfo("UTC")).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "end": end_dt.astimezone(ZoneInfo("UTC")).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "tz": tz,
    }


def _validate_partial_payload(
    kind_id: str,
    payload: Mapping[str, Any],
    kind_spec: Mapping[str, Any],
    missing_fields: set[str],
    seen_temp_kinds: Mapping[str, str],
) -> tuple[dict[str, Any], list[str]]:
    """Validate proposal payload against public schema + engine field rules.

    Allows required fields to be omitted ONLY if explicitly listed in ``missing_fields``,
    so missing portions remain missing instead of inventing defaults.
    """
    fields = {f["name"]: f for f in kind_spec["fields"]}
    for key in payload:
        if key not in fields:
            raise IntakeValidationError("unknown_field", f"{kind_id}: unknown field {key!r}")

    cleaned: dict[str, Any] = {}
    unresolved_refs: list[str] = []
    for fname, value in payload.items():
        fspec = fields[fname]
        if fspec["type"] == "entry_ref":
            if not isinstance(value, str) or not value.startswith(TEMP_REF_PREFIX):
                raise IntakeValidationError(
                    "forbidden_ref",
                    f"{kind_id}.{fname}: model may only emit temporary $temp: refs",
                )
            ref_id = value[len(TEMP_REF_PREFIX) :]
            if ref_id not in seen_temp_kinds:
                raise IntakeValidationError(
                    "bad_temp_ref", f"{kind_id}.{fname}: unknown temp ref {ref_id!r}"
                )
            allowed_kinds = fspec.get("ref_kinds")
            if allowed_kinds and seen_temp_kinds[ref_id] not in allowed_kinds:
                raise IntakeValidationError(
                    "bad_temp_ref_kind",
                    f"{kind_id}.{fname}: temp ref {ref_id!r} has disallowed kind",
                )
            cleaned[fname] = value
            unresolved_refs.append(fname)
            continue
        # Reuse engine's own validator per-field via synthetic full-or-single check.
        eng_spec = kinds.field_spec(kind_id, fname)
        if eng_spec is None:
            raise IntakeValidationError("unknown_field", f"{kind_id}: unknown field {fname!r}")
        try:
            kinds._check_field(eng_spec, value)
        except kinds.PayloadError as err:
            raise IntakeValidationError("bad_value", f"{kind_id}.{fname}: {err.message}") from err
        cleaned[fname] = value

    # Cross-field check for food item_keys / variations when present.
    if kind_id == "food" and ("item_keys" in cleaned or "variations" in cleaned):
        if "items" not in cleaned:
            raise IntakeValidationError(
                "missing_items", "food: item_keys or variations require items"
            )
        if hasattr(kinds, "check_food_variations"):
            try:
                kinds.check_food_variations(cleaned)
            except kinds.PayloadError as err:
                raise IntakeValidationError("bad_variation", err.message) from err

    for fname, fspec in fields.items():
        if fspec.get("required") and fname not in cleaned and fname not in missing_fields:
            raise IntakeValidationError(
                "undeclared_missing",
                f"{kind_id}.{fname}: required field absent without appearing in missing_fields",
            )
    return cleaned, unresolved_refs


def validate_extraction(
    raw_response: str,
    source_text: str,
    public_schema: Mapping[str, Any],
    *,
    now: datetime,
    tz: str,
    rollover_hour: int = 3,
) -> ValidatedExtraction:
    """Parse and strictly validate a raw model JSON response against ``public_schema``."""
    if not isinstance(source_text, str) or len(source_text) > MAX_SOURCE_TEXT_CHARS:
        raise IntakeValidationError("bad_source", "source_text exceeds limit")
    if public_schema.get("schema_version") != EXTRACTION_SCHEMA_VERSION:
        raise IntakeValidationError("unsupported_schema", "unknown public extraction schema")
    if not isinstance(raw_response, str) or len(raw_response.encode("utf-8")) > MAX_RESPONSE_BYTES:
        raise IntakeValidationError("oversized_output", "response exceeds maximum byte limit")
    try:
        doc = json.loads(raw_response)
    except json.JSONDecodeError as err:
        raise IntakeValidationError("invalid_json", "response is not valid JSON") from err
    if not isinstance(doc, Mapping):
        raise IntakeValidationError("bad_root", "response root must be a JSON object")
    extra_top = sorted(set(doc) - _TOP_KEYS)
    if extra_top:
        raise IntakeValidationError("unknown_key", f"unexpected top-level keys: {extra_top}")
    if doc.get("schema_version") != EXTRACTION_SCHEMA_VERSION:
        raise IntakeValidationError("unsupported_version", "unsupported response schema_version")

    raw_proposals = doc.get("proposals")
    raw_fragments = doc.get("unassigned_fragments", [])
    if not isinstance(raw_proposals, list) or len(raw_proposals) > MAX_PROPOSALS:
        raise IntakeValidationError("bad_proposals", "proposals must be a bounded list")
    if not isinstance(raw_fragments, list) or len(raw_fragments) > MAX_FRAGMENTS:
        raise IntakeValidationError("bad_fragments", "unassigned_fragments must be a bounded list")

    allowed_kinds = {k["id"]: k for k in public_schema.get("kinds", [])}
    seen_temp_kinds: dict[str, str] = {}
    validated_proposals: list[ValidatedProposal] = []

    for idx, item in enumerate(raw_proposals):
        label = f"proposals[{idx}]"
        if not isinstance(item, Mapping):
            raise IntakeValidationError("bad_proposal", f"{label}: must be an object")
        extra_keys = sorted(set(item) - _PROPOSAL_KEYS)
        if extra_keys:
            raise IntakeValidationError("unknown_key", f"{label}: unexpected keys {extra_keys}")
        temp_id = item.get("temp_id")
        if not isinstance(temp_id, str) or not _TEMP_ID_RE.match(temp_id):
            raise IntakeValidationError("bad_temp_id", f"{label}: invalid temp_id")
        if temp_id in seen_temp_kinds:
            raise IntakeValidationError("duplicate_temp_id", f"{label}: duplicate temp_id")
        kind_id = item.get("kind")
        if not isinstance(kind_id, str) or kind_id not in allowed_kinds:
            raise IntakeValidationError("disallowed_kind", f"{label}: kind {kind_id!r} not allowed")
        status = item.get("event_status")
        if status not in EVENT_STATUSES:
            raise IntakeValidationError("bad_status", f"{label}: invalid event_status {status!r}")
        raw_spans = item.get("spans")
        if (
            not isinstance(raw_spans, list)
            or not raw_spans
            or len(raw_spans) > MAX_SPANS_PER_PROPOSAL
        ):
            raise IntakeValidationError("bad_spans", f"{label}: needs 1..{MAX_SPANS_PER_PROPOSAL}")
        spans = tuple(
            _check_span(s, source_text, f"{label}.spans[{i}]") for i, s in enumerate(raw_spans)
        )

        time_phrase = item.get("time_phrase")
        if time_phrase is not None and not isinstance(time_phrase, str):
            raise IntakeValidationError("bad_time_phrase", f"{label}: time_phrase must be string")
        kind_spec = allowed_kinds[kind_id]
        field_names = {f["name"] for f in kind_spec["fields"]}
        uncertain = _check_field_names(
            item.get("uncertain_fields", []), field_names, f"{label}.uncertain_fields"
        )
        missing = _check_field_names(
            item.get("missing_fields", []), field_names, f"{label}.missing_fields"
        )
        payload_raw = item.get("payload")
        if not isinstance(payload_raw, Mapping):
            raise IntakeValidationError("bad_payload", f"{label}: payload must be an object")
        cleaned, unresolved_refs = _validate_partial_payload(
            kind_id, payload_raw, kind_spec, set(missing), seen_temp_kinds
        )

        # Medicine confirmation can never be bypassed; planned/hypothetical/negated cannot commit.
        requires_confirm = bool(kind_spec.get("requires_local_confirmation", False))
        committable = status in COMMITTABLE_STATUSES
        resolved_time = resolve_time_phrase(time_phrase, now, tz, rollover_hour)
        required_missing = [
            f["name"] for f in kind_spec["fields"] if f.get("required") and f["name"] not in cleaned
        ]
        ready = (
            committable
            and not requires_confirm
            and not required_missing
            and len(cleaned) >= int(kind_spec.get("min_fields", 0))
            and not unresolved_refs
            and resolved_time is not None
            and resolved_time.get("precision") != "unresolved"
        )
        seen_temp_kinds[temp_id] = kind_id
        validated_proposals.append(
            ValidatedProposal(
                temp_id=temp_id,
                kind=kind_id,
                payload=cleaned,
                spans=spans,
                time_phrase=time_phrase,
                resolved_time=resolved_time,
                uncertain_fields=uncertain,
                missing_fields=missing,
                event_status=status,
                committable=committable,
                requires_local_confirmation=requires_confirm,
                ready_to_commit=ready,
                unresolved_refs=tuple(unresolved_refs),
            )
        )

    fragments = tuple(
        _check_span(frag, source_text, f"unassigned_fragments[{i}]")
        for i, frag in enumerate(raw_fragments)
    )
    return ValidatedExtraction(
        schema_version=EXTRACTION_SCHEMA_VERSION,
        proposals=tuple(validated_proposals),
        unassigned_fragments=fragments,
        sensitive_hints=detect_sensitive_hints(source_text),
    )


def serialize_extraction(extraction: ValidatedExtraction) -> dict[str, Any]:
    """Plain JSON shape of a validated extraction for the local review screen."""
    return {
        "schema_version": extraction.schema_version,
        "sensitive_hints": list(extraction.sensitive_hints),
        "proposals": [
            {
                "temp_id": p.temp_id,
                "kind": p.kind,
                "payload": p.payload,
                "spans": [{"start": s.start, "end": s.end, "text": s.text} for s in p.spans],
                "time_phrase": p.time_phrase,
                "resolved_time": p.resolved_time,
                "uncertain_fields": list(p.uncertain_fields),
                "missing_fields": list(p.missing_fields),
                "event_status": p.event_status,
                "committable": p.committable,
                "requires_local_confirmation": p.requires_local_confirmation,
                "ready_to_commit": p.ready_to_commit,
                "unresolved_refs": list(p.unresolved_refs),
            }
            for p in extraction.proposals
        ],
        "unassigned_fragments": [
            {"start": s.start, "end": s.end, "text": s.text}
            for s in extraction.unassigned_fragments
        ],
    }
