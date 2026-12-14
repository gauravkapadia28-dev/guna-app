"""Weights, states and rotation of the method portfolio (ADR-004 §3, "Weights" to "Backtests").

- **Weights** per target: ``w_m ∝ exp(Σ_t λ^(T−t) · LS_{m,t})``, λ = 0.98, over the days
  every active method has a scored prospective forecast (computed in log space).
  Shadow and retired methods weigh 0.
- **States**: new methods and versions start in ``shadow``. ``shadow → active`` after 30
  scored forecasts (at most 15 from backtests) and a mean log score above
  ``climatology``'s on the same days with paired-t confidence ≥ 0.80, the standard error
  inflated for lag-1 autocorrelation. ``active → retired`` when the weight stays below
  0.02 for 60 scored days in a row, or the same test puts it below ``climatology``.
  Retired methods forecast once a week; a weekly check returns one to ``shadow`` when
  those forecasts beat ``climatology``. The baselines are always ``active``.
- Every change is a ``method_states`` row with a plain reason.

The ensemble is recorded and scored as a method (``ledger``), but never takes part in
the weights.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import math
import statistics
from collections import defaultdict
from collections.abc import Iterable, Mapping
from dataclasses import dataclass
from datetime import datetime, timedelta

from .. import __version__ as ENGINE_VERSION
from ..store import MethodState, Store, StoreView
from .methods import Method, methods
from .stats import inflation, lag1_autocorr, t_cdf
from .targets import ALL_TARGETS, is_effect

LAMBDA = 0.98
MIN_SCORED = 30
MAX_BACKTEST = 15
CONFIDENCE = 0.80
RETIRE_WEIGHT = 0.02
RETIRE_DAYS = 60
RECHECK_EVERY = timedelta(days=7)
MIN_RECHECK_PAIRS = 4
#: A weight change smaller than this is not written as a new row.
WEIGHT_STEP = 0.01
BASELINES = ("climatology", "persistence")
REFERENCE = "climatology"
#: On the effect-check targets (ADR-010 §2) neither daily baseline serves: ``effect_baseline`` is
#: the reference a method must beat. It starts in shadow like any method and is never retired by
#: a comparison with itself, so it stays the yardstick.
EFFECT_REFERENCE = "effect_baseline"
ENSEMBLE = "ensemble"

#: (origin, mode) -> log score, for one method version and target.
Series = dict[tuple[datetime, str], float]


def scored_series(view: StoreView | Store, target: str) -> dict[tuple[str, str], Series]:
    """Each (method, version)'s latest log scores for ``target``, keyed by (origin, mode)."""
    scores = view.latest_scores()  # type: ignore[union-attr]
    found: dict[tuple[str, str], Series] = defaultdict(dict)
    effect = is_effect(target)
    for f in view.forecasts(target=target):
        score = scores.get(f.forecast_id)
        if score is not None:
            # Several checks share one exposure origin, so an effect forecast is keyed by the
            # instant of its check.
            when = f.window_start if effect else f.origin
            found[(f.method, f.method_version)][(when, f.mode)] = score.log_score
    return dict(found)


def _prospective(series: Series) -> dict[datetime, float]:
    return {origin: ls for (origin, mode), ls in series.items() if mode == "prospective"}


def weights(
    series: Mapping[str, Mapping[datetime, float]], until: datetime | None = None
) -> dict[str, float]:
    """Forgetting-weighted model averaging over the days every member has a score.

    ``series`` maps each member to its daily log scores. ``until`` ignores later days.
    With no common day the members share the weight equally.
    """
    members = list(series)
    if not members:
        return {}
    days = set.intersection(*(set(series[m]) for m in members))
    if until is not None:
        days = {d for d in days if d <= until}
    if not days:
        return dict.fromkeys(members, 1.0 / len(members))
    last = max(days)
    logs = {
        m: sum(LAMBDA ** ((last - d) / timedelta(days=1)) * series[m][d] for d in days)
        for m in members
    }
    top = max(logs.values())
    raw = {m: math.exp(v - top) for m, v in logs.items()}
    total = sum(raw.values())
    return {m: v / total for m, v in raw.items()}


@dataclass(frozen=True)
class PairedTest:
    """Whether ``a`` scores better than ``b`` on paired days."""

    n: int
    mean_diff: float
    confidence: float
    #: The inflated standard error of the mean difference; ``None`` below two days or with
    #: no spread.
    se: float | None = None


def paired_test(a: Mapping[object, float], b: Mapping[object, float]) -> PairedTest:
    """One-sided paired t on daily log-score differences (a − b), in day order.

    The standard error is inflated by ``sqrt((1+r)/(1-r))`` for the lag-1
    autocorrelation of the differences (ADR-004 §2-3). ``confidence`` is the
    probability that a's mean log score is higher.
    """
    keys = sorted(set(a) & set(b))  # type: ignore[type-var]
    diffs = [a[k] - b[k] for k in keys]
    n = len(diffs)
    if n < 2:
        return PairedTest(n, statistics.fmean(diffs) if diffs else 0.0, 0.5)
    mean = statistics.fmean(diffs)
    sd = statistics.stdev(diffs)
    if sd == 0:
        return PairedTest(n, mean, 1.0 if mean > 0 else 0.0 if mean < 0 else 0.5)
    se = sd / math.sqrt(n) * inflation(lag1_autocorr(diffs))
    return PairedTest(n, mean, t_cdf(mean / se, n - 1), se)


def _capped_pairs(own: Series, reference: Series) -> tuple[int, Series, Series]:
    """Scored count (backtests capped at 15) and the paired days used for the test."""
    prospective = [k for k in own if k[1] == "prospective"]
    backtest = sorted((k for k in own if k[1] == "backtest"), key=lambda k: k[0])
    kept = prospective + backtest[-MAX_BACKTEST:]
    count = len(prospective) + min(len(backtest), MAX_BACKTEST)
    pairs = [k for k in kept if k in reference]
    return count, {k: own[k] for k in pairs}, {k: reference[k] for k in pairs}


def _weight_history(
    series: Mapping[str, Mapping[datetime, float]], member: str, days: int
) -> list[float]:
    """The member's weight on each of the last ``days`` common days (fewer if there aren't)."""
    common = sorted(set.intersection(*(set(s) for s in series.values()))) if series else []
    return [weights(series, until=d)[member] for d in common[-days:]]


@dataclass(frozen=True)
class Decision:
    """A state and weight for one method version and target."""

    method: str
    version: str
    target: str
    state: str
    weight: float
    reason: str


def _fmt_p(confidence: float) -> str:
    return f"{confidence:.2f}"


def _decide_state(
    name: str,
    version: str,
    current: MethodState | None,
    series: Mapping[tuple[str, str], Series],
    reference: Series,
    active_weights: Mapping[str, Mapping[datetime, float]],
    now: datetime,
    target: str = "",
) -> tuple[str, str]:
    if name in BASELINES:
        return "active", "baseline: always active"
    ref = EFFECT_REFERENCE if is_effect(target) else REFERENCE
    if is_effect(target) and name == EFFECT_REFERENCE:
        return "shadow", "reference for effect checks: stays in shadow as the yardstick"
    if current is None:
        return "shadow", "new method or version: starts in shadow"
    own = series.get((name, version), {})
    if current.state == "shadow":
        count, mine, theirs = _capped_pairs(own, reference)
        test = paired_test(mine, theirs)
        if count >= MIN_SCORED and test.n >= 2 and test.confidence >= CONFIDENCE:
            return "active", (
                f"promoted: beat {ref} on {test.n} days (p={_fmt_p(test.confidence)})"
            )
        return "shadow", current.reason
    if current.state == "active":
        mine, theirs = _prospective(own), _prospective(reference)
        test = paired_test(theirs, mine)
        if test.n >= MIN_SCORED and test.confidence >= CONFIDENCE:
            return "retired", (
                f"retired: below {ref} on {test.n} days (p={_fmt_p(test.confidence)})"
            )
        history = (
            _weight_history(active_weights, name, RETIRE_DAYS) if name in active_weights else []
        )
        if len(history) >= RETIRE_DAYS and all(w < RETIRE_WEIGHT for w in history):
            return "retired", f"retired: weight below {RETIRE_WEIGHT} for {RETIRE_DAYS} scored days"
        return "active", current.reason
    if current.state == "retired":
        if now - current.computed_at < RECHECK_EVERY:
            return "retired", current.reason
        since = {o: ls for o, ls in _prospective(own).items() if o > current.computed_at}
        test = paired_test(since, _prospective(reference))
        if test.n >= MIN_RECHECK_PAIRS and test.mean_diff > 0:
            return "shadow", (
                f"back in shadow: beat {ref} on its {test.n} weekly forecasts since retiring"
            )
        return "retired", current.reason
    return "shadow", f"unknown state {current.state!r}: back to shadow"


def decide(
    store: Store, target: str, now: datetime, roster: Iterable[Method] | None = None
) -> list[Decision]:
    """States and weights for every method version serving ``target``.

    ``roster`` defaults to the registered methods.
    """
    latest = {(s.method, s.method_version): s for s in store.latest_method_states(target)}
    series = scored_series(store, target)
    pool = methods() if roster is None else tuple(roster)
    serving = [m for m in pool if target in m.targets and m.name != ENSEMBLE]
    reference_name = EFFECT_REFERENCE if is_effect(target) else REFERENCE
    reference = next(
        (series.get((m.name, m.version), {}) for m in serving if m.name == reference_name), {}
    )
    # Pass 1: states, judged against the weights of the methods active before this run.
    active_before = {
        m.name: _prospective(series.get((m.name, m.version), {}))
        for m in serving
        if m.name in BASELINES
        or getattr(latest.get((m.name, m.version)), "state", None) == "active"
    }
    states = {
        m.name: _decide_state(
            m.name,
            m.version,
            latest.get((m.name, m.version)),
            series,
            reference,
            active_before,
            now,
            target,
        )
        for m in serving
    }
    # Pass 2: weights among the methods now active.
    active = {
        m.name: _prospective(series.get((m.name, m.version), {}))
        for m in serving
        if states[m.name][0] == "active"
    }
    current_weights = weights(active)
    return [
        Decision(
            m.name,
            m.version,
            target,
            states[m.name][0],
            current_weights.get(m.name, 0.0),
            states[m.name][1],
        )
        for m in serving
    ]


def update(
    store: Store,
    now: datetime,
    targets: Iterable[str] | None = None,
    roster: Iterable[Method] | None = None,
) -> list[Decision]:
    """Decide every target and write a row where the state changed or the weight moved.

    Returns the decisions that were written.
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    chosen = list(targets) if targets is not None else [t.id for t in ALL_TARGETS]
    roster = None if roster is None else tuple(roster)
    written: list[Decision] = []
    with store.transaction():
        for target in chosen:
            if is_effect(target) and not store.forecasts(target=target):
                continue  # no effect check has been forecast yet: nothing to decide
            latest = {(s.method, s.method_version): s for s in store.latest_method_states(target)}
            for d in decide(store, target, now, roster):
                old = latest.get((d.method, d.version))
                moved = (
                    old is None or old.state != d.state or abs(old.weight - d.weight) >= WEIGHT_STEP
                )
                if moved:
                    store.put_method_state(
                        d.method, d.version, d.target, d.state, d.weight, d.reason, ENGINE_VERSION
                    )
                    written.append(d)
    return written


def current_weights(
    store: StoreView | Store, target: str, roster: Iterable[Method] | None = None
) -> dict[str, float]:
    """The latest written weight of each active method version for ``target``, by name.

    Before any row is written, the baselines share the weight equally.
    """
    rows = store.latest_method_states(target)  # type: ignore[union-attr]
    registered = {(m.name, m.version) for m in (methods() if roster is None else roster)}
    found = {
        s.method: s.weight
        for s in rows
        if s.state == "active" and (s.method, s.method_version) in registered and s.weight > 0
    }
    if not found:
        return dict.fromkeys(BASELINES, 1.0 / len(BASELINES))
    total = sum(found.values())
    return {m: w / total for m, w in found.items()}


def summary(store: Store, now: datetime) -> list[dict[str, object]]:
    """The ledger he can see: per target, each method's state, weight, counts and scores.

    Counts are scored forecasts by mode; the mean log score is over prospective
    forecasts whose origin falls in the 60 days before ``now``. ``input_report.missing``
    lists ``{"signal": "backtests", "reason": "pending", "count": n}`` for a shadow method
    with fewer than 15 scored backtests, ``n`` being how many it lacks.
    """
    since = now - timedelta(days=RETIRE_DAYS)
    registered = {m.name: m.version for m in methods()}
    rows: list[dict[str, object]] = []
    for tgt in ALL_TARGETS:
        series = scored_series(store, tgt.id)
        states = {(s.method, s.method_version): s for s in store.latest_method_states(tgt.id)}
        keys = sorted(set(series) | set(states))
        for method, version in keys:
            own = series.get((method, version), {})
            recent = [ls for (o, mode), ls in own.items() if mode == "prospective" and o >= since]
            state = states.get((method, version))
            scored_backtest = sum(1 for _, m in own if m == "backtest")
            pending = (
                MAX_BACKTEST - scored_backtest
                if state is not None
                and state.state == "shadow"
                and method not in BASELINES
                and not is_effect(tgt.id)  # effect forecasts are made per check: none to replay
                and scored_backtest < MAX_BACKTEST
                and registered.get(method) == version
                else 0
            )
            rows.append(
                {
                    "target": tgt.id,
                    "method": method,
                    "version": version,
                    "state": state.state
                    if state
                    else ("scored" if method == ENSEMBLE else "shadow"),
                    "weight": state.weight if state else 0.0,
                    "scored_prospective": sum(1 for _, m in own if m == "prospective"),
                    "scored_backtest": scored_backtest,
                    "mean_log_score_60d": statistics.fmean(recent) if recent else None,
                    "reason": state.reason if state else None,
                    # ADR-004 §5a.7: a shadow method still short of backtests says so (#341).
                    "input_report": {
                        "used": [],
                        "missing": (
                            [{"signal": "backtests", "reason": "pending", "count": pending}]
                            if pending
                            else []
                        ),
                    },
                }
            )
    return rows
