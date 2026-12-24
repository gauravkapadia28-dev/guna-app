"""Schema v5 and the analysis records (ADR-004 §6). All data here is synthetic."""

import sqlite3
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import backup
from guna_engine.store import SCHEMA_VERSION, ComparisonUnitIn, NotFoundError, Store
from guna_engine.store.schema import LOCAL_ONLY_TABLES, MIGRATIONS

T0 = datetime(2030, 1, 1, tzinfo=UTC)
DAY = timedelta(days=1)
NEW_TABLES = (
    "registrations",
    "comparisons",
    "comparison_units",
    "forecasts",
    "forecast_scores",
    "method_states",
)


class Clock:
    def __init__(self) -> None:
        self.now = T0

    def __call__(self) -> datetime:
        self.now += timedelta(seconds=1)
        return self.now


@pytest.fixture
def clock():
    return Clock()


@pytest.fixture
def store(tmp_path, clock):
    s = Store(str(tmp_path / "s.db"), clock=clock)
    yield s
    s.close()


def unit(index: int, arm: str = "a") -> ComparisonUnitIn:
    return ComparisonUnitIn(index, index // 2, T0 + index * DAY, T0 + (index + 1) * DAY, arm)


def forecast(store, target="t.one", method="m", mode="prospective", day=0):
    return store.put_forecast(
        method=method,
        method_version="1",
        target=target,
        window_start=T0 + day * DAY,
        window_end=T0 + (day + 1) * DAY,
        origin=T0 + day * DAY,
        mode=mode,
        distribution={"type": "gaussian", "mu": 1.0, "sigma": 0.5},
        input_report={"used": [], "missing": ["x"]},
    )


def fill(store):
    store.register("method", "m", {"version": "1"})
    store.put_comparison("c", {"arms": ["a", "b"]}, "active")
    store.add_comparison_units("c", [unit(0)])
    forecast_id = forecast(store)
    store.put_score(forecast_id, 1.5, -1.0, "0.0-old")
    store.put_method_state("m", "1", "t.one", "shadow", 0.0, "new", "0.0-old")
    return forecast_id


def test_a_fresh_database_is_at_the_current_version(store):
    assert SCHEMA_VERSION == 15
    assert store.connection.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
    assert set(store.dump_tables()) >= set(NEW_TABLES)


def test_a_version_4_database_migrates_with_its_rows_untouched(tmp_path):
    path = str(tmp_path / "old.db")
    raw = sqlite3.connect(path)
    raw.executescript("\n".join(MIGRATIONS[:4]) + "\nPRAGMA user_version = 4;")
    raw.execute(
        "INSERT INTO heartbeats (what, at, signals) VALUES ('app_open', ?, NULL)",
        ("2030-01-01T00:00:00.000000Z",),
    )
    raw.execute(
        "INSERT INTO profile_items (section, item_id, version, data, logged_at, retracted)"
        " VALUES ('s', 'i', 1, '{}', '2030-01-01T00:00:00.000000Z', 0)"
    )
    raw.commit()
    before = {
        name: raw.execute(f"SELECT * FROM {name}").fetchall()
        for name in ("entry_versions", "profile_items", "heartbeats")
    }
    raw.close()
    store = Store(path)
    assert store.connection.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
    for name, rows in before.items():
        assert store.connection.execute(f"SELECT * FROM {name}").fetchall() == rows
    store.close()


@pytest.mark.parametrize("table", NEW_TABLES)
@pytest.mark.parametrize("sql", ["UPDATE {} SET row_id = row_id + 100", "DELETE FROM {}"])
def test_new_tables_are_append_only(store, table, sql):
    fill(store)
    with pytest.raises(sqlite3.IntegrityError, match="append-only"):
        store.connection.execute(sql.format(table))


@pytest.mark.parametrize(
    "assignment", ["log_score = 0", "stale = 0", "stale = 1, log_score = 0", "pit = 0.5"]
)
def test_a_score_allows_no_change_but_going_stale(store, assignment):
    fill(store)
    with pytest.raises(sqlite3.IntegrityError, match="append-only"):
        store.connection.execute(f"UPDATE forecast_scores SET {assignment}")


def test_restore_marks_only_scores_of_other_engines_stale(store, tmp_path):
    forecast_id = fill(store)
    copy = str(tmp_path / "copy.db")
    backup.snapshot(copy, store)
    before = store.dump_tables(exclude=LOCAL_ONLY_TABLES)
    assert backup.restore(store, copy)["stale"] == 1
    after = store.dump_tables(exclude=LOCAL_ONLY_TABLES)
    assert store.latest_score(forecast_id).stale
    before["forecast_scores"][0]["stale"] = 1
    assert after == before
    with pytest.raises(sqlite3.IntegrityError):
        store.connection.execute("UPDATE forecast_scores SET stale = 0")


def test_registrations_round_trip(store):
    first = store.register("comparison", "c", {"b": 2, "a": 1})
    second = store.register("claim", "k", {})
    assert first != second
    assert [r.reg_id for r in store.registrations()] == [first, second]
    (only,) = store.registrations("comparison")
    assert (only.subject_id, only.spec) == ("c", {"a": 1, "b": 2})
    assert only.registered_at > T0
    assert store.dump_tables()["registrations"][0]["spec"] == '{"a":1,"b":2}'


def test_comparisons_keep_every_version_and_list_the_newest(store):
    assert store.put_comparison("c", {"n": 1}, "active") == 1
    assert store.put_comparison("d", {}, "active") == 1
    assert store.put_comparison("c", {"n": 1}, "stopped") == 2
    assert store.comparison("c").status == "stopped"
    assert [c.version for c in store.comparison_history("c")] == [1, 2]
    assert [(c.comparison_id, c.version) for c in store.comparisons()] == [("c", 2), ("d", 1)]
    assert [c.comparison_id for c in store.comparisons("active")] == ["d"]
    with pytest.raises(NotFoundError):
        store.comparison("unknown")


def test_units_are_listed_by_index(store):
    store.add_comparison_units("c", [unit(1, "b"), unit(0)])
    units = store.comparison_units("c")
    assert [(u.unit_index, u.arm) for u in units] == [(0, "a"), (1, "b")]
    assert (units[0].unit_start, units[0].unit_end) == (T0, T0 + DAY)
    assert units[0].drawn_at == units[1].drawn_at
    assert store.comparison_units("other") == []


@pytest.mark.parametrize("batch", [[unit(1), unit(0)], [unit(1), unit(1)]])
def test_a_drawn_unit_index_is_refused_and_nothing_is_written(store, batch):
    store.add_comparison_units("c", [unit(0)])
    with pytest.raises(ValueError, match="already drawn"):
        store.add_comparison_units("c", batch)
    assert [u.unit_index for u in store.comparison_units("c")] == [0]


def test_units_join_an_open_transaction_all_or_none(store):
    with store.transaction():
        store.put_comparison("c", {"arms": ["a", "b"]}, "active")
        store.add_comparison_units("c", [unit(0), unit(1, "b")])
    assert [u.unit_index for u in store.comparison_units("c")] == [0, 1]
    with pytest.raises(ValueError, match="already drawn"), store.transaction():
        store.put_comparison("d", {"arms": ["a", "b"]}, "active")
        store.add_comparison_units("d", [unit(0), unit(0)])
    with pytest.raises(NotFoundError):
        store.comparison("d")
    assert store.comparison_units("d") == []


def test_forecasts_round_trip_and_filter(store):
    one = forecast(store)
    two = forecast(store, target="t.two", method="n", mode="backtest", day=3)
    found = store.forecasts()
    assert [f.forecast_id for f in found] == [one, two]
    assert found[0].distribution == {"type": "gaussian", "mu": 1.0, "sigma": 0.5}
    assert found[0].input_report == {"used": [], "missing": ["x"]}
    assert (found[0].window_start, found[0].window_end, found[0].origin) == (T0, T0 + DAY, T0)
    assert [f.forecast_id for f in store.forecasts(target="t.two")] == [two]
    assert [f.forecast_id for f in store.forecasts(method="m")] == [one]
    assert [f.forecast_id for f in store.forecasts(mode="backtest")] == [two]
    assert store.forecasts(window_end_before=T0 + DAY) == []
    assert [f.forecast_id for f in store.forecasts(window_end_before=T0 + 2 * DAY)] == [one]


def test_the_newest_score_wins(store):
    forecast_id = forecast(store)
    assert store.latest_score(forecast_id) is None
    store.put_score(forecast_id, 1.0, -1.0, "e", crps=0.2, pit=0.4)
    store.put_score(forecast_id, "high", -2.0, "e", brier=0.1)
    score = store.latest_score(forecast_id)
    assert (score.observed, score.log_score, score.brier) == ("high", -2.0, 0.1)
    assert (score.crps, score.pit, score.stale) == (None, None, False)
    assert len(store.dump_tables()["forecast_scores"]) == 2


def test_latest_method_states_are_per_method_version_and_target(store):
    store.put_method_state("m", "1", "t.one", "shadow", 0.0, "new", "e")
    store.put_method_state("m", "2", "t.one", "shadow", 0.0, "new", "e")
    store.put_method_state("m", "1", "t.two", "retired", 0.0, "low", "e")
    store.put_method_state("m", "1", "t.one", "active", 0.7, "beat baseline", "e")
    rows = store.latest_method_states("t.one")
    assert [(r.method_version, r.state, r.weight) for r in rows] == [
        ("1", "active", 0.7),
        ("2", "shadow", 0.0),
    ]
    assert len(store.latest_method_states()) == 3


@pytest.mark.parametrize(
    "write",
    [
        lambda s: s.register("other", "x", {}),
        lambda s: s.put_comparison("c", {}, "paused"),
        lambda s: s.add_comparison_units("c", [ComparisonUnitIn(0, 0, T0, T0, "a")]),
        lambda s: forecast(s, mode="replay"),
        lambda s: s.put_method_state("m", "1", "t", "active", 1.5, "r", "e"),
    ],
)
def test_values_outside_the_schema_are_refused(store, write):
    with pytest.raises(sqlite3.IntegrityError):
        write(store)


def test_as_of_hides_later_forecasts_and_comparison_versions(store, clock):
    early = forecast(store)
    store.put_comparison("c", {}, "active")
    cutoff = clock.now
    forecast(store, day=1)
    store.put_comparison("c", {}, "completed")
    store.put_comparison("d", {}, "active")
    view = store.as_of(cutoff)
    assert [f.forecast_id for f in view.forecasts()] == [early]
    assert [(c.comparison_id, c.status) for c in view.comparisons()] == [("c", "active")]
    assert view.comparison("c").version == 1
    assert len(store.forecasts()) == 2


def test_stamps_never_go_backwards_across_tables(store, clock):
    forecast(store)
    (first,) = store.forecasts()
    clock.now = T0 - DAY
    store.register("method", "m", {})
    entry_time = store.registrations()[0].registered_at
    store.put_method_state("m", "1", "t", "shadow", 0.0, "new", "e")
    assert first.made_at < entry_time < store.latest_method_states()[0].computed_at
