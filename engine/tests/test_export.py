"""``export.dump``. Synthetic data only."""

import json
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from guna_engine import bridge, export
from guna_engine.store import Store
from guna_engine.store.schema import LOCAL_ONLY_TABLES

AT = datetime(2030, 1, 2, 8, 0, tzinfo=UTC)


def call(op: str, args: dict | None = None) -> dict:
    resp = json.loads(bridge.handle(json.dumps({"v": 1, "id": "r1", "op": op, "args": args or {}})))
    assert resp["ok"], resp
    return resp["result"]


@pytest.fixture
def store(tmp_path: Path):
    opened = Store(str(tmp_path / "guna.db"))
    yield opened
    opened.close()


def _fill(store: Store) -> str:
    entry = store.record("bowel", {"bristol": 4}, (AT, AT), "exact", "manual", "Etc/UTC")
    store.edit(entry.entry_id, {"payload": {"bristol": 3}})
    store.retract(entry.entry_id)
    store.record_passive(
        "sleep", {}, (AT, AT + timedelta(hours=1)), "hc:test:1", AT, "Etc/UTC", source="draft"
    )
    store.put_profile_item("dishes", "dish-1", {"id": "dish-1", "name": "Dish 1"})
    store.put_profile_item("dishes", "dish-1", {"id": "dish-1", "name": "Dish 1b"})
    store.heartbeat("app_open", AT)
    return entry.entry_id


def test_dump_has_every_version_and_every_table(store: Store) -> None:
    entry_id = _fill(store)
    out = export.dump(store, {"engine": "x"}, now=AT)

    assert out["format"] == "guna-export"
    assert out["format_version"] == 1
    assert out["exported_at"] == "2030-01-02T08:00:00.000000Z"
    assert out["engine"] == {"engine": "x"}
    tables = out["tables"]
    on_disk = {
        r[0]
        for r in store._conn.execute("SELECT name FROM sqlite_master WHERE type = 'table'")
        if not r[0].startswith("sqlite_")
    }
    assert (
        set(tables)
        == on_disk - LOCAL_ONLY_TABLES
        >= {
            "entry_versions",
            "profile_items",
            "heartbeats",
        }
    )
    assert not (set(tables) & LOCAL_ONLY_TABLES)

    mine = [r for r in tables["entry_versions"] if r["entry_id"] == entry_id]
    assert [(r["version"], r["retracted"]) for r in mine] == [(1, 0), (2, 0), (3, 1)]
    assert json.loads(mine[0]["payload"]) == {"bristol": 4}
    assert any(r["confirmed"] == 0 for r in tables["entry_versions"])
    assert [r["version"] for r in tables["profile_items"]] == [1, 2]
    assert [r["what"] for r in tables["heartbeats"]] == ["app_open"]


def test_dump_includes_a_table_added_later(store: Store) -> None:
    store._conn.execute("CREATE TABLE safety_events (what TEXT)")
    store._conn.execute("INSERT INTO safety_events VALUES ('synthetic')")

    assert export.dump(store, {})["tables"]["safety_events"] == [{"what": "synthetic"}]


def test_dump_excludes_intake_receipts_and_legacy_profile_receipts(store: Store) -> None:
    store.connection.execute(
        "INSERT INTO intake_actions (action_id, fingerprint, result, logged_at)"
        " VALUES ('a1', 'mac', '{\"count\":1}', '2030-01-02T08:00:00Z')"
    )
    store.put_profile_item("intake_actions", "legacy-1", {"action_id": "legacy-1", "count": 1})
    store.put_profile_item("dishes", "d1", {"id": "d1", "name": "Dal"})
    dumped = export.dump(store, {})
    assert "intake_actions" not in dumped["tables"]
    assert "local_state" not in dumped["tables"]
    assert [row["section"] for row in dumped["tables"]["profile_items"]] == ["dishes"]


def test_export_op_carries_engine_info(tmp_path: Path) -> None:
    previous = bridge._engine.store, bridge._engine.path
    bridge._engine.store = bridge._engine.path = None
    try:
        call("engine.open", {"path": str(tmp_path / "guna.db")})
        out = call("export.dump")
        assert out["engine"] == call("engine.info")
        assert out["exported_at"].endswith("Z")
        assert out["tables"]["entry_versions"] == []
    finally:
        bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous
