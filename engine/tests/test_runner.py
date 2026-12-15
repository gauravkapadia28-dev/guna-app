"""The background analysis runner (#80, ADR-004 §5). Synthetic data only."""

from __future__ import annotations

import json
import sqlite3
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.analysis import ledger, rotation, runner
from guna_engine.analysis.methods.ledger import LEDGER_METHODS
from guna_engine.backup import mark_stale
from guna_engine.store import SCHEMA_VERSION, Store
from guna_engine.store.schema import MIGRATIONS

D0 = datetime(2032, 5, 1, tzinfo=UTC)
DAY = timedelta(days=1)
H = timedelta(hours=1)


class Clock:
    def __init__(self) -> None:
        self.now = D0

    def __call__(self) -> datetime:
        return self.now


class Ticker:
    """A fake monotonic clock that advances ``step`` seconds per reading."""

    def __init__(self, step: float = 0.0) -> None:
        self.t = 0.0
        self.step = step

    def __call__(self) -> float:
        self.t += self.step
        return self.t


@pytest.fixture
def clock() -> Clock:
    return Clock()


@pytest.fixture
def store(clock):
    s = Store(":memory:", clock=clock)
    yield s
    s.close()


def mood(store: Store, day: int, value: int, hour: int = 10) -> str:
    at = D0 + day * DAY + hour * H
    return store.record(
        "mood_moment", {"mood": value, "energy": 0}, at, "exact", "manual", "UTC"
    ).entry_id


def run(store: Store, clock: Clock, budget_ms: int = 60_000, **kw) -> runner.RunReport:
    return runner.run(store, clock.now, budget_ms, clock=kw.pop("ticker", Ticker()), **kw)


def test_an_empty_store_gives_zero_counts_and_records_the_run(store, clock):
    report = run(store, clock)
    assert report.done["scored"] == 0 and report.done["recomputed"] == 0
    # The ledger variants, dlr, kalman_level, bocpd, agni, gunas and high_pitta start in shadow,
    # so each needs backtests.
    shadows = len(LEDGER_METHODS) + 6  # and dlr, kalman_level, bocpd, agni, gunas, high_pitta
    assert report.backlog == {
        "recompute": 0,
        "forecasts_due": 0,
        "unscored": 0,
        "backtests": shadows,
        "by_priority": {"1": 0, "2": 0, "3": 0, "4": 0, "5": shadows},
    }
    assert store.last_run().report["done"] == report.done


def test_priorities_run_in_order(store, clock, monkeypatch):
    calls: list[str] = []
    real_score = ledger.score_forecasts

    def score(s, forecasts):
        calls.append("score")
        return real_score(s, forecasts)

    def make(s, origin):
        calls.append("forecast")
        return []

    monkeypatch.setattr(ledger, "score_forecasts", score)
    monkeypatch.setattr(ledger, "make_forecasts", make)
    monkeypatch.setattr(runner.rotation, "update", lambda s, now: calls.append("rotation") or [])
    run(store, clock)  # first run: nothing to recompute
    assert calls == ["forecast", "rotation"]


def test_a_daily_cycle_forecasts_then_scores(store, clock):
    for day in (1, 2, 3, 4):
        clock.now = D0 + day * DAY + 11 * H
        mood(store, day, day % 3)
    clock.now = D0 + 5 * DAY + 5 * H
    first = run(store, clock)
    assert first.done["forecasts_made"] > 0
    clock.now = D0 + 6 * DAY + 11 * H
    mood(store, 6, 1)
    clock.now = D0 + 7 * DAY + 5 * H
    second = run(store, clock)
    # New outcomes since the last run are picked up by the recompute step.
    assert second.done["recomputed"] + second.done["scored"] >= 1
    assert second.done["forecasts_made"] > 0
    assert second.backlog["unscored"] == 0


def test_an_edit_to_a_past_outcome_is_rescored_on_the_next_run(store, clock):
    for day in (1, 2, 3):
        clock.now = D0 + day * DAY + 11 * H
        mood(store, day, 0)
    clock.now = D0 + 4 * DAY + 5 * H
    run(store, clock)
    clock.now = D0 + 5 * DAY + 11 * H
    outcome = mood(store, 5, 2)
    clock.now = D0 + 6 * DAY + 5 * H
    run(store, clock)
    clock.now += H
    store.edit(outcome, {"payload": {"mood": -2, "energy": 0}})
    report = run(store, clock)
    assert report.done["recomputed"] >= 1
    rows = store.connection.execute("SELECT COUNT(*) FROM forecast_scores").fetchone()[0]
    assert rows > report.done["recomputed"]  # the old scores stay


def scored_day_5(store: Store, clock: Clock) -> str:
    """Forecast on day 4, log day 5's mood and score it; returns that entry's id."""
    for day in (1, 2, 3):
        clock.now = D0 + day * DAY + 11 * H
        mood(store, day, 0)
    clock.now = D0 + 4 * DAY + 5 * H
    run(store, clock)
    clock.now = D0 + 5 * DAY + 11 * H
    outcome = mood(store, 5, 2)
    clock.now = D0 + 7 * DAY + 5 * H
    run(store, clock)
    return outcome


def test_a_retracted_outcome_leaves_the_series_on_the_next_run(store, clock):
    outcome = scored_day_5(store, clock)
    before = set(store.latest_scores())
    count = "SELECT COUNT(*) FROM forecast_scores"
    rows = store.connection.execute(count).fetchone()[0]
    clock.now += H
    store.retract(outcome)
    run(store, clock)
    assert set(store.latest_scores()) < before
    assert store.connection.execute(count).fetchone()[0] > rows  # the old rows stay


@pytest.mark.parametrize("retracted", [False, True])
def test_stale_scores_are_rescored_in_one_run(store, clock, retracted):
    outcome = scored_day_5(store, clock)
    if retracted:  # a withdrawal can go stale too
        clock.now += H
        store.retract(outcome)
        run(store, clock)
    clock.now += H
    assert mark_stale(store.connection, "another-version") > 0
    assert store.stale_score_ids()
    run(store, clock)
    assert store.stale_score_ids() == set()
    assert not any(score.stale for score in store.latest_scores().values())


def test_the_budget_is_respected(store, clock):
    for day in range(1, 30):
        clock.now = D0 + day * DAY + 11 * H
        mood(store, day, day % 3)
    clock.now = D0 + 2 * DAY + 5 * H
    ledger.backtest(store, "climatology", D0, D0 + 25 * DAY)  # lots to score
    ledger.backtest(store, "persistence", D0, D0 + 25 * DAY)
    clock.now = D0 + 30 * DAY + 5 * H
    # Each clock reading advances 0.1 s; a scoring step takes two readings.
    report = run(store, clock, budget_ms=500, ticker=Ticker(0.1))
    assert report.stopped_by_budget
    assert report.elapsed_ms < 1000  # fake readings tick too; no step started past 500 ms
    assert report.backlog["unscored"] > 0
    rest = run(store, clock, budget_ms=60_000)
    assert rest.backlog["unscored"] == 0
    assert rest.done["scored"] > 0


def test_a_step_that_would_overrun_is_not_started(store, clock):
    ticker = Ticker(0.0)
    budget = runner._Budget(1000, ticker)
    ticker.step = 0.3
    budget.step("x", lambda: None)  # takes 0.3 s; 0.6 s spent after it
    assert budget.allows("x") is False  # 0.6 + 0.3 > 1.0 once read
    assert budget.stopped


def test_heavy_work_only_with_allow_heavy(store, clock, monkeypatch):
    monkeypatch.setattr(runner, "_needs_backtests", lambda s: ["climatology"])
    calls = []
    monkeypatch.setattr(runner, "_backtest_slice", lambda s, n, now: calls.append(n) or 5)
    light = run(store, clock)
    assert calls == [] and light.backlog["backtests"] == 1
    heavy = run(store, clock, allow_heavy=True)
    assert calls == ["climatology"] and heavy.done["backtests"] == 5


def test_backtest_slices_replay_30_days_and_climatology(store, clock):
    for day in range(1, 40):
        clock.now = D0 + day * DAY + 11 * H
        mood(store, day, day % 3)
    clock.now = D0 + 45 * DAY + 5 * H
    made = runner._backtest_slice(store, "persistence", clock.now)
    origins = {f.origin for f in store.forecasts(method="persistence", mode="backtest")}
    assert len(origins) == 30
    assert {f.origin for f in store.forecasts(method="climatology", mode="backtest")} == origins
    assert made > 0
    runner._backtest_slice(store, "persistence", clock.now)
    assert len({f.origin for f in store.forecasts(method="persistence", mode="backtest")}) == 60


def test_migration_5_to_6_and_the_runs_table_is_append_only(tmp_path):
    path = str(tmp_path / "v5.db")
    raw = sqlite3.connect(path)
    raw.executescript("\n".join(MIGRATIONS[:5]) + "\nPRAGMA user_version = 5;")
    raw.close()
    store = Store(path)
    assert store.connection.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
    run_row = store.put_run(datetime(2020, 1, 1, tzinfo=UTC), {"done": {}})
    assert store.last_run() == run_row
    with pytest.raises(sqlite3.DatabaseError):
        store.connection.execute("UPDATE analysis_runs SET report = '{}'")
    with pytest.raises(sqlite3.DatabaseError):
        store.connection.execute("DELETE FROM analysis_runs")
    store.close()


def test_bridge_analysis_run(store, clock, monkeypatch):
    monkeypatch.setattr(bridge, "_store", lambda: store)
    clock.now = datetime(2032, 5, 2, 6, 0, tzinfo=UTC)

    def call(args):
        return json.loads(
            bridge.handle(json.dumps({"v": 1, "id": "r", "op": "analysis.run", "args": args}))
        )

    out = call({"budget_ms": 500, "now": "2032-05-02T06:00:00Z"})
    assert out["ok"], out
    assert set(out["result"]) == {"done", "backlog", "elapsed_ms", "stopped_by_budget"}
    bad = call({"budget_ms": 0})
    assert not bad["ok"] and bad["error"]["detail"]["field"] == "budget_ms"


def meal(store: Store, day: int, items: list[str]) -> str:
    at = D0 + day * DAY + 13 * H
    payload = {"items": items, "portion": "usual"}
    return store.record("food", payload, at, "exact", "manual", "UTC").entry_id


def test_an_edit_to_a_past_meal_appends_a_new_sitting_version(store, clock):
    clock.now = D0 + DAY + 14 * H
    entry = meal(store, 1, ["Curd"])
    clock.now += H
    assert run(store, clock).done["sittings"] == 1
    clock.now += H
    assert run(store, clock).done["sittings"] == 0
    clock.now += H
    store.edit(entry, {"payload": {"items": ["Curd", "Cow's milk"], "portion": "usual"}})
    assert run(store, clock).done["sittings"] == 1
    rows = store.connection.execute("SELECT version FROM sitting_results").fetchall()
    assert [r[0] for r in rows] == [1, 2]


def test_sittings_are_checked_once_a_day_without_a_food_change(store, clock, monkeypatch):
    calls = []
    monkeypatch.setattr(runner, "_sitting_checks", lambda s: calls.append(1) or 0)
    for hours in (6, 7, 8):
        clock.now = D0 + DAY + hours * H
        run(store, clock)
    assert len(calls) == 1
    clock.now = D0 + 2 * DAY + 6 * H
    run(store, clock)
    assert len(calls) == 2


def test_marked_sittings_left_by_the_budget_are_done_next_run(store, clock):
    clock.now = D0 + DAY + 14 * H
    run(store, clock)
    clock.now += H
    meal(store, 1, ["Curd"])
    clock.now += H
    cut = run(store, clock, budget_ms=1, ticker=Ticker(1.0))
    assert cut.done["sittings"] == 0 and cut.stopped_by_budget
    clock.now += H
    assert run(store, clock).done["sittings"] == 1


# -- changed reference data (#174, ADR-006 §8) ---------------------------------------------


def _tick(clock: Clock, days: int = 1) -> None:
    clock.now += days * DAY


def test_first_recording_marks_nothing_stale(store, clock):
    from guna_engine import knowledge

    for d in range(4):
        mood(store, d, 1)
    knowledge.record_versions(store)
    _tick(clock)
    run(store, clock)
    _tick(clock)
    second = run(store, clock)
    assert second.done["claims_registered"] == 0
    assert store.last_run().report["knowledge_pending"] is False


def test_a_changed_rule_file_recomputes_but_never_rewrites(store, clock, monkeypatch):
    from guna_engine import incompatibility, knowledge

    calls: list[int] = []
    real = incompatibility.recompute
    monkeypatch.setattr(
        incompatibility, "recompute", lambda s, *a, **k: calls.append(1) or real(s, *a, **k)
    )

    for d in range(6):
        mood(store, d, 1)
    knowledge.record_versions(store)
    _tick(clock, 8)
    run(store, clock)
    forecasts = store.forecasts()
    calls.clear()
    _tick(clock)
    store.put_knowledge_version("rules_incompatibility.json", 2, "d" * 64)  # new content seen
    _tick(clock)
    report = run(store, clock)
    # The first run's monthly check registered every claim; new knowledge re-runs the check.
    assert report.done["claims_registered"] == 0
    assert report.done["claims_checked"] > 0
    assert calls  # the sitting checks were redone (new versions; old ones stay)
    assert store.last_run().report["fit_day"] is not None
    assert [f.forecast_id for f in store.forecasts()][: len(forecasts)] == [
        f.forecast_id for f in forecasts
    ]
    # Settled: a further run changes nothing (no endless recompute).
    _tick(clock)
    calls.clear()
    again = run(store, clock)
    assert again.done["claims_registered"] == 0
    assert again.done["claims_checked"] == 0
    assert store.last_run().report["knowledge_pending"] is False


def test_heavy_value_is_closeness_to_a_decision():
    assert runner.heavy_value(15, 0.0, 0.1) == 1.0
    assert runner.heavy_value(0, 0.5, 0.1) == 0.0
    assert runner.heavy_value(15, 0.1, 0.1) == 0.5
    assert runner.heavy_value(0, 0.0, 0.1) == 0.5
    assert runner.heavy_value(15, -0.05, 0.1) == pytest.approx(0.75)
    assert runner.heavy_value(30, 0.0, 0.1) == 0.5  # beyond 15 is as far as below it
    assert runner.heavy_value(7, None, 0.1) < runner.heavy_value(7, 0.0, 0.1)  # unknown gap
    near = runner.heavy_value(12, 0.02, 0.1)
    far = runner.heavy_value(2, 0.2, 0.1)
    assert 0 <= far < near <= 1
    with pytest.raises(ValueError):
        runner.heavy_value(1, 0.0, 0.0)


def test_needs_backtests_orders_by_value_then_oldest(store, clock, monkeypatch):
    run(store, clock)  # writes the shadow states
    names = runner._needs_backtests(store)
    assert len(names) > 3
    top, tied_old, tied_new = names[2], names[0], names[1]
    value = {top: 0.9}
    versions = {m.name: m.version for m in runner.methods()}
    current = [""]
    real = store.forecasts

    def forecasts(**kw):
        current[0] = kw.get("method", "")
        found = real(**kw)
        if kw.get("mode") == "backtest" and current[0] == tied_new:
            return [_Made(1.0, versions[tied_new])]
        if kw.get("mode") == "backtest" and current[0] == tied_old:
            return [_Made(0.0, versions[tied_old])]
        return found

    monkeypatch.setattr(store, "forecasts", forecasts)
    monkeypatch.setattr(runner, "heavy_value", lambda n, g, t: value.get(current[0], 0.2))
    ordered = runner._needs_backtests(store)
    assert ordered[0] == top  # highest value first
    assert ordered.index(tied_old) < ordered.index(tied_new)  # then the oldest last backtest


class _Made:
    def __init__(self, stamp: float, method_version: int) -> None:
        self.made_at = datetime.fromtimestamp(stamp, UTC)
        self.method_version = method_version


def test_max_priority_2_runs_only_recompute_and_due_forecasts(store, clock):
    for day in (1, 2, 3):
        clock.now = D0 + day * DAY + 11 * H
        mood(store, day, day % 3)
    clock.now = D0 + 4 * DAY + 5 * H
    run(store, clock)
    clock.now = D0 + 5 * DAY + 11 * H
    mood(store, 5, 1)
    clock.now = D0 + 6 * DAY + 5 * H
    report = run(store, clock, max_priority=2)
    assert report.done["forecasts_made"] > 0
    assert report.done["scored"] == 0 and report.done["states_written"] == 0
    assert report.done["fits"] == 0 and report.done["backtests"] == 0
    assert report.backlog["unscored"] > 0 and report.backlog["by_priority"]["2"] == 0
    assert report.backlog["by_priority"]["3"] == report.backlog["unscored"]
    assert report.backlog["by_priority"]["4"] > 0
    assert report.backlog["by_priority"]["5"] == report.backlog["backtests"] > 0
    assert store.forecasts(mode="prospective")
    full = run(store, clock)  # the skipped work is still there for the next call
    assert full.done["fits"] > 0 and full.backlog["unscored"] == 0
    assert full.backlog["by_priority"]["3"] == 0 == full.backlog["by_priority"]["4"]


def test_max_priority_1_reports_the_forecast_due(store, clock):
    clock.now = D0 + 4 * DAY + 5 * H
    report = run(store, clock, max_priority=1)
    assert report.done["forecasts_made"] == 0
    assert report.backlog["forecasts_due"] == 1 == report.backlog["by_priority"]["2"]
    assert not store.forecasts(mode="prospective")


def test_a_past_edit_is_recomputed_by_the_next_max_priority_2_call(store, clock):
    for day in (1, 2, 3):
        clock.now = D0 + day * DAY + 11 * H
        mood(store, day, 0)
    clock.now = D0 + 4 * DAY + 5 * H
    run(store, clock)
    clock.now = D0 + 5 * DAY + 11 * H
    outcome = mood(store, 5, 2)
    clock.now = D0 + 6 * DAY + 5 * H
    run(store, clock)
    clock.now += H
    store.edit(outcome, {"payload": {"mood": -2, "energy": 0}})
    report = run(store, clock, max_priority=2)
    assert report.done["recomputed"] >= 1 and report.backlog["by_priority"]["1"] == 0
    assert run(store, clock, max_priority=2).done["recomputed"] == 0


def test_heavy_work_resumes_at_the_next_slice_without_duplicates(store, clock, monkeypatch):
    for day in range(1, 40):
        clock.now = D0 + day * DAY + 11 * H
        mood(store, day, day % 3)
    clock.now = D0 + 45 * DAY + 5 * H
    runner._backtest_slice(store, "persistence", clock.now)  # a first slice finishes
    one = len(store.forecasts(method="persistence", mode="backtest"))
    # A slice interrupted after a few days (descending replay): its days stay committed.
    real = ledger.backtest
    calls = []

    def stop_after_three(s, method, start, end):
        calls.append(start)
        if len(calls) > 6:
            raise KeyboardInterrupt
        return real(s, method, start, end)

    monkeypatch.setattr(ledger, "backtest", stop_after_three)
    with pytest.raises(KeyboardInterrupt):
        runner._backtest_slice(store, "persistence", clock.now)
    monkeypatch.setattr(ledger, "backtest", real)
    origins = [f.origin for f in store.forecasts(method="persistence", mode="backtest")]
    assert len(origins) > one
    done = sorted({*origins})
    assert done[-1] - done[0] == timedelta(days=len(done) - 1)  # contiguous, no hole
    runner._backtest_slice(store, "persistence", clock.now)  # resumes just before the frontier
    runner._backtest_slice(store, "persistence", clock.now)
    for name in ("persistence", "climatology"):
        found = store.forecasts(method=name, mode="backtest")
        per = {}
        for f in found:
            per[(f.origin, f.target)] = per.get((f.origin, f.target), 0) + 1
        assert max(per.values()) == 1, name


def test_a_budget_spent_by_one_slice_resumes_at_the_next_run(store, clock, monkeypatch):
    for day in range(1, 70):
        clock.now = D0 + day * DAY + 11 * H
        mood(store, day, day % 3)
    clock.now = D0 + 75 * DAY + 5 * H
    run(store, clock)  # today's light work, so the runs below only do heavy work
    monkeypatch.setattr(runner, "_needs_backtests", lambda s: ["persistence", "climatology"])
    real = runner._backtest_slice
    ticker = Ticker(0.0)
    slices = []

    def slow(s, name, now):
        slices.append(name)
        made = real(s, name, now)
        ticker.t += 100.0  # one slice spends more than the whole budget
        return made

    monkeypatch.setattr(runner, "_backtest_slice", slow)
    first = run(store, clock, budget_ms=60_000, ticker=ticker, max_priority=5)
    assert slices == ["persistence"] and first.stopped_by_budget
    ticker.t = 0.0
    run(store, clock, budget_ms=60_000, ticker=ticker, max_priority=5)
    assert slices == ["persistence", "persistence"]
    origins = sorted({f.origin for f in store.forecasts(method="persistence", mode="backtest")})
    assert len(origins) == 60
    assert origins[-1] - origins[0] == timedelta(days=59)  # the second slice follows the first
    for name in ("persistence", "climatology"):
        per: dict[tuple, int] = {}
        for f in store.forecasts(method=name, mode="backtest"):
            per[(f.origin, f.target)] = per.get((f.origin, f.target), 0) + 1
        assert max(per.values()) == 1, name


def test_the_bridge_takes_max_priority(store, clock, monkeypatch):
    monkeypatch.setattr(bridge, "_store", lambda: store)
    clock.now = datetime(2032, 5, 2, 6, 0, tzinfo=UTC)

    def call(args):
        return json.loads(
            bridge.handle(json.dumps({"v": 1, "id": "r", "op": "analysis.run", "args": args}))
        )

    out = call({"budget_ms": 500, "max_priority": 2, "now": "2032-05-02T06:00:00Z"})
    assert out["ok"], out
    assert set(out["result"]["backlog"]["by_priority"]) == {"1", "2", "3", "4", "5"}
    for bad in (0, 6, "2", True):
        got = call({"budget_ms": 500, "max_priority": bad})
        assert not got["ok"] and got["error"]["detail"]["field"] == "max_priority"
    assert call({"budget_ms": 500, "allow_heavy": True, "now": "2032-05-02T06:00:00Z"})["ok"]


def test_the_ledger_reports_pending_backtests_as_missing(store, clock):
    run(store, clock)
    rows = rotation.summary(store, clock.now)
    shadow = [r for r in rows if r["state"] == "shadow" and r["scored_backtest"] < 15]
    assert shadow
    for r in shadow:
        assert r["input_report"]["missing"] == [
            {"signal": "backtests", "reason": "pending", "count": 15 - r["scored_backtest"]}
        ]
    for r in rows:
        if r not in shadow:
            assert r["input_report"]["missing"] == []
