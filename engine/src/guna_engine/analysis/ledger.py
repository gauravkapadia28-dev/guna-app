"""The forecast ledger: make forecasts at origins, freeze them, score them once resolved
(ADR-004 §3, "Forecast ledger" and "Scoring").

- ``make_forecasts`` runs every registered method on every target it serves, reading
  only ``store.as_of(origin)``, so a forecast uses nothing logged after its origin.
  Forecasts are frozen (hard rule 4); a repeat call skips what already exists.
- ``score_due`` scores forecasts whose window has ended, against the current view, so
  corrections count. A changed observation adds a new score row; old rows stay. A
  window with nothing known stays unscored, never scored as a miss (ADR-003).
- ``backtest`` replays daily origins for one method with ``mode="backtest"``.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Iterable
from datetime import datetime, timedelta
from typing import Any

from .. import __version__ as ENGINE_VERSION
from ..store import Store
from . import scoring
from .methods import Method, get_method, methods
from .targets import Target, observe, target

MODES = ("prospective", "backtest")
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


def _forecast_at(store: Store, origin: datetime, mode: str, roster: Iterable[Method]) -> list[str]:
    if mode not in MODES:
        raise ValueError(f"mode must be one of {MODES}")
    _aware(origin)
    now = store._now()
    if origin > now:
        raise ValueError("an origin can't be in the future")
    view = store.as_of(origin)
    done = _existing(store, origin, mode)
    made: list[str] = []
    with store.transaction():
        for method in roster:
            for target_id in method.targets:
                if (method.name, method.version, target_id) in done:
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
    return made


def make_forecasts(store: Store, origin: datetime, mode: str = "prospective") -> list[str]:
    """Forecast every target of every registered method at ``origin``; return new ids.

    Idempotent: a (method, version, target, origin, mode) that already has a forecast is
    skipped. A prospective forecast whose window has already opened is not made: that
    would be a backtest, which ``backtest`` labels as one.
    """
    return _forecast_at(store, origin, mode, methods())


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


def _scores(tgt: Target, distribution: dict[str, Any], observed: float | str) -> dict[str, Any]:
    if distribution["type"] == "gaussian":
        mu, sigma, y = distribution["mu"], distribution["sigma"], float(observed)
        return {
            "log_score": scoring.gaussian_log_score(mu, sigma, y),
            "crps": scoring.gaussian_crps(mu, sigma, y),
            "pit": scoring.gaussian_pit(mu, sigma, y),
        }
    if distribution["type"] == "categorical":
        return {"log_score": scoring.categorical_log_score(distribution["probs"], str(observed))}
    raise ValueError(f"unknown distribution type {distribution['type']!r} for {tgt.id}")


def score_due(store: Store, now: datetime) -> int:
    """Score every resolved forecast that is unscored, stale or whose outcome changed.

    Returns the number of score rows written.
    """
    _aware(now)
    written = 0
    with store.transaction():
        for forecast in store.forecasts(window_end_before=now + _TINY):
            try:
                tgt = target(forecast.target)
            except KeyError:
                continue
            observed, _ = observe(store, tgt, (forecast.window_start, forecast.window_end))
            if observed is None:
                continue
            latest = store.latest_score(forecast.forecast_id)
            if latest is not None and not latest.stale and latest.observed == observed:
                continue
            store.put_score(
                forecast.forecast_id,
                observed,
                engine_version=ENGINE_VERSION,
                **_scores(tgt, forecast.distribution, observed),
            )
            written += 1
    return written
