"""Gaussian ridge with per-coefficient prior means and SDs (ADR-006 §5, ADR-005 §7). Prior values are chosen by the caller.

Numpy is imported inside each function that needs it, so the module loads even if numpy fails (ADR-001 §3, ADR-004 §2).
"""

from __future__ import annotations

import math
import statistics
from collections.abc import Sequence


def ridge_posterior(
    X: Sequence[Sequence[float | None]],
    y: Sequence[float | None],
    prior_mean: Sequence[float],
    prior_sd: Sequence[float],
    noise_sd: float,
) -> dict:
    """Posterior of a Gaussian linear model with known noise SD (ADR-006 §5).

    A prior SD of ``math.inf`` is a flat prior on that coefficient. Rows with an unknown outcome
    or covariate are dropped and counted in ``dropped``, never filled with zero (ADR-003).
    Raises ``ValueError`` on shape or range errors, or when the posterior is not identifiable.
    """
    import numpy as np

    p = len(prior_mean)
    if len(prior_sd) != p:
        raise ValueError("prior_sd must match prior_mean in length")
    if len(X) != len(y):
        raise ValueError("X and y must have the same number of rows")
    if any(len(row) != p for row in X):
        raise ValueError("every row of X must have one value per coefficient")
    if noise_sd <= 0:
        raise ValueError("noise_sd must be positive")
    if any(sd <= 0 for sd in prior_sd):
        raise ValueError("prior_sd values must be positive (math.inf for a flat prior)")

    kept = [
        (row, outcome)
        for row, outcome in zip(X, y, strict=True)
        if outcome is not None and all(value is not None for value in row)
    ]
    dropped = len(X) - len(kept)
    n = len(kept)

    precision = np.array([0.0 if math.isinf(sd) else 1.0 / sd**2 for sd in prior_sd], dtype=float)
    prior_p = np.diag(precision)
    if n:
        design = np.array([[float(v) for v in row] for row, _ in kept], dtype=float)
        target = np.array([float(outcome) for _, outcome in kept], dtype=float)
        xtx = design.T @ design
        xty = design.T @ target
    else:
        xtx = np.zeros((p, p))
        xty = np.zeros(p)

    a = xtx / noise_sd**2 + prior_p
    b = xty / noise_sd**2 + prior_p @ np.array(prior_mean, dtype=float)
    if np.linalg.matrix_rank(a) < p:
        raise ValueError("not identifiable")
    cov = np.linalg.inv(a)
    mean = cov @ b
    return {
        "mean": [float(v) for v in mean],
        "sd": [float(math.sqrt(cov[j][j])) for j in range(p)],
        "cov": [[float(v) for v in row] for row in cov],
        "n": n,
        "dropped": dropped,
    }


def summed_effect(
    mean: Sequence[float], cov: Sequence[Sequence[float]], indices: Sequence[int]
) -> tuple[float, float]:
    """Sum of the coefficients at ``indices`` and its SD from the covariance matrix.

    Standard library only. Empty ``indices`` raises ``ValueError``.
    """
    if not indices:
        raise ValueError("indices must not be empty")
    total = sum(mean[i] for i in indices)
    variance = sum(cov[i][j] for i in indices for j in indices)
    return float(total), math.sqrt(variance)


def normal_interval(mean: float, sd: float, level: float) -> tuple[float, float]:
    """Central normal interval at ``level`` (for example 0.8). Standard library only.

    ``level`` must be strictly between 0 and 1, and ``sd`` must not be negative.
    """
    if not 0 < level < 1:
        raise ValueError("level must be strictly between 0 and 1")
    if sd < 0:
        raise ValueError("sd must not be negative")
    z = statistics.NormalDist().inv_cdf(0.5 + level / 2)
    return mean - z * sd, mean + z * sd
