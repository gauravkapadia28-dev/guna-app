"""Dummy coding for categorical covariates in the effect regression (ADR-006 §5).

Reference coding is ours (ADR-006 §5): the first level is the reference and gets no column.
A missing value is unknown, so it gives no row at all and the caller leaves it out; it is
never coded as the reference level (ADR-003).

Standard library only, so analysis runs if numpy fails to load (ADR-001 §3, ADR-004 §2).
"""

from __future__ import annotations

from collections.abc import Sequence


def dummy_columns(
    name: str,
    values: Sequence[str | None],
    levels: Sequence[str] | None = None,
) -> tuple[list[str], list[list[float] | None]]:
    """Return the dummy column names and one row per value for a categorical covariate.

    ``levels`` gives the categories in order; the first is the reference and has no column.
    If ``levels`` is ``None``, the sorted distinct non-``None`` values are used. Each other
    level gets a column named ``f"{name}={level}"``. A row holds ``1.0`` in its level's column
    and ``0.0`` elsewhere, so the reference level gives all zeros. A ``None`` value gives a
    ``None`` row, which the caller must leave out (ADR-003).

    With fewer than two levels there are no columns: each row is ``[]``, or ``None`` for a
    ``None`` value.

    Raises ``ValueError`` if ``levels`` repeats a level or if a value is not among the
    explicit ``levels``.
    """
    if levels is None:
        resolved = sorted({value for value in values if value is not None})
    else:
        resolved = list(levels)
        if len(set(resolved)) != len(resolved):
            raise ValueError("levels must not repeat")
        for value in values:
            if value is not None and value not in resolved:
                raise ValueError(f"value {value!r} is not among the levels")

    if len(resolved) < 2:
        columns: list[str] = []
        return columns, [None if value is None else [] for value in values]

    non_reference = resolved[1:]
    columns = [f"{name}={level}" for level in non_reference]
    rows: list[list[float] | None] = []
    for value in values:
        if value is None:
            rows.append(None)
            continue
        rows.append([1.0 if value == level else 0.0 for level in non_reference])
    return columns, rows
