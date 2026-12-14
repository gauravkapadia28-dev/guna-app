"""The background analysis run: a priority queue worked in short steps (ADR-004 §5).

``run(store, now, budget_ms, allow_heavy, max_priority)`` does as much as fits in
``budget_ms``, in this order. Each step has a priority (ADR-004 §5a, #341): 1 recompute,
2 forecasts due, 3 score, 4 refit, 5 heavy. Work above ``max_priority`` (default 4; 5 with
``allow_heavy``) is skipped, and its backlog is still reported in ``backlog["by_priority"]``:

0. changed reference data (a rule file whose hash is new, ADR-006 §8, #174) marks derived
   results stale from the beginning: forecasts are rescored as for an edit to the earliest
   entry, the sitting checks and the parameter fits are redone, and claims for new rules are
   registered. Entries, forecasts made, offered sets and offer probabilities stay as they are;
   a first recording of the files marks nothing. Claim evidence is recomputed by running the
   monthly check (step 5) again, whatever the month;
1. recompute what an edit to the past marked: forecasts whose windows end after the
   earliest change since the last run are rescored (new rows; old ones stay), and the
   sitting checks are redone when a food entry changed (#139);
2. make today's forecasts (04:00 local origin), if not made, and one forecast per effect
   check with a known elapsed time (``ledger.make_effect_forecasts``, ADR-010 §2);
3. score resolved forecasts (new ones, and any whose score is stale), then update
   weights and states;
4. refit methods whose inputs changed (a hook; methods with a ``refit`` plug in later),
   fit the ledger's parameters once a local day (``analysis.fits``, one sweep per chunk so a
   run can stop and resume, three sweeps a day), fit the felt-fade parameters of items with
   effect checks (``fits.fit_felt``, ADR-010 §2), and redo the sitting checks once a local day,
   which picks up dish changes (priority 4);
5. (priority 4) the monthly claim check (``analysis.monthly``, ADR-006 §7) at the first run in a new local
   calendar month (``schedule.monthly_due``), or after changed reference data; then, only with
   priority 5, backtests for shadow methods with fewer than 15 backtest scores, the most
   valuable method first (``heavy_value``), in 30-day slices walked backward day by day, each
   day committed before the next, so a stopped run resumes at the next day; climatology is
   replayed on the same days.

Each step is small (a batch of forecasts, one origin, one slice). A step is started only
if the time spent plus that kind of step's last duration fits the budget. Every run is
recorded in ``analysis_runs``. Prospective forecasts, comparison units and menus are never
rewritten (hard rule 4). Nothing here prompts or notifies (hard rule 3), and a missing
signal never stops a run (ADR-003).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import statistics
import time
from collections.abc import Callable
from dataclasses import asdict, dataclass, field
from datetime import date, datetime, timedelta
from typing import Any

from .. import incompatibility, knowledge
from ..store import Forecast as StoredForecast
from ..store import Store, StoreView
from ..store.common import fmt, parse
from . import claims, fits, ledger, monthly, rotation
from .methods import get_method, methods
from .schedule import monthly_due
from .targets import DAY_START, is_effect, local_zone, origin_day

#: Forecasts scored per step.
BATCH = 40
#: The most one step should take; the app calls with budgets of this size.
STEP_MS = 500
BACKTEST_SLICE = timedelta(days=30)
BACKTEST_HORIZON = timedelta(days=180)
NEEDED_BACKTESTS = rotation.MAX_BACKTEST
#: Priorities (ADR-004 §5a): 1 recompute, 2 forecasts due, 3 score, 4 refit, 5 heavy.
DEFAULT_PRIORITY = 4
HEAVY_PRIORITY = 5
#: The mean log score gap to the ensemble (nats) at which a shadow method is as far from a
#: promotion or retirement decision as the backtest count allows (ours, ADR-004 §5a.6).
PROMOTION_GAP = 0.1


def heavy_value(n_backtests: int, score_gap: float | None, threshold: float) -> float:
    """How worth a shadow method's next backtest slice is, in [0, 1] (ours, ADR-004 §5a.6).

    Closeness to a promotion or retirement decision: the backtest count against 15 and the
    score gap (method minus ensemble mean log score) against ``threshold``. An unknown gap
    earns no closeness credit (unknown, never zero).
    """
    if threshold <= 0:
        raise ValueError("threshold must be positive")
    count_term = min(1.0, abs(NEEDED_BACKTESTS - n_backtests) / NEEDED_BACKTESTS)
    gap_term = 1.0 if score_gap is None else min(1.0, abs(score_gap) / threshold)
    return 1.0 - count_term * 0.5 - gap_term * 0.5


@dataclass
class RunReport:
    """What a run did, what is left, and how long it took."""

    done: dict[str, int] = field(default_factory=dict)
    backlog: dict[str, Any] = field(default_factory=dict)
    elapsed_ms: int = 0
    stopped_by_budget: bool = False

    def to_json(self) -> dict[str, Any]:
        """JSON for the bridge and the ``analysis_runs`` table."""
        return asdict(self)


class _Budget:
    """Time spent so far, and whether the next step of a kind still fits."""

    def __init__(self, budget_ms: int, clock: Callable[[], float]) -> None:
        self.budget = budget_ms / 1000.0
        self.clock = clock
        self.start = clock()
        self.last: dict[str, float] = {}
        self.stopped = False

    def spent(self) -> float:
        return self.clock() - self.start

    def allows(self, kind: str) -> bool:
        spent = self.spent()
        fits = spent < self.budget and spent + self.last.get(kind, 0.0) <= self.budget
        if not fits:
            self.stopped = True
        return fits

    def step(self, kind: str, work: Callable[[], Any]) -> Any:
        began = self.clock()
        result = work()
        self.last[kind] = self.clock() - began
        return result


def today_origin(view: StoreView, now: datetime) -> datetime:
    """Today's forecast origin: 04:00 local on the forecasting day ``now`` falls in."""
    zone = local_zone(view, now)
    return datetime.combine(origin_day(now, zone), DAY_START, zone)


def _earliest_change(store: Store) -> datetime | None:
    last = store.last_run()
    if last is None:
        return None
    marks = [store.earliest_change_since(last.started_at)]
    pending = last.report.get("pending_since")
    if pending:
        marks.append(parse(pending))
    found = [m for m in marks if m is not None]
    return min(found) if found else None


def _scored_through(store: Store) -> datetime | None:
    last = store.last_run()
    if last is None or not last.report.get("scored_through"):
        return None
    return parse(last.report["scored_through"])


def _beginning(store: Store) -> datetime | None:
    """The earliest confirmed entry's occurred time: where a reference change reaches back to."""
    row = store.connection.execute(
        "SELECT MIN(occurred_start) FROM entry_versions WHERE confirmed = 1"
    ).fetchone()
    return None if row is None or row[0] is None else parse(row[0])


def _knowledge_changed(store: Store) -> bool:
    """Whether reference data changed since the last run, or a run left its re-scoring unfinished."""
    last = store.last_run()
    if last is None:
        return False  # nothing was derived yet; the first run computes from the current files
    if last.report.get("knowledge_pending"):
        return True
    return knowledge.changed_since(store.knowledge_versions(), last.started_at)


def _food_changed(store: Store) -> bool:
    """Whether the sitting checks are marked: a food entry changed, or a run left them."""
    last = store.last_run()
    if last is None:
        return False
    if last.report.get("sittings_pending"):
        return True
    row = store.connection.execute(
        "SELECT 1 FROM entry_versions WHERE kind = 'food' AND confirmed = 1"
        " AND logged_at > ? LIMIT 1",
        (fmt(last.started_at),),
    ).fetchone()
    return row is not None


def _forecasts_made(store: Store, origin: datetime) -> bool:
    """Whether any prospective forecast exists at ``origin``."""
    return any(f.origin == origin for f in store.forecasts(mode="prospective"))


def _sitting_checks(store: Store) -> int:
    """Redo the sitting checks; the number of versions appended."""
    counts = incompatibility.recompute(store)
    return counts["added"] + counts["updated"] + counts["withdrawn"]


def _batches(
    store: Store, budget: _Budget, kind: str, items: list[StoredForecast]
) -> tuple[int, int]:
    """Score ``items`` in batches while the budget allows; (rows written, items left)."""
    written, index = 0, 0
    while index < len(items) and budget.allows(kind):
        chunk = items[index : index + BATCH]
        written += budget.step(kind, lambda c=chunk: ledger.score_forecasts(store, c))
        index += len(chunk)
    return written, len(items) - index


def _mean_gap(own: dict[Any, float], ensemble: dict[Any, float]) -> float | None:
    """Mean log score of ``own`` minus the ensemble's on the days both were scored."""
    common = own.keys() & ensemble.keys()
    if not common:
        return None
    return statistics.fmean(own[k] for k in common) - statistics.fmean(ensemble[k] for k in common)


def _needs_backtests(store: Store) -> list[str]:
    """Shadow methods (current version) with fewer than 15 scored backtests on any target.

    Ordered by ``heavy_value`` descending, then by the oldest last backtest (a method never
    replayed comes first).
    """
    registered = {m.name: m.version for m in methods()}
    series: dict[str, Any] = {}
    counts: dict[str, int] = {}
    gaps: dict[str, list[float]] = {}
    for state in store.latest_method_states():
        name = state.method
        if state.state != "shadow" or registered.get(name) != state.method_version:
            continue
        if is_effect(state.target):
            continue  # effect checks are forecast as they are logged; there is nothing to replay
        if state.target not in series:
            series[state.target] = rotation.scored_series(store, state.target)
        found = series[state.target]
        own = found.get((name, state.method_version), {})
        scored = sum(1 for _, mode in own if mode == "backtest")
        if scored >= NEEDED_BACKTESTS:
            continue
        counts[name] = min(counts.get(name, scored), scored)
        ensemble = max(
            (s for (m, _), s in found.items() if m == rotation.ENSEMBLE),
            key=lambda s: len(s.keys() & own.keys()),
            default={},
        )
        gap = _mean_gap(own, ensemble)
        if gap is not None:
            gaps.setdefault(name, []).append(gap)
        else:
            gaps.setdefault(name, [])

    def order(name: str) -> tuple[float, float]:
        known = gaps.get(name, [])
        gap = statistics.fmean(known) if known else None
        made = [
            f.made_at.timestamp()
            for f in store.forecasts(method=name, mode="backtest")
            if f.method_version == registered[name]
        ]
        value = heavy_value(counts[name], gap, PROMOTION_GAP)
        return -value, max(made) if made else float("-inf")

    return sorted(counts, key=order)


def _backtest_slice(store: Store, name: str, now: datetime) -> int:
    """Replay the next 30 days back for one method and climatology; score them.

    Days are replayed newest first and each day is committed before the next, so the
    earliest stored origin is the frontier of a contiguous run of days: the next slice (or
    the rest of this one, after an interruption) starts just before it and never redoes a
    stored day (ADR-004 §5a.5, #341).
    """
    method = get_method(name)
    earlier = [f.origin for f in store.forecasts(method=name, mode="backtest")]
    end = (min(earlier) if earlier else today_origin(store, now)) - timedelta(days=1)
    if end < now - BACKTEST_HORIZON:
        return 0
    start = end - BACKTEST_SLICE + timedelta(days=1)
    reference = get_method(rotation.REFERENCE)
    made: list[str] = []
    day = end
    while day >= start:
        made += ledger.backtest(store, method, day, day)
        if name != rotation.REFERENCE:
            made += ledger.backtest(store, reference, day, day)
        day -= timedelta(days=1)
    wanted, scored = set(made), store.latest_scores()
    replayed = [  # also days an interrupted slice stored but did not get to score
        f
        for f in store.forecasts(mode="backtest")
        if f.forecast_id in wanted
        or (f.method in (name, rotation.REFERENCE) and f.forecast_id not in scored)
    ]
    ledger.score_forecasts(store, replayed)
    return len(made)


def run(
    store: Store,
    now: datetime,
    budget_ms: int,
    allow_heavy: bool = False,
    clock: Callable[[], float] = time.monotonic,
    max_priority: int | None = None,
) -> RunReport:
    """Work through the priorities within ``budget_ms`` and record the run.

    ``max_priority`` (1 to 5) skips work above it and reports that work's backlog; it
    defaults to 4, or 5 with ``allow_heavy`` (which always means 5).
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    if budget_ms <= 0:
        raise ValueError("budget_ms must be positive")
    if max_priority is not None and (
        isinstance(max_priority, bool) or not 1 <= max_priority <= HEAVY_PRIORITY
    ):
        raise ValueError("max_priority must be a whole number from 1 to 5")
    if allow_heavy:
        level = HEAVY_PRIORITY
    else:
        level = DEFAULT_PRIORITY if max_priority is None else max_priority
    budget = _Budget(budget_ms, clock)
    started_at = store._now()
    kinds = ("recomputed", "sittings", "forecasts_made", "scored", "states_written")
    done = dict.fromkeys(
        (*kinds, "refits", "fits", "backtests", "claims_registered", "claims_checked"), 0
    )
    backlog: dict[str, Any] = dict.fromkeys(
        ("recompute", "forecasts_due", "unscored", "backtests"), 0
    )
    pending4 = 0  # priority-4 items skipped by ``max_priority`` or the budget

    # 1. Edits to the past.
    earliest = _earliest_change(store)
    knowledge_marked = _knowledge_changed(store)
    carried = bool(store.last_run() and store.last_run().report.get("knowledge_pending"))
    if knowledge_marked:
        beginning = None if carried else _beginning(store)  # a carried mark rides pending_since
        if beginning is not None:
            earliest = beginning if earliest is None else min(earliest, beginning)
        done["claims_registered"] = len(claims.register_claims(store, now))  # idempotent
    resolved = ledger.resolved(store, now)
    pending_since = None
    if earliest is not None:
        marked = [f for f in resolved if f.window_end > earliest]
        done["recomputed"], backlog["recompute"] = _batches(store, budget, "recompute", marked)
        if backlog["recompute"]:
            pending_since = earliest
    origin = today_origin(store, now)
    today = origin.date().isoformat()
    last = store.last_run()
    sittings_day = last.report.get("sittings_day") if last else None
    sittings_marked = knowledge_marked or _food_changed(store)
    if sittings_marked and budget.allows("sittings"):
        done["sittings"] = budget.step("sittings", lambda: _sitting_checks(store))
        sittings_day, sittings_marked = today, False

    # 2. Today's forecasts.
    if origin > started_at:
        pass  # the store clock is behind ``now``; today's origin hasn't come for it yet
    elif level < 2:
        backlog["forecasts_due"] = 0 if _forecasts_made(store, origin) else 1
    elif budget.allows("forecast"):
        made = budget.step("forecast", lambda: ledger.make_forecasts(store, origin))
        done["forecasts_made"] = len(made)
    else:
        backlog["forecasts_due"] = 1

    # 2b. One forecast per effect check, made at its exposure (ADR-010 §2).
    if level >= 2 and budget.allows("effect_forecast"):
        made_effect = budget.step("effect_forecast", lambda: ledger.make_effect_forecasts(store))
        done["forecasts_made"] += len(made_effect.made)
        resolved = ledger.resolved(store, now) if made_effect.made else resolved

    # 3. Score what resolved, then weights and states.
    through = _scored_through(store)
    scores = store.latest_scores()
    stale = store.stale_score_ids()
    unscored = [
        f
        for f in resolved
        if f.forecast_id in stale
        or (
            (through is None or f.window_end > through or is_effect(f.target))
            and f.forecast_id not in scores
        )
    ]
    if level >= 3:
        done["scored"], backlog["unscored"] = _batches(store, budget, "score", unscored)
    else:
        backlog["unscored"] = len(unscored)
    scored_through = through if backlog["unscored"] else now
    if level >= 3 and budget.allows("rotation"):
        done["states_written"] = len(budget.step("rotation", lambda: rotation.update(store, now)))

    # 4. Refits (no method caches a fit yet).
    for method in methods() if level >= 4 else ():
        refit = getattr(method, "refit", None)
        if refit is not None and budget.allows("refit"):
            budget.step("refit", lambda r=refit: r(store, earliest))
            done["refits"] += 1
    fit_day = last.report.get("fit_day") if last else None
    fit_sweeps = last.report.get("fit_sweeps", 0) if last else 0
    if fit_day != today or (knowledge_marked and not carried):
        fit_sweeps = 0
    began = fit_sweeps
    while (
        level >= 4
        and fit_sweeps < fits.SWEEPS
        and origin <= started_at
        and not budget.stopped
        and budget.allows("fit")
    ):
        try:
            result = budget.step("fit", lambda: fits.fit_sweep(store, origin))
        except ImportError:
            break  # numpy didn't load: the measurement model can't be scored; try tomorrow
        fit_sweeps += 1
        done["fits"] += 1
        if result.released == 0:
            fit_sweeps = fits.SWEEPS  # nothing released: more sweeps would change nothing
    if origin <= started_at and fit_sweeps < fits.SWEEPS and (level < 4 or budget.stopped):
        pending4 += 1
    if fit_sweeps > began or (fit_day == today and (carried or not knowledge_marked)):
        fit_day = today
    else:
        fit_sweeps = last.report.get("fit_sweeps", 0) if last else 0
    if level >= 4 and not budget.stopped and budget.allows("felt_fit"):
        budget.step("felt_fit", lambda: fits.fit_felt(store))
    if sittings_day != today:
        if level >= 4 and not budget.stopped and budget.allows("sittings"):
            done["sittings"] += budget.step("sittings", lambda: _sitting_checks(store))
            sittings_day, sittings_marked = today, False
        else:
            pending4 += 1

    # 5. The monthly claim check, then heavy work only when allowed (nightly, on the charger).
    local_today = now.astimezone(local_zone(store, now)).date()
    claims_day = last.report.get("claims_day") if last else None
    claims_pending = bool(last and last.report.get("claims_pending")) or knowledge_marked
    due = claims_pending or monthly_due(
        date.fromisoformat(claims_day) if claims_day else None, local_today
    )
    if due:
        if level >= 4 and not budget.stopped and budget.allows("claims"):
            checked = budget.step("claims", lambda: monthly.monthly_check(store, now))
            done["claims_checked"] = checked["claims"]
            claims_day, claims_pending = local_today.isoformat(), False
        else:
            pending4 += 1

    needing = _needs_backtests(store)
    if level >= HEAVY_PRIORITY:
        for name in list(needing):
            if not budget.allows("backtest"):
                break
            replayed = budget.step("backtest", lambda n=name: _backtest_slice(store, n, now))
            done["backtests"] += replayed
            if replayed == 0:
                needing.remove(name)  # nothing left to replay within the horizon
    backlog["backtests"] = len(needing)
    backlog["by_priority"] = {
        "1": backlog["recompute"] + int(sittings_marked),
        "2": backlog["forecasts_due"],
        "3": backlog["unscored"],
        "4": pending4,
        "5": backlog["backtests"],
    }

    report = RunReport(
        done=done,
        backlog=backlog,
        elapsed_ms=round(budget.spent() * 1000),
        stopped_by_budget=budget.stopped,
    )
    stored = {
        **report.to_json(),
        "pending_since": fmt(pending_since) if pending_since else None,
        "scored_through": fmt(scored_through) if scored_through else None,
        "sittings_day": sittings_day,
        "sittings_pending": sittings_marked,
        "fit_day": fit_day,
        "fit_sweeps": fit_sweeps,
        "claims_day": claims_day,
        "claims_pending": claims_pending,
        "knowledge_pending": knowledge_marked
        and (fit_day != today or fit_sweeps < fits.SWEEPS or sittings_marked),
    }
    with store.transaction():
        store.put_run(started_at, stored)
    return report
