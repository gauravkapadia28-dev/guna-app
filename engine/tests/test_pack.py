"""Personal-pack import tests. Synthetic data only."""

import copy
import json
import sqlite3
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

import pytest

from guna_engine import bridge, pack
from guna_engine.pack import PackError, import_pack, validate_pack
from guna_engine.store import SCHEMA_VERSION, Store
from guna_engine.store.schema import MIGRATIONS

REPO = Path(__file__).resolve().parents[2]
EXAMPLE = json.loads(
    (REPO / "data" / "examples" / "personal_pack.example.json").read_text(encoding="utf-8")
)


def example() -> dict[str, Any]:
    return copy.deepcopy(EXAMPLE)


@pytest.fixture
def store() -> Store:
    return Store(":memory:")


def counts(store: Store) -> tuple[int, int]:
    one = "SELECT COUNT(*) FROM "
    return tuple(
        store._conn.execute(one + table).fetchone()[0]
        for table in ("profile_items", "entry_versions")
    )


def test_packaged_schema_matches_the_repo_copy() -> None:
    packaged = Path(pack.__file__).parent / "data" / "personal_pack.schema.json"
    repo = REPO / "data" / "schemas" / "personal_pack.schema.json"
    assert packaged.read_bytes() == repo.read_bytes()


def test_first_import_then_identical_import(store: Store) -> None:
    first = import_pack(store, example())
    assert (first["added"], first["updated"], first["unchanged"]) == (7, 0, 0)
    assert first["by_section"]["medicines"] == {"added": 2, "updated": 0, "unchanged": 0}
    before = counts(store)
    again = import_pack(store, example())
    assert (again["added"], again["updated"], again["unchanged"]) == (0, 0, 7)
    assert counts(store) == before == (7, 3)


def test_changed_dose_makes_version_two(store: Store) -> None:
    import_pack(store, example())
    changed = example()
    changed["medicines"][0]["doses"][0]["amount"] = 20
    assert import_pack(store, changed)["updated"] == 1
    history = store.profile_history("medicines", "med-a")
    assert [v["doses"][0]["amount"] for v in history] == [10, 20]
    assert [m["id"] for m in store.profile_items("medicines")] == ["med-a", "med-b"]
    assert store.profile_items("medicines")[0]["doses"][0]["amount"] == 20


def test_items_absent_from_a_later_pack_stay(store: Store) -> None:
    import_pack(store, example())
    import_pack(store, {"pack_version": 1, "created": "2020-02-01"})
    assert len(store.profile_items("dishes")) == 2
    assert len(store.current("phase_rating")) == 3


def test_phase_rows_become_backfilled_entries(store: Store) -> None:
    import_pack(store, example())
    entries = store.current("phase_rating")
    assert [e.payload["phase"] for e in entries] == [-2, 2, 0]
    for entry in entries:
        assert (entry.source, entry.backfilled, entry.confirmed) == ("import", True, True)
        assert (entry.precision, entry.tz) == ("part_of_day", "Etc/UTC")
    assert entries[0].occurred_start == datetime(2019, 1, 1, tzinfo=UTC)
    assert entries[0].occurred_end == datetime(2019, 3, 31, 23, 59, 59, 999999, tzinfo=UTC)
    # An open end covers the start day only.
    assert entries[2].occurred_end.date() == entries[2].occurred_start.date()


def test_changed_phase_row_versions_its_entry(store: Store) -> None:
    import_pack(store, example())
    changed = example()
    changed["phase_history"][0]["phase"] = -1
    import_pack(store, changed)
    entry = store.current("phase_rating")[0]
    assert (entry.version, entry.payload) == (2, {"phase": -1})
    assert [e.payload["phase"] for e in store.history(entry.entry_id)] == [-2, -1]


def test_note_only_change_keeps_a_correction_made_in_the_app(store: Store) -> None:
    import_pack(store, example())
    entry = store.current("phase_rating")[0]
    store.edit(entry.entry_id, {"payload": {"phase": -3}})
    changed = example()
    changed["phase_history"][0]["note"] = "synthetic"
    assert import_pack(store, changed)["updated"] == 1
    assert store.current("phase_rating")[0].payload == {"phase": -3}


def test_retracted_entry_returns_only_when_its_row_changes(store: Store) -> None:
    import_pack(store, example())
    store.retract(store.current("phase_rating")[0].entry_id)
    import_pack(store, example())
    assert len(store.current("phase_rating")) == 2
    changed = example()
    changed["phase_history"][0]["phase"] = 1
    import_pack(store, changed)
    assert len(store.current("phase_rating")) == 3


@pytest.mark.parametrize(
    ("mutate", "path"),
    [
        (lambda p: p["medicines"][1]["doses"][0].update(amount=0), "medicines[1].doses[0].amount"),
        (lambda p: p["medicines"][0].pop("classes"), "medicines[0].classes"),
        (lambda p: p["medicines"][0].update(classes=[]), "medicines[0].classes"),
        (lambda p: p["medicines"][0].update(classes=["x"]), "medicines[0].classes[0]"),
        (lambda p: p["medicines"][0].update(extra=1), "medicines[0].extra"),
        (lambda p: p["medicines"][0].update(started="2019-13-01"), "medicines[0].started"),
        (lambda p: p["medicines"][0].update(id="Med A"), "medicines[0].id"),
        (lambda p: p["medicines"][1].update(id="med-a"), "medicines[1].id"),
        (lambda p: p["phase_history"][0].update(phase=5), "phase_history[0].phase"),
        (lambda p: p["phase_history"][0].update(phase=True), "phase_history[0].phase"),
        (lambda p: p["phase_history"][1].update(end="2018-01-01"), "phase_history[1].end"),
        (
            lambda p: p["dishes"][1]["ingredients"][0].update(share=float("inf")),
            "dishes[1].ingredients[0].share",
        ),
        (lambda p: p.update(pack_version=True), "pack_version"),
        (lambda p: p.pop("created"), "created"),
        (lambda p: p.update(dishes={}), "dishes"),
    ],
)
def test_invalid_pack_imports_nothing(store: Store, mutate, path: str) -> None:
    data = example()
    mutate(data)
    with pytest.raises(PackError) as caught:
        import_pack(store, data)
    assert caught.value.path == path
    assert counts(store) == (0, 0)


def test_validate_pack_refuses_a_non_object() -> None:
    validate_pack(example())
    with pytest.raises(PackError) as caught:
        validate_pack([])
    assert caught.value.path == "pack"


def test_a_failure_while_writing_rolls_everything_back(
    store: Store, monkeypatch: pytest.MonkeyPatch
) -> None:
    def boom(*args: Any, **kwargs: Any) -> None:
        raise RuntimeError("synthetic")

    monkeypatch.setattr(store, "record", boom)
    with pytest.raises(RuntimeError):
        import_pack(store, example())
    assert counts(store) == (0, 0)


def test_profile_items_are_append_only(store: Store) -> None:
    import_pack(store, example())
    for sql in ("UPDATE profile_items SET retracted = 1", "DELETE FROM profile_items"):
        with pytest.raises(sqlite3.IntegrityError):
            store._conn.execute(sql)


def test_a_schema_one_database_upgrades(tmp_path: Path) -> None:
    path = str(tmp_path / "old.db")
    raw = sqlite3.connect(path)
    raw.executescript(MIGRATIONS[0] + "\nPRAGMA user_version = 1;")
    raw.close()
    upgraded = Store(path)
    assert upgraded._conn.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
    assert import_pack(upgraded, example())["added"] == 7
    upgraded.close()


def call(op: str, args: dict[str, Any]) -> dict[str, Any]:
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": None, "op": op, "args": args})))


def test_bridge_ops(tmp_path: Path) -> None:
    try:
        assert call("engine.open", {"path": str(tmp_path / "guna.db")})["ok"]
        bad = example()
        bad["medicines"][1]["doses"][0]["amount"] = -1
        error = call("pack.import", {"pack": bad})["error"]
        assert error["code"] == "invalid_args"
        assert error["detail"] == {"field": "medicines[1].doses[0].amount"}
        assert call("pack.medicines", {})["result"] == {"items": []}
        assert call("pack.import", {})["error"]["code"] == "invalid_args"
        assert call("pack.import", {"pack": example()})["result"]["added"] == 7
        assert call("pack.medicines", {})["result"]["items"] == EXAMPLE["medicines"]
        assert call("pack.dishes", {})["result"]["items"] == EXAMPLE["dishes"]
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None


def test_example_with_medicine_effects_is_valid() -> None:
    validate_pack(example())
    assert EXAMPLE["medicines"][0]["effects"][0] == {
        "signal": "appetite",
        "direction": "down",
        "size": "medium",
    }


def one_medicine_with_effects(effects: list[dict[str, Any]]) -> dict[str, Any]:
    data = example()
    data["medicines"] = [{**data["medicines"][0], "effects": effects}]
    return data


@pytest.mark.parametrize(
    ("effects", "path"),
    [
        ([{"signal": "appetite"}], "medicines[0].effects[0].direction"),
        (
            [{"signal": "appetite", "direction": "sideways"}],
            "medicines[0].effects[0].direction",
        ),
        ([{"signal": "luck", "direction": "up"}], "medicines[0].effects[0].signal"),
        (
            [{"signal": "appetite", "direction": "up", "why": "x"}],
            "medicines[0].effects[0].why",
        ),
    ],
)
def test_invalid_medicine_effect_imports_nothing(
    store: Store, effects: list[dict[str, Any]], path: str
) -> None:
    with pytest.raises(PackError) as caught:
        import_pack(store, one_medicine_with_effects(effects))
    assert caught.value.path == path
    assert counts(store) == (0, 0)


def test_changed_medicine_effect_makes_version_two(store: Store) -> None:
    import_pack(store, example())
    changed = example()
    changed["medicines"][0]["effects"][0]["size"] = "large"
    assert import_pack(store, changed)["updated"] == 1
    history = store.profile_history("medicines", "med-a")
    assert [len(v["effects"]) for v in history] == [2, 2]
    assert history[-1]["effects"][0] == {
        "signal": "appetite",
        "direction": "down",
        "size": "large",
    }


def with_baseline(state: str = "manda") -> dict[str, Any]:
    data = example()
    data["baseline"] = {"agni": {"state": state}}
    return data


def with_low_doshas(doshas: list[str] | None = None) -> dict[str, Any]:
    data = example()
    data["baseline"] = {"low_doshas": {"doshas": ["kapha"] if doshas is None else doshas}}
    return data


def test_baseline_agni_is_stored_and_read(store: Store) -> None:
    result = import_pack(store, with_baseline("manda"))
    assert result["by_section"]["baseline"] == {"added": 1, "updated": 0, "unchanged": 0}
    assert pack.baseline_agni(store) == "manda"
    assert store.profile_items("baseline") == [{"state": "manda"}]


def test_baseline_agni_is_none_without_the_section(store: Store) -> None:
    import_pack(store, example())
    assert pack.baseline_agni(store) is None


def test_baseline_agni_versions_on_change(store: Store) -> None:
    import_pack(store, with_baseline("manda"))
    assert import_pack(store, with_baseline("sama"))["by_section"]["baseline"]["updated"] == 1
    assert pack.baseline_agni(store) == "sama"
    assert [v["state"] for v in store.profile_history("baseline", "agni")] == ["manda", "sama"]


def test_baseline_low_doshas_is_stored_and_read(store: Store) -> None:
    result = import_pack(store, with_low_doshas())
    assert result["by_section"]["baseline"] == {"added": 1, "updated": 0, "unchanged": 0}
    assert pack.baseline_low_doshas(store) == ["kapha"]
    assert pack.baseline_agni(store) is None
    assert store.profile_items("baseline") == [{"doshas": ["kapha"]}]


def test_baseline_low_doshas_is_empty_without_the_section(store: Store) -> None:
    import_pack(store, example())
    assert pack.baseline_low_doshas(store) == []


def test_baseline_low_doshas_versions_on_change(store: Store) -> None:
    import_pack(store, with_low_doshas(["kapha"]))
    changed = with_low_doshas(["vata", "pitta"])
    assert import_pack(store, changed)["by_section"]["baseline"]["updated"] == 1
    assert pack.baseline_low_doshas(store) == ["vata", "pitta"]
    assert [v["doshas"] for v in store.profile_history("baseline", "low_doshas")] == [
        ["kapha"],
        ["vata", "pitta"],
    ]


def test_baseline_agni_and_low_doshas_coexist(store: Store) -> None:
    data = example()
    data["baseline"] = {
        "agni": {"state": "manda"},
        "low_doshas": {"doshas": ["kapha"]},
    }
    import_pack(store, data)
    assert pack.baseline_agni(store) == "manda"
    assert pack.baseline_low_doshas(store) == ["kapha"]


@pytest.mark.parametrize(
    ("baseline", "path"),
    [
        ({"agni": {"state": "wild"}}, "baseline.agni.state"),
        ({"pitta": {"state": "manda"}}, "baseline.pitta"),
        ({"agni": {}}, "baseline.agni.state"),
        ({"agni": {"state": "manda", "extra": 1}}, "baseline.agni.extra"),
        ({"agni": "manda"}, "baseline.agni"),
        ({"low_doshas": {"doshas": ["kapha", "kapha"]}}, "baseline.low_doshas.doshas"),
        ({"low_doshas": {"doshas": []}}, "baseline.low_doshas.doshas"),
        ({"low_doshas": {"doshas": ["kapha", "unknown"]}}, "baseline.low_doshas.doshas[1]"),
        ({"low_doshas": {"doshas": ["kapha", 1]}}, "baseline.low_doshas.doshas[1]"),
        ({"low_doshas": {}}, "baseline.low_doshas.doshas"),
        ({"low_doshas": {"doshas": ["kapha"], "extra": 1}}, "baseline.low_doshas.extra"),
        ({"low_doshas": "kapha"}, "baseline.low_doshas"),
    ],
)
def test_invalid_baseline_imports_nothing(
    store: Store, baseline: dict[str, Any], path: str
) -> None:
    data = example()
    data["baseline"] = baseline
    with pytest.raises(PackError) as caught:
        import_pack(store, data)
    assert caught.value.path == path
    assert counts(store) == (0, 0)


def test_bridge_pack_import_with_baseline(tmp_path: Path) -> None:
    try:
        assert call("engine.open", {"path": str(tmp_path / "guna.db")})["ok"]
        result = call("pack.import", {"pack": with_baseline("tikshna")})["result"]
        assert result["by_section"]["baseline"] == {"added": 1, "updated": 0, "unchanged": 0}
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None


def test_bridge_pack_import_with_low_doshas(tmp_path: Path) -> None:
    try:
        assert call("engine.open", {"path": str(tmp_path / "guna.db")})["ok"]
        result = call("pack.import", {"pack": with_low_doshas()})["result"]
        assert result["by_section"]["baseline"] == {"added": 1, "updated": 0, "unchanged": 0}
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None


# -- medicines edited in the app ---------------------------------------------------


def _medicine(**extra: Any) -> dict[str, Any]:
    """A synthetic medicine record; the names and numbers mean nothing."""
    record: dict[str, Any] = {"id": "test-a", "name": "Synthetic A", "classes": ["other"]}
    record.update(extra)
    return record


def _seed(store: Store, record: dict[str, Any]) -> dict[str, Any]:
    """A medicine already in the profile, as an earlier import or add left it."""
    store.put_profile_item("medicines", record["id"], record)
    return record


def test_app_add_mints_an_id_and_stores_only_what_was_sent(store: Store) -> None:
    result = pack.save_medicine(
        store,
        {
            "name": "Synthetic B",
            "classes": ["supplement"],
            "doses": [{"amount": 2, "unit": "tablet"}],
        },
    )
    assert result["outcome"] == "added"
    minted = result["medicine"]["id"]
    assert minted.startswith("med-") and len(minted) == 16
    assert result["medicine"] == {
        "id": minted,
        "name": "Synthetic B",
        "classes": ["supplement"],
        "doses": [{"amount": 2, "unit": "tablet"}],
    }
    assert store.profile_items("medicines") == [result["medicine"]]


def test_app_edit_keeps_history_and_reports_unchanged(store: Store) -> None:
    first = _seed(store, _medicine())
    edited = {**first, "name": "Synthetic A2", "started": "2030-01-05"}
    assert pack.save_medicine(store, edited)["outcome"] == "updated"
    assert pack.save_medicine(store, edited)["outcome"] == "unchanged"
    history = store.profile_history("medicines", "test-a")
    assert history == [first, edited]
    assert store.profile_items("medicines") == [edited]


def test_app_edit_of_an_unknown_id_is_refused(store: Store) -> None:
    with pytest.raises(PackError, match="^id: is not a medicine"):
        pack.save_medicine(store, _medicine(id="test-missing"))
    assert store.profile_items("medicines") == []


def test_app_save_refuses_a_bad_record_before_writing(store: Store) -> None:
    bad_curve = _medicine(curve={"onset_min": 30, "peak_min": 10, "duration_min": 60})
    with pytest.raises(PackError, match="^curve: needs"):
        pack.save_medicine(store, bad_curve)
    with pytest.raises(PackError, match="^ended: is before started"):
        pack.save_medicine(store, _medicine(started="2030-02-01", ended="2030-01-01"))
    with pytest.raises(PackError, match="^classes: needs at least 1"):
        pack.save_medicine(store, _medicine(classes=[]))
    with pytest.raises(PackError, match="^dose_extra: is not a known field"):
        pack.save_medicine(store, _medicine(dose_extra=1))
    assert counts(store) == (0, 0)


def test_stop_sets_ended_and_keeps_the_record(store: Store) -> None:
    _seed(store, _medicine(started="2030-01-01"))
    result = pack.stop_medicine(store, "test-a", "2030-03-01")
    assert result["outcome"] == "updated"
    assert result["medicine"] == _medicine(started="2030-01-01", ended="2030-03-01")
    assert len(store.profile_history("medicines", "test-a")) == 2


def test_stop_refuses_an_end_before_the_start(store: Store) -> None:
    _seed(store, _medicine(started="2030-01-01"))
    with pytest.raises(PackError, match="^ended: is before started"):
        pack.stop_medicine(store, "test-a", "2029-12-31")
    with pytest.raises(PackError, match="^id: is not a medicine"):
        pack.stop_medicine(store, "test-zz", "2030-01-02")


def test_a_reimport_of_an_older_file_keeps_the_app_edit(store: Store) -> None:
    data = example()
    import_pack(store, data)
    medicine = data["medicines"][0]
    pack.save_medicine(store, {**medicine, "name": "Edited in app"})
    pack.stop_medicine(store, medicine["id"], "2030-03-01")
    outcome = import_pack(store, data)
    assert outcome["by_section"]["medicines"]["updated"] == 0
    latest = store.profile_items("medicines")[0]
    assert (latest["name"], latest["ended"]) == ("Edited in app", "2030-03-01")


def test_a_file_with_a_new_value_still_updates_a_medicine(store: Store) -> None:
    data = example()
    import_pack(store, data)
    data["medicines"][0]["name"] = "Changed in file"
    outcome = import_pack(store, data)
    assert outcome["by_section"]["medicines"]["updated"] == 1
    assert store.profile_items("medicines")[0]["name"] == "Changed in file"
