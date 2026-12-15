"""The agni method: climatology shifted by the agni reading (ADR-004 §3; ADR-011 §5).

The texts tie the state of digestion (agni) to how a meal sits and how the bowels move
(A.H. Sū. 1.8; Ca. Vi. 6.12). Which state shifts which target, and by how much, is ours:
priors to test, shipped as ``forecast_shift`` in ``data/agni.json``. The portfolio scores
them by their forecasts like any other method (ADR-006).

- Climatology's forecast is the base. When it is the prior, that is returned as is.
- When the reading is ``unknown`` or ``mixed``, climatology's forecast comes back under this
  method's name with basis ``prior``: no reading, no shift.
- Otherwise ``mu`` moves by the state's shift and is clipped to the target's range; ``sigma``
  is multiplied by the state's ``sd_scale`` when one is set. Basis ``data``.

Gaussian targets only. Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from dataclasses import replace
from datetime import datetime

from ...agni import agni_data, agni_estimate
from ...coverage import InputReport, MissingInput, UsedInput
from ...store import StoreView
from ..targets import Target
from .base import Forecast
from .baselines import CLIMATOLOGY

#: Readings that carry no direction: the forecast stays climatology's.
NO_SHIFT = ("unknown", "mixed")


def _merge(first: InputReport, second: InputReport) -> InputReport:
    """Used and missing side by side; a signal in both is listed once, from ``first``."""
    used: dict[str, UsedInput] = {}
    missing: dict[str, MissingInput] = {}
    for report in (first, second):
        for item in report.used:
            used.setdefault(item.signal, item)
        for gap in report.missing:
            missing.setdefault(gap.signal, gap)
    return InputReport(
        list(used.values()),
        list(missing.values()),
        min(first.confidence, second.confidence),
        "data" if used else "prior",
    )


class AgniMethod:
    """Climatology shifted by the agni state read from the last 7 days of logged signs."""

    name = "agni"
    version = "1"
    targets: tuple[str, ...] = ("meal_after.heavy.next_day", "bowel.next_day")
    key_signals: tuple[str, ...] = ("food", "food_after", "bowel", "body_signs")

    def forecast(self, view: StoreView, origin: datetime, target: Target) -> Forecast:
        """Forecast ``target`` for the window that follows ``origin``, from ``view`` alone."""
        if target.id not in self.targets:
            raise ValueError(f"{self.name} does not forecast {target.id!r}")
        base = CLIMATOLOGY.forecast(view, origin, target)
        if base.input_report.basis == "prior":
            return replace(base, method=self.name, method_version=self.version)
        reading = agni_estimate(view, origin)
        if reading.label in NO_SHIFT:
            report = replace(_merge(base.input_report, reading.input_report), basis="prior")
            return replace(base, method=self.name, method_version=self.version, input_report=report)
        shift = agni_data()["forecast_shift"]
        mu = base.distribution["mu"] + shift[target.id][reading.label]
        sigma = base.distribution["sigma"] * shift.get("sd_scale", {}).get(target.id, {}).get(
            reading.label, 1.0
        )
        distribution = {
            "type": "gaussian",
            "mu": min(max(mu, target.lo), target.hi),
            "sigma": sigma,
        }
        return replace(
            base,
            method=self.name,
            method_version=self.version,
            distribution=distribution,
            input_report=replace(_merge(base.input_report, reading.input_report), basis="data"),
        )


AGNI = AgniMethod()
