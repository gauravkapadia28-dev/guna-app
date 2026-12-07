"""Proper scoring rules for the method portfolio (ADR-004 §3, "Scoring").

Standard library only. All rules follow Gneiting T., Raftery A.E. (2007), Strictly proper
scoring rules, prediction and estimation, JASA 102:359-378.
"""

from __future__ import annotations

import math
from collections.abc import Mapping, Sequence

_SQRT2 = math.sqrt(2.0)
_SQRT_PI = math.sqrt(math.pi)
_P_FLOOR = 1e-6
_SUM_TOL = 1e-6


def _std_normal_cdf(z: float) -> float:
    return 0.5 * (1.0 + math.erf(z / _SQRT2))


def _std_normal_pdf(z: float) -> float:
    return math.exp(-z * z / 2.0) / math.sqrt(2.0 * math.pi)


def _check_gaussian(mu: float, sigma: float, y: float) -> None:
    if not math.isfinite(mu):
        raise ValueError("mu must be finite")
    if not math.isfinite(y):
        raise ValueError("y must be finite")
    if not math.isfinite(sigma) or sigma <= 0:
        raise ValueError("sigma must be finite and positive")


def _check_p(p: float) -> None:
    if not math.isfinite(p) or p < 0.0 or p > 1.0:
        raise ValueError("p must be in [0, 1]")


def gaussian_log_score(mu: float, sigma: float, y: float) -> float:
    """Log predictive density of y under Normal(mu, sigma); higher is better (Gneiting & Raftery 2007)."""
    _check_gaussian(mu, sigma, y)
    return -0.5 * math.log(2.0 * math.pi * sigma**2) - (y - mu) ** 2 / (2.0 * sigma**2)


def gaussian_crps(mu: float, sigma: float, y: float) -> float:
    """Closed-form CRPS of Normal(mu, sigma) at y; lower is better (Gneiting & Raftery 2007, eq. 21)."""
    _check_gaussian(mu, sigma, y)
    z = (y - mu) / sigma
    return sigma * (
        z * (2.0 * _std_normal_cdf(z) - 1.0) + 2.0 * _std_normal_pdf(z) - 1.0 / _SQRT_PI
    )


def gaussian_pit(mu: float, sigma: float, y: float) -> float:
    """Probability integral transform of y under Normal(mu, sigma), in [0, 1] (Gneiting & Raftery 2007)."""
    _check_gaussian(mu, sigma, y)
    return _std_normal_cdf((y - mu) / sigma)


def bernoulli_log_score(p: float, y: bool) -> float:
    """Log score of a binary forecast p for outcome y, with p clipped to [1e-6, 1-1e-6] (Gneiting & Raftery 2007)."""
    _check_p(p)
    q = min(max(p, _P_FLOOR), 1.0 - _P_FLOOR)
    return math.log(q) if y else math.log(1.0 - q)


def brier(p: float, y: bool) -> float:
    """Brier score of a binary forecast p for outcome y; lower is better (Gneiting & Raftery 2007)."""
    _check_p(p)
    return (p - (1.0 if y else 0.0)) ** 2


def categorical_log_score(probs: Mapping[str, float], y: str) -> float:
    """Log score of a categorical forecast for label y, floored at log(1e-6) (Gneiting & Raftery 2007)."""
    total = 0.0
    for label, prob in probs.items():
        if not math.isfinite(prob) or prob < 0.0:
            raise ValueError(f"probability for {label!r} must be a non-negative number")
        total += prob
    if abs(total - 1.0) > _SUM_TOL:
        raise ValueError("probabilities must sum to 1")
    return math.log(max(probs.get(y, 0.0), _P_FLOOR))


def mixture_log_score(components: Sequence[Mapping[str, float]], y: float) -> float:
    """Log density of y under a Gaussian mixture ``[{w, mu, sigma}, ...]`` (Gneiting & Raftery 2007).

    Computed in log space (log-sum-exp), so far-off components never underflow to log(0).
    Weights must be non-negative and sum to 1.
    """
    if not components:
        raise ValueError("a mixture needs at least one component")
    weights = [c["w"] for c in components]
    if any(not math.isfinite(w) or w < 0 for w in weights) or abs(sum(weights) - 1.0) > _SUM_TOL:
        raise ValueError("mixture weights must be non-negative and sum to 1")
    terms = [
        math.log(c["w"]) + gaussian_log_score(c["mu"], c["sigma"], y)
        for c in components
        if c["w"] > 0
    ]
    top = max(terms)
    return top + math.log(sum(math.exp(t - top) for t in terms))
