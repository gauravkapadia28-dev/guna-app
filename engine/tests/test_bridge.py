"""Bridge tests. Synthetic data only."""

import json
import subprocess
import sys
from pathlib import Path

import pytest

from guna_engine import bridge
from guna_engine.bridge import handle
from guna_engine.store import SCHEMA_VERSION

OCC = {
    "start": "2030-01-02T08:10:00Z",
    "end": "2030-01-02T08:10:00Z",
    "precision": "exact",
    "tz": "Europe/Lisbon",
}


def call(op: str, args: dict | None = None, rid: str | None = "r1") -> dict:
    out = handle(json.dumps({"v": 1, "id": rid, "op": op, "args": args or {}}))
    return json.loads(out)


def ok(op: str, args: dict | None = None) -> dict:
    resp = call(op, args)
    assert resp["ok"], resp
    return resp["result"]


@pytest.fixture(autouse=True)
def fresh_engine(tmp_path: Path):
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None
    bridge._engine.debug = False
    yield tmp_path / "guna.db"
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None


@pytest.fixture
def opened(fresh_engine: Path) -> Path:
    ok("engine.open", {"path": str(fresh_engine)})
    return fresh_engine


def err(resp: dict) -> str:
    assert resp["ok"] is False
    return resp["error"]["code"]


def test_malformed_json() -> None:
    assert err(json.loads(handle("{nope"))) == "bad_request"
    assert err(json.loads(handle("[1]"))) == "bad_request"


def test_unknown_op_and_echoed_id() -> None:
    resp = call("nope.nothing", rid="abc")
    assert err(resp) == "unknown_op"
    assert resp["id"] == "abc"


def test_wrong_version() -> None:
    resp = json.loads(handle(json.dumps({"v": 2, "id": "x", "op": "engine.info"})))
    assert err(resp) == "unsupported_version"
    assert resp["error"]["detail"] == {"bridge_versions": [1]}
    assert err(json.loads(handle(json.dumps({"op": "engine.info"})))) == "bad_request"


def test_bad_envelope_fields() -> None:
    assert err(json.loads(handle(json.dumps({"v": 1, "op": 3})))) == "bad_request"
    assert err(json.loads(handle(json.dumps({"v": 1, "op": "engine.info", "args": 5})))) == (
        "bad_request"
    )
    assert err(json.loads(handle(json.dumps({"v": 1, "id": 7, "op": "engine.info"})))) == (
        "bad_request"
    )


def test_not_open_before_open() -> None:
    assert err(call("store.current")) == "not_open"
    assert err(call("store.record", {})) == "not_open"


def test_info_works_before_open() -> None:
    info = ok("engine.info")
    assert info["bridge_versions"] == [1]
    assert info["schema_version"] == SCHEMA_VERSION
    assert info["python"].startswith("3.")
    assert info["numpy"] is None or isinstance(info["numpy"], str)


def test_open_is_idempotent_and_switches(fresh_engine: Path, tmp_path: Path) -> None:
    ok("engine.open", {"path": str(fresh_engine)})
    first = bridge._engine.store
    ok("engine.open", {"path": str(fresh_engine)})
    assert bridge._engine.store is first
    ok("engine.open", {"path": str(tmp_path / "other.db")})
    assert bridge._engine.store is not first
    assert err(call("engine.open", {})) == "invalid_args"


def test_record_edit_history_round_trip(opened: Path) -> None:
    rec = ok(
        "store.record",
        {"kind": "bowel", "payload": {"bristol": 4}, "occurred": OCC, "source": "manual"},
    )
    assert rec["version"] == 1 and rec["confirmed"] is True
    assert rec["occurred"]["start"].endswith("Z")
    eid = rec["entry_id"]
    edited = ok("store.edit", {"entry_id": eid, "changes": {"payload": {"bristol": 5}}})
    assert edited["version"] == 2 and edited["supersedes"] == 1
    hist = ok("store.history", {"entry_id": eid})["versions"]
    assert [v["version"] for v in hist] == [1, 2]
    assert hist[0]["payload"] == {"bristol": 4}
    cur = ok("store.current", {"kind": "bowel"})["entries"]
    assert [e["payload"] for e in cur] == [{"bristol": 5}]
    ok("store.retract", {"entry_id": eid})
    assert ok("store.current")["entries"] == []
    assert len(ok("store.history", {"entry_id": eid})["versions"]) == 3


def test_edit_occurred_and_range_query(opened: Path) -> None:
    eid = ok(
        "store.record",
        {"kind": "note", "payload": {"text": "x"}, "occurred": OCC, "source": "manual"},
    )["entry_id"]
    moved = {
        "start": "2030-01-05T00:00:00Z",
        "end": "2030-01-05T04:00:00Z",
        "precision": "part_of_day",
    }
    out = ok("store.edit", {"entry_id": eid, "changes": {"occurred": moved}})
    assert out["occurred"]["precision"] == "part_of_day"
    hit = ok("store.current", {"start": "2030-01-05T01:00:00Z", "end": "2030-01-05T02:00:00Z"})
    assert len(hit["entries"]) == 1
    miss = ok("store.current", {"start": "2030-01-02T00:00:00Z", "end": "2030-01-03T00:00:00Z"})
    assert miss["entries"] == []


def test_draft_flow(opened: Path) -> None:
    rec = ok(
        "store.record",
        {
            "kind": "sleep",
            "payload": {"quality": 4},
            "occurred": OCC,
            "source": "draft",
            "external_ref": "hc:sleep:1",
        },
    )
    assert rec["confirmed"] is False
    assert ok("store.current")["entries"] == []
    assert len(ok("store.drafts")["entries"]) == 1
    conf = ok("store.confirm_draft", {"entry_id": rec["entry_id"]})
    assert conf["confirmed"] is True
    assert ok("store.drafts")["entries"] == []
    assert len(ok("store.current")["entries"]) == 1


def test_store_errors_map_to_codes(opened: Path) -> None:
    assert err(call("store.history", {"entry_id": "missing"})) == "not_found"
    assert err(call("store.retract", {"entry_id": "missing"})) == "not_found"
    rec = ok(
        "store.record",
        {"kind": "note", "payload": {"text": "x"}, "occurred": OCC, "source": "manual"},
    )
    ok("store.retract", {"entry_id": rec["entry_id"]})
    assert err(call("store.edit", {"entry_id": rec["entry_id"], "changes": {}})) == "conflict"
    assert err(call("store.confirm_draft", {"entry_id": "zz"})) == "not_found"


def test_invalid_args(opened: Path) -> None:
    base = {"kind": "note", "payload": {"text": "x"}, "occurred": OCC, "source": "manual"}
    assert err(call("store.record", {**base, "source": "bogus"})) == "invalid_args"
    assert err(call("store.record", {**base, "kind": 3})) == "invalid_args"
    assert err(call("store.record", {**base, "occurred": {"start": "x", "end": "y"}})) == (
        "invalid_args"
    )
    naive = {**OCC, "start": "2030-01-02T08:10:00", "end": "2030-01-02T08:10:00"}
    assert err(call("store.record", {**base, "occurred": naive})) == "invalid_args"
    assert err(call("store.edit", {"entry_id": "a", "changes": {"kind": "x"}})) == "invalid_args"
    assert err(call("store.current", {"start": "nope"})) == "invalid_args"


def test_internal_error_traceback_only_in_debug(
    fresh_engine: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    def boom(args: dict) -> None:
        raise RuntimeError("kaboom")

    monkeypatch.setitem(bridge._REGISTRY, "test.boom", boom)
    ok("engine.open", {"path": str(fresh_engine)})
    resp = call("test.boom")
    assert err(resp) == "internal" and resp["error"]["detail"] is None
    ok("engine.open", {"path": str(fresh_engine), "debug": True})
    resp = call("test.boom")
    assert "kaboom" in resp["error"]["detail"]["traceback"]


def test_handle_returns_json_for_any_string() -> None:
    for text in ["", "null", "123", '"s"', "{}", '{"v":1}', "\x00", "[]", "{" * 50]:
        assert isinstance(json.loads(handle(text)), dict)
    assert json.loads(handle(None))["ok"] is False  # type: ignore[arg-type]


def _strict(text: str) -> dict:
    def reject(name: str) -> None:
        raise AssertionError(f"non-standard JSON constant {name}")

    return json.loads(text, parse_constant=reject)


def test_non_finite_numbers_are_rejected(opened: Path) -> None:
    for const in ["NaN", "Infinity", "-Infinity"]:
        request = (
            '{"v":1,"id":"n","op":"store.record","args":{"kind":"x","payload":{"a":'
            + const
            + '},"source":"manual","occurred":{"start":"2026-01-02T08:10:00Z",'
            '"end":"2026-01-02T08:10:00Z","precision":"exact","tz":"UTC"}}}'
        )
        resp = _strict(handle(request))
        assert resp["ok"] is False and resp["error"]["code"] == "bad_request"
    assert ok("store.current")["entries"] == []


def test_deep_nesting_is_bad_request() -> None:
    resp = _strict(handle("[" * 100_000))
    assert resp["error"]["code"] == "bad_request"


def test_import_without_numpy() -> None:
    code = (
        "import sys; sys.modules['numpy'] = None\n"
        "import guna_engine.bridge as b, json\n"
        "r = json.loads(b.handle(json.dumps({'v':1,'id':None,'op':'engine.info'})))\n"
        "assert r['ok'] and r['result']['numpy'] is None, r\n"
    )
    subprocess.run([sys.executable, "-I", "-c", code], check=True)


def test_every_registered_op_is_documented() -> None:
    doc = (Path(__file__).parents[1] / "docs" / "bridge.md").read_text()
    for name in bridge._REGISTRY:
        if name.startswith("test."):
            continue
        assert f"`{name}`" in doc, name


def test_invalid_payload_maps_to_its_own_code(opened: Path) -> None:
    base = {"kind": "bowel", "occurred": OCC, "source": "manual"}
    resp = call("store.record", {**base, "payload": {"bristol": 9}})
    assert err(resp) == "invalid_payload"
    assert resp["error"]["detail"] == {"field": "bristol"}
    eid = ok("store.record", {**base, "payload": {"bristol": 4}})["entry_id"]
    resp = call("store.edit", {"entry_id": eid, "changes": {"payload": {"bristol": 4, "x": 1}}})
    assert err(resp) == "invalid_payload"
    assert resp["error"]["detail"] == {"field": "x"}
    assert len(ok("store.history", {"entry_id": eid})["versions"]) == 1


def test_open_records_the_shipped_data_file_versions(fresh_engine: Path):
    ok("engine.open", {"path": str(fresh_engine)})
    seen = bridge._engine.store.knowledge_versions()
    assert seen and all(len(row.sha256) == 64 for row in seen)
    ok("engine.open", {"path": str(fresh_engine)})  # an unchanged restart records nothing new
    assert bridge._engine.store.knowledge_versions() == seen


def test_baselines_series_separates_main_sleep_and_other_reports(opened: Path) -> None:
    ok("settings.set", {"rollover_hour": 3})
    night = ok(
        "store.record",
        {
            "kind": "sleep",
            "payload": {"quality": 4},
            "occurred": {
                "start": "2026-03-07T23:00:00Z",
                "end": "2026-03-08T07:00:00Z",
                "precision": "exact",
                "tz": "UTC",
            },
            "source": "manual",
        },
    )
    rough = ok(
        "store.record",
        {
            "kind": "sleep",
            "payload": {"quality": 1},
            "occurred": {
                "start": "2026-03-08T12:45:00Z",
                "end": "2026-03-08T13:15:00Z",
                "precision": "within_30min",
                "tz": "UTC",
            },
            "source": "manual",
        },
    )
    out = ok(
        "baselines.series",
        {"now": "2026-03-08T18:00:00Z", "tz": "UTC", "span_days": 7},
    )
    assert out["series"]["sleep_hours"][-1]["value"] == 8.0
    felt = out["felt"][-1]
    assert felt["date"] == "2026-03-08"
    assert felt["sleep_entry_id"] == night["entry_id"]
    assert felt["sleep_quality"] == 4.0
    assert felt["awakenings"] is None
    assert felt["other_sleep_reports"] == [
        {
            "entry_id": rough["entry_id"],
            "start": "2026-03-08T12:45:00Z",
            "end": "2026-03-08T13:15:00Z",
            "precision": "within_30min",
            "tz": "UTC",
            "quality": 1.0,
            "awakenings": None,
            "nap": None,
        }
    ]


@pytest.mark.parametrize("source", ["manual", "draft", "import", "passive"])
def test_m02a_bridge_rejects_invalid_food_and_food_after_across_sources(
    opened: Path, source: str
) -> None:
    resp_food = call(
        "store.record",
        {"kind": "food", "payload": {}, "occurred": OCC, "source": source},
    )
    assert err(resp_food) == "invalid_payload"
    expected_food_field = "source" if source == "passive" else "items"
    assert resp_food["error"]["detail"] == {"field": expected_food_field}

    resp_after = call(
        "store.record",
        {
            "kind": "food_after",
            "payload": {"meal": "missing-id", "effects": ["light"]},
            "occurred": OCC,
            "source": source,
        },
    )
    assert err(resp_after) == "invalid_payload"
    expected_after_field = "source" if source == "passive" else "meal"
    assert resp_after["error"]["detail"] == {"field": expected_after_field}

    assert ok("store.current", {"kind": "food"})["entries"] == []
    assert ok("store.current", {"kind": "food_after"})["entries"] == []
    assert ok("store.drafts")["entries"] == []


def test_m02a_bridge_rejects_populated_passive_meals_and_keeps_controls(opened: Path) -> None:
    valid_food = ok(
        "store.record",
        {
            "kind": "food",
            "payload": {"items": ["A"], "portion": "small"},
            "occurred": OCC,
            "source": "manual",
        },
    )
    resp_food = call(
        "store.record",
        {
            "kind": "food",
            "payload": {"items": ["B"], "portion": "usual"},
            "occurred": OCC,
            "source": "passive",
        },
    )
    assert err(resp_food) == "invalid_payload"
    assert resp_food["error"]["detail"] == {"field": "source"}

    resp_after = call(
        "store.record",
        {
            "kind": "food_after",
            "payload": {"meal": valid_food["entry_id"], "effects": ["light"]},
            "occurred": OCC,
            "source": "passive",
        },
    )
    assert err(resp_after) == "invalid_payload"
    assert resp_after["error"]["detail"] == {"field": "source"}

    # Passive sensor control stays valid.
    sensor = ok(
        "store.record",
        {
            "kind": "heart_rate",
            "payload": {"bpm_avg": 60},
            "occurred": OCC,
            "source": "passive",
        },
    )
    assert sensor["source"] == "passive"


def test_medicine_save_and_stop_round_trip(opened: Path) -> None:
    added = ok("medicine.save", {"medicine": {"name": "Synthetic C", "classes": ["other"]}})
    assert added["outcome"] == "added"
    medicine_id = added["medicine"]["id"]
    edited = {
        **added["medicine"],
        "started": "2030-01-02",
        "curve": {
            "onset_min": 10,
            "peak_min": 60,
            "duration_min": 240,
        },
    }
    assert ok("medicine.save", {"medicine": edited})["outcome"] == "updated"
    assert ok("pack.medicines")["items"] == [edited]
    stopped = ok("medicine.stop", {"id": medicine_id, "ended": "2030-04-01"})
    assert stopped["outcome"] == "updated"
    assert stopped["medicine"]["ended"] == "2030-04-01"
    assert ok("pack.medicines")["items"][0]["ended"] == "2030-04-01"


def test_medicine_save_refusals_name_the_field(opened: Path) -> None:
    bad = call("medicine.save", {"medicine": {"name": "Synthetic D", "classes": []}})
    assert err(bad) == "invalid_args"
    assert bad["error"]["detail"] == {"field": "classes"}
    unknown = call(
        "medicine.save", {"medicine": {"id": "test-missing", "name": "X", "classes": ["other"]}}
    )
    assert err(unknown) == "invalid_args"
    assert unknown["error"]["detail"] == {"field": "id"}
    missing = call("medicine.stop", {"id": "test-missing", "ended": "2030-01-01"})
    assert err(missing) == "invalid_args"
    not_date = call(
        "medicine.save", {"medicine": {"name": "X", "classes": ["other"], "ended": "2030-02-30"}}
    )
    assert err(not_date) == "invalid_args"
    assert call("medicine.save", {})["error"]["code"] == "invalid_args"
    assert ok("pack.medicines") == {"items": []}
