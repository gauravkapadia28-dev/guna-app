"""Co-occurrence counts for learned pair candidates (ADR-006 §4).

Thresholds are ours, not classical. Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections import Counter
from collections.abc import Iterable
from itertools import combinations

MIN_CO = 8  # ours (ADR-006 §4)
MIN_ALONE = 8  # ours (ADR-006 §4)


def co_occurring_pairs(
    groups: Iterable[Iterable[str | None]],
    min_co: int = MIN_CO,
    min_alone: int = MIN_ALONE,
) -> list[dict]:
    """Return the id pairs that co-occur often enough to be learned-pair candidates.

    Each group is one sitting (foods) or one local day (measures). Within a group, ``None``
    is dropped and each id counts once; empty groups count for nothing (ADR-003: a missing
    id is not an item). A pair ``(x, y)`` with ``x < y`` is kept when it appears together in
    at least ``min_co`` groups and each id appears without the other in at least
    ``min_alone`` groups (ADR-006 §4).

    Args:
        groups: Iterable of groups of item ids; read once.
        min_co: Minimum number of groups holding both ids. Must be at least 1.
        min_alone: Minimum groups holding each id without the other. Must be non-negative.

    Returns:
        One dict per kept pair, sorted by ``(a, b)``, with keys ``a``, ``b``, ``together``,
        ``a_alone`` and ``b_alone``.

    Raises:
        ValueError: If ``min_co < 1`` or ``min_alone < 0``.
    """
    if min_co < 1 or min_alone < 0:
        raise ValueError("min_co must be at least 1 and min_alone at least 0")

    item_groups: Counter[str] = Counter()
    pair_groups: Counter[tuple[str, str]] = Counter()
    for group in groups:
        ids = sorted({x for x in group if x is not None})
        item_groups.update(ids)
        pair_groups.update(combinations(ids, 2))

    result: list[dict] = []
    for a, b in sorted(pair_groups):
        together = pair_groups[(a, b)]
        a_alone = item_groups[a] - together
        b_alone = item_groups[b] - together
        if together >= min_co and a_alone >= min_alone and b_alone >= min_alone:
            result.append(
                {
                    "a": a,
                    "b": b,
                    "together": together,
                    "a_alone": a_alone,
                    "b_alone": b_alone,
                }
            )
    return result
