"""The kshaya method: climatology shifted down for a doṣa read as low (ADR-013 §6).

A doṣa running low (kṣaya) shows fewer of its own signs (Ca. Sū. 18.49–52, also 17.62). The
size of the shift is ours: a prior to test, ``forecast_shift.low`` in ``data/kshaya.json``.
The portfolio scores the method by its forecasts like any other (ADR-006).

- Climatology's forecast is the base. When it is the prior, that is returned as is.
- With the target's doṣa read ``low``, ``mu`` moves by the shift, clipped to the target's
  range; ``sigma`` is kept. Basis ``data``.
- Otherwise climatology's forecast comes back under this method's name with basis ``prior``.

Gaussian targets only. Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
from dataclasses import replace
from datetime import datetime
from functools import cache
from importlib import resources

from ...kshaya import kshaya_reading
from ...store import StoreView
from ..targets import Target
from .agni import _merge
from .base import Forecast
from .baselines import CLIMATOLOGY
from .gunas import _prior, _shifted


@cache
def low_shift() -> float:
    """``forecast_shift.low`` from ``data/kshaya.json`` (our mapping, not classical)."""
    text = resources.files("guna_engine.data").joinpath("kshaya.json").read_text("utf-8")
    return float(json.loads(text)["forecast_shift"]["low"])


class KshayaMethod:
    """Climatology shifted down for the sign target of a doṣa the kṣaya reading reads low."""

    name = "kshaya"
    version = "1"
    targets: tuple[str, ...] = (
        "signs.vata.next_day",
        "signs.pitta.next_day",
        "signs.kapha.next_day",
    )
    key_signals: tuple[str, ...] = ("body_signs", "low_signs", "mind", "food")

    def forecast(self, view: StoreView, origin: datetime, target: Target) -> Forecast:
        """Forecast ``target`` for the window that follows ``origin``, from ``view`` alone."""
        if target.id not in self.targets:
            raise ValueError(f"{self.name} does not forecast {target.id!r}")
        base = CLIMATOLOGY.forecast(view, origin, target)
        if base.input_report.basis == "prior":
            return replace(base, method=self.name, method_version=self.version)
        reading = kshaya_reading(view, origin)
        report = _merge(base.input_report, reading.input_report)
        if target.dosha not in reading.low:
            return _prior(base, self.name, report)
        return _shifted(base, target, low_shift(), self.name, report)


KSHAYA = KshayaMethod()
