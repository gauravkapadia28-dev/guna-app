"""Forecasting the felt level at an effect check (ADR-010 §2, #336).

An effect check rates how strongly he feels an exposure, 0-3, on a mind and a body scale.
Each check with a known elapsed time is one observation of ``effect.<scale>.at_check``. A
method's forecast is made at the exposure's start from what had been logged by then, for the
moment of the check, so it is judged like every other method (proper scores, shadow, rotation).

- ``effect_baseline``: the mean of his earlier checks of the same item and scale in the same
  elapsed band (0-60, 60-180, 180-480, over 480 minutes) with their SD (floor 0.5); fewer than
  2 earlier checks gives mean 1.5, SD 1.0 and ``basis: "prior"``.
- ``felt_fade`` (ours, not classical): ``level(t) = a * t / 30`` for ``t < 30`` minutes, else
  ``a * exp(-(t - 30) / tau)``, SD 0.75, with ``a`` and ``tau_felt`` read from the newest
  ``parameter_fits`` rows of the item and scale (their prior medians when unfitted).

A check with an unknown elapsed time (a coarse time) makes no forecast and is reported as
``coarse_time`` (ADR-003). Neither method says anything about acting on a substance or a
medicine (hard rule 5).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import math
import statistics
from datetime import datetime, timedelta

from ...coverage import InputReport, MissingInput, UsedInput
from ...effect_checks import SCALES, CheckRow, check_rows
from ...fade_prior import FadePrior, from_record, wide_default
from ...items import CLASS_DEFAULT_HOURS
from ...quality_ledger import catalogue_items, main_fade_class, modern_fade_priors
from ...store import StoreView
from ..targets import EFFECT_TARGETS, Target
from .base import Forecast

#: Elapsed bands in minutes, ``[low, high)``; the last has no end.
BANDS = ((0.0, 60.0), (60.0, 180.0), (180.0, 480.0), (480.0, math.inf))
#: The prior forecast when fewer than ``MIN_EARLIER`` earlier checks are in the band.
PRIOR_MEAN, PRIOR_SD = 1.5, 1.0
MIN_EARLIER = 2
SD_FLOOR = 0.5
#: Noise SD of the felt-fade model, and the minute at which the level peaks.
FADE_SD = 0.75
PEAK_MINUTES = 30.0
#: Prior of ``a`` (the peak level): Normal(1.5, 0.75) truncated to the scale 0-3.
A_PRIOR_MEAN, A_PRIOR_SD = 1.5, 0.75
A_LOW, A_HIGH = 0.0, 3.0
#: ``parameter_fits`` names of the two felt-fade parameters; the scope is ``<item>.<scale>``.
A_NAME, TAU_NAME = "a", "tau_felt"
#: One microsecond: the window of an at-check forecast is the instant of the check.
INSTANT = timedelta(microseconds=1)


def band_of(minutes: float) -> int:
    """The index in ``BANDS`` of an elapsed time in minutes."""
    return next(i for i, (low, high) in enumerate(BANDS) if low <= minutes < high)


def scope_of(item: str, scale: str) -> str:
    """The ``parameter_fits`` scope of an item's parameter on a scale."""
    return f"{item}.{scale}"


def tau_prior(item: str) -> FadePrior:
    """The prior of ``tau_felt`` in hours (ADR-010 §2, ADR-005 §5; ours).

    A catalogue item's fade prior for its main fade class; else the agreed modern prior of an
    input of that name (caffeine, alcohol, ...); else the ``effect`` class default (a measure,
    an exercise, a medicine, any item without a prior).
    """
    found = catalogue_items().get(item)
    if found is not None:
        record = found.fade.get(main_fade_class(found))
        if record:
            return from_record(record)
    modern = modern_fade_priors().get(item)
    if modern is not None:
        return from_record(modern)
    return wide_default(CLASS_DEFAULT_HOURS["effect"])


def felt_level(a: float, tau_hours: float, minutes: float) -> float:
    """The felt level ``minutes`` after the exposure: rises to ``a`` at 30, then fades."""
    if minutes < PEAK_MINUTES:
        return a * minutes / PEAK_MINUTES
    return a * math.exp(-(minutes - PEAK_MINUTES) / (tau_hours * 60.0))


def _window(row: CheckRow) -> tuple[datetime, datetime]:
    start = row.check.occurred_start
    return start, start + INSTANT


class EffectMethod:
    """What both methods share: the targets, and why ``forecast`` is not the entry point."""

    name = ""
    version = "1"
    targets: tuple[str, ...] = tuple(t.id for t in EFFECT_TARGETS)
    key_signals: tuple[str, ...] = ("effect_check",)

    def forecast(self, view: StoreView, origin: datetime, target: Target) -> Forecast:
        """Not used: a forecast is about one check, so call ``forecast_check``."""
        raise ValueError(f"{self.name} forecasts one effect check at a time: use forecast_check")

    def forecast_check(
        self, view: StoreView, origin: datetime, row: CheckRow, target: Target
    ) -> Forecast:
        """Forecast the felt level at ``row``'s check, made at ``origin`` from ``view`` alone."""
        raise NotImplementedError


class EffectBaseline(EffectMethod):
    """His earlier checks of the same item and scale in the same elapsed band."""

    name = "effect_baseline"

    def forecast_check(
        self, view: StoreView, origin: datetime, row: CheckRow, target: Target
    ) -> Forecast:
        """Mean and SD of the earlier checks in the band; the prior with fewer than two."""
        if row.elapsed is None:
            raise ValueError("an effect check with an unknown elapsed time has no forecast")
        band = band_of(row.elapsed)
        found: list[tuple[CheckRow, float]] = []
        coarse = 0
        for other in check_rows(view, None, origin):
            value = other.reading(target.field)
            if (
                other.item != row.item
                or other.check.entry_id == row.check.entry_id
                or value is None
            ):
                continue
            if other.elapsed is None:
                coarse += 1
            elif band_of(other.elapsed) == band:
                found.append((other, value))
        values = [v for _, v in found]
        if len(values) < MIN_EARLIER:
            distribution = {"type": "gaussian", "mu": PRIOR_MEAN, "sigma": PRIOR_SD}
            basis = "prior"
        else:
            sigma = max(statistics.stdev(values), SD_FLOOR)
            distribution = {"type": "gaussian", "mu": statistics.fmean(values), "sigma": sigma}
            basis = "data"
        sources = sorted({r.check.source for r, _ in found})
        report = InputReport(
            [UsedInput("effect_check", sources, 1.0)] if found else [],
            [MissingInput("effect_check", "coarse_time", 0.0)] if coarse else [],
            min(len(values) / 10, 1.0),
            basis,
        )
        start, end = _window(row)
        return Forecast(
            self.name, self.version, target.id, start, end, origin, distribution, report
        )


class FeltFade(EffectMethod):
    """The felt-fade model with the fitted ``a`` and ``tau_felt`` (ours, not classical)."""

    name = "felt_fade"

    def forecast_check(
        self, view: StoreView, origin: datetime, row: CheckRow, target: Target
    ) -> Forecast:
        """``level(t)`` at the check's elapsed time, SD 0.75; prior medians when unfitted."""
        if row.elapsed is None:
            raise ValueError("an effect check with an unknown elapsed time has no forecast")
        scope = scope_of(row.item, target.field)
        a_fit = next(iter(view.parameter_fits(A_NAME, scope)), None)
        tau_fit = next(iter(view.parameter_fits(TAU_NAME, scope)), None)
        a = a_fit.value if a_fit else A_PRIOR_MEAN
        tau = tau_fit.value if tau_fit else tau_prior(row.item).median_hours
        learned = any(f is not None and f.basis == "learned" for f in (a_fit, tau_fit))
        mu = felt_level(a, tau, row.elapsed)
        n = max((f.n for f in (a_fit, tau_fit) if f is not None), default=0)
        report = InputReport(
            [UsedInput("effect_check", [], 1.0)] if learned else [],
            [],
            min(n / 10, 1.0) if learned else 0.0,
            "data" if learned else "prior",
        )
        start, end = _window(row)
        return Forecast(
            self.name,
            self.version,
            target.id,
            start,
            end,
            origin,
            {"type": "gaussian", "mu": mu, "sigma": FADE_SD},
            report,
        )


EFFECT_BASELINE = EffectBaseline()
FELT_FADE = FeltFade()
EFFECT_METHODS: tuple[EffectMethod, ...] = (EFFECT_BASELINE, FELT_FADE)

__all__ = [
    "A_NAME",
    "BANDS",
    "EFFECT_BASELINE",
    "EFFECT_METHODS",
    "FELT_FADE",
    "SCALES",
    "TAU_NAME",
    "EffectBaseline",
    "EffectMethod",
    "FeltFade",
    "band_of",
    "felt_level",
    "scope_of",
    "tau_prior",
]
