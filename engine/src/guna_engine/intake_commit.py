"""Commit explicitly selected, locally validated intake proposals (W5-2).

Uses the ordinary local write path only: no network, no model call, no store operation
the user could not do by hand. Every write is validated again by the store; overlaps with
live entries and drafts are refused before anything is written; one action id makes a
repeated commit idempotent (recording-and-intake-plan §5 "Extraction contract" 4).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
from collections.abc import Mapping
from datetime import UTC, datetime
from importlib import resources
from typing import Any
from zoneinfo import ZoneInfo

from .intake import IntakeValidationError, ValidatedExtraction, validate_extraction
from .logical_day import logical_day
from .store.common import ConflictError
from .store.store import Store

ACTION_SECTION = "intake_actions"
TEMPORARY_PREFIX = "$temp:"


def load_public_schema() -> dict[str, Any]:
    """The packaged minimal public extraction schema."""
    source = resources.files("guna_engine.data").joinpath("public_extraction_schema.json")
    return json.loads(source.read_text(encoding="utf-8"))


def _occurred(
    resolved: Mapping[str, Any] | None,
) -> tuple[tuple[datetime, datetime], str] | None:
    """Turn a locally resolved time phrase into ``((start, end), precision)``."""
    if not resolved or resolved.get("precision") == "unresolved":
        return None
    start_text, end_text = resolved.get("start"), resolved.get("end")
    if not isinstance(start_text, str) or not isinstance(end_text, str):
        return None
    try:
        start = datetime.fromisoformat(start_text).astimezone(UTC)
        end = datetime.fromisoformat(end_text).astimezone(UTC)
    except ValueError:
        return None
    if end < start:
        return None
    precision = "part_of_day" if resolved.get("precision") == "part_of_day" else "exact"
    return (start, end), precision


def _overlaps(store: Store, kind: str, start: datetime, end: datetime) -> list[str]:
    """Ids of live confirmed entries or drafts that already overlap this occurrence."""
    found = [e.entry_id for e in store.current(kind, start, end)]
    found.extend(
        draft.entry_id
        for draft in store.drafts()
        if draft.kind == kind and draft.occurred_end >= start and draft.occurred_start <= end
    )
    return found


def commit_extraction(
    store: Store,
    *,
    action_id: str,
    source_text: str,
    raw_response: str,
    selected_temp_ids: list[str],
    now: datetime,
    tz: str,
    rollover_hour: int = 3,
    public_schema: Mapping[str, Any] | None = None,
) -> dict[str, Any]:
    """Validate and write only the selected, ready proposals; returns the saved ids.

    A repeated call with the same ``action_id`` returns the stored result without writing
    again. Dependent temporary links resolve on device to the newly written entry ids.
    Medicine or any proposal needing local confirmation is refused: record it manually.
    """
    if not isinstance(action_id, str) or not action_id.strip() or len(action_id) > 100:
        raise IntakeValidationError("bad_action_id", "action_id must be a short non-empty text")
    history = store.profile_history(ACTION_SECTION, action_id)
    if history:
        stored = dict(history[-1])
        stored["replayed"] = True
        return stored
    if not isinstance(selected_temp_ids, list) or not selected_temp_ids:
        raise IntakeValidationError("empty_selection", "select at least one proposal to save")
    if not all(isinstance(t, str) for t in selected_temp_ids):
        raise IntakeValidationError("bad_selection", "selected_temp_ids must be text")
    schema = dict(public_schema) if public_schema is not None else load_public_schema()
    extraction: ValidatedExtraction = validate_extraction(
        raw_response, source_text, schema, now=now, tz=tz, rollover_hour=rollover_hour
    )
    by_id = {p.temp_id: p for p in extraction.proposals}
    wanted = list(dict.fromkeys(selected_temp_ids))
    unknown = [t for t in wanted if t not in by_id]
    if unknown:
        raise IntakeValidationError("unknown_proposal", f"unknown temp ids {unknown}")
    chosen = [by_id[t] for t in wanted]
    public_kinds = {k["id"]: k for k in schema.get("kinds", [])}
    for proposal in chosen:
        if proposal.requires_local_confirmation:
            raise IntakeValidationError(
                "local_confirmation_required",
                f"{proposal.kind} must be confirmed manually; it is never saved by intake",
            )
        if not proposal.committable:
            raise IntakeValidationError(
                "not_committable", f"{proposal.temp_id} is {proposal.event_status}, not finished"
            )
        kind_spec = public_kinds.get(proposal.kind, {})
        required_missing = [
            field["name"]
            for field in kind_spec.get("fields", [])
            if field.get("required") and field["name"] not in proposal.payload
        ]
        refs_ok = True
        for field_name in proposal.unresolved_refs:
            ref = str(proposal.payload.get(field_name, ""))
            target = ref[len(TEMPORARY_PREFIX) :] if ref.startswith(TEMPORARY_PREFIX) else ""
            if target not in wanted or target not in by_id:
                refs_ok = False
        ready = (
            not required_missing
            and len(proposal.payload) >= int(kind_spec.get("min_fields", 0))
            and refs_ok
            and _occurred(proposal.resolved_time) is not None
        )
        if not ready:
            raise IntakeValidationError(
                "not_ready", f"{proposal.temp_id} still needs local review before saving"
            )

    plans: dict[str, tuple[tuple[datetime, datetime], str]] = {}
    for proposal in chosen:
        when = _occurred(proposal.resolved_time)
        assert when is not None
        overlaps = _overlaps(store, proposal.kind, when[0][0], when[0][1])
        if overlaps:
            raise ConflictError(
                f"{proposal.kind} overlaps existing entries or drafts: {', '.join(overlaps[:5])}"
            )
        plans[proposal.temp_id] = when

    today = logical_day(now, tz, rollover_hour)
    saved: dict[str, str] = {}
    entry_ids: dict[str, str] = {}
    pending = list(chosen)
    with store.transaction():
        while pending:
            progressed = False
            for proposal in list(pending):
                payload = dict(proposal.payload)
                missing_ref = False
                for key, value in list(payload.items()):
                    if isinstance(value, str) and value.startswith(TEMPORARY_PREFIX):
                        ref = value[len(TEMPORARY_PREFIX) :]
                        if ref not in entry_ids:
                            missing_ref = True
                            break
                        payload[key] = entry_ids[ref]
                if missing_ref:
                    continue
                when, precision = plans[proposal.temp_id]
                local_day = when[0].astimezone(ZoneInfo(tz)).date()
                entry = store.record(
                    proposal.kind,
                    payload,
                    when,
                    precision,
                    "manual",
                    tz,
                    backfilled=local_day < today,
                )
                entry_ids[proposal.temp_id] = entry.entry_id
                saved[proposal.temp_id] = entry.entry_id
                pending.remove(proposal)
                progressed = True
            if not progressed:
                raise IntakeValidationError(
                    "unresolved_dependency",
                    "a selected proposal needs another proposal that was not selected",
                )
        result = {
            "action_id": action_id,
            "entry_ids": saved,
            "count": len(saved),
            "replayed": False,
        }
        store.put_profile_item(ACTION_SECTION, action_id, result)
    return result
