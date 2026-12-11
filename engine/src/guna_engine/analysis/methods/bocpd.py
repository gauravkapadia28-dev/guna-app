"""Change-point detection as a forecasting method, ``bocpd`` (ADR-004 §3, stage 3).

The run-length mixture of Student-t predictives of Adams & MacKay (2007),
https://arxiv.org/abs/0710.3742, moment-matched to one gaussian
(``analysis.changepoint``). Days with no value between the first known day and the
target's are change-point steps only (ADR-003). With fewer than ``MIN_DAYS`` known days
it gives the target's prior. Gaussian targets only.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import math
from dataclasses import replace
from datetime import datetime, timedelta

from ...store import StoreView
from ..changepoint import next_moments, range_prior
from ..targets import TARGETS, Target, history, local_zone, window_for
from .base import Forecast
from .baselines import MIN_DAYS, SIGMA_FLOOR, prior

_GAUSSIAN = tuple(t for t in TARGETS if t.dist == "gaussian")


class ChangePoint:
    """The mean and spread expected if a change may have happened on any day."""

    name = "bocpd"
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
            known = {day: float(value) for day, value in past.days}
            first = past.days[0][0]
            length = (start.astimezone(zone).date() - first).days
            values = [known.get(first + timedelta(days=i)) for i in range(length)]
            mean, variance = next_moments(values, range_prior(target.lo, target.hi))
            distribution = {
                "type": "gaussian",
                "mu": min(max(mean, target.lo), target.hi),
                "sigma": max(math.sqrt(variance), SIGMA_FLOOR * target.span),
            }
        return Forecast(
            self.name, self.version, target.id, start, end, origin, distribution, report
        )


BOCPD = ChangePoint()
