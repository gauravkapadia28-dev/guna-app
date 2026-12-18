"""Analyse a personal randomised comparison (ADR-004 §2, "Adherence" to "Interim").

Intention-to-treat (by assigned arm) is the headline; per-protocol (units he followed)
is shown beside it. Each effect is a difference of unit means with a Normal prior,
an autocorrelation-inflated standard error and Student's t intervals. A randomisation
check re-draws the block design; a carry-over check refits with the previous unit's arm.

Missing data (ADR-003): a unit with no known outcome is ``unknown``, left out, counted
and listed, never imputed. No ``measure_log`` entry means ``unknown`` adherence, never
"not done". Results are never presented as established (hard rule 6).

A passive ``sum`` over a partly covered unit would read the uncovered hours as zero
(ADR-003 §3), so a unit covered less than ``MIN_SUM_COVERAGE`` is unknown for that
outcome and counted as dropped. Means are kept at any coverage. Both report ``covered``.

Standard library only, so it runs if numpy fails to load (ADR-004 §2).
"""

from __future__ import annotations

import math
import random
import statistics
from collections.abc import Mapping, Sequence
from dataclasses import asdict, dataclass, field, replace
from datetime import datetime, timedelta
from statistics import NormalDist
from typing import Any

from .analysis.stats import inflation, lag1_autocorr, ols, t_cdf, t_ppf
from .comparisons import NO_MEASURE
from .coverage import InputReport, Interval, coverage, covered_fraction, entry_count
from .kinds import PASSIVE_KINDS
from .store import ComparisonUnit, ComparisonUnitIn, Entry, Store, StoreView

Unit = ComparisonUnit | ComparisonUnitIn

#: The value each passive kind contributes to an outcome (engine/docs/store.md).
PASSIVE_VALUE = {
    "steps": "count",
    "heart_rate": "bpm_avg",
    "hrv": "rmssd_ms",
    "skin_temp_delta": "celsius",
    "spo2": "percent",
    "screen_session": "seconds",
    "app_use_day": "total_minutes",
    "media_minutes_day": "minutes",
    "barometer": "hpa",
    "calendar_day": "busy_minutes",
    "calls_day": "minutes",
}
#: The least share of a unit (after washout) a passive ``sum`` needs to count.
MIN_SUM_COVERAGE = 0.8
RANDOMISATION_DRAWS = 2000
RANDOMISATION_SALT = 0x5EED
MEASURE_LOG = "measure_log"
_Z80, _Z95 = NormalDist().inv_cdf(0.9), NormalDist().inv_cdf(0.975)
_SE_FLOOR = 1e-9


# -- per-unit data -------------------------------------------------------------------


@dataclass(frozen=True)
class UnitObservation:
    """One unit's assigned arm, the previous unit's arm, its outcome and adherence.

    ``outcome`` is None when nothing is known. ``covered`` is the passive covered
    fraction (None for manual fields). ``low_coverage`` marks a sum that had values
    but too little coverage to count.
    """

    unit_index: int
    block_index: int
    arm: str
    prev_arm: str | None
    outcome: float | None
    adherence: str
    covered: float | None = None
    low_coverage: bool = False


def _midpoint(entry: Entry) -> datetime:
    return entry.occurred_start + (entry.occurred_end - entry.occurred_start) / 2


def _inside(entries: Sequence[Entry], start: datetime, end: datetime) -> list[Entry]:
    return [e for e in entries if start <= _midpoint(e) < end]


def _number(value: Any) -> float | None:
    if isinstance(value, bool) or not isinstance(value, int | float):
        return None
    return float(value) if math.isfinite(value) else None


def _known_share(intervals: Sequence[Interval], start: datetime, end: datetime) -> float:
    """The known share of ``[start, end)`` according to coverage ``intervals``."""
    known = timedelta()
    for i in intervals:
        if i.status == "known":
            overlap = min(i.end, end) - max(i.start, start)
            if overlap > timedelta():
                known += overlap
    return known / (end - start)


def unit_outcome(
    view: StoreView,
    outcome: Mapping[str, Any],
    start: datetime,
    end: datetime,
    heartbeats: Sequence[Any] = (),
    entries: Sequence[Entry] | None = None,
    intervals: Sequence[Interval] | None = None,
) -> tuple[float | None, float | None]:
    """The outcome over ``[start, end)``: (value, covered fraction for passive kinds).

    A manual field gives the mean of its known values. A passive kind gives the sum or
    mean of its value field over entries inside the range, with the share of the
    range its coverage knows. Nothing known gives ``(None, ...)``.

    ``entries`` and ``intervals`` may be passed already read for a wider span.
    """
    if end <= start:
        return None, None
    kind = outcome["kind"]
    pool = view.current(kind, start, end) if entries is None else entries
    inside = _inside(pool, start, end)
    if kind in PASSIVE_KINDS:
        name = PASSIVE_VALUE.get(kind)
        values = [v for e in inside if (v := _number(e.payload.get(name))) is not None]
        if intervals is None:
            covered = covered_fraction(coverage(view, kind, start, end, heartbeats))
        else:
            covered = _known_share(intervals, start, end)
        if not values:
            return None, covered
        total = sum(values)
        return (total if outcome.get("agg") == "sum" else total / len(values)), covered
    values = [v for e in inside if (v := _number(e.payload.get(outcome["field"]))) is not None]
    return (statistics.fmean(values) if values else None), None


def adherence(
    view: StoreView, unit: Unit, arms: Sequence[str], logs: Sequence[Entry] | None = None
) -> str:
    """``followed``, ``not_followed`` or ``unknown`` from ``measure_log`` in the unit.

    ``logs`` may be passed already read for a wider span.
    """
    pool = view.current(MEASURE_LOG, unit.unit_start, unit.unit_end) if logs is None else logs
    inside = _inside(pool, unit.unit_start, unit.unit_end)
    measures = {a for a in arms if a != NO_MEASURE}
    done = {e.payload.get("measure_id") for e in inside if e.payload.get("status") == "done"}
    # Explicit "skipped" (rest/travel/context) stays unknown adherence, never not_followed (ADR-003).
    skipped = {e.payload.get("measure_id") for e in inside if e.payload.get("status") == "not_done"}
    if unit.arm == NO_MEASURE:
        if done & measures:
            return "not_followed"
        return "followed" if skipped & measures else "unknown"
    if unit.arm in skipped or done & (measures - {unit.arm}):
        return "not_followed"
    return "followed" if unit.arm in done else "unknown"


# -- the effect ----------------------------------------------------------------------


@dataclass(frozen=True)
class Effect:
    """One arm against the reference arm for one analysis set (ITT or per-protocol)."""

    arm: str
    reference: str
    diff: float
    sd: float
    ci80: tuple[float, float]
    ci95: tuple[float, float]
    p_better: float
    n_by_arm: dict[str, int]
    autocorr: float
    basis: str


def reference_arm(arms: Sequence[str]) -> str:
    """``none`` if it is an arm, else the first arm."""
    return NO_MEASURE if NO_MEASURE in arms else arms[0]


def prior_scale(values: Sequence[float]) -> float:
    """The prior SD: the SD of all known unit outcomes, or 1.0 with fewer than 2 (or none)."""
    if len(values) < 2:
        return 1.0
    spread = statistics.stdev(values)
    return spread if spread > 0 else 1.0


def effect(
    observations: Sequence[UnitObservation], arm: str, reference: str, better: str
) -> Effect:
    """The posterior for ``arm`` minus ``reference`` from units with known outcomes.

    ``observations`` are in unit order and all have an outcome. The prior is
    ``Normal(0, s)`` with ``s`` from ``prior_scale``; the standard error is inflated for
    lag-1 autocorrelation of residuals; intervals use Student's t with n - 2 df.
    """
    known = [o for o in observations if o.outcome is not None]
    s = prior_scale([o.outcome for o in known])  # type: ignore[misc]
    a = [o.outcome for o in known if o.arm == arm]
    b = [o.outcome for o in known if o.arm == reference]
    counts = {arm: len(a), reference: len(b)}
    if len(a) < 2 or len(b) < 2:
        return Effect(
            arm,
            reference,
            0.0,
            s,
            (-_Z80 * s, _Z80 * s),
            (-_Z95 * s, _Z95 * s),
            0.5,
            counts,
            0.0,
            "prior",
        )
    diff = statistics.fmean(a) - statistics.fmean(b)  # type: ignore[arg-type]
    df = len(a) + len(b) - 2
    pooled = ((len(a) - 1) * statistics.variance(a) + (len(b) - 1) * statistics.variance(b)) / df  # type: ignore[arg-type]
    se = math.sqrt(pooled * (1 / len(a) + 1 / len(b)))
    means = {
        g: statistics.fmean([o.outcome for o in known if o.arm == g])
        for g in {o.arm for o in known}
    }  # type: ignore[misc]
    residuals = [o.outcome - means[o.arm] for o in known]  # type: ignore[operator]
    r = min(max(lag1_autocorr(residuals), 0.0), 0.8)
    se = max(se * inflation(r), _SE_FLOOR)
    precision = 1 / s**2 + 1 / se**2
    mean = (diff / se**2) / precision
    sd = math.sqrt(1 / precision)
    q80, q95 = t_ppf(0.9, df), t_ppf(0.975, df)
    p_higher = t_cdf(mean / sd, df)
    return Effect(
        arm=arm,
        reference=reference,
        diff=mean,
        sd=sd,
        ci80=(mean - q80 * sd, mean + q80 * sd),
        ci95=(mean - q95 * sd, mean + q95 * sd),
        p_better=p_higher if better == "higher" else 1.0 - p_higher,
        n_by_arm=counts,
        autocorr=r,
        basis="data",
    )


def _raw_diff(
    outcomes: Sequence[float], arms: Sequence[str], arm: str, reference: str
) -> float | None:
    a = [y for y, g in zip(outcomes, arms, strict=True) if g == arm]
    b = [y for y, g in zip(outcomes, arms, strict=True) if g == reference]
    if not a or not b:
        return None
    return statistics.fmean(a) - statistics.fmean(b)


def randomisation_check(
    observations: Sequence[UnitObservation],
    arm_set: Sequence[str],
    arm: str,
    reference: str,
    seed: int,
    draws: int = RANDOMISATION_DRAWS,
) -> float | None:
    """Share of re-drawn schedules whose |difference| is at least the observed one.

    Each draw shuffles the arms within every block, as the design did, keeping the
    known outcomes in place. Seeded with ``seed ^ 0x5EED``.
    """
    known = [o for o in observations if o.outcome is not None]
    outcomes = [o.outcome for o in known]
    observed = _raw_diff(outcomes, [o.arm for o in known], arm, reference)  # type: ignore[arg-type]
    if observed is None:
        return None
    blocks = sorted({o.block_index for o in observations})
    position = {o.unit_index: o.unit_index - o.block_index * len(arm_set) for o in observations}
    rng = random.Random(seed ^ RANDOMISATION_SALT)
    hits = 0
    for _ in range(draws):
        orders = {}
        for block in blocks:
            order = list(arm_set)
            rng.shuffle(order)
            orders[block] = order
        drawn = [orders[o.block_index][position[o.unit_index]] for o in known]
        value = _raw_diff(outcomes, drawn, arm, reference)  # type: ignore[arg-type]
        if value is not None and abs(value) >= abs(observed) - 1e-12:
            hits += 1
    return hits / draws


@dataclass(frozen=True)
class CarryOver:
    """The previous unit's arm as a covariate (two arms only)."""

    checked: bool
    coefficient: float | None = None
    ci80: tuple[float, float] | None = None
    possible_carry_over: bool = False
    note: str = ""


def carry_over_check(observations: Sequence[UnitObservation], arm_set: Sequence[str]) -> CarryOver:
    """Regress the unit outcome on its arm and the previous unit's arm.

    Flags ``possible_carry_over`` when the previous-arm coefficient's 80% interval
    excludes zero. Skipped for three arms or too few units.
    """
    if len(arm_set) != 2:
        return CarryOver(False, note="skipped: carry-over is checked for two arms only")
    ref = reference_arm(arm_set)
    other = next(a for a in arm_set if a != ref)
    rows, ys = [], []
    for o in observations:
        if o.outcome is None or o.prev_arm is None:
            continue
        rows.append([1.0, float(o.arm == other), float(o.prev_arm == other)])
        ys.append(o.outcome)
    if len(rows) < 6:
        return CarryOver(False, note="skipped: too few units with a previous unit")
    try:
        beta, se, df = ols(rows, ys)
    except ValueError:
        return CarryOver(False, note="skipped: the design can't separate the two effects")
    q = t_ppf(0.9, df)
    low, high = beta[2] - q * se[2], beta[2] + q * se[2]
    flagged = low > 0 or high < 0
    note = "possible carry-over; consider longer units or a washout" if flagged else ""
    return CarryOver(True, beta[2], (low, high), flagged, note)


# -- results -------------------------------------------------------------------------


@dataclass(frozen=True)
class UnitCoverage:
    """The passive covered fraction of one elapsed unit, after washout."""

    unit_index: int
    covered: float


@dataclass(frozen=True)
class OutcomeResult:
    """Everything reported for one outcome.

    ``unknown_units`` includes ``low_coverage_units``. ``covered`` is empty for
    manual fields.
    """

    outcome: dict[str, Any]
    role: str
    exploratory: bool
    itt: list[Effect]
    per_protocol: list[Effect]
    n_unknown: int
    unknown_units: list[int]
    n_unknown_adherence: int
    randomisation_p: dict[str, float | None] = field(default_factory=dict)
    carry_over: CarryOver | None = None
    covered: list[UnitCoverage] = field(default_factory=list)
    low_coverage_units: list[int] = field(default_factory=list)
    observations: list[UnitObservation] = field(default_factory=list)


@dataclass(frozen=True)
class ComparisonResult:
    """A comparison's analysis at one moment (ADR-004 §2)."""

    comparison_id: str
    arms: list[str]
    reference: str
    units_elapsed: int
    units_planned: int
    interim: bool
    stopped_early: bool
    outcomes: list[OutcomeResult]
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """JSON for the bridge; tuples become lists."""
        return asdict(self)


def _elapsed(units: Sequence[Unit], cutoff: datetime) -> list[Unit]:
    return [u for u in units if u.unit_end <= cutoff]


def _beats(view: StoreView, start: datetime, end: datetime) -> list[Any]:
    if isinstance(view, Store):
        return view.heartbeats(start - timedelta(minutes=20), end)
    return []


def observe_units(
    view: StoreView,
    units: Sequence[Unit],
    arms: Sequence[str],
    outcome: Mapping[str, Any],
    washout_hours: int,
) -> list[UnitObservation]:
    """Outcome and adherence for each unit, in unit order, after washout.

    A passive sum covered less than ``MIN_SUM_COVERAGE`` has no outcome.
    """
    ordered = sorted(units, key=lambda u: u.unit_index)
    if not ordered:
        return []
    by_index = {u.unit_index: u for u in ordered}
    first, last = ordered[0].unit_start, max(u.unit_end for u in ordered)
    kind = outcome["kind"]
    entries = view.current(kind, first, last)
    logs = view.current(MEASURE_LOG, first, last)
    intervals = None
    if kind in PASSIVE_KINDS:
        intervals = coverage(view, kind, first, last, _beats(view, first, last))
    found = []
    for unit in ordered:
        before = by_index.get(unit.unit_index - 1)
        prev_arm = before.arm if before is not None else None
        start = unit.unit_start
        if prev_arm is not None and prev_arm != unit.arm:
            start += timedelta(hours=washout_hours)
        value, covered = unit_outcome(
            view, outcome, start, unit.unit_end, entries=entries, intervals=intervals
        )
        low = (
            value is not None
            and covered is not None
            and outcome.get("agg") == "sum"
            and covered < MIN_SUM_COVERAGE
        )
        if low:
            value = None
        found.append(
            UnitObservation(
                unit.unit_index,
                unit.block_index,
                unit.arm,
                prev_arm,
                value,
                adherence(view, unit, arms, logs),
                covered,
                low,
            )
        )
    return found


def analyse_schedule(
    view: StoreView,
    comparison_id: str,
    spec: Mapping[str, Any],
    status: str,
    units: Sequence[Unit],
    now: datetime,
    stopped_at: datetime | None = None,
    draws: int = RANDOMISATION_DRAWS,
) -> ComparisonResult:
    """Analyse a schedule as of ``now``. Only units that had ended count as elapsed;
    for a stopped comparison, units that hadn't ended when it stopped never count."""
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    arms = list(spec["arms"])
    ref = reference_arm(arms)
    cutoff = min(now, stopped_at) if stopped_at is not None else now
    elapsed = _elapsed(units, cutoff)
    planned = spec["target_blocks"] * len(arms)
    results: list[OutcomeResult] = []
    signals: dict[str, Any] = {}
    sources: dict[str, list[str]] = {}
    counts: dict[str, int] = {}
    first = min((u.unit_start for u in units), default=cutoff)
    span_end = max(cutoff, first)
    primary_known = 0
    primary_basis = "prior"
    for outcome in spec["outcomes"]:
        observations = observe_units(view, elapsed, arms, outcome, spec.get("washout_hours", 0))
        known = [o for o in observations if o.outcome is not None]
        followed = [o for o in known if o.adherence == "followed"]
        others = [a for a in arms if a != ref]
        itt = [effect(known, a, ref, outcome["better"]) for a in others]
        pp = [effect(followed, a, ref, outcome["better"]) for a in others]
        primary = outcome["role"] == "primary"
        randomisation: dict[str, float | None] = {}
        carry = None
        if primary:
            primary_known = len(known)
            primary_basis = "data" if any(e.basis == "data" for e in itt) else "prior"
            seed = int(spec.get("seed", 0))
            randomisation = {
                a: randomisation_check(observations, arms, a, ref, seed, draws) for a in others
            }
            carry = carry_over_check(observations, arms)
        results.append(
            OutcomeResult(
                outcome=dict(outcome),
                role=outcome["role"],
                exploratory=not primary,
                itt=itt,
                per_protocol=pp,
                n_unknown=len(observations) - len(known),
                unknown_units=[o.unit_index for o in observations if o.outcome is None],
                n_unknown_adherence=sum(o.adherence == "unknown" for o in known),
                randomisation_p=randomisation,
                carry_over=carry,
                covered=[
                    UnitCoverage(o.unit_index, o.covered)
                    for o in observations
                    if o.covered is not None
                ],
                low_coverage_units=[o.unit_index for o in observations if o.low_coverage],
                observations=list(observations),
            )
        )
        kind = outcome["kind"]
        if kind not in signals:
            signals[kind] = coverage(view, kind, first, span_end, _beats(view, first, span_end))
            sources[kind] = sorted({e.source for e in view.current(kind, first, span_end)})
            counts[kind] = entry_count(view, kind, first, span_end)
    signals[MEASURE_LOG] = coverage(view, MEASURE_LOG, first, span_end, [])
    sources[MEASURE_LOG] = sorted({e.source for e in view.current(MEASURE_LOG, first, span_end)})
    counts[MEASURE_LOG] = entry_count(view, MEASURE_LOG, first, span_end)
    confidence = primary_known / len(elapsed) if elapsed else 0.0
    report = InputReport.build(signals, sources, confidence, counts)
    if primary_basis == "prior":
        report = replace(report, basis="prior")
    return ComparisonResult(
        comparison_id=comparison_id,
        arms=arms,
        reference=ref,
        units_elapsed=len(elapsed),
        units_planned=planned,
        interim=len(elapsed) < planned,
        stopped_early=status == "stopped" and len(elapsed) < planned,
        outcomes=results,
        input_report=report,
    )


def analyse(store: Store, comparison_id: str, now: datetime) -> ComparisonResult:
    """Analyse a stored comparison as of ``now`` (ADR-004 §2)."""
    history = store.comparison_history(comparison_id)
    current = history[-1]
    stopped_at = next((c.logged_at for c in history if c.status == "stopped"), None)
    return analyse_schedule(
        store,
        comparison_id,
        current.spec,
        current.status,
        store.comparison_units(comparison_id),
        now,
        stopped_at,
    )


# -- plain words ---------------------------------------------------------------------


def _fmt(value: float) -> str:
    text = f"{value:.1f}"
    return "0.0" if text == "-0.0" else text


def plain_words(result: ComparisonResult, outcome_label: str, index: int = 0) -> str:
    """Plain words for one outcome; "likely" is the 80% interval.

    Never says it proves, works or causes (hard rule 6).
    """
    outcome = result.outcomes[index]
    parts = []
    for eff in outcome.itt:
        if eff.basis == "prior":
            parts.append(
                f"Not enough units yet to compare {eff.arm} with {eff.reference} on {outcome_label}."
            )
            continue
        direction = "higher" if eff.diff >= 0 else "lower"
        low, high = eff.ci80
        parts.append(
            f"On units with {eff.arm}, {outcome_label} was {_fmt(abs(eff.diff))} {direction} "
            f"than with {eff.reference} (likely {_fmt(low)} to {_fmt(high)})."
        )
    dropped = len(outcome.low_coverage_units)
    counted = f"{result.units_elapsed} units, {outcome.n_unknown - dropped} without data"
    if dropped:
        counted += f", {dropped} dropped for too little coverage"
    parts.append(f"{counted}.")
    if outcome.exploratory:
        parts.append("Exploratory.")
    arm_counts: dict[str, int] = {}
    for eff in outcome.itt:
        arm_counts.update(eff.n_by_arm)
    known_total = sum(arm_counts.values())
    if any(eff.basis == "data" for eff in outcome.itt) and known_total < 15:
        parts.append("Early data — fewer than 15 paired units.")
    if result.stopped_early:
        parts.append("Stopped early.")
    elif result.interim:
        parts.append("Interim.")
    parts.append("Not certain.")
    return " ".join(parts)
