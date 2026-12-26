"""Snapshots and restore. Synthetic data only."""

import json
import sqlite3
from datetime import UTC, datetime
from pathlib import Path

import pytest

from guna_engine import __version__, backup, bridge
from guna_engine.store import SCHEMA_VERSION, SchemaTooNewError, Store
from guna_engine.store.schema import LOCAL_ONLY_TABLES, MIGRATIONS

AT = datetime(2030, 1, 2, 8, 0, tzinfo=UTC)
LATER = datetime(2030, 1, 3, 8, 0, tzinfo=UTC)


@pytest.fixture
def store(tmp_path: Path):
    opened = Store(str(tmp_path / "guna.db"))
    yield opened
    opened.close()


def fill(store: Store) -> str:
    """Two versions of one entry, a draft, a passive row, a profile item, a heartbeat."""
    entry = store.record("bowel", {"bristol": 4}, AT, "exact", "manual", "Europe/Lisbon")
    store.edit(entry.entry_id, {"payload": {"bristol": 3}})
    store.record_passive("sleep", {}, (AT, LATER), "hc:sleep:1", LATER, "Europe/Lisbon", "draft")
    store.record_passive("steps", {"count": 10}, (AT, LATER), "hc:steps:1", LATER, "Europe/Lisbon")
    store.put_profile_item("dishes", "d1", {"id": "d1", "name": "Dish 1"})
    store.heartbeat("app_open", AT)
    return entry.entry_id


def derived(path: str) -> None:
    with sqlite3.connect(path) as conn:
        conn.execute(
            "CREATE TABLE synthetic_derived (name TEXT, engine_version TEXT NOT NULL,"
            " stale INTEGER NOT NULL DEFAULT 0)"
        )
        conn.execute("CREATE TABLE synthetic_frozen (name TEXT, engine_version TEXT NOT NULL)")
        conn.executemany(
            "INSERT INTO synthetic_derived (name, engine_version) VALUES (?,?)",
            [("old", "0.0.0"), ("same", __version__)],
        )
        conn.execute("INSERT INTO synthetic_frozen VALUES ('offered', '0.0.0')")
    conn.close()


def test_snapshot_then_restore_gives_everything_back(store: Store, tmp_path: Path) -> None:
    entry_id = fill(store)
    before = store.dump_tables(exclude=LOCAL_ONLY_TABLES)
    old_db_id = store.db_id
    copy = str(tmp_path / "copy.db")

    assert backup.snapshot(copy, store) == {"schema_version": SCHEMA_VERSION, "engine": __version__}
    assert not Path(copy + "-wal").exists()
    store.record("bowel", {"bristol": 1}, LATER, "exact", "manual", "Europe/Lisbon")
    store.retract(entry_id)
    result = backup.restore(store, copy)

    assert result == {
        "schema_version": SCHEMA_VERSION,
        "from_schema_version": SCHEMA_VERSION,
        "stale": 0,
    }
    assert store.dump_tables(exclude=LOCAL_ONLY_TABLES) == before
    assert store.db_id != old_db_id
    assert [e.version for e in store.history(entry_id)] == [1, 2]
    assert len(store.drafts()) == 1
    assert store.connection.execute("PRAGMA journal_mode").fetchone()[0] == "wal"
    # The store stays usable, and the append-only triggers came with the copy.
    store.record("bowel", {"bristol": 5}, LATER, "exact", "manual", "Europe/Lisbon")
    with pytest.raises(sqlite3.DatabaseError, match="append-only"):
        store.connection.execute("DELETE FROM entry_versions")
    assert not Path(store.path + ".restoring").exists()


def test_restore_marks_only_other_engine_versions(store: Store, tmp_path: Path) -> None:
    fill(store)
    copy = str(tmp_path / "copy.db")
    backup.snapshot(copy, store)
    derived(copy)
    bytes_before = Path(copy).read_bytes()

    assert backup.restore(store, copy)["stale"] == 1

    rows = store.connection.execute("SELECT name, stale FROM synthetic_derived ORDER BY name")
    assert rows.fetchall() == [("old", 1), ("same", 0)]
    frozen = store.connection.execute("SELECT * FROM synthetic_frozen").fetchall()
    assert frozen == [("offered", "0.0.0")]
    assert Path(copy).read_bytes() == bytes_before


def old_database(path: str, version: int) -> None:
    conn = sqlite3.connect(path, isolation_level=None)
    for index in range(version):
        conn.executescript(MIGRATIONS[index])
    conn.execute(f"PRAGMA user_version = {version}")
    conn.execute(
        "INSERT INTO entry_versions (entry_id, version, kind, payload, occurred_start,"
        " occurred_end, precision, tz, logged_at, retracted, source, confirmed, backfilled)"
        " VALUES ('old', 1, 'bowel', '{\"bristol\":4}', '2030-01-02T08:00:00.000000Z',"
        " '2030-01-02T08:00:00.000000Z', 'exact', 'UTC', '2030-01-02T08:00:00.000000Z',"
        " 0, 'manual', 1, 0)"
    )
    conn.close()


def test_an_older_snapshot_is_migrated_forward(store: Store, tmp_path: Path) -> None:
    old = str(tmp_path / "old.db")
    old_database(old, 1)

    result = backup.restore(store, old)

    assert result["from_schema_version"] == 1
    assert store.connection.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
    assert [e.entry_id for e in store.current()] == ["old"]
    store.heartbeat("app_open", AT)


def test_a_snapshot_of_an_unopened_database_is_not_migrated(tmp_path: Path) -> None:
    old = str(tmp_path / "old.db")
    old_database(old, 2)
    copy = str(tmp_path / "copy.db")

    assert backup.snapshot(copy, source=old)["schema_version"] == 2
    assert backup.inspect(copy)["versions"] == 1


def _newer_database(path: str, version: int = SCHEMA_VERSION + 1) -> None:
    old_database(path, SCHEMA_VERSION)
    conn = sqlite3.connect(path, isolation_level=None)
    try:
        conn.execute(f"PRAGMA user_version = {version}")
    finally:
        conn.close()


def test_snapshot_refuses_newer_source_without_creating_destination(tmp_path: Path) -> None:
    newer = str(tmp_path / "newer.db")
    _newer_database(newer)
    out_dir = tmp_path / "out"
    out_dir.mkdir()
    copy = out_dir / "copy.db"

    with pytest.raises(SchemaTooNewError):
        backup.snapshot(str(copy), source=newer)

    assert not copy.exists()
    assert list(out_dir.iterdir()) == []


def test_snapshot_refuses_newer_source_preserves_existing_destination(
    store: Store, tmp_path: Path
) -> None:
    fill(store)
    out_dir = tmp_path / "out"
    out_dir.mkdir()
    copy = out_dir / "copy.db"
    backup.snapshot(str(copy), store)
    bytes_before = copy.read_bytes()

    newer = str(tmp_path / "newer.db")
    _newer_database(newer)

    with pytest.raises(SchemaTooNewError):
        backup.snapshot(str(copy), source=newer)

    assert copy.read_bytes() == bytes_before
    assert list(out_dir.iterdir()) == [copy]


def test_snapshot_of_v12_source_leaves_source_unmigrated(tmp_path: Path) -> None:
    old = str(tmp_path / "old_v12.db")
    old_database(old, 12)
    copy = str(tmp_path / "copy_v12.db")

    assert backup.snapshot(copy, source=old)["schema_version"] == 12
    assert backup.inspect(copy)["schema_version"] == 12
    with sqlite3.connect(old) as conn:
        assert conn.execute("PRAGMA user_version").fetchone()[0] == 12


def test_snapshot_of_v13_source_clears_local_only_tables(tmp_path: Path) -> None:
    live = str(tmp_path / "live_v13.db")
    seed = Store(live)
    fill(seed)
    seed.connection.execute(
        "INSERT INTO intake_actions (action_id, fingerprint, result, logged_at)"
        " VALUES ('act-1', 'fp-1', '{\"ok\":true}', '2030-01-02T08:00:00.000000Z')"
    )
    seed.close()

    copy = str(tmp_path / "copy_v13.db")
    assert backup.snapshot(copy, source=live)["schema_version"] == SCHEMA_VERSION
    assert backup.inspect(copy)["entries"] == 1

    with sqlite3.connect(copy) as conn:
        for table in sorted(LOCAL_ONLY_TABLES):
            assert conn.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0] == 0
    with sqlite3.connect(live) as conn:
        assert conn.execute("SELECT COUNT(*) FROM intake_actions").fetchone()[0] == 1
        assert conn.execute("SELECT COUNT(*) FROM local_state").fetchone()[0] >= 1


def test_inspect_counts(store: Store, tmp_path: Path) -> None:
    fill(store)
    copy = str(tmp_path / "copy.db")
    backup.snapshot(copy, store)

    assert backup.inspect(copy) == {
        "schema_version": SCHEMA_VERSION,
        "entries": 1,
        "signals": 1,
        "drafts": 1,
        "versions": 4,
        "newest_entry": "2030-01-02T08:00:00.000000Z",
        "newest_date": None,
    }


def test_bad_files_leave_the_database_alone(store: Store, tmp_path: Path) -> None:
    fill(store)
    before = store.dump_tables()
    junk = tmp_path / "junk.db"
    junk.write_bytes(b"not a database" * 100)
    empty = tmp_path / "empty.db"
    sqlite3.connect(empty).close()
    newer = str(tmp_path / "newer.db")
    backup.snapshot(newer, store)
    conn = sqlite3.connect(newer)
    conn.execute(f"PRAGMA user_version = {SCHEMA_VERSION + 1}")
    conn.close()

    for path in (str(junk), str(empty), str(tmp_path / "missing.db"), store.path):
        with pytest.raises(ValueError):
            backup.restore(store, path)
    with pytest.raises(SchemaTooNewError):
        backup.restore(store, newer)
    with pytest.raises(ValueError):
        backup.snapshot(store.path, store)
    with pytest.raises(ValueError):
        backup.snapshot(str(tmp_path / "x.db"), source=str(tmp_path / "missing.db"))
    with pytest.raises(ValueError):
        backup.snapshot(str(tmp_path / "x.db"))
    assert store.dump_tables() == before
    assert not (tmp_path / "missing.db").exists()


def test_bridge_ops(tmp_path: Path) -> None:
    def call(op: str, **args) -> dict:
        return json.loads(bridge.handle(json.dumps({"v": 1, "op": op, "args": args})))

    live = str(tmp_path / "live.db")
    copy = str(tmp_path / "copy.db")
    seed = Store(live)
    fill(seed)
    seed.close()
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None
    try:
        assert call("backup.snapshot", path=copy)["error"]["code"] == "not_open"
        assert call("backup.snapshot", path=copy, source=live)["ok"]
        assert call("backup.inspect", path=copy)["result"]["entries"] == 1
        assert call("backup.restore", path=copy)["error"]["code"] == "not_open"
        assert call("engine.open", path=live)["ok"]
        assert call("backup.snapshot", path=copy)["ok"]
        assert call("backup.restore", path=copy)["ok"]
        assert call("backup.restore", path=live)["error"]["code"] == "invalid_args"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None
