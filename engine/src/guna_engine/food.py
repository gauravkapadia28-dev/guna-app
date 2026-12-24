"""Helpers for food entries (design, Food tab: dishes are picked or typed freely).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Iterable

from .quality_ledger import _is_valid_food_payload
from .store import Entry

RECENT_ITEMS_LIMIT = 50
RECENT_MEALS_LIMIT = 12


def recent_items(entries: Iterable[Entry], limit: int = RECENT_ITEMS_LIMIT) -> list[str]:
    """The ``limit`` most-used item strings of the food entries, most used first.

    Ties go to the item eaten most recently, then alphabetically. Surrounding spaces
    are ignored, and an item counts once per entry.
    """
    uses: dict[str, int] = {}
    last: dict[str, float] = {}
    for entry in entries:
        items = entry.payload.get("items")
        if entry.kind != "food" or not isinstance(items, list):
            continue
        for item in {i.strip() for i in items if isinstance(i, str)} - {""}:
            uses[item] = uses.get(item, 0) + 1
            moment = entry.occurred_start.timestamp()
            last[item] = max(last.get(item, moment), moment)
    return sorted(uses, key=lambda i: (-uses[i], -last[i], i))[:limit]


def recent_meals(
    entries: Iterable[Entry], limit: int = RECENT_MEALS_LIMIT
) -> list[dict[str, object]]:
    """Recent complete confirmed meals for repeat entry: items and portion only.

    Subjective answers, time, effects, context, and exceptions are never copied forward
    (recording-and-intake-plan §2). Deduplicated case-insensitively by trimmed item list
    and portion; most used first, ties broken by most recent occurrence.
    """
    counts: dict[tuple[tuple[str, ...], str], int] = {}
    last: dict[tuple[tuple[str, ...], str], float] = {}
    display: dict[tuple[tuple[str, ...], str], tuple[list[str], str]] = {}
    for entry in entries:
        if (
            entry.kind != "food"
            or not entry.confirmed
            or entry.retracted
            or entry.source == "passive"
            or entry.time_shape != "instant"
            or entry.precision == "day_span"
            or not _is_valid_food_payload(entry.payload)
        ):
            continue
        cleaned = [i.strip() for i in entry.payload["items"]]
        portion = entry.payload["portion"]
        key = (tuple(i.casefold() for i in cleaned), portion)
        counts[key] = counts.get(key, 0) + 1
        moment = entry.occurred_start.timestamp()
        if key not in last or moment >= last[key]:
            last[key] = moment
            display[key] = (cleaned, portion)
    ordered = sorted(counts, key=lambda k: (-counts[k], -last[k], k[0], k[1]))[:limit]
    return [{"items": display[k][0], "portion": display[k][1], "count": counts[k]} for k in ordered]
