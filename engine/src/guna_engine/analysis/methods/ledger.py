"""The quality ledger as forecasting methods (ADR-006 §2).

Each method turns the doṣa loads of ``quality_reading`` into a forecast of one sign target by
a small measurement model, fitted at every origin on the trailing 90 days of
``(origin, load, observed)``:

    observed = a + b · load + c · phase

``load`` is the load of the target's doṣa at the origin: vata, pitta or kapha for
``signs.<dosha>.next_day``, and kapha for ``meal_after.heavy.next_day``. That mapping is ours,
not classical (heaviness after a meal is read as kapha). ``phase`` is the latest ``phase_rating``
before the origin. Ridge priors (``analysis.ridge``): ``a ~ N(mean of observed, span)`` and
``b, c ~ N(0, span)``, with ``span`` the target's range. ``b`` is held at ``>= 0``: a fit with
``b < 0`` is replaced by ``b = 0`` and ``a`` and ``c`` are fitted again, so a load never
forecasts the opposite of what the text says. These are classical priors under test
(CLAUDE.md hard rule 6): the portfolio tests which property predicts best.

The forecast is Gaussian: ``mu`` from the model, ``sigma`` the residual SD, never below 1% of
the target's range (as the baselines floor it).

Unknown stays unknown (ADR-003):

- a load counts only if the ledger rested on some input (no entries, no load, never zero);
- with no ``phase_rating`` before the origin the ``c`` term is dropped and ``phase_rating`` is
  listed as missing;
- with fewer than ``MIN_PAIRS`` known pairs, or an unknown load now, the forecast is the prior
  (``basis: "prior"``), as for the baselines.

The variants differ only in the action channel's weights: ``ledger_quality`` has ``beta = 0``
(the ten axes alone), ``ledger_rasa``, ``ledger_vipaka`` and ``ledger_virya`` keep one property,
and ``ledger_texts`` keeps ADR-005 §3's starting weights. ``ledger_fitted`` uses the parameters
fitted from his data (``analysis.fits``, ADR-006 §3). All start in shadow (ADR-004 §3).

Standard library only here; ``analysis.ridge`` imports numpy inside its function (ADR-001 §3).
"""

from __future__ import annotations

import math
import statistics
from collections.abc import Mapping, Sequence
from dataclasses import dataclass, replace
from datetime import datetime, timedelta
from typing import Any

from ...coverage import InputReport, MissingInput, UsedInput
from ...quality_ledger import ACTION_WEIGHT_KEYS, INPUT_KINDS, QualityReading, quality_reading
from ...store import StoreView
from ..ridge import ridge_posterior
from ..targets import Target, history, local_zone, origin_day, window_for
from .base import Forecast
from .baselines import SIGMA_FLOOR, prior

#: Days of past origins the measurement model is fitted on.
TRAIL_DAYS = 90
#: Fewer known pairs than this and the forecast is the prior.
MIN_PAIRS = 10
#: Target -> the doṣa whose load predicts it (the meal mapping is ours).
TARGET_DOSHA: Mapping[str, str] = {
    "signs.vata.next_day": "vata",
    "signs.pitta.next_day": "pitta",
    "signs.kapha.next_day": "kapha",
    "meal_after.heavy.next_day": "kapha",
}
PHASE_KIND = "phase_rating"


@dataclass(frozen=True)
class LedgerSettings:
    """The ledger parameters one forecast call uses (``None``: the texts' starting values)."""

    beta: float
    action_weights: Mapping[str, float] | None
    fades: Mapping[str, float] | None


@dataclass(frozen=True)
class _Pair:
    load: float
    observed: float
    phase: float | None


def _phase_value(payload: Mapping[str, Any]) -> float | None:
    value = payload.get("phase")
    if value is None or isinstance(value, bool):
        return None
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def _known(reading: QualityReading) -> bool:
    """Whether the ledger rested on any input: with none, the load is unknown, not zero."""
    return (
        reading.input_report.basis == "data"
        or bool(reading.contributions)
        or bool(reading.action_contributions)
    )


def _fit(
    pairs: Sequence[_Pair], use_phase: bool, tgt: Target, mean: float, with_load: bool
) -> tuple[list[float], list[str]]:
    """Posterior means of the model's coefficients, and their names (``a``, ``b``, ``c``)."""
    names = ["a"] + (["b"] if with_load else []) + (["c"] if use_phase else [])
    rows: list[list[float | None]] = []
    for p in pairs:
        row: list[float | None] = [1.0]
        if with_load:
            row.append(p.load)
        if use_phase:
            row.append(p.phase)
        rows.append(row)
    y = [p.observed for p in pairs]
    spread = statistics.stdev(y) if len(y) > 1 else 0.0
    noise = max(spread, SIGMA_FLOOR * tgt.span)
    means = [mean] + [0.0] * (len(names) - 1)
    sds = [tgt.span] * len(names)
    return ridge_posterior(rows, y, means, sds, noise)["mean"], names


def _model(
    pairs: Sequence[_Pair], use_phase: bool, tgt: Target
) -> tuple[dict[str, float], float, int]:
    """Coefficients ``{a, b, c}`` (``c`` only with phase), the residual SD and the pair count."""
    if use_phase:
        pairs = [p for p in pairs if p.phase is not None]
    mean = statistics.fmean(p.observed for p in pairs)
    coefs, names = _fit(pairs, use_phase, tgt, mean, with_load=True)
    fitted = dict(zip(names, coefs, strict=True))
    if fitted["b"] < 0:
        # b is held at 0 (the text says more load means more of the sign): refit the rest.
        coefs, names = _fit(pairs, use_phase, tgt, mean, with_load=False)
        fitted = {"b": 0.0, **dict(zip(names, coefs, strict=True))}
    residuals = [
        p.observed - (fitted["a"] + fitted["b"] * p.load + fitted.get("c", 0.0) * (p.phase or 0.0))
        for p in pairs
    ]
    freedom = max(len(pairs) - len(fitted), 1)
    sigma = math.sqrt(sum(r * r for r in residuals) / freedom)
    return fitted, max(sigma, SIGMA_FLOOR * tgt.span), len(pairs)


def _merge(*reports: InputReport, extra_missing: Sequence[MissingInput] = ()) -> InputReport:
    """The ledger's input report with the measurement model's: used and missing side by side."""
    used: dict[str, UsedInput] = {}
    missing: dict[str, MissingInput] = {}
    for report in reports:
        for item in report.used:
            used.setdefault(item.signal, item)
        for gap in report.missing:
            missing.setdefault(gap.signal, gap)
    for gap in extra_missing:
        missing.setdefault(gap.signal, gap)
    confidence = min(report.confidence for report in reports)
    return InputReport(
        list(used.values()), list(missing.values()), confidence, "data" if used else "prior"
    )


class LedgerMethod:
    """One variant of the ledger: the same measurement model over different loads."""

    targets: tuple[str, ...] = tuple(TARGET_DOSHA)
    key_signals: tuple[str, ...] = (*INPUT_KINDS, "body_signs", "food_after", PHASE_KIND)

    def __init__(
        self,
        name: str,
        action_weights: Mapping[str, float] | None,
        beta: float = 1.0,
        version: str = "1",
    ) -> None:
        self.name = name
        self.version = version
        self.action_weights = dict(action_weights) if action_weights else None
        self.beta = beta

    def _settings(self, view: StoreView) -> LedgerSettings:
        """The ledger's parameters for a forecast made from ``view``."""
        return LedgerSettings(self.beta, self.action_weights, None)

    def _reading(
        self,
        view: StoreView,
        at: datetime,
        cache: dict[datetime, QualityReading],
        settings: LedgerSettings,
    ) -> QualityReading:
        """The ledger at ``at``, computed once per forecast call."""
        if at not in cache:
            cache[at] = quality_reading(
                view,
                at,
                beta=settings.beta,
                action_weights=settings.action_weights,
                fades=settings.fades,
            )
        return cache[at]

    def _phase_at(self, phases: Sequence[tuple[datetime, float]], at: datetime) -> float | None:
        """The latest phase rating that began before ``at``."""
        known = [value for start, value in phases if start < at]
        return known[-1] if known else None

    def forecast(self, view: StoreView, origin: datetime, target: Target) -> Forecast:
        """Forecast ``target`` from the ledger's load for its doṣa, fitted on 90 days."""
        dosha = TARGET_DOSHA[target.id]
        zone = local_zone(view, origin, target.kind)
        start, end = window_for(target, origin, zone)
        past = history(view, target, origin, days=TRAIL_DAYS)
        cache: dict[datetime, QualityReading] = {}
        settings = self._settings(view)
        now = self._reading(view, origin, cache, settings)

        phase_entries = view.current(PHASE_KIND, None, origin)
        phases = [
            (e.occurred_start, v)
            for e in phase_entries
            if (v := _phase_value(e.payload)) is not None
        ]
        phases.sort(key=lambda p: p[0])
        phase_now = self._phase_at(phases, origin)

        today = origin_day(origin, zone)
        lead = 1 if target.window == "next_day" else 0
        pairs: list[_Pair] = []
        for day, value in past.days:
            at = origin - timedelta(days=(today - day).days + lead)
            reading = self._reading(view, at, cache, settings)
            if _known(reading):
                pairs.append(_Pair(reading.loads[dosha], float(value), self._phase_at(phases, at)))

        use_phase = phase_now is not None
        extra: list[MissingInput] = []
        if not use_phase:
            extra.append(MissingInput(PHASE_KIND, "no_data", 0.0))
        usable = [p for p in pairs if p.phase is not None] if use_phase else pairs
        reports = [now.input_report, past.input_report]
        if use_phase:
            sources = sorted({e.source for e in phase_entries})
            reports.append(InputReport([UsedInput(PHASE_KIND, sources, 1.0)], [], 1.0, "data"))

        if len(usable) < MIN_PAIRS or not _known(now):
            report = replace(_merge(*reports, extra_missing=extra), basis="prior")
            distribution = prior(target)
        else:
            fitted, sigma, _ = _model(usable, use_phase, target)
            mu = fitted["a"] + fitted["b"] * now.loads[dosha]
            if use_phase:
                mu += fitted["c"] * float(phase_now)
            distribution = {"type": "gaussian", "mu": mu, "sigma": sigma}
            report = _merge(*reports, extra_missing=extra)
        return Forecast(
            self.name, self.version, target.id, start, end, origin, distribution, report
        )


class FittedLedgerMethod(LedgerMethod):
    """The ledger with the parameters fitted from his data (ADR-006 §3).

    It reads the learned rows of ``parameter_fits`` that existed at the origin (the view is
    frozen there), so a forecast never uses a fit made later. A parameter that is only at its
    prior stays at the texts' starting value, and with no learned parameter at all this
    forecasts like ``ledger_texts``. It starts in shadow like any method (ADR-004 §3).
    """

    def _settings(self, view: StoreView) -> LedgerSettings:
        from ..fits import learned_settings

        return learned_settings(view)


def _only(keep: str) -> dict[str, float]:
    return {key: 0.0 for key in ACTION_WEIGHT_KEYS if key != keep}


LEDGER_QUALITY = LedgerMethod("ledger_quality", None, beta=0.0)
LEDGER_RASA = LedgerMethod("ledger_rasa", _only("rasa"))
LEDGER_VIPAKA = LedgerMethod("ledger_vipaka", _only("vipaka"))
LEDGER_VIRYA = LedgerMethod("ledger_virya", _only("virya"))
LEDGER_TEXTS = LedgerMethod("ledger_texts", None)
LEDGER_FITTED = FittedLedgerMethod("ledger_fitted", None)

LEDGER_METHODS: tuple[LedgerMethod, ...] = (
    LEDGER_QUALITY,
    LEDGER_RASA,
    LEDGER_VIPAKA,
    LEDGER_VIRYA,
    LEDGER_TEXTS,
    LEDGER_FITTED,
)

__all__ = [
    "LEDGER_FITTED",
    "LEDGER_METHODS",
    "LEDGER_QUALITY",
    "LEDGER_RASA",
    "LEDGER_TEXTS",
    "LEDGER_VIPAKA",
    "LEDGER_VIRYA",
    "MIN_PAIRS",
    "TARGET_DOSHA",
    "TRAIL_DAYS",
    "FittedLedgerMethod",
    "LedgerMethod",
    "LedgerSettings",
]
