"""Fade-time priors as two-piece log-normals (ADR-005 §5).

Every fade prior is given by three numbers, all e-folding times ``τ`` in hours for the
ledger's ``exp(−Δt / τ)``: ``median_hours`` and the 5th and 95th percentiles
``low_hours`` and ``high_hours``. A plain log-normal has two parameters, so it can hold
all three only when the median is the geometric mean of the range. The agreed modern
rows aren't (ADR-005 §5), so the prior is a **two-piece log-normal**:

- ``ln τ`` is normal with mean ``μ = ln median`` below the median with ``σ_low`` and
  above it with ``σ_high``, each half holding half the mass;
- ``σ_low = ln(median / low) / z₀.₉₅`` and ``σ_high = ln(high / median) / z₀.₉₅``.

All three numbers are then exactly the median and the 5th and 95th percentiles. When
the range is symmetric about the median on the log scale (the wide default, alcohol)
the two halves have one ``σ`` and this is the ordinary log-normal. The density of
``ln τ`` steps at the median when the halves differ, so fitting evaluates it on a grid
over ``ln τ`` rather than following gradients across the median.

Every number in a prior is ours or modern, never classical (ADR-005 §5).
"""

from __future__ import annotations

import math
from collections.abc import Mapping
from dataclasses import dataclass
from statistics import NormalDist

_STANDARD = NormalDist()

#: The 95th percentile of the standard normal, about 1.645.
Z95 = _STANDARD.inv_cdf(0.95)

#: The wide default spans a quarter of the median to four times it (ADR-005 §5).
WIDE_DEFAULT_FACTOR = 4.0


@dataclass(frozen=True)
class FadePrior:
    """A fade-time prior: median and 5th/95th percentiles of ``τ`` in hours."""

    median_hours: float
    low_hours: float
    high_hours: float

    def __post_init__(self) -> None:
        if not 0 < self.low_hours < self.median_hours < self.high_hours:
            raise ValueError(
                "A fade prior needs 0 < low_hours < median_hours < high_hours, got "
                f"{self.low_hours}, {self.median_hours}, {self.high_hours}"
            )

    @property
    def mu(self) -> float:
        """Mean of ``ln τ``, the log of the median."""
        return math.log(self.median_hours)

    @property
    def sigma_low(self) -> float:
        """Spread of ``ln τ`` below the median."""
        return math.log(self.median_hours / self.low_hours) / Z95

    @property
    def sigma_high(self) -> float:
        """Spread of ``ln τ`` above the median."""
        return math.log(self.high_hours / self.median_hours) / Z95

    @property
    def is_symmetric(self) -> bool:
        """True when the prior is an ordinary log-normal (one ``σ``)."""
        return math.isclose(self.sigma_low, self.sigma_high, rel_tol=1e-9)

    def quantile(self, p: float) -> float:
        """The ``p`` quantile of ``τ`` in hours, for ``0 < p < 1``."""
        if not 0 < p < 1:
            raise ValueError(f"p must lie strictly between 0 and 1, got {p}")
        sigma = self.sigma_low if p < 0.5 else self.sigma_high
        return math.exp(self.mu + sigma * _STANDARD.inv_cdf(p))

    def cdf(self, tau_hours: float) -> float:
        """Probability that ``τ`` is at most ``tau_hours``."""
        if tau_hours <= 0:
            return 0.0
        z = math.log(tau_hours) - self.mu
        sigma = self.sigma_low if z < 0 else self.sigma_high
        return _STANDARD.cdf(z / sigma)

    def log_density_log_tau(self, tau_hours: float) -> float:
        """Log density of ``ln τ`` at ``tau_hours``: what a fit on a ``ln τ`` grid adds."""
        if tau_hours <= 0:
            raise ValueError(f"tau_hours must be positive, got {tau_hours}")
        z = math.log(tau_hours) - self.mu
        sigma = self.sigma_low if z < 0 else self.sigma_high
        return -0.5 * (z / sigma) ** 2 - math.log(sigma) - 0.5 * math.log(2 * math.pi)


def from_record(record: Mapping[str, object]) -> FadePrior:
    """Build a prior from a ``fade_prior`` record or a ``fade_priors.json`` row."""
    return FadePrior(
        median_hours=float(record["median_hours"]),  # type: ignore[arg-type]
        low_hours=float(record["low_hours"]),  # type: ignore[arg-type]
        high_hours=float(record["high_hours"]),  # type: ignore[arg-type]
    )


def wide_default(median_hours: float) -> FadePrior:
    """The wide default around a median: a quarter of it to four times it (ADR-005 §5)."""
    return FadePrior(
        median_hours=median_hours,
        low_hours=median_hours / WIDE_DEFAULT_FACTOR,
        high_hours=median_hours * WIDE_DEFAULT_FACTOR,
    )


def wide_default_problems(record: Mapping[str, object]) -> list[str]:
    """Plain-language problems with a ``basis: wide_default`` record; empty when fine."""
    median = float(record["median_hours"])  # type: ignore[arg-type]
    expected = wide_default(median)
    problems = []
    if not math.isclose(float(record["low_hours"]), expected.low_hours, rel_tol=1e-9):  # type: ignore[arg-type]
        problems.append(f"low_hours should be median/4 = {expected.low_hours:g}")
    if not math.isclose(float(record["high_hours"]), expected.high_hours, rel_tol=1e-9):  # type: ignore[arg-type]
        problems.append(f"high_hours should be median×4 = {expected.high_hours:g}")
    return problems
