"""Commit explicitly selected, locally validated intake proposals (W5-2, C5-1/C5-2).

Uses the ordinary local write path only: no network, no model call, no store operation
the user could not do by hand. Every write, dependency check, overlap check, replay check
and receipt happen inside one transaction. Receipts live in the local-only
``intake_actions`` table and keep only an opaque action id, a keyed fingerprint of the
canonical reviewed action, a minimal replay result, and a timestamp.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import hashlib
import hmac
import json
from collections.abc import Mapping
from datetime import UTC, datetime
from importlib import resources
from typing import Any
from zoneinfo import ZoneInfo

from .intake import IntakeValidationError, ValidatedExtraction, validate_extraction
from .logical_day import logical_day
from .store.common import ConflictError
from .store.common import fmt as _fmt
from .store.store import Store

#: Legacy profile_items section used by older builds; read for replay, never written now.
ACTION_SECTION = "intake_actions"
TEMPORARY_PREFIX = "$temp:"
SECRET_KEY = "intake_action_secret"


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


def _canonical_action(
    *,
    source_text: str,
    raw_response: str,
    selected_temp_ids: list[str],
    now: datetime,
    tz: str,
    rollover_hour: int,
    schema_version: Any,
) -> str:
    """Canonical reviewed action for a keyed fingerprint; never stored in plaintext."""
    return json.dumps(
        {
            "source_text": source_text,
            "raw_response": raw_response,
            "selected_temp_ids": sorted(selected_temp_ids),
            "reviewed_at": _fmt(now),
            "tz": tz,
            "rollover_hour": rollover_hour,
            "schema_version": schema_version,
        },
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
    )


def _fingerprint(store: Store, canonical: str) -> str:
    secret = store.local_secret(SECRET_KEY)
    return hmac.new(secret.encode("utf-8"), canonical.encode("utf-8"), hashlib.sha256).hexdigest()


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
    reviewed_db_id: str | None = None,
) -> dict[str, Any]:
    """Validate and write only the selected, ready proposals; returns the saved ids.

    A repeated call with the same ``action_id`` and the same canonical reviewed action
    returns the stored minimal result without writing again; a changed reuse is refused.
    Receipt checks, dependency checks, overlap checks, writes and the receipt itself run in
    one ``BEGIN IMMEDIATE`` transaction, so a failure leaves no partial entries or receipt.
    """
    if not isinstance(action_id, str) or not action_id.strip() or len(action_id) > 100:
        raise IntakeValidationError("bad_action_id", "action_id must be a short non-empty text")
    if not isinstance(selected_temp_ids, list) or not selected_temp_ids:
        raise IntakeValidationError("empty_selection", "select at least one proposal to save")
    if not all(isinstance(t, str) for t in selected_temp_ids):
        raise IntakeValidationError("bad_selection", "selected_temp_ids must be text")
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    schema = dict(public_schema) if public_schema is not None else load_public_schema()
    wanted = list(dict.fromkeys(selected_temp_ids))
    canonical = _canonical_action(
        source_text=source_text,
        raw_response=raw_response,
        selected_temp_ids=wanted,
        now=now,
        tz=tz,
        rollover_hour=rollover_hour,
        schema_version=schema.get("schema_version"),
    )

    with store.transaction():
        if reviewed_db_id is not None and reviewed_db_id != store.db_id:
            raise IntakeValidationError(
                "stale_review", "the database changed since review (restore); review again"
            )
        fingerprint = _fingerprint(store, canonical)
        receipt = store.intake_action(action_id)
        if receipt is not None:
            stored_fingerprint, stored_result = receipt
            if not hmac.compare_digest(stored_fingerprint, fingerprint):
                raise IntakeValidationError(
                    "action_id_reused",
                    "action_id was already used for a different reviewed action",
                )
            stored = json.loads(stored_result)
            return {"action_id": action_id, **stored, "replayed": True}
        # Legacy receipts predate keyed fingerprints. Preserve exact replay for a known
        # action id (never silently drop a committed action) but write no new legacy rows.
        legacy = store.profile_history(ACTION_SECTION, action_id)
        if legacy:
            stored = dict(legacy[-1])
            stored["action_id"] = stored.get("action_id", action_id)
            stored["replayed"] = True
            return stored

        extraction: ValidatedExtraction = validate_extraction(
            raw_response, source_text, schema, now=now, tz=tz, rollover_hour=rollover_hour
        )
        by_id = {p.temp_id: p for p in extraction.proposals}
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
                    "not_committable",
                    f"{proposal.temp_id} is {proposal.event_status}, not finished",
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
        occurrences: list[tuple[str, datetime, datetime]] = []
        for proposal in chosen:
            when = _occurred(proposal.resolved_time)
            assert when is not None
            start, end = when[0]
            overlaps = _overlaps(store, proposal.kind, start, end)
            if overlaps:
                raise ConflictError(
                    f"{proposal.kind} overlaps existing entries or drafts: "
                    f"{', '.join(overlaps[:5])}"
                )
            for other_kind, other_start, other_end in occurrences:
                if other_kind == proposal.kind and start <= other_end and other_start <= end:
                    raise IntakeValidationError(
                        "duplicate_observation",
                        f"two {proposal.kind} proposals overlap in the same batch",
                    )
            occurrences.append((proposal.kind, start, end))
            plans[proposal.temp_id] = when

        today = logical_day(now, tz, rollover_hour)
        saved: dict[str, str] = {}
        entry_ids: dict[str, str] = {}
        pending = list(chosen)
        while pending:
            progressed = False
            for proposal in list(pending):
                kind_spec = public_kinds.get(proposal.kind, {})
                ref_fields = {
                    field["name"]
                    for field in kind_spec.get("fields", [])
                    if field["type"] == "entry_ref"
                }
                payload = dict(proposal.payload)
                missing_ref = False
                for key, value in list(payload.items()):
                    # Only catalogue-declared entry-reference fields resolve temporary refs.
                    if (
                        key in ref_fields
                        and isinstance(value, str)
                        and value.startswith(TEMPORARY_PREFIX)
                    ):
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
        result = {"entry_ids": saved, "count": len(saved)}
        store.put_intake_action(action_id, fingerprint, result)
    return {"action_id": action_id, **result, "replayed": False}
