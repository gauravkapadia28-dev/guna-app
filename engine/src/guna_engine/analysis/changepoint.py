"""Bayesian online change-point detection, the slow layer (ADR-004 §3, stage 3).

Adams & MacKay (2007), *Bayesian Online Changepoint Detection*,
https://arxiv.org/abs/0710.3742. Daily values are Gaussian with unknown mean and
variance inside a run, with a conjugate Normal-Inverse-Gamma prior, so each run
length predicts with a Student-t. A change point has the constant hazard ``H``.

Run length ``r`` on day ``t`` means the current run began on day ``t - r``. A ``None``
day applies the change-point step only, with no likelihood: a gap is unknown, never
zero (ADR-003). The hazard, the threshold and the look-back are ours
(engine/docs/changepoint.md). Nothing is stored or notified.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import math
from collections.abc import Iterator, Sequence
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from typing import Any

from ..coverage import InputReport, MissingInput, UsedInput
from ..store import StoreView
from .targets import Target, day_window, history, local_zone, origin_day, target

#: Chance per day that a new run begins (ours: about one change a month).
HAZARD = 1 / 30
#: Longer runs are merged into the last bucket.
MAX_RUN = 365
#: Local days a reading looks over.
WINDOW_DAYS = 120
#: A change is listed when this probable (ours).
THRESHOLD = 0.5
#: Days after a candidate day at which it is judged (ours).
JUDGE_AFTER = 7
#: Fewer known days than this and a reading names no run, as the baselines give the prior.
MIN_KNOWN = 3

#: The series a reading can be asked for, and the target that defines each one's days.
SERIES = {"phase": "phase.next_day", "sleep_hours": "sleep_hours.night"}
#: ``phase`` is categorical as a target, so its catalogue range is stated here.
_PHASE_RANGE = (-4.0, 4.0)


@dataclass(frozen=True)
class NIG:
    """Normal-Inverse-Gamma parameters: a prior, or what one run has learned."""

    mu0: float
    beta0: float
    kappa0: float = 1.0
    alpha0: float = 1.0

    def update(self, x: float) -> NIG:
        """The posterior after one observation."""
        kappa = self.kappa0 + 1.0
        return NIG(
            mu0=(self.kappa0 * self.mu0 + x) / kappa,
            beta0=self.beta0 + self.kappa0 * (x - self.mu0) ** 2 / (2.0 * kappa),
            kappa0=kappa,
            alpha0=self.alpha0 + 0.5,
        )

    @property
    def nu(self) -> float:
        """Degrees of freedom of the Student-t predictive."""
        return 2.0 * self.alpha0

    @property
    def scale2(self) -> float:
        """Squared scale of the Student-t predictive."""
        return self.beta0 * (self.kappa0 + 1.0) / (self.alpha0 * self.kappa0)

    def log_predictive(self, x: float) -> float:
        """Log density of ``x`` under the Student-t predictive."""
        nu, scale2 = self.nu, self.scale2
        return (
            math.lgamma((nu + 1.0) / 2.0)
            - math.lgamma(nu / 2.0)
            - 0.5 * math.log(nu * math.pi * scale2)
            - (nu + 1.0) / 2.0 * math.log1p((x - self.mu0) ** 2 / (nu * scale2))
        )


def range_prior(lo: float, hi: float) -> NIG:
    """The prior for a field with this range: midpoint, and ``beta0 = (span / 4)^2``."""
    return NIG(mu0=(lo + hi) / 2.0, beta0=((hi - lo) / 4.0) ** 2)


def _steps(
    values: Sequence[float | None], prior: NIG, hazard: float, max_run: int
) -> Iterator[tuple[list[float], list[NIG]]]:
    """Each day's run-length posterior, and each run's parameters before that day's value."""
    if not 0.0 < hazard < 1.0:
        raise ValueError("hazard must be between 0 and 1")
    if max_run < 1:
        raise ValueError("max_run must be at least 1")
    probs: list[float] = []
    learned: list[NIG] = []
    for value in values:
        if probs:
            total = sum(probs)
            probs = [hazard * total, *((1.0 - hazard) * p for p in probs)]
        else:
            probs = [1.0]
        before = [prior, *learned]
        if len(probs) > max_run + 1:
            last = probs.pop()
            # The merged bucket keeps the parameters of its likelier member.
            if last > probs[-1]:
                before[-2] = before[-1]
            probs[-1] += last
            before.pop()
        if value is not None:
            logs = [
                math.log(p) + run.log_predictive(value) if p > 0 else -math.inf
                for p, run in zip(probs, before, strict=True)
            ]
            top = max(logs)
            probs = [math.exp(v - top) for v in logs]
        total = sum(probs)
        probs = [p / total for p in probs]
        learned = before if value is None else [run.update(value) for run in before]
        yield probs, before


def run_length_posterior(
    values: Sequence[float | None], prior: NIG, hazard: float = HAZARD, max_run: int = MAX_RUN
) -> list[list[float]]:
    """One posterior over run lengths per day (Adams & MacKay 2007, algorithm 1).

    Row ``t`` has an entry for each run length ``0 .. min(t, max_run)`` and sums to 1.
    """
    return [probs for probs, _ in _steps(values, prior, hazard, max_run)]


def next_moments(
    values: Sequence[float | None], prior: NIG, hazard: float = HAZARD, max_run: int = MAX_RUN
) -> tuple[float, float]:
    """Mean and variance of the run-length mixture for the day after ``values``.

    Each run's Student-t has variance ``scale^2 nu / (nu - 2)``; at ``nu <= 2``, where
    that is infinite, ``3 scale^2`` stands in (ours).
    """
    probs, runs = [1.0], [prior]
    for probs, runs in _steps([*values, None], prior, hazard, max_run):
        pass
    mean = second = 0.0
    for p, run in zip(probs, runs, strict=True):
        factor = run.nu / (run.nu - 2.0) if run.nu > 2.0 else 3.0
        mean += p * run.mu0
        second += p * (run.scale2 * factor + run.mu0**2)
    return mean, max(second - mean**2, 0.0)


def find_changes(rows: Sequence[Sequence[float]]) -> list[tuple[int, float]]:
    """``(day index, probability)`` of each change in a posterior from ``rows``.

    Day ``d`` is judged on row ``d + JUDGE_AFTER``: the probability that the run then
    current began on ``d - 1 .. d + 1``. Day 0 is where the series starts, not a
    change. Adjacent qualifying days are one change, at the most probable of them.
    """
    found: list[tuple[int, float]] = []
    previous = None
    for day in range(1, len(rows) - JUDGE_AFTER):
        t = day + JUDGE_AFTER
        row = rows[t]
        p = sum(row[t - s] for s in range(max(day - 1, 1), day + 2) if t - s < len(row))
        if p < THRESHOLD:
            continue
        if previous == day - 1:
            if p > found[-1][1]:
                found[-1] = (day, p)
        else:
            found.append((day, p))
        previous = day
    return found


def _phase_days(
    view: StoreView, tgt: Target, now: datetime
) -> tuple[list[tuple[date, float]], InputReport]:
    """The last non-backfilled numeric ``phase_rating`` of each local day up to ``now``."""
    zone = local_zone(view, now, tgt.kind)
    today = origin_day(now, zone)
    first = today - timedelta(days=WINDOW_DAYS - 1)
    entries = view.current(tgt.kind, day_window(tgt, first, zone)[0], now)
    daily: dict[date, tuple[datetime, float, str]] = {}
    for entry in entries:
        value = entry.payload.get("phase")
        middle = entry.occurred_start + (entry.occurred_end - entry.occurred_start) / 2
        if entry.backfilled or middle > now:
            continue
        if isinstance(value, bool) or not isinstance(value, int | float):
            continue
        lo, hi = _PHASE_RANGE
        day = origin_day(middle, zone)
        if lo <= value <= hi and day >= first and (day not in daily or middle >= daily[day][0]):
            daily[day] = (middle, float(value), entry.source)
    share = len(daily) / WINDOW_DAYS
    used = [UsedInput(tgt.kind, sorted({d[2] for d in daily.values()}), share)] if daily else []
    gaps = WINDOW_DAYS - len(daily)
    missing = [MissingInput(tgt.kind, "not_logged", gaps * 24.0)] if gaps else []
    report = InputReport(used, missing, share, "data" if used else "prior")
    return [(day, daily[day][1]) for day in sorted(daily)], report


def change_points(view: StoreView, now: datetime, series: str) -> dict[str, Any]:
    """The current run and the recent changes of ``series``, over ``WINDOW_DAYS`` days.

    ``series`` is a key of ``SERIES``; anything else raises ``ValueError``. The days run
    from the first known one to today (``phase``) or the last ended night
    (``sleep_hours``). With fewer than ``MIN_KNOWN`` known days ``current_run`` is
    ``None`` and no change is listed.
    """
    if series not in SERIES:
        raise ValueError(f"series must be one of {', '.join(SERIES)}")
    tgt = target(SERIES[series])
    zone = local_zone(view, now, tgt.kind)
    if series == "phase":
        known, report = _phase_days(view, tgt, now)
        last = origin_day(now, zone)
        prior = range_prior(*_PHASE_RANGE)
    else:
        past = history(view, tgt, now, days=WINDOW_DAYS)
        known = [(day, float(value)) for day, value in past.days]
        report = past.input_report
        last = origin_day(now, zone) - timedelta(days=1)
        if day_window(tgt, last, zone)[1] > now:
            last -= timedelta(days=1)
        prior = range_prior(tgt.lo, tgt.hi)
    current_run = None
    changes: list[dict[str, Any]] = []
    if len(known) >= MIN_KNOWN:
        first = known[0][0]
        by_day = dict(known)
        length = (max(last, known[-1][0]) - first).days + 1
        values = [by_day.get(first + timedelta(days=i)) for i in range(length)]
        rows = run_length_posterior(values, prior)
        run = max(range(len(rows[-1])), key=rows[-1].__getitem__)
        current_run = {
            "started": (first + timedelta(days=length - 1 - run)).isoformat(),
            "probability": rows[-1][run],
        }
        changes = [
            {"day": (first + timedelta(days=day)).isoformat(), "probability": min(p, 1.0)}
            for day, p in find_changes(rows)
        ]
    return {
        "series": series,
        "current_run": current_run,
        "changes": changes,
        "input_report": report.to_json(),
    }
