"""Bridge contract tests: a fixed list of request/response cases. Synthetic data only."""

import json
from pathlib import Path

import pytest

from guna_engine import bridge
from guna_engine.bridge import handle

OCC = {
    "start": "2020-01-02T08:10:00Z",
    "end": "2020-01-02T08:10:00Z",
    "precision": "exact",
    "tz": "UTC",
}


def send(request: str) -> dict:
    return json.loads(handle(request))


def call(op: str, args: dict | None = None, rid: str | None = "r1") -> dict:
    return send(json.dumps({"v": 1, "id": rid, "op": op, "args": args or {}}))


def ok(op: str, args: dict | None = None) -> dict:
    resp = call(op, args)
    assert resp["ok"], resp
    return resp["result"]


def error_code(resp: dict) -> str:
    assert resp["ok"] is False, resp
    return resp["error"]["code"]


def bowel(bristol: int) -> dict:
    return {
        "kind": "bowel",
        "payload": {"bristol": bristol},
        "occurred": OCC,
        "source": "manual",
    }


@pytest.fixture(autouse=True)
def fresh_engine(tmp_path: Path):
    """Close any store left open by an earlier test, then open a fresh database per test."""
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None
    yield
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None


@pytest.fixture
def opened(tmp_path: Path) -> Path:
    path = tmp_path / "g.db"
    assert ok("engine.open", {"path": str(path)}) is not None
    return path


def record_bowel(bristol: int = 4) -> dict:
    return ok("store.record", bowel(bristol))


# 1
def test_case_01_raw_non_json_is_bad_request() -> None:
    resp = send("not json")
    assert error_code(resp) == "bad_request"
    assert resp["id"] is None


# 2
def test_case_02_missing_op_is_bad_request_with_id() -> None:
    resp = send(json.dumps({"v": 1, "id": "a"}))
    assert error_code(resp) == "bad_request"
    assert resp["id"] == "a"


# 3
def test_case_03_unsupported_version() -> None:
    resp = send(json.dumps({"v": 2, "id": "b", "op": "engine.info", "args": {}}))
    assert error_code(resp) == "unsupported_version"


# 4
def test_case_04_unknown_op_echoes_id() -> None:
    resp = send(json.dumps({"v": 1, "id": "c", "op": "nope.nope", "args": {}}))
    assert error_code(resp) == "unknown_op"
    assert resp["id"] == "c"


# 5
def test_case_05_engine_info() -> None:
    resp = send(json.dumps({"v": 1, "id": "d", "op": "engine.info", "args": {}}))
    assert resp["ok"] is True
    assert 1 in resp["result"]["bridge_versions"]
    assert resp["result"]["python"].startswith("3.")


# 6
def test_case_06_engine_open(tmp_path: Path) -> None:
    assert ok("engine.open", {"path": str(tmp_path / "g.db")}) is not None


# 7
def test_case_07_record_valid_bowel(opened: Path) -> None:
    resp = call("store.record", bowel(4))
    assert resp["ok"] is True
    assert resp["result"]["version"] == 1
    assert isinstance(resp["result"]["entry_id"], str)
    assert resp["result"]["entry_id"]


# 8
def test_case_08_record_bristol_out_of_range(opened: Path) -> None:
    assert error_code(call("store.record", bowel(9))) == "invalid_payload"


# 9
def test_case_09_record_unknown_kind(opened: Path) -> None:
    body = {**bowel(4), "kind": "no_such_kind"}
    assert error_code(call("store.record", body)) == "invalid_payload"


# 10
def test_case_10_edit_missing_entry(opened: Path) -> None:
    resp = call(
        "store.edit",
        {"entry_id": "missing", "changes": {"payload": {"bristol": 3}}},
    )
    assert error_code(resp) == "not_found"


# 11
def test_case_11_edit_then_history(opened: Path) -> None:
    entry_id = record_bowel(4)["entry_id"]
    ok("store.edit", {"entry_id": entry_id, "changes": {"payload": {"bristol": 3}}})
    versions = ok("store.history", {"entry_id": entry_id})["versions"]
    assert [v["version"] for v in versions] == [1, 2]
    assert versions[1]["payload"] == {"bristol": 3}


# 12
def test_case_12_retract_then_current_is_empty(opened: Path) -> None:
    entry_id = record_bowel(4)["entry_id"]
    ok("store.retract", {"entry_id": entry_id})
    assert ok("store.current", {"kind": "bowel"})["entries"] == []


# 13
@pytest.mark.parametrize(
    "raw",
    [
        '""',
        "null",
        "[]",
        "{}",
        "1",
        '"text"',
        '{"v":1}',
        '{"v":1,"op":5}',
        '{"v":1,"op":"engine.info","args":[]}',
    ],
)
def test_case_13_malformed_envelopes_never_raise(raw: str) -> None:
    resp = send(raw)
    assert {"v", "id", "ok"} <= set(resp)
    assert resp["ok"] is False


def test_case_interval_entry(tmp_path: Path) -> None:
    ok("engine.open", {"path": str(tmp_path / "interval.db")})
    occurred = {
        "start": "2020-01-01T23:10:00Z",
        "end": "2020-01-02T06:40:00Z",
        "precision": "exact",
        "tz": "UTC",
    }
    sleep = {"kind": "sleep", "payload": {}, "occurred": occurred, "source": "manual"}
    stored = ok("store.record", sleep)["occurred"]
    assert stored["start"].startswith("2020-01-01T23:10:00")
    assert stored["end"].startswith("2020-01-02T06:40:00")
    refused = call("store.record", {**bowel(4), "occurred": occurred})
    assert error_code(refused) == "invalid_args"
