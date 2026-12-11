"""The local-level Kalman filter, method ``kalman_level`` (ADR-004 §3, stage 3).

A smoothed rating level and its uncertainty (Durbin & Koopman, *Time Series Analysis by
State Space Methods*, ch. 2), on the daily values of ``targets.history``::

    y_t = x_t + e_t,        e_t ~ N(0, s2_e)
    x_t = x_{t-1} + w_t,    w_t ~ N(0, s2_w)

- A day with no value is a predict-only step: the level's variance grows by ``s2_w`` and
  nothing is updated. A gap is unknown, never zero (ADR-003).
- The level starts at the first value with the series' sample variance; filtering starts
  at the next known day, so the first value is not counted twice.
- ``q = s2_w / s2_e`` is picked from ``Q_GRID`` by likelihood, with ``s2_e`` at its
  closed-form maximum-likelihood value from a run with ``s2_e = 1``. The level and its
  variance then come from a run with the fitted variances.
- With fewer than ``MIN_DAYS`` known days it gives the target's prior.

Gaussian targets only. Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import math
import statistics
from collections.abc import Sequence
from dataclasses import dataclass, replace
from datetime import date, datetime

from ...store import StoreView
from ..targets import TARGETS, Target, history, local_zone, window_for
from .base import Forecast
from .baselines import MIN_DAYS, SIGMA_FLOOR, prior

#: Candidate signal-to-noise ratios, smallest first: a tie keeps the smaller.
Q_GRID = (0.01, 0.03, 0.1, 0.3, 1.0, 3.0)
#: Keeps ``s2_e`` positive on a constant series, as a share of the field's range.
_NOISE_FLOOR = 1e-6

_GAUSSIAN = tuple(t for t in TARGETS if t.dist == "gaussian")


@dataclass(frozen=True)
class LevelFit:
    """The fitted ratio and variances, and the filtered level at the last known day."""

    q: float
    s2_e: float
    s2_w: float
    level: float
    variance: float


def _filter(
    days: Sequence[tuple[date, float]], p0: float, s2_e: float, s2_w: float
) -> tuple[float, float, list[tuple[float, float]]]:
    """Level, its variance, and each ``(innovation, innovation variance)`` after day one."""
    last, level = days[0]
    variance = p0
    innovations: list[tuple[float, float]] = []
    for day, value in days[1:]:
        variance += (day - last).days * s2_w
        v, f = value - level, variance + s2_e
        gain = variance / f
        level += gain * v
        variance *= 1.0 - gain
        innovations.append((v, f))
        last = day
    return level, variance, innovations


def fit_level(days: Sequence[tuple[date, float]], span: float) -> LevelFit:
    """Fit the local level to known ``(day, value)`` pairs, oldest first, at least one.

    ``span`` is the width of the field's range: it sets the start variance when there is
    only one value.
    """
    if not days:
        raise ValueError("at least one known day is needed")
    values = [value for _, value in days]
    p0 = statistics.variance(values) if len(values) > 1 else (span / 4) ** 2
    best: tuple[float, float, float] | None = None  # log-likelihood, q, s2_e
    for q in Q_GRID:
        innovations = _filter(days, p0, 1.0, q)[2]
        n = len(innovations)
        scaled = sum(v * v / f for v, f in innovations)
        s2_e = max(scaled / n if n else 0.0, (_NOISE_FLOOR * span) ** 2)
        loglik = -0.5 * (
            n * math.log(s2_e) + sum(math.log(f) for _, f in innovations) + scaled / s2_e
        )
        if best is None or loglik > best[0]:
            best = (loglik, q, s2_e)
    assert best is not None
    _, q, s2_e = best
    level, variance, _ = _filter(days, p0, s2_e, q * s2_e)
    return LevelFit(q, s2_e, q * s2_e, level, variance)


class LocalLevel:
    """The filtered level carried forward to the target's window."""

    name = "kalman_level"
    version = "1"
    targets: tuple[str, ...] = tuple(t.id for t in _GAUSSIAN)
    key_signals: tuple[str, ...] = tuple(sorted({t.kind for t in _GAUSSIAN}))

    def forecast(self, view: StoreView, origin: datetime, target: Target) -> Forecast:
        """Forecast ``target`` for the window that follows ``origin``, from ``view`` alone."""
        if target.dist != "gaussian":
            raise ValueError(f"{self.name} forecasts gaussian targets only, not {target.id!r}")
        past = history(view, target, origin)
        report = past.input_report
        zone = local_zone(view, origin, target.kind)
        start, end = window_for(target, origin, zone)
        if len(past.days) < MIN_DAYS:
            distribution = prior(target)
            report = replace(report, basis="prior")
        else:
            fit = fit_level([(day, float(value)) for day, value in past.days], target.span)
            ahead = max((start.astimezone(zone).date() - past.days[-1][0]).days, 1)
            sigma = math.sqrt(fit.variance + ahead * fit.s2_w + fit.s2_e)
            distribution = {
                "type": "gaussian",
                "mu": min(max(fit.level, target.lo), target.hi),
                "sigma": max(sigma, SIGMA_FLOOR * target.span),
            }
        return Forecast(
            self.name, self.version, target.id, start, end, origin, distribution, report
        )


KALMAN = LocalLevel()
