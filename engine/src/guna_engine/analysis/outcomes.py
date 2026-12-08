"""Outcome readings shared by targets and learned pairs (ADR-006 §1, §4).

The mapping is ours, not classical.
"""

from __future__ import annotations

from collections.abc import Iterable

HEAVY_EFFECTS: frozenset[str] = frozenset({"heavy", "bloated"})
LIGHT_EFFECTS: frozenset[str] = frozenset({"light", "fine"})
NEUTRAL_EFFECTS: frozenset[str] = frozenset({"sleepy", "wired"})


def meal_heavy(effects: Iterable[str]) -> int | None:
    """Read a ``food_after`` rating as heavy (1), not heavy (0) or unknown (None).

    Rules, in this order:

    1. Any value outside the three sets above raises ``ValueError``.
    2. Any value in ``HEAVY_EFFECTS`` gives 1, even if a light effect is also present.
    3. Else any value in ``LIGHT_EFFECTS`` gives 0.
    4. Else (empty, or only ``sleepy`` / ``wired``) gives None: the rating says
       nothing about heaviness, and ADR-003 reads that as unknown, never 0.
    """
    values = list(effects)
    known = HEAVY_EFFECTS | LIGHT_EFFECTS | NEUTRAL_EFFECTS
    for value in values:
        if value not in known:
            raise ValueError(f"unknown food_after effect: {value}")
    if any(value in HEAVY_EFFECTS for value in values):
        return 1
    if any(value in LIGHT_EFFECTS for value in values):
        return 0
    return None
