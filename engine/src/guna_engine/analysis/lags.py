"""Lag guard and lagged doses for the distributed-lag regression (ADR-006 §5; guard from ADR-004 §4).

Thresholds are ours, not classical. Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from datetime import date, datetime, timedelta

MIN_ITEM_DAYS = 8  # ours (ADR-006 §5)
MAX_LAG = 3  # ours (ADR-006 §5)


def pool_sparse(
    known_days: Mapping[str, int], min_days: int = MIN_ITEM_DAYS
) -> tuple[list[str], list[str]]:
    """Split item ids into those with enough known days and those pooled (ADR-006 §5).

    An id is kept when ``known_days[id] >= min_days``; the rest are pooled into the
    ``other`` term. Both lists are sorted.

    Args:
        known_days: Number of days each item is known on.
        min_days: Smallest known-day count that keeps an item on its own.

    Returns:
        ``(kept, pooled)`` as sorted lists of ids.

    Raises:
        ValueError: If ``min_days`` is less than 1.
    """
    if min_days < 1:
        raise ValueError("min_days must be at least 1")
    kept = sorted(item for item, days in known_days.items() if days >= min_days)
    pooled = sorted(item for item, days in known_days.items() if days < min_days)
    return kept, pooled


def lag_guard(
    n_known_days: int, n_items: int, n_covariates: int, max_lag: int = MAX_LAG
) -> int | None:
    """Return the largest lag the data can carry (ADR-006 §5; guard from ADR-004 §4).

    Lag ``L`` has ``1 + n_covariates + n_items * (L + 1)`` free parameters (intercept,
    covariates, one coefficient per item per lag). The guard needs at least 10 known
    days per parameter. ``n_items`` already counts the pooled ``other`` term.

    Args:
        n_known_days: Days with known outcome data.
        n_items: Number of item terms, including ``other`` if any were pooled.
        n_covariates: Number of covariate terms.
        max_lag: Largest lag to consider.

    Returns:
        The largest ``L`` in ``0..max_lag`` that fits, or ``None`` when even lag 0
        does not (the caller reports "too little data").

    Raises:
        ValueError: If any argument is negative, or ``max_lag`` exceeds ``MAX_LAG``.
    """
    if min(n_known_days, n_items, n_covariates, max_lag) < 0:
        raise ValueError("arguments must not be negative")
    if max_lag > MAX_LAG:
        raise ValueError(f"max_lag must not exceed {MAX_LAG}")
    for lag in range(max_lag, -1, -1):
        params = 1 + n_covariates + n_items * (lag + 1)
        if 10 * params <= n_known_days:
            return lag
    return None


def lagged_rows(
    doses: Mapping[date, float | None], days: Sequence[date], lag: int
) -> list[list[float] | None]:
    """Build each day's lagged dose row for the regression design (ADR-006 §5).

    For day ``d`` the row is ``[dose(d), dose(d - 1 day), ..., dose(d - lag days)]``,
    so it has length ``lag + 1``. If any of those dates is missing from ``doses`` or
    maps to ``None``, the entry is ``None``: unknown, never zero (ADR-003).

    Args:
        doses: Dose per calendar day; ``None`` marks an unknown dose.
        days: Days to build rows for, in order.
        lag: Largest lag in days.

    Returns:
        One entry per day in ``days``, in the same order.

    Raises:
        ValueError: If ``lag`` is negative.
        TypeError: If any element of ``days`` is a ``datetime``.
    """
    if lag < 0:
        raise ValueError("lag must not be negative")
    rows: list[list[float] | None] = []
    for day in days:
        if isinstance(day, datetime):
            raise TypeError("days must be dates, not datetimes")
        row: list[float] = []
        for back in range(lag + 1):
            value = doses.get(day - timedelta(days=back))
            if value is None:
                rows.append(None)
                break
            row.append(float(value))
        else:
            rows.append(row)
    return rows
