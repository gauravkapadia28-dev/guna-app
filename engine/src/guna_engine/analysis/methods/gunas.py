"""The gunas and high_pitta methods: climatology shifted by the readings (ADR-012 §7).

Rajas and tamas are the mind's doṣas (Ca. Sū. 1.57; A.H. Sū. 1.21); body doṣas show through
the mind as channels (ADR-012 §3-4). Which reading shifts which target, and by how much, is
ours: priors to test, shipped as ``forecast_shift`` in ``data/mahagunas.json``. The
portfolio scores both methods by their forecasts like any other (ADR-006), so the competing
readings, the guṇa channels and the fixed rule "high = pitta", are judged side by side.

- Climatology's forecast is the base. When it is the prior, that is returned as is.
- ``gunas``: an ``unknown`` guṇa reading gives climatology's forecast under this method's
  name with basis ``prior``. Otherwise energy moves by the label's shift (rajas +0.3,
  tamas -0.3, others 0); mood by 0, kept so the ledger scores it; vāta and pitta signs by
  ``channel_slope`` × (channel score − ``channel_centre``) when the channel is known, else 0.
- ``high_pitta``: when ``state_now``'s band is ``high`` or ``rising``, the sign targets move by
  their shift; any other band gives climatology's forecast with basis ``prior``.
- ``mu`` is clipped to the target's range; ``sigma`` is kept. Basis ``data``.

Gaussian targets only. Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
from dataclasses import replace
from datetime import datetime
from functools import cache
from importlib import resources
from typing import Any

from ...coverage import InputReport
from ...gunas import guna_reading
from ...state_now import state_now
from ...store import StoreView
from ..targets import Target
from .agni import _merge
from .base import Forecast
from .baselines import CLIMATOLOGY

ENERGY = "energy.next_day"
MOOD = "mood.next_day"
VATA = "signs.vata.next_day"
PITTA = "signs.pitta.next_day"
#: Bands that read as high for the fixed rule (ADR-012 §5).
HIGH_BANDS = ("high", "rising")


@cache
def forecast_shift() -> dict[str, Any]:
    """The ``forecast_shift`` block of ``data/mahagunas.json`` (our mapping, not classical)."""
    text = resources.files("guna_engine.data").joinpath("mahagunas.json").read_text("utf-8")
    return json.loads(text)["forecast_shift"]


def _shifted(
    base: Forecast, target: Target, shift: float, name: str, report: InputReport
) -> Forecast:
    mu = min(max(base.distribution["mu"] + shift, target.lo), target.hi)
    return replace(
        base,
        method=name,
        method_version="1",
        distribution={**base.distribution, "mu": mu},
        input_report=replace(report, basis="data"),
    )


def _prior(base: Forecast, name: str, report: InputReport) -> Forecast:
    return replace(
        base, method=name, method_version="1", input_report=replace(report, basis="prior")
    )


def guna_shift(target_id: str, label: str, channels: dict[str, float | None]) -> float:
    """The ``gunas`` shift of ``mu`` for ``target_id`` under a known reading (ours)."""
    table = forecast_shift()["gunas"]
    if target_id in (VATA, PITTA):
        score = channels.get("vata" if target_id == VATA else "pitta")
        if score is None:
            return 0.0
        return table["channel_slope"] * (score - table["channel_centre"])
    return float(table.get(target_id, {}).get(label, 0.0))


class GunasMethod:
    """Climatology shifted by the guṇa reading of the 24 hours before the origin."""

    name = "gunas"
    version = "1"
    targets: tuple[str, ...] = (MOOD, ENERGY, VATA, PITTA)
    key_signals: tuple[str, ...] = ("mind", "low_signs", "body_signs", "bowel", "sleep")

    def forecast(self, view: StoreView, origin: datetime, target: Target) -> Forecast:
        """Forecast ``target`` for the window that follows ``origin``, from ``view`` alone."""
        if target.id not in self.targets:
            raise ValueError(f"{self.name} does not forecast {target.id!r}")
        base = CLIMATOLOGY.forecast(view, origin, target)
        if base.input_report.basis == "prior":
            return replace(base, method=self.name, method_version=self.version)
        reading = guna_reading(view, origin)
        report = _merge(base.input_report, reading.input_report)
        if reading.label == "unknown":
            return _prior(base, self.name, report)
        shift = guna_shift(target.id, reading.label, reading.channels)
        return _shifted(base, target, shift, self.name, report)


class HighPittaMethod:
    """Climatology shifted toward pitta signs whenever the phase band reads high or rising."""

    name = "high_pitta"
    version = "1"
    targets: tuple[str, ...] = (VATA, PITTA)
    key_signals: tuple[str, ...] = ("phase_rating", "body_signs")

    def forecast(self, view: StoreView, origin: datetime, target: Target) -> Forecast:
        """Forecast ``target`` for the window that follows ``origin``, from ``view`` alone."""
        if target.id not in self.targets:
            raise ValueError(f"{self.name} does not forecast {target.id!r}")
        base = CLIMATOLOGY.forecast(view, origin, target)
        if base.input_report.basis == "prior":
            return replace(base, method=self.name, method_version=self.version)
        reading = state_now(view, origin)
        report = _merge(base.input_report, reading.input_report)
        if reading.band not in HIGH_BANDS:
            return _prior(base, self.name, report)
        shift = float(forecast_shift()["high_pitta"][target.id])
        return _shifted(base, target, shift, self.name, report)


GUNAS = GunasMethod()
HIGH_PITTA = HighPittaMethod()
