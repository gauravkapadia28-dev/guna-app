"""The background analysis runner (#80, ADR-004 §5). Synthetic data only."""

from __future__ import annotations

import json
import sqlite3
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.analysis import ledger, runner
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
    # The ledger variants, dlr, kalman_level and bocpd start in shadow, so each needs backtests.
    assert report.backlog == {
        "recompute": 0,
        "forecasts_due": 0,
        "unscored": 0,
        "backtests": len(LEDGER_METHODS) + 3,  # and dlr, kalman_level and bocpd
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
