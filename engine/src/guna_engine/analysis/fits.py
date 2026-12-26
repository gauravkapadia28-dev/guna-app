"""Fitting the ledger's parameters from his data (ADR-006 §3).

What is fitted: ``beta`` (the action channel's weight), the weights ``w_rasa``, ``w_vipaka``,
``w_virya`` and ``w_dosha_action``, the fade time of each fade class (``tau.taste``,
``tau.potency``, ``tau.post_digestive``, ``tau.effect``) and, for items he has logged at least
``MIN_ITEM_USES`` times, a fade time of their own (``tau`` with the item id as scope). An item's
own ``τ`` stands for its slowest-fading class only (``quality_ledger.main_fade_class``; ours).
Every number here is ours or modern, never classical (ADR-005 §5): the texts give the order
of the fade classes (Ca. Sū. 26.66), not the hours, and the priors are only where a fit starts.

Priors (ours unless noted): ``beta`` log-normal, median 1, 5th to 95th percentile 0.5 to 2; each
weight log-normal around ADR-005 §3's starting weight, ½× to 2×; each class ``τ`` the wide
default around its default hours; an item's ``τ`` the item's own fade prior. All are
``FadePrior`` (a two-piece log-normal; a plain log-normal when the range is symmetric).

The objective is the log posterior: over the four ledger targets of ``analysis.methods.ledger``,
the Gaussian log-likelihood of the measurement model ``observed = a + b·load + c·phase`` on the
trailing 90 days, plus the log priors. The days counted are fixed at the starting parameters, so
likelihoods compare; a day the ledger knows nothing about is left out, never zero (ADR-003).

The search is a grid of 25 points per parameter from the prior's 1st to 99th percentile (log
spaced, with the prior's median among them), coordinate ascent, one sweep per call so a run can
stop and resume. Grid points that break ``τ_taste ≤ τ_potency ≤ τ_post_digestive`` are skipped.
The 80% interval is read from the normalised grid with the other parameters at their modes at that
moment: approximate.

Free parameters never exceed known sign-days ÷ 10 (ADR-004 §4). They are released in this order:
``beta``, ``tau.potency``, the four weights, the other class ``τ``s, then item ``τ``s. A parameter
not released stays at its prior median and is stored with ``basis: "prior"``, and only released
parameters reach the ledger.

The search is standard library only; the measurement model it scores uses
``analysis.ridge``, which imports numpy inside its function (ADR-001 §3).
"""

from __future__ import annotations

import math
from collections import Counter
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from datetime import datetime, timedelta
from typing import Any

from .. import __version__ as ENGINE_VERSION
from ..coverage import InputReport, MissingInput, UsedInput
from ..effect_checks import SCALES, check_rows
from ..exposures import exposures as exposure_rows
from ..fade_prior import FadePrior, from_record, wide_default
from ..items import CLASS_DEFAULT_HOURS, EATEN, fade_of
from ..quality_ledger import (
    ACTION_BETA,
    ACTION_WEIGHT_KEYS,
    _is_exact_food,
    _is_valid_food_payload,
    catalogue_items,
    eaten_food_ids,
    main_fade_class,
    modern_fade_priors,
    quality_reading,
    starting_action_weights,
)
from ..store import Store, StoreView
from .methods.effect import (
    A_HIGH,
    A_LOW,
    A_NAME,
    A_PRIOR_MEAN,
    A_PRIOR_SD,
    FADE_SD,
    TAU_NAME,
    felt_level,
    scope_of,
    tau_prior,
)
from .methods.ledger import (
    MIN_PAIRS,
    PHASE_KIND,
    TARGET_DOSHA,
    TRAIL_DAYS,
    LedgerSettings,
    _known,
    _merge,
    _model,
    _Pair,
    _phase_value,
)
from .targets import history, local_zone, origin_day, target

#: Points on each parameter's grid.
GRID_POINTS = 25
#: Coordinate-ascent sweeps in one nightly fit.
SWEEPS = 3
#: Known sign-days needed per free parameter (ADR-004 §4).
DAYS_PER_PARAMETER = 10
#: Logged uses an item needs before it gets a fade time of its own (ADR-006 §3).
MIN_ITEM_USES = 30
#: Label of a parameter that isn't learned yet (ADR-005 §5).
DEFAULT_LABEL = "default, not yet learned"
MODERN_LABEL = "modern prior, not yet learned"
_CLASS_ORDER = ("taste", "potency", "post_digestive")
#: Parameters in the order they are released (ADR-006 §3); item ``τ``s follow.
_RELEASE = (
    "beta",
    "tau.potency",
    *(f"w_{key}" for key in ACTION_WEIGHT_KEYS),
    "tau.taste",
    "tau.post_digestive",
    "tau.effect",
)


@dataclass(frozen=True)
class Param:
    """One fitted parameter: its key, where it is stored and its prior."""

    key: str
    name: str
    scope: str
    prior: FadePrior


@dataclass(frozen=True)
class FitResult:
    """What one sweep did."""

    n_days: int
    released: int
    wrote: bool


def _symmetric(median: float, factor: float) -> FadePrior:
    return FadePrior(median, median / factor, median * factor)


def parameters(item_uses: Mapping[str, int] | None = None) -> list[Param]:
    """Every parameter in release order; item ``τ``s only for items with enough uses."""
    starting = starting_action_weights()
    made: dict[str, Param] = {"beta": Param("beta", "beta", "global", _symmetric(ACTION_BETA, 2.0))}
    for key in ACTION_WEIGHT_KEYS:
        made[f"w_{key}"] = Param(f"w_{key}", f"w_{key}", "global", _symmetric(starting[key], 2.0))
    for cls, hours in CLASS_DEFAULT_HOURS.items():
        made[f"tau.{cls}"] = Param(f"tau.{cls}", f"tau.{cls}", "global", wide_default(hours))
    ordered = [made[key] for key in _RELEASE]
    items = catalogue_items()
    uses = item_uses or {}
    for item_id in sorted(uses, key=lambda i: (-uses[i], i)):
        item = items.get(item_id)
        if item is None or item.item_class not in EATEN or uses[item_id] < MIN_ITEM_USES:
            continue
        cls = main_fade_class(item)
        record = item.fade.get(cls)
        prior = from_record(record) if record else wide_default(fade_of(item, cls)[0])
        ordered.append(Param(f"tau.{item_id}", "tau", item_id, prior))
    return ordered


def _prior_json(prior: FadePrior) -> dict[str, Any]:
    return {
        "form": "two_piece_log_normal",
        "median": prior.median_hours,
        "p05": prior.low_hours,
        "p95": prior.high_hours,
        "source": "ADR-006 §3",
    }


def _grid(prior: FadePrior) -> list[float]:
    """25 points from the prior's 1st to 99th percentile, log spaced, the median among them."""
    low, median, high = prior.quantile(0.01), prior.median_hours, prior.quantile(0.99)
    below = [
        math.exp(math.log(low) + (math.log(median) - math.log(low)) * i / 12) for i in range(12)
    ]
    above = [
        math.exp(math.log(median) + (math.log(high) - math.log(median)) * i / 12)
        for i in range(1, 13)
    ]
    return [*below, median, *above]


def _interval(points: Sequence[tuple[float, float]]) -> tuple[float, float] | None:
    """The 80% interval of a grid posterior given as ``(value, log density of ln value)``."""
    if len(points) < 3:
        return None
    logs = [math.log(v) for v, _ in points]
    top = max(lp for _, lp in points)
    masses = []
    for i, (_, lp) in enumerate(points):
        before = logs[i] - logs[i - 1] if i else 0.0
        after = logs[i + 1] - logs[i] if i + 1 < len(points) else 0.0
        masses.append(math.exp(lp - top) * (before + after) / 2)
    total = sum(masses)
    if total <= 0:
        return None

    def quantile(q: float) -> float:
        cumulative = 0.0
        for i, mass in enumerate(masses):
            if cumulative + mass / total >= q:
                if i == 0:
                    return points[0][0]
                fraction = (q - cumulative) / (mass / total)
                return math.exp(logs[i - 1] + fraction * (logs[i] - logs[i - 1]))
            cumulative += mass / total
        return points[-1][0]

    return quantile(0.10), quantile(0.90)


def _uses(view: StoreView, origin: datetime) -> Counter[str]:
    """Logged uses per catalogue food (a dish counts its ingredients)."""
    dishes = view.profile_items("dishes")
    counts: Counter[str] = Counter()
    for entry in view.current("food", None, origin):
        if not _is_exact_food(entry) or not _is_valid_food_payload(entry.payload):
            continue
        for text in entry.payload["items"]:
            counts.update(set(eaten_food_ids(text.strip(), dishes)))
    return counts


def _phases(view: StoreView, origin: datetime) -> tuple[list[tuple[datetime, float]], list[str]]:
    entries = view.current(PHASE_KIND, None, origin)
    found = [(e.occurred_start, v) for e in entries if (v := _phase_value(e.payload)) is not None]
    return sorted(found), sorted({e.source for e in entries})


def _phase_at(phases: Sequence[tuple[datetime, float]], at: datetime) -> float | None:
    known = [value for start, value in phases if start < at]
    return known[-1] if known else None


class _Problem:
    """The data of one fit: what the four targets observed and the ledger's days."""

    def __init__(self, view: StoreView, origin: datetime) -> None:
        self.view = view
        self.origin = origin
        phases, sources = _phases(view, origin)
        self.targets = [target(t) for t in TARGET_DOSHA]
        self.rows: dict[str, list[tuple[datetime, float, float | None]]] = {}
        reports = []
        for tgt in self.targets:
            zone = local_zone(view, origin, tgt.kind)
            past = history(view, tgt, origin, days=TRAIL_DAYS)
            today = origin_day(origin, zone)
            lead = 1 if tgt.window == "next_day" else 0
            self.rows[tgt.id] = []
            for day, value in past.days:
                at = origin - timedelta(days=(today - day).days + lead)
                self.rows[tgt.id].append((at, float(value), _phase_at(phases, at)))
            reports.append(past.input_report)
        gaps = [] if phases else [MissingInput(PHASE_KIND, "no_data", 0.0)]
        if phases:
            reports.append(InputReport([UsedInput(PHASE_KIND, sources, 1.0)], [], 1.0, "data"))
        self.report = _merge(*reports, extra_missing=gaps)
        # Fade fits are timed consumers: span exposure rows carry no time of day, so
        # they are dropped from the item-use counts and reported (ADR-006 §3).
        zone = local_zone(view, origin, self.targets[0].kind) if self.targets else None
        if zone is not None:
            tz = getattr(zone, "key", "UTC")
            span_days = len(
                {
                    row.day
                    for row in exposure_rows(
                        view, origin - timedelta(days=TRAIL_DAYS), origin, tz
                    ).rows
                    if row.from_span
                }
            )
            if span_days:
                self.report = InputReport(
                    self.report.used,
                    [
                        *self.report.missing,
                        MissingInput("exposures", "span_no_time", 24.0 * span_days),
                    ],
                    self.report.confidence,
                    self.report.basis,
                )
        # The days counted are those the ledger rests on at the starting parameters.
        self.known: set[datetime] = set()
        for at in {at for rows in self.rows.values() for at, _, _ in rows}:
            if _known(quality_reading(view, at)):
                self.known.add(at)
        self.n_days = len(self.known)
        self._cache: dict[tuple[tuple[str, float], ...], float] = {}

    def contributing(self) -> int:
        """How many targets have enough known days to say anything."""
        return sum(
            1
            for rows in self.rows.values()
            if sum(1 for at, _, _ in rows if at in self.known) >= MIN_PAIRS
        )

    def loglik(self, settings: LedgerSettings) -> float:
        """The summed Gaussian log-likelihood of the measurement model over the targets."""
        readings: dict[datetime, Any] = {}
        total = 0.0
        for tgt in self.targets:
            dosha = TARGET_DOSHA[tgt.id]
            pairs = []
            for at, observed, phase in self.rows[tgt.id]:
                if at not in self.known:
                    continue
                if at not in readings:
                    readings[at] = quality_reading(
                        self.view,
                        at,
                        beta=settings.beta,
                        action_weights=settings.action_weights,
                        fades=settings.fades,
                    )
                pairs.append(_Pair(readings[at].loads[dosha], observed, phase))
            use_phase = sum(1 for p in pairs if p.phase is not None) >= MIN_PAIRS
            usable = [p for p in pairs if p.phase is not None] if use_phase else pairs
            if len(usable) < MIN_PAIRS:
                continue
            fitted, sigma, _ = _model(usable, use_phase, tgt)
            for p in usable:
                mu = fitted["a"] + fitted["b"] * p.load + fitted.get("c", 0.0) * (p.phase or 0.0)
                total += (
                    -0.5 * ((p.observed - mu) / sigma) ** 2
                    - math.log(sigma)
                    - 0.5 * math.log(2 * math.pi)
                )
        return total

    def log_posterior(
        self, params: Sequence[Param], modes: Mapping[str, float], released: Sequence[Param]
    ) -> float:
        """The log posterior at ``modes``; only ``released`` parameters reach the ledger."""
        key = tuple(sorted((p.key, modes[p.key]) for p in released))
        if key not in self._cache:
            settings = settings_from(released, modes)
            prior = sum(p.prior.log_density_log_tau(modes[p.key]) for p in released)
            self._cache[key] = self.loglik(settings) + prior
        return self._cache[key]


def settings_from(released: Sequence[Param], modes: Mapping[str, float]) -> LedgerSettings:
    """The ledger settings that ``released`` parameters at ``modes`` stand for."""
    beta = ACTION_BETA
    weights: dict[str, float] = {}
    fades: dict[str, float] = {}
    for p in released:
        if p.key == "beta":
            beta = modes[p.key]
        elif p.key.startswith("w_"):
            weights[p.key[2:]] = modes[p.key]
        else:
            fades[p.key[4:]] = modes[p.key]
    return LedgerSettings(beta, weights or None, fades or None)


def _order_ok(key: str, value: float, modes: Mapping[str, float]) -> bool:
    """``τ_taste ≤ τ_potency ≤ τ_post_digestive`` (ADR-005 §5) with ``value`` for ``key``."""
    if not key.startswith("tau.") or key[4:] not in _CLASS_ORDER:
        return True
    taus = [value if f"tau.{cls}" == key else modes[f"tau.{cls}"] for cls in _CLASS_ORDER]
    return taus[0] <= taus[1] <= taus[2]


def fit_sweep(store: Store, origin: datetime, release_limit: int | None = None) -> FitResult:
    """One coordinate-ascent sweep from the latest learned values; store every parameter.

    ``origin`` is the forecasting day's 04:00 local start. A past edit changes the next sweep
    because the data is read afresh; the earlier rows stay (hard rule 4). ``release_limit`` caps
    the released parameters (tests, and a phone that must go slower).
    """
    problem = _Problem(store, origin)
    params = parameters(_uses(store, origin))
    allowed = problem.n_days // DAYS_PER_PARAMETER if problem.contributing() else 0
    if release_limit is not None:
        allowed = min(allowed, release_limit)
    released = params[: min(allowed, len(params))]
    latest = {(f.name, f.scope): f for f in store.parameter_fits() if f.name not in FELT_NAMES}
    shown = {p.key for p in released}
    modes = {}
    for p in params:
        fit = latest.get((p.name, p.scope))
        warm = fit is not None and fit.basis == "learned" and p.key in shown
        modes[p.key] = fit.value if warm and fit else p.prior.median_hours

    grids: dict[str, list[tuple[float, float]]] = {}
    for p in released:
        points = []
        for value in _grid(p.prior):
            if not _order_ok(p.key, value, modes):
                continue
            trial = {**modes, p.key: value}
            density = problem.log_posterior(params, trial, released)
            points.append((value, density))
        if points:
            modes[p.key] = max(points, key=lambda point: point[1])[0]
            grids[p.key] = points

    rows = []
    for p in params:
        if p.key in shown and p.key in grids:
            span = _interval(grids[p.key])
            rows.append((p, modes[p.key], span, "learned"))
        else:
            rows.append((p, p.prior.median_hours, None, "prior"))
    previous = [f for f in latest.values()]
    unchanged = (
        not released
        and previous
        and all(f.basis == "prior" and f.n == problem.n_days for f in previous)
    )
    if unchanged:
        return FitResult(problem.n_days, 0, False)
    report = problem.report.to_json()
    with store.transaction():
        for p, value, span, basis in rows:
            store.put_parameter_fit(
                p.name,
                p.scope,
                value,
                span[0] if span else None,
                span[1] if span else None,
                problem.n_days,
                basis,
                _prior_json(p.prior),
                report,
                ENGINE_VERSION,
            )
    return FitResult(problem.n_days, len(grids), True)


def fit(
    store: Store, origin: datetime, sweeps: int = SWEEPS, release_limit: int | None = None
) -> FitResult:
    """``sweeps`` sweeps in a row; the last result."""
    result = FitResult(0, 0, False)
    for _ in range(sweeps):
        result = fit_sweep(store, origin, release_limit)
        if result.released == 0:
            break
    return result


def learned_settings(view: StoreView) -> LedgerSettings:
    """The ledger settings from the learned rows of ``parameter_fits`` in ``view``.

    Parameters that are only at their prior are left out, so they stay at the texts' starting
    values; a key the catalogue no longer has is ignored.
    """
    items = catalogue_items()
    beta = ACTION_BETA
    weights: dict[str, float] = {}
    fades: dict[str, float] = {}
    for fit_row in view.parameter_fits():
        if fit_row.basis != "learned" or fit_row.name in FELT_NAMES:
            continue
        name = fit_row.name
        if name == "beta":
            beta = fit_row.value
        elif name.startswith("w_") and name[2:] in ACTION_WEIGHT_KEYS:
            weights[name[2:]] = fit_row.value
        elif name.startswith("tau.") and name[4:] in CLASS_DEFAULT_HOURS:
            fades[name[4:]] = fit_row.value
        elif name == "tau" and fit_row.scope in items:
            fades[fit_row.scope] = fit_row.value
    return LedgerSettings(beta, weights or None, fades or None)


def ledger_parameters(view: Store, now: datetime) -> dict[str, Any]:
    """The ledger parameters the app should show and use (ADR-006 §3).

    The latest fits when ``ledger_fitted`` is ``active`` for at least one target; otherwise the
    starting values, each labelled "default, not yet learned" (the four modern fade priors:
    "modern prior, not yet learned"). Every row has ``basis`` and ``n``; a fitted row is
    labelled "learned from n days", and a fitted row that is still at its prior is a default.
    A fit that hasn't beaten the texts' version never drives the screen.
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    states = view.latest_method_states()
    active = any(s.method == "ledger_fitted" and s.state == "active" for s in states)
    rows: list[dict[str, Any]] = []
    reads = view.as_of(now) if hasattr(view, "as_of") else view
    fitted = {(f.name, f.scope): f for f in reads.parameter_fits()} if active else {}
    for p in parameters():
        fit_row = fitted.get((p.name, p.scope))
        if fit_row is not None and fit_row.basis == "learned":
            rows.append(
                {
                    "name": p.name,
                    "scope": p.scope,
                    "value": fit_row.value,
                    "low80": fit_row.low80,
                    "high80": fit_row.high80,
                    "n": fit_row.n,
                    "basis": "learned",
                    "label": f"learned from {fit_row.n} days",
                }
            )
        else:
            rows.append(
                {
                    "name": p.name,
                    "scope": p.scope,
                    "value": p.prior.median_hours,
                    "low80": None,
                    "high80": None,
                    "n": 0 if fit_row is None else fit_row.n,
                    "basis": "prior",
                    "label": DEFAULT_LABEL,
                }
            )
    if active:
        known = {(r["name"], r["scope"]) for r in rows}
        for fit_row in fitted.values():
            if fit_row.name in FELT_NAMES:
                continue
            if (fit_row.name, fit_row.scope) not in known and fit_row.basis == "learned":
                rows.append(
                    {
                        "name": fit_row.name,
                        "scope": fit_row.scope,
                        "value": fit_row.value,
                        "low80": fit_row.low80,
                        "high80": fit_row.high80,
                        "n": fit_row.n,
                        "basis": "learned",
                        "label": f"learned from {fit_row.n} days",
                    }
                )
    for name, record in sorted(modern_fade_priors().items()):
        rows.append(
            {
                "name": f"fade.{name}",
                "scope": "global",
                "value": from_record(record).median_hours,
                "low80": None,
                "high80": None,
                "n": 0,
                "basis": "prior",
                "label": MODERN_LABEL,
            }
        )
    return {"source": "learned" if active else "default", "parameters": rows}


# --- Felt fade: tau_felt and a per item and scale (ADR-010 §2, #336) -------------------------

#: Checks with a known elapsed time, over at least this many exposures, release a felt-fade fit.
FELT_MIN_CHECKS = 10
FELT_MIN_EXPOSURES = 3
FELT_NAMES = (A_NAME, TAU_NAME)
FELT_SOURCE = "ADR-010 §2"
#: The grid of ``a``: 25 points from 0 to 3 (the scale's range).
A_GRID = tuple(A_LOW + (A_HIGH - A_LOW) * i / (GRID_POINTS - 1) for i in range(GRID_POINTS))
_Obs = tuple[str, float, float]  # exposure id, elapsed minutes, rating


@dataclass(frozen=True)
class FeltFit:
    """One item's felt-fade fit on one scale."""

    item: str
    scale: str
    a: float
    tau_hours: float
    a_interval: tuple[float, float] | None
    tau_interval: tuple[float, float] | None
    n: int
    exposures: int
    basis: str
    coarse: int


def _felt_loglik(obs: Sequence[_Obs], a: float, tau_hours: float) -> float:
    """Gaussian log-likelihood (SD 0.75) of the ratings under the felt-fade curve."""
    sd = FADE_SD
    const = -math.log(sd) - 0.5 * math.log(2 * math.pi)
    return sum(const - 0.5 * ((y - felt_level(a, tau_hours, t)) / sd) ** 2 for _, t, y in obs)


def _a_log_prior(a: float) -> float:
    return -0.5 * ((a - A_PRIOR_MEAN) / A_PRIOR_SD) ** 2


def _linear_interval(points: Sequence[tuple[float, float]]) -> tuple[float, float] | None:
    """The 80% interval of a posterior on an even grid given as ``(value, log density)``."""
    top = max(lp for _, lp in points)
    masses = [math.exp(lp - top) for _, lp in points]
    total = sum(masses)
    if total <= 0:
        return None

    def quantile(q: float) -> float:
        cumulative = 0.0
        for (value, _), mass in zip(points, masses, strict=True):
            cumulative += mass / total
            if cumulative >= q:
                return value
        return points[-1][0]

    return quantile(0.10), quantile(0.90)


def fit_felt_item(obs: Sequence[_Obs], item: str, scale: str, coarse: int = 0) -> FeltFit:
    """Fit ``a`` and ``tau_felt`` for one item and scale by coordinate ascent on the grids.

    25 grid points each, 3 sweeps, starting at the prior mean of ``a`` and the prior median of
    ``tau_felt``. Released (``basis: "learned"``) only with at least ``FELT_MIN_CHECKS`` checks
    over ``FELT_MIN_EXPOSURES`` exposures; otherwise the prior values with ``basis: "prior"``.
    """
    prior = tau_prior(item)
    exposures = len({e for e, _, _ in obs})
    if len(obs) < FELT_MIN_CHECKS or exposures < FELT_MIN_EXPOSURES:
        return FeltFit(
            item, scale, A_PRIOR_MEAN, prior.median_hours, None, None, len(obs), exposures,
            "prior", coarse,
        )  # fmt: skip
    a, tau = A_PRIOR_MEAN, prior.median_hours
    a_points: list[tuple[float, float]] = []
    tau_points: list[tuple[float, float]] = []
    for _ in range(SWEEPS):
        a_points = [(v, _felt_loglik(obs, v, tau) + _a_log_prior(v)) for v in A_GRID]
        a = max(a_points, key=lambda point: point[1])[0]
        tau_points = [
            (v, _felt_loglik(obs, a, v) + prior.log_density_log_tau(v)) for v in _grid(prior)
        ]
        tau = max(tau_points, key=lambda point: point[1])[0]
    return FeltFit(
        item, scale, a, tau, _linear_interval(a_points), _interval(tau_points), len(obs),
        exposures, "learned", coarse,
    )  # fmt: skip


def felt_observations(
    view: StoreView,
) -> tuple[dict[tuple[str, str], list[_Obs]], dict[tuple[str, str], int]]:
    """Each (item, scale)'s ratings with a known elapsed time, and its count of coarse ones.

    A coarse-time check is left out and counted (reason ``coarse_time``; unknown, never zero).
    """
    found: dict[tuple[str, str], list[_Obs]] = {}
    coarse: dict[tuple[str, str], int] = {}
    for row in check_rows(view):
        for scale in SCALES:
            value = row.reading(scale)
            if value is None:
                continue
            key = (row.item, scale)
            if row.elapsed is None:
                coarse[key] = coarse.get(key, 0) + 1
            else:
                found.setdefault(key, []).append((row.exposure.entry_id, row.elapsed, value))
    return found, coarse


def _felt_rows(fit_: FeltFit, sources: list[str]) -> list[dict[str, Any]]:
    prior = tau_prior(fit_.item)
    report = InputReport(
        [UsedInput("effect_check", sources, 1.0)] if fit_.n else [],
        [MissingInput("effect_check", "coarse_time", 0.0)] if fit_.coarse else [],
        min(fit_.n / FELT_MIN_CHECKS, 1.0),
        "data" if fit_.basis == "learned" else "prior",
    ).to_json()
    tau_prior_json = {**_prior_json(prior), "source": FELT_SOURCE}
    a_prior_json = {
        "form": "truncated_normal",
        "mean": A_PRIOR_MEAN,
        "sd": A_PRIOR_SD,
        "low": A_LOW,
        "high": A_HIGH,
        "source": FELT_SOURCE,
    }
    scope = scope_of(fit_.item, fit_.scale)
    return [
        {"name": TAU_NAME, "scope": scope, "value": fit_.tau_hours, "span": fit_.tau_interval,
         "prior": tau_prior_json, "report": report},
        {"name": A_NAME, "scope": scope, "value": fit_.a, "span": fit_.a_interval,
         "prior": a_prior_json, "report": report},
    ]  # fmt: skip


def fit_felt(store: Store) -> int:
    """Fit ``tau_felt`` and ``a`` for every item and scale with effect checks; rows written.

    Reads the current effect checks (a past edit is picked up by the next run; earlier rows
    stay, hard rule 4). A row is appended only when its value, basis or count changed. Below
    ``FELT_MIN_CHECKS`` checks over ``FELT_MIN_EXPOSURES`` exposures a row stays at the prior
    with ``basis: "prior"``. Standard library only; this never acts on a substance or a
    medicine (hard rule 5).
    """
    found, coarse = felt_observations(store)
    sources = sorted({r.check.source for r in check_rows(store)})
    latest = {(f.name, f.scope): f for f in store.parameter_fits() if f.name in FELT_NAMES}
    written = 0
    with store.transaction():
        for (item, scale), obs in sorted(found.items()):
            result = fit_felt_item(obs, item, scale, coarse.get((item, scale), 0))
            for row in _felt_rows(result, sources):
                old = latest.get((row["name"], row["scope"]))
                if (
                    old is not None
                    and old.basis == result.basis
                    and old.n == result.n
                    and math.isclose(old.value, row["value"])
                ):
                    continue
                span = row["span"]
                store.put_parameter_fit(
                    row["name"],
                    row["scope"],
                    row["value"],
                    span[0] if span else None,
                    span[1] if span else None,
                    result.n,
                    result.basis,
                    row["prior"],
                    row["report"],
                    ENGINE_VERSION,
                )
                written += 1
    return written


def felt_parameters(view: Store, now: datetime) -> list[dict[str, Any]]:
    """The felt-fade parameters the app shows, apart from the ledger's ``τ`` (ADR-010 §2).

    A fitted row is labelled "felt fade: learned from n checks" only when ``felt_fade`` is
    ``active`` for that scale (it has beaten ``effect_baseline`` on forecasts); otherwise the
    row shows the prior, "default, not yet learned". Neither is called classical.
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    active = {
        s.target
        for s in view.latest_method_states()
        if s.method == "felt_fade" and s.state == "active"
    }
    rows = []
    for fit_row in view.as_of(now).parameter_fits():
        if fit_row.name not in FELT_NAMES:
            continue
        item, _, scale = fit_row.scope.rpartition(".")
        shown = fit_row.basis == "learned" and f"effect.{scale}.at_check" in active
        rows.append(
            {
                "name": fit_row.name,
                "scope": fit_row.scope,
                "value": fit_row.value
                if shown
                else (tau_prior(item).median_hours if fit_row.name == TAU_NAME else A_PRIOR_MEAN),
                "low80": fit_row.low80 if shown else None,
                "high80": fit_row.high80 if shown else None,
                "n": fit_row.n,
                "basis": "learned" if shown else "prior",
                "label": f"felt fade: learned from {fit_row.n} checks" if shown else DEFAULT_LABEL,
            }
        )
    return rows


__all__ = [
    "DEFAULT_LABEL",
    "MODERN_LABEL",
    "SWEEPS",
    "FeltFit",
    "FitResult",
    "Param",
    "felt_parameters",
    "fit",
    "fit_felt",
    "fit_felt_item",
    "fit_sweep",
    "learned_settings",
    "ledger_parameters",
    "parameters",
    "settings_from",
]
