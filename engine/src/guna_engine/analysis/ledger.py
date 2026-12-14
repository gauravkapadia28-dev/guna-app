"""The forecast ledger: make forecasts at origins, freeze them, score them once resolved
(ADR-004 §3, "Forecast ledger" and "Scoring").

- ``make_forecasts`` runs every registered method on every target it serves, reading
  only ``store.as_of(origin)``, so a forecast uses nothing logged after its origin.
  Forecasts are frozen (hard rule 4); a repeat call skips what already exists.
- ``score_due`` scores forecasts whose window has ended, against the current view, so
  corrections count. A changed observation adds a new score row; old rows stay. A
  window with nothing known stays unscored, never scored as a miss (ADR-003). If a
  scored window loses its outcome, a withdrawal row takes the score out of use.
- ``backtest`` replays daily origins for one method with ``mode="backtest"``.
- After the methods, ``make_forecasts`` records the ``ensemble``: the weighted mixture of
  the active methods' forecasts (``rotation.current_weights``). It is scored like any
  method but never takes part in the weights (ADR-004 §3).
- Retired methods forecast once a week, so they can earn their way back (#79).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Iterable
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from typing import Any

from .. import __version__ as ENGINE_VERSION
from ..coverage import MissingInput
from ..effect_checks import SCALES, check_rows
from ..store import Forecast as StoredForecast
from ..store import Store
from . import scoring
from .methods import Method, get_method, methods
from .methods.effect import EffectMethod
from .rotation import ENSEMBLE, current_weights
from .targets import DAY_START, Target, is_effect, local_zone, observe, origin_day, target

MODES = ("prospective", "backtest")
ENSEMBLE_VERSION = "1"
RETIRED_EVERY = timedelta(days=7)
_TINY = timedelta(microseconds=1)


def _aware(moment: datetime) -> datetime:
    if moment.tzinfo is None or moment.utcoffset() is None:
        raise ValueError("datetimes must be timezone-aware")
    return moment


def _existing(store: Store, origin: datetime, mode: str) -> set[tuple[str, str, str]]:
    """(method, version, target) already forecast at this origin in this mode."""
    return {
        (f.method, f.method_version, f.target)
        for f in store.forecasts(mode=mode)
        if f.origin == origin
    }


def _resting(store: Store, origin: datetime) -> set[tuple[str, str, str]]:
    """Retired (method, version, target) that already forecast in the week before origin."""
    found = set()
    for state in store.latest_method_states():
        if state.state != "retired":
            continue
        recent = [
            f
            for f in store.forecasts(target=state.target, method=state.method, mode="prospective")
            if f.method_version == state.method_version
            and origin - RETIRED_EVERY < f.origin <= origin
        ]
        if recent:
            found.add((state.method, state.method_version, state.target))
    return found


def _forecast_at(
    store: Store,
    origin: datetime,
    mode: str,
    roster: Iterable[Method],
    with_ensemble: bool = False,
) -> list[str]:
    if mode not in MODES:
        raise ValueError(f"mode must be one of {MODES}")
    _aware(origin)
    now = store._now()
    if origin > now:
        raise ValueError("an origin can't be in the future")
    view = store.as_of(origin)
    done = _existing(store, origin, mode)
    resting = _resting(store, origin) if mode == "prospective" else set()
    made: list[str] = []
    with store.transaction():
        for method in roster:
            for target_id in method.targets:
                key = (method.name, method.version, target_id)
                if is_effect(target_id):
                    continue  # an effect check is forecast one at a time (make_effect_forecasts)
                if key in done or key in resting:
                    continue
                result = method.forecast(view, origin, target(target_id))
                # A prospective forecast must exist before its window opens.
                if mode == "prospective" and result.window_start <= now:
                    continue
                made.append(
                    store.put_forecast(
                        result.method,
                        result.method_version,
                        result.target,
                        result.window_start,
                        result.window_end,
                        result.origin,
                        mode,
                        result.distribution,
                        result.input_report.to_json(),
                    )
                )
        if with_ensemble:
            made += _ensemble(store, origin, mode, now)
    return made


def make_forecasts(store: Store, origin: datetime, mode: str = "prospective") -> list[str]:
    """Forecast every target of every registered method at ``origin``; return new ids.

    Idempotent: a (method, version, target, origin, mode) that already has a forecast is
    skipped. A prospective forecast whose window has already opened is not made: that
    would be a backtest, which ``backtest`` labels as one.
    """
    return _forecast_at(store, origin, mode, methods(), with_ensemble=True)


def backtest(store: Store, method: Method | str, start: datetime, end: datetime) -> list[str]:
    """Replay daily origins from ``start`` up to ``end`` (inclusive) for one method.

    Each origin reads ``store.as_of(origin)``, so a replay sees only what had been
    logged by then. Forecasts are stored with ``mode="backtest"``.
    """
    chosen = get_method(method) if isinstance(method, str) else method
    _aware(start)
    _aware(end)
    made: list[str] = []
    origin = start
    while origin <= end:
        made += _forecast_at(store, origin, "backtest", [chosen])
        origin += timedelta(days=1)
    return made


@dataclass(frozen=True)
class EffectForecasts:
    """What ``make_effect_forecasts`` did: new forecast ids, and the checks it had to skip.

    ``coarse`` holds the ids of effect checks with a rating but no known elapsed time; they
    make no forecast and ``missing`` says so with reason ``coarse_time`` (ADR-003).
    """

    made: list[str] = field(default_factory=list)
    coarse: list[str] = field(default_factory=list)
    missing: list[MissingInput] = field(default_factory=list)


def make_effect_forecasts(store: Store) -> EffectForecasts:
    """Forecast every effect check's rated scales with the effect methods (ADR-010 §2).

    One forecast per method, check and scale with a known elapsed time. Its origin is the
    exposure's occurred start and it reads only ``store.as_of(origin)``, so it knows nothing
    logged after the exposure. The window is the instant of the check. Forecasts are frozen:
    a (method, version, target, origin, window) that already exists is skipped (hard rule 4).
    """
    effect_ids = [f"effect.{scale}.at_check" for scale in SCALES]
    have = {
        (f.method, f.method_version, f.target, f.origin, f.window_start)
        for tid in effect_ids
        for f in store.forecasts(target=tid, mode="prospective")
    }
    roster = [m for m in methods() if isinstance(m, EffectMethod)]
    result = EffectForecasts()
    with store.transaction():
        for row in check_rows(store):
            origin = row.exposure.occurred_start
            for scale in SCALES:
                if row.reading(scale) is None:
                    continue
                if row.elapsed is None:
                    if row.check.entry_id not in result.coarse:
                        result.coarse.append(row.check.entry_id)
                    continue
                tgt = target(f"effect.{scale}.at_check")
                view = store.as_of(origin)
                for method in roster:
                    if (
                        method.name,
                        method.version,
                        tgt.id,
                        origin,
                        row.check.occurred_start,
                    ) in have:
                        continue
                    made = method.forecast_check(view, origin, row, tgt)
                    result.made.append(
                        store.put_forecast(
                            made.method,
                            made.method_version,
                            made.target,
                            made.window_start,
                            made.window_end,
                            origin,
                            "prospective",
                            made.distribution,
                            made.input_report.to_json(),
                        )
                    )
    if result.coarse:
        result.missing.append(MissingInput("effect_check", "coarse_time", 0.0))
    return result


def _combine(tgt: Target, parts: list[tuple[float, dict[str, Any]]]) -> dict[str, Any]:
    """The weighted mixture (gaussian) or average (categorical) of component forecasts."""
    if tgt.dist == "categorical":
        probs = dict.fromkeys(tgt.labels, 0.0)
        for w, dist in parts:
            for label, p in dist["probs"].items():
                probs[label] = probs.get(label, 0.0) + w * p
        return {"type": "categorical", "probs": probs}
    components = [{"w": w, "mu": d["mu"], "sigma": d["sigma"]} for w, d in parts]
    return {"type": "mixture", "components": components}


def _ensemble_report(parts: list[tuple[float, dict[str, Any]]]) -> dict[str, Any]:
    """The heaviest component's report, with confidence averaged by weight."""
    heaviest = max(parts, key=lambda p: p[0])[1]
    confidence = sum(w * r["confidence"] for w, r in parts)
    basis = "data" if any(r["basis"] == "data" for _, r in parts) else "prior"
    return {**heaviest, "confidence": min(max(confidence, 0.0), 1.0), "basis": basis}


def _ensemble(store: Store, origin: datetime, mode: str, now: datetime) -> list[str]:
    """Record the ensemble for each target at ``origin`` from the stored component forecasts."""
    registered = {m.name: m.version for m in methods()}
    at_origin = [f for f in store.forecasts(mode=mode) if f.origin == origin]
    made: list[str] = []
    for tgt_id in sorted({f.target for f in at_origin if not is_effect(f.target)}):
        tgt = target(tgt_id)
        if any(f.method == ENSEMBLE and f.target == tgt_id for f in at_origin):
            continue
        weights = current_weights(store, tgt_id)
        chosen = {
            f.method: f
            for f in at_origin
            if f.target == tgt_id
            and f.method in weights
            and registered.get(f.method) == f.method_version
        }
        if not chosen:
            continue
        total = sum(weights[m] for m in chosen)
        parts = [(weights[m] / total, f) for m, f in sorted(chosen.items())]
        first = parts[0][1]
        if mode == "prospective" and first.window_start <= now:
            continue
        made.append(
            store.put_forecast(
                ENSEMBLE,
                ENSEMBLE_VERSION,
                tgt_id,
                first.window_start,
                first.window_end,
                origin,
                mode,
                _combine(tgt, [(w, f.distribution) for w, f in parts]),
                _ensemble_report([(w, f.input_report) for w, f in parts]),
            )
        )
    return made


def ensemble_today(store: Store, now: datetime) -> list[dict[str, Any]]:
    """The ensemble forecast of each target at today's origin (04:00 local), as stored."""
    zone = local_zone(store, now)
    day = origin_day(now, zone)
    origin = datetime.combine(day, DAY_START, zone)
    found = [f for f in store.forecasts(method=ENSEMBLE, mode="prospective") if f.origin == origin]
    return [
        {
            "target": f.target,
            "origin": f.origin,
            "window_start": f.window_start,
            "window_end": f.window_end,
            "distribution": f.distribution,
            "input_report": f.input_report,
        }
        for f in found
    ]


def _scores(tgt: Target, distribution: dict[str, Any], observed: float | str) -> dict[str, Any]:
    if distribution["type"] == "gaussian":
        mu, sigma, y = distribution["mu"], distribution["sigma"], float(observed)
        return {
            "log_score": scoring.gaussian_log_score(mu, sigma, y),
            "crps": scoring.gaussian_crps(mu, sigma, y),
            "pit": scoring.gaussian_pit(mu, sigma, y),
        }
    if distribution["type"] == "mixture":
        return {"log_score": scoring.mixture_log_score(distribution["components"], float(observed))}
    if distribution["type"] == "categorical":
        return {"log_score": scoring.categorical_log_score(distribution["probs"], str(observed))}
    raise ValueError(f"unknown distribution type {distribution['type']!r} for {tgt.id}")


def resolved(store: Store, now: datetime) -> list[StoredForecast]:
    """Forecasts whose window had ended by ``now``, in the order they were made."""
    _aware(now)
    return store.forecasts(window_end_before=now + _TINY)


def score_forecasts(store: Store, forecasts: Iterable[StoredForecast]) -> int:
    """Score each forecast that is unscored, stale or whose outcome changed.

    Observations come from the current view, so corrections count. A scored forecast
    whose outcome is no longer known gets a withdrawal row (``observed`` None); a
    stale withdrawal is written afresh. Returns the number of score rows written.
    """
    written = 0
    with store.transaction():
        for forecast in forecasts:
            try:
                tgt = target(forecast.target)
            except KeyError:
                continue
            observed, _ = observe(store, tgt, (forecast.window_start, forecast.window_end))
            latest = store.latest_score(forecast.forecast_id)
            if latest is None and observed is None:
                continue
            if latest is not None and not latest.stale and latest.observed == observed:
                continue
            values = (
                {"log_score": 0.0}  # filler: the column is NOT NULL
                if observed is None
                else _scores(tgt, forecast.distribution, observed)
            )
            store.put_score(forecast.forecast_id, observed, engine_version=ENGINE_VERSION, **values)
            written += 1
    return written


def score_due(store: Store, now: datetime) -> int:
    """Score every resolved forecast that is unscored, stale or whose outcome changed.

    Returns the number of score rows written.
    """
    return score_forecasts(store, resolved(store, now))
