"""Helpers for food entries (design, Food tab: dishes are picked or typed freely).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Iterable

from .store import Entry

RECENT_ITEMS_LIMIT = 50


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
