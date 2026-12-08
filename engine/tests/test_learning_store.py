"""Storage for stage-5 learning: schema version 9 (ADR-006 §9, #162)."""

import sqlite3
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import backup
from guna_engine.store import (
    SCHEMA_VERSION,
    Claim,
    KnowledgeVersion,
    NotFoundError,
    ParameterFit,
    Store,
)
from guna_engine.store.schema import MIGRATIONS

T0 = datetime(2030, 1, 1, tzinfo=UTC)
NEW_TABLES = ("parameter_fits", "claims", "knowledge_versions")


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
    opened = Store(str(tmp_path / "s.db"), clock=clock)
    yield opened
    opened.close()


def fit(store, name="beta", scope="global", value=1.0, basis="prior", interval=(None, None)):
    store.put_parameter_fit(
        name,
        scope,
        value,
        *interval,
        n=0,
        basis=basis,
        prior={"median": 1.0},
        input_report={"used": [], "missing": ["signs"]},
        engine_version="e",
    )


def claim(store, claim_id="c", state="open"):
    return store.put_claim(claim_id, {"direction": 1}, state, {"basis": "none"}, "e")


def fill(store):
    fit(store)
    claim(store)
    store.put_knowledge_version("rules.json", 1, "a" * 64)


def test_a_version_8_database_migrates_and_gains_the_tables(tmp_path):
    path = str(tmp_path / "old.db")
    raw = sqlite3.connect(path)
    raw.executescript("\n".join(MIGRATIONS[:8]) + "\nPRAGMA user_version = 8;")
    raw.execute(
        "INSERT INTO heartbeats (what, at, signals) VALUES ('app_open', ?, NULL)",
        ("2030-01-01T00:00:00.000000Z",),
    )
    raw.commit()
    before = raw.execute("SELECT * FROM heartbeats").fetchall()
    raw.close()
    store = Store(path)
    assert store.connection.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
    assert set(store.dump_tables()) >= set(NEW_TABLES)
    assert store.connection.execute("SELECT * FROM heartbeats").fetchall() == before
    assert (store.parameter_fits(), store.claims(), store.knowledge_versions()) == ([], [], [])
    store.close()


@pytest.mark.parametrize("table", NEW_TABLES)
@pytest.mark.parametrize("sql", ["UPDATE {} SET row_id = row_id + 100", "DELETE FROM {}"])
def test_the_tables_are_append_only(store, table, sql):
    fill(store)
    with pytest.raises(sqlite3.IntegrityError, match="append-only"):
        store.connection.execute(sql.format(table))


@pytest.mark.parametrize(
    "write",
    [
        lambda s: fit(s, basis="guessed"),
        lambda s: claim(s, state="proven"),
    ],
)
def test_values_outside_the_schema_are_refused(store, write):
    with pytest.raises(sqlite3.IntegrityError):
        write(store)


def test_parameter_fits_give_the_newest_per_name_and_scope(store):
    fit(store, name="tau", scope="item-b")
    fit(store, name="tau", scope="item-a")
    fit(store, value=1.0)
    fit(store, value=1.4, basis="learned", interval=(1.1, 1.8))
    newest = store.parameter_fits()
    assert [(f.name, f.scope) for f in newest] == [
        ("beta", "global"),
        ("tau", "item-a"),
        ("tau", "item-b"),
    ]
    beta = newest[0]
    assert isinstance(beta, ParameterFit)
    assert (beta.value, beta.low80, beta.high80, beta.basis) == (1.4, 1.1, 1.8, "learned")
    assert beta.prior == {"median": 1.0}
    assert beta.input_report == {"used": [], "missing": ["signs"]}
    assert [f.scope for f in store.parameter_fits(name="tau")] == ["item-a", "item-b"]
    assert [f.name for f in store.parameter_fits(scope="global")] == ["beta"]
    history = store.parameter_fit_history("beta", "global")
    assert [f.value for f in history] == [1.0, 1.4]
    assert (history[0].low80, history[0].high80) == (None, None)
    assert store.parameter_fit_history("beta", "item-a") == []


def test_claims_keep_every_version_and_list_the_newest(store):
    assert claim(store, "c") == 1
    assert claim(store, "d") == 1
    assert claim(store, "c", "holding") == 2
    assert [(c.claim_id, c.version, c.state) for c in store.claims()] == [
        ("c", 2, "holding"),
        ("d", 1, "open"),
    ]
    assert [c.claim_id for c in store.claims(state="open")] == ["d"]
    history = store.claim_history("c")
    assert all(isinstance(c, Claim) for c in history)
    assert [c.state for c in history] == ["open", "holding"]
    assert history[0].spec == {"direction": 1}
    assert history[0].evidence == {"basis": "none"}
    with pytest.raises(NotFoundError):
        store.claim_history("missing")


def test_a_known_file_content_is_recorded_once(store):
    assert store.put_knowledge_version("rules.json", 1, "a" * 64) is True
    assert store.put_knowledge_version("rules.json", 2, "a" * 64) is False
    assert store.put_knowledge_version("rules.json", 2, "b" * 64) is True
    assert store.put_knowledge_version("items.json", 1, "a" * 64) is True
    seen = store.knowledge_versions()
    assert all(isinstance(v, KnowledgeVersion) for v in seen)
    assert [(v.file, v.version, v.sha256[0]) for v in seen] == [
        ("rules.json", 1, "a"),
        ("rules.json", 2, "b"),
        ("items.json", 1, "a"),
    ]


def test_a_view_sees_only_what_was_stored_by_its_cutoff(store, clock):
    fit(store, value=1.0)
    claim(store)
    store.put_knowledge_version("rules.json", 1, "a" * 64)
    cutoff = clock.now
    fit(store, value=2.0)
    fit(store, name="late")
    claim(store, state="reversed")
    claim(store, "late")
    store.put_knowledge_version("rules.json", 2, "b" * 64)
    view = store.as_of(cutoff)
    assert [(f.name, f.value) for f in view.parameter_fits()] == [("beta", 1.0)]
    assert [f.value for f in view.parameter_fit_history("beta", "global")] == [1.0]
    assert [(c.claim_id, c.state) for c in view.claims()] == [("c", "open")]
    assert view.claims(state="reversed") == []
    assert [c.version for c in view.claim_history("c")] == [1]
    with pytest.raises(NotFoundError):
        view.claim_history("late")
    assert [v.version for v in view.knowledge_versions()] == [1]


def test_stamps_stay_monotonic_after_a_clock_jump(store, clock):
    fit(store)
    clock.now = T0 - timedelta(days=1)
    claim(store)
    clock.now = T0 - timedelta(days=1)
    store.put_knowledge_version("rules.json", 1, "a" * 64)
    assert (
        store.parameter_fits()[0].computed_at
        < store.claims()[0].computed_at
        < store.knowledge_versions()[0].first_seen_at
    )


def test_a_backup_carries_the_rows_through_restore(store, tmp_path):
    fill(store)
    copy = str(tmp_path / "copy.db")
    backup.snapshot(copy, store)
    before = store.dump_tables()
    backup.restore(store, copy)
    after = store.dump_tables()
    for table in NEW_TABLES:
        assert after[table] == before[table]
