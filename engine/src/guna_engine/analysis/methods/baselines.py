"""The two baselines that never retire: climatology and persistence (ADR-004 §3, "Baselines").

A method earns weight only by beating them. Both read the target's known daily values
over the 28 days before the origin (``targets.history``).

- With fewer than 3 known days, both give the prior: the midpoint of the field's range
  with sigma = range / 4, or uniform probabilities, with ``basis: "prior"``.
- ``sigma`` is never below 1% of the field's range.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import statistics
from collections import Counter
from collections.abc import Sequence
from dataclasses import replace
from datetime import date, datetime
from typing import Any

from ...store import StoreView
from ..targets import TARGETS, History, Target, history, local_zone, window_for
from .base import Forecast

#: Fewer known days than this and a baseline gives the prior.
MIN_DAYS = 3
#: Share of probability persistence puts on the last label.
PERSISTENCE_P = 0.6
SIGMA_FLOOR = 0.01


def prior(tgt: Target) -> dict[str, Any]:
    """The prior distribution for a target, used before there is enough data."""
    if tgt.dist == "categorical":
        share = 1.0 / len(tgt.labels)
        return {"type": "categorical", "probs": dict.fromkeys(tgt.labels, share)}
    return {"type": "gaussian", "mu": tgt.lo + tgt.span / 2, "sigma": tgt.span / 4}


def _sigma(tgt: Target, values: Sequence[float]) -> float:
    spread = statistics.stdev(values) if len(values) > 1 else 0.0
    return max(spread, SIGMA_FLOOR * tgt.span)


def _numbers(days: Sequence[tuple[date, float | str]]) -> list[float]:
    return [float(v) for _, v in days]


def _labels(days: Sequence[tuple[date, float | str]]) -> list[str]:
    return [str(v) for _, v in days]


class _Baseline:
    name = ""
    version = "1"
    targets: tuple[str, ...] = tuple(t.id for t in TARGETS)
    key_signals: tuple[str, ...] = tuple(sorted({t.kind for t in TARGETS}))

    def _distribution(self, tgt: Target, past: History) -> dict[str, Any]:
        raise NotImplementedError

    def forecast(self, view: StoreView, origin: datetime, target: Target) -> Forecast:
        """Forecast ``target`` for the window that follows ``origin``, from ``view`` alone."""
        past = history(view, target, origin)
        report = past.input_report
        if len(past.days) < MIN_DAYS:
            distribution = prior(target)
            report = replace(report, basis="prior")
        else:
            distribution = self._distribution(target, past)
        start, end = window_for(target, origin, local_zone(view, origin, target.kind))
        return Forecast(
            self.name, self.version, target.id, start, end, origin, distribution, report
        )


class Climatology(_Baseline):
    """His own trailing 28-day mean and SD; label frequencies with add-one smoothing."""

    name = "climatology"

    def _distribution(self, tgt: Target, past: History) -> dict[str, Any]:
        if tgt.dist == "categorical":
            counts = Counter(_labels(past.days))
            total = len(past.days) + len(tgt.labels)
            return {
                "type": "categorical",
                "probs": {label: (counts[label] + 1) / total for label in tgt.labels},
            }
        values = _numbers(past.days)
        return {"type": "gaussian", "mu": statistics.fmean(values), "sigma": _sigma(tgt, values)}


class Persistence(_Baseline):
    """The last known daily value, with the trailing SD; 0.6 on the last label."""

    name = "persistence"

    def _distribution(self, tgt: Target, past: History) -> dict[str, Any]:
        if tgt.dist == "categorical":
            last = _labels(past.days)[-1]
            rest = (1.0 - PERSISTENCE_P) / (len(tgt.labels) - 1)
            probs = {label: PERSISTENCE_P if label == last else rest for label in tgt.labels}
            return {"type": "categorical", "probs": probs}
        values = _numbers(past.days)
        return {"type": "gaussian", "mu": values[-1], "sigma": _sigma(tgt, values)}


CLIMATOLOGY = Climatology()
PERSISTENCE = Persistence()
