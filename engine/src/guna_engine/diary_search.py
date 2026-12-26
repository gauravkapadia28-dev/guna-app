"""Private local diary search (PRD §6, C2).

Searches recorded diary entries strictly on-device, completely separate from the offline
guide search and action picker. Privacy filtering (``exclude_kinds`` and
``private_mode``) runs before matching, snippets, counts, or input reports, and
matching/snippets use explicit per-kind safe field allowlists so raw link IDs,
internal keys, unsupported fields, and unknown kinds are never exposed.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Sequence
from datetime import UTC, date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .coverage import InputReport, UsedInput
from .food_variations import Observation, meal_observations
from .logical_day import DEFAULT_ROLLOVER_HOUR, logical_day_bounds, validate_rollover_hour
from .store.store import _COLUMNS, Entry, StoreView, _entry
from .store.store import _fmt as _fmt_utc

DEFAULT_LIMIT = 50
MIN_LIMIT = 1
MAX_LIMIT = 200
SNIPPET_MAX_LEN = 120

SPARSE_FOOD_SNIPPET = "Meal \u00b7 details not recorded"

_SORT_ALIASES = {
    "occurred": "occurred",
    "logged_at": "logged_at",
    "recently_changed": "logged_at",
}

#: Safe searchable and displayable payload fields per entry kind.
#: Never include raw entry_ref fields (``meal``, ``exposure``, ``hunch``),
#: ``external_ref``, ``item_keys``, ``wake_bouts``, or unknown keys.
_FOOD_SAFE_FIELDS: tuple[str, ...] = (
    "portion",
    "hunger_before",
    "previous_digested",
    "temperature",
    "processing",
    "ingredient_tags",
    "eaten_with",
    "place",
    "company",
    "liking",
    "since_last_meal",
    "amount",
)

_SAFE_FIELDS: dict[str, tuple[str, ...]] = {
    "mood_moment": ("mood", "energy", "anxiety"),
    "phase_rating": ("phase",),
    "sleep": ("quality", "awakenings", "nap"),
    "food_after": ("effects",),
    "effect_check": ("mind", "body"),
    "mind": (
        "immersed_hours",
        "overthinking_no_output",
        "crying_release",
        "racing",
        "racing_object",
        "wanting",
        "irritation",
        "inertia",
    ),
    "low_signs": (
        "fear",
        "weakness",
        "brooding",
        "dejection",
        "tired_but_wired",
        "fog",
        "slow_start",
    ),
    "body_signs": (
        "dryness",
        "stiffness",
        "heaviness",
        "thermal",
        "appetite",
        "thirst",
        "bloating",
    ),
    "exercise": ("type", "intensity", "minutes", "distance_km", "felt_after"),
    "substance": (
        "substance",
        "stomach",
        "amount",
        "unit",
        "volume_ml",
        "abv_percent",
        "form",
        "share",
    ),
    "measure_log": ("measure_id", "status", "amount", "unit"),
    "medicine_dose": ("medicine_id", "amount", "unit", "taken", "skip_reason"),
    "stay": ("land", "company"),
    "hunch": ("target", "confidence", "check_by", "text"),
    "hunch_outcome": ("happened",),
    "season_mark": ("season",),
    "bowel": ("bristol", "bristol_2", "strain", "gas", "urge_held", "attempt", "after"),
    "cravings": ("warm_cool", "heavy_light", "oily_dry", "still_moving", "company_solitude"),
    "libido": ("level",),
    "laughing": ("context",),
    "fresh_air": ("source", "minutes"),
    "ac_fan": ("device", "setting_c", "use", "felt"),
    "daylight": ("minutes_outdoors", "morning_light", "room_daylight", "through_glass"),
    "company": ("with", "minutes", "wanted"),
}

_NUMERIC_ONLY_FIELDS: dict[str, frozenset[str]] = {
    "effect_check": frozenset({"mind", "body"}),
}

_PUNGENCY_COMPARISON_META: dict[str, tuple[str, tuple[str, ...]]] = {
    "more": ("more spicy", ("more spicy", "spicier", "pungency")),
    "less": ("less spicy", ("less spicy", "pungency")),
    "usual": ("usual spice", ("usual spice", "pungency")),
}
_PUNGENCY_ABSOLUTE_META: dict[str, tuple[str, tuple[str, ...]]] = {
    "spicy": ("spicy", ("spicy", "pungency")),
}


def _iso(moment: datetime) -> str:
    return moment.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%S.%f") + "Z"


def _utc(moment: datetime, field: str) -> datetime:
    if not isinstance(moment, datetime):
        raise TypeError(f"{field} must be a datetime")
    if moment.tzinfo is None or moment.utcoffset() is None:
        raise ValueError(f"{field} must be timezone-aware")
    return moment.astimezone(UTC)


def _string_list(values: Sequence[str] | None, field: str) -> frozenset[str] | None:
    if values is None:
        return None
    if isinstance(values, (str, bytes)) or not isinstance(values, Sequence):
        raise TypeError(f"{field} must be a sequence of strings")
    out: set[str] = set()
    for item in values:
        if not isinstance(item, str):
            raise TypeError(f"{field} must contain only strings")
        out.add(item)
    return frozenset(out)


def _collapse(text: str) -> str:
    return " ".join(text.split())


def _truncate(text: str, max_len: int = SNIPPET_MAX_LEN) -> str:
    cleaned = _collapse(text)
    if len(cleaned) <= max_len:
        return cleaned
    return cleaned[: max_len - 1].rstrip() + "\u2026"


def _clean_items(raw: Any) -> list[str]:
    if not isinstance(raw, list):
        return []
    out: list[str] = []
    for item in raw:
        if isinstance(item, str):
            cleaned = _collapse(item)
            if cleaned:
                out.append(cleaned)
    return out


def _observation_meta(obs: Observation) -> tuple[str, tuple[str, ...]] | None:
    if obs.dimension != "pungency":
        return None
    if obs.comparison is not None:
        return _PUNGENCY_COMPARISON_META.get(obs.comparison)
    if obs.absolute is not None:
        return _PUNGENCY_ABSOLUTE_META.get(obs.absolute)
    return None


def _food_serving_projection(payload: dict[str, Any]) -> tuple[str | None, list[str]]:
    """Build annotated display string for food items and safe searchable serving aliases.

    Never exposes meal-local ``item_keys`` (such as ``K1``/``K2``).
    """
    raw_items = payload.get("items")
    keys = payload.get("item_keys")
    observations = meal_observations(payload)

    by_key: dict[str, list[str]] = {}
    meal_labels: list[str] = []
    aliases: list[str] = []

    for obs in observations:
        meta = _observation_meta(obs)
        if meta is None:
            continue
        label, terms = meta
        aliases.extend(terms)
        if obs.scope == "item" and obs.item_key is not None:
            by_key.setdefault(obs.item_key, []).append(label)
        elif obs.scope == "meal":
            meal_labels.append(label)

    if not isinstance(raw_items, list):
        return None, aliases

    aligned_keys = isinstance(keys, list) and len(keys) == len(raw_items)
    annotated: list[str] = []
    for idx, raw in enumerate(raw_items):
        if not isinstance(raw, str):
            continue
        name = _collapse(raw)
        if not name:
            continue
        if aligned_keys and isinstance(keys[idx], str):
            labels = by_key.get(keys[idx], [])
            if labels:
                annotated.append(f"{name} ({', '.join(labels)})")
                continue
        annotated.append(name)

    if not annotated:
        return None, aliases
    summary = ", ".join(annotated)
    if meal_labels:
        summary = f"{summary} ({', '.join(meal_labels)})"
    return summary, aliases


def _format_safe_value(val: Any, *, numeric_only: bool = False) -> str | None:
    if numeric_only:
        if isinstance(val, (int, float)) and not isinstance(val, bool):
            return str(val)
        return None
    if val is None or val == "" or val == [] or val == {}:
        return None
    if isinstance(val, bool):
        return str(val)
    if isinstance(val, (int, float)):
        return str(val)
    if isinstance(val, str):
        cleaned = _collapse(val)
        return cleaned or None
    if isinstance(val, list):
        item_texts = [
            _collapse(str(x))
            for x in val
            if isinstance(x, (str, int, float, bool)) and _collapse(str(x))
        ]
        return ", ".join(item_texts) if item_texts else None
    return None


def _safe_field_entries(kind: str, payload: dict[str, Any]) -> list[tuple[str, str]]:
    fields = _SAFE_FIELDS.get(kind)
    if not fields:
        return []
    numeric_only_keys = _NUMERIC_ONLY_FIELDS.get(kind, frozenset())
    out: list[tuple[str, str]] = []
    for key in fields:
        if key not in payload:
            continue
        rendered = _format_safe_value(payload[key], numeric_only=key in numeric_only_keys)
        if rendered is not None:
            out.append((key, rendered))
    return out


def _add_with_human_form(text: str, out: list[str]) -> None:
    out.append(text)
    if "_" in text:
        out.append(text.replace("_", " "))


def _payload_search_texts(entry: Entry) -> list[str]:
    payload = entry.payload
    if not isinstance(payload, dict):
        return []
    if entry.kind == "food":
        texts: list[str] = []
        items = _clean_items(payload.get("items"))
        if items:
            texts.append(", ".join(items))
        annotated, aliases = _food_serving_projection(payload)
        if annotated:
            texts.append(annotated)
        texts.extend(aliases)
        for key in _FOOD_SAFE_FIELDS:
            rendered = _format_safe_value(payload.get(key))
            if rendered is not None:
                _add_with_human_form(rendered, texts)
        return texts
    if entry.kind == "note":
        text = payload.get("text")
        if isinstance(text, str):
            cleaned = _collapse(text)
            if cleaned:
                return [cleaned]
        return []
    pairs = _safe_field_entries(entry.kind, payload)
    if not pairs:
        return []
    texts = []
    for key, rendered in pairs:
        _add_with_human_form(key, texts)
        _add_with_human_form(rendered, texts)
    return texts


def _matches(entry: Entry, needle: str, zone: ZoneInfo, *, private_mode: bool) -> bool:
    if not needle:
        return True
    if entry.local_date is not None:
        days = [entry.local_date.isoformat()]
    else:
        days = [entry.occurred_start.astimezone(z).date().isoformat() for z in (zone, UTC)]
    metadata = [entry.kind, entry.kind.replace("_", " "), *days]
    if any(needle in part.casefold() for part in metadata):
        return True
    if private_mode:
        return False
    return any(needle in part.casefold() for part in _payload_search_texts(entry))


def _snippet(entry: Entry, *, private_mode: bool) -> str | None:
    if private_mode:
        return None
    payload = entry.payload if isinstance(entry.payload, dict) else {}
    if entry.kind == "food":
        if not payload:
            return SPARSE_FOOD_SNIPPET
        annotated, _ = _food_serving_projection(payload)
        if annotated:
            return _truncate(annotated)
        place = _format_safe_value(payload.get("place"))
        if place:
            return _truncate(place)
        portion = _format_safe_value(payload.get("portion"))
        if portion:
            return _truncate(f"Meal ({portion})")
        amount = _format_safe_value(payload.get("amount"))
        if amount:
            return _truncate(amount)
        return SPARSE_FOOD_SNIPPET
    if entry.kind == "note":
        text = payload.get("text")
        if isinstance(text, str):
            cleaned = _collapse(text)
            if cleaned:
                return _truncate(cleaned)
        return None
    pairs = _safe_field_entries(entry.kind, payload)
    if not pairs:
        return None
    return _truncate(" \u00b7 ".join(f"{key}: {rendered}" for key, rendered in pairs))


def _retracted_entries(
    view: StoreView,
    start_utc: datetime | None,
    end_utc: datetime | None,
    *,
    include_drafts: bool,
) -> list[Entry]:
    cut = "" if view._cutoff is None else " AND logged_at <= :cut"
    sql = (
        f"SELECT {_COLUMNS} FROM entry_versions v WHERE retracted = 1"
        " AND time_shape IN ('instant', 'date_only')"
        " AND precision != 'day_span'"
        " AND version = (SELECT MAX(version) FROM entry_versions"
        f" WHERE entry_id = v.entry_id{cut})"
    )
    args: dict[str, Any] = {}
    if view._cutoff is not None:
        args["cut"] = view._cutoff
    if not include_drafts:
        sql += " AND confirmed = 1"
    if start_utc is not None:
        sql += " AND occurred_end >= :start"
        args["start"] = _fmt_utc(start_utc)
    if end_utc is not None:
        sql += " AND occurred_start <= :end"
        args["end"] = _fmt_utc(end_utc)
    rows = view._conn.execute(sql, args).fetchall()
    return [_entry(r) for r in rows]


def _overlaps(
    entry: Entry,
    start_utc: datetime | None,
    end_utc: datetime | None,
    *,
    half_open: bool = False,
) -> bool:
    if not half_open:
        if start_utc is not None and entry.occurred_end < start_utc:
            return False
        return not (end_utc is not None and entry.occurred_start > end_utc)
    if entry.occurred_start == entry.occurred_end:
        if start_utc is not None and entry.occurred_start < start_utc:
            return False
        return not (end_utc is not None and entry.occurred_start >= end_utc)
    if start_utc is not None and entry.occurred_end <= start_utc:
        return False
    return not (end_utc is not None and entry.occurred_start >= end_utc)


def _format_result(entry: Entry, *, private_mode: bool) -> dict[str, Any]:
    return {
        "entry_id": entry.entry_id,
        "version": entry.version,
        "kind": entry.kind,
        "source": entry.source,
        "confirmed": entry.confirmed,
        "retracted": entry.retracted,
        "occurred": {
            "start": _iso(entry.occurred_start),
            "end": _iso(entry.occurred_end),
            "precision": entry.precision,
            "tz": entry.tz,
        },
        "logged_at": _iso(entry.logged_at),
        "time_shape": entry.time_shape,
        "local_date": None if entry.local_date is None else entry.local_date.isoformat(),
        "snippet": _snippet(entry, private_mode=private_mode),
    }


def search(
    view: StoreView,
    query: str = "",
    *,
    kinds: Sequence[str] | None = None,
    start: datetime | None = None,
    end: datetime | None = None,
    half_open: bool = False,
    day: date | None = None,
    rollover_hour: int = DEFAULT_ROLLOVER_HOUR,
    include_drafts: bool = False,
    include_passive: bool = False,
    include_retracted: bool = False,
    private_mode: bool = False,
    exclude_kinds: Sequence[str] | None = None,
    sort: str = "occurred",
    limit: int = DEFAULT_LIMIT,
    tz: str = "UTC",
) -> dict[str, Any]:
    """Search diary entries locally with privacy filtering before matching and counting.

    Returns ``{"query", "sort", "total", "results", "input_report"}``.
    """
    if not isinstance(query, str):
        raise TypeError("query must be a string")
    if sort not in _SORT_ALIASES:
        raise ValueError("sort must be 'occurred', 'logged_at', or 'recently_changed'")
    canonical_sort = _SORT_ALIASES[sort]
    if isinstance(limit, bool) or not isinstance(limit, int) or not MIN_LIMIT <= limit <= MAX_LIMIT:
        raise ValueError(f"limit must be a whole number from {MIN_LIMIT} to {MAX_LIMIT}")
    if not isinstance(tz, str) or not tz:
        raise ValueError(f"unknown time zone {tz!r}")
    try:
        zone = ZoneInfo(tz)
    except (ZoneInfoNotFoundError, ValueError):
        raise ValueError(f"unknown time zone {tz!r}") from None
    valid_rollover = validate_rollover_hour(rollover_hour)

    if day is not None:
        if isinstance(day, datetime) or not isinstance(day, date):
            raise TypeError("day must be a date")
        if start is not None or end is not None:
            raise ValueError("cannot combine day with start or end")
        start_utc, end_utc = logical_day_bounds(day, tz, valid_rollover)
        effective_half_open = True
    else:
        start_utc = None if start is None else _utc(start, "start")
        end_utc = None if end is None else _utc(end, "end")
        if start_utc is not None and end_utc is not None and end_utc < start_utc:
            raise ValueError("end is before start")
        effective_half_open = bool(half_open)

    allowed_kinds = _string_list(kinds, "kinds")
    excluded_kinds = _string_list(exclude_kinds, "exclude_kinds") or frozenset()

    # A date-only envelope sits in its own zone, so read a day of slack and place it below.
    slack = timedelta(days=1)
    wide_start = None if start_utc is None else start_utc - slack
    wide_end = None if end_utc is None else end_utc + slack
    candidates: dict[str, Entry] = {}
    for entry in view.current(start=wide_start, end=wide_end, include_date_only=True):
        candidates[entry.entry_id] = entry
    if include_drafts:
        for entry in view.drafts():
            candidates.setdefault(entry.entry_id, entry)
    if include_retracted:
        for entry in _retracted_entries(view, wide_start, wide_end, include_drafts=include_drafts):
            candidates.setdefault(entry.entry_id, entry)

    # Privacy, time-shape, source, kind, and range filtering strictly BEFORE matching/counts.
    visible: list[Entry] = []
    for entry in candidates.values():
        if entry.time_shape != "instant" and entry.local_date is None:
            continue
        if not include_passive and entry.source == "passive":
            continue
        if entry.kind in excluded_kinds:
            continue
        if allowed_kinds is not None and entry.kind not in allowed_kinds:
            continue
        if entry.local_date is not None:
            # A chosen date matches its own day, or a range its lookup day really overlaps.
            if day is not None:
                if entry.local_date != day:
                    continue
            elif not _overlaps(entry, start_utc, end_utc, half_open=True):
                continue
        elif not _overlaps(entry, start_utc, end_utc, half_open=effective_half_open):
            continue
        visible.append(entry)

    needle = query.strip().casefold()
    matched = [
        entry for entry in visible if _matches(entry, needle, zone, private_mode=private_mode)
    ]

    # Stable tie-break on entry_id ascending, then newest timestamp first.
    matched.sort(key=lambda e: e.entry_id)
    if canonical_sort == "occurred":
        matched.sort(key=lambda e: e.occurred_start, reverse=True)
    else:
        matched.sort(key=lambda e: e.logged_at, reverse=True)

    total = len(matched)
    page = matched[:limit]

    sources = sorted({entry.source for entry in matched})
    report = InputReport(
        used=[UsedInput("entries", sources, 1.0)] if matched else [],
        missing=[],
        confidence=1.0 if matched else 0.0,
        basis="data" if matched else "prior",
    ).to_json()

    return {
        "query": query,
        "sort": canonical_sort,
        "total": total,
        "results": [_format_result(entry, private_mode=private_mode) for entry in page],
        "input_report": report,
    }
