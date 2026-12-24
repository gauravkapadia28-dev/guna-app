"""ADR-014 Phase 2 (v15): date-only meals keep the chosen date and never become a time.

Synthetic data only.
"""

from __future__ import annotations

import json
import sqlite3
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, date, datetime, timedelta
from pathlib import Path
from typing import Any

import pytest

from guna_engine import (
    backup,
    bridge,
    calendar_view,
    diary_search,
    effect_checks,
    export,
    food,
    food_variations,
)
from guna_engine.exposures import exposures, stomach_reading
from guna_engine.incompatibility import group_sittings
from guna_engine.kinds import PayloadError
from guna_engine.quality_ledger import quality_reading
from guna_engine.similar import similar_exposures
from guna_engine.spans import span_days
from guna_engine.store import ConflictError, DiaryConflictError, SchemaTooNewError, Store
from guna_engine.store import schema as schema_mod
from guna_engine.store.time_shape import parse_date_only, read_date_only

NOW = datetime(2030, 3, 10, 12, 0, tzinfo=UTC)
FULL = {"items": ["shali_rice"], "portion": "usual"}


def _day(text: str, tz: str = "UTC", hour: int | None = 3) -> dict[str, Any]:
    if hour is None:
        return {"local_date": text, "basis": "civil_day", "tz": tz}
    return {"local_date": text, "basis": "logical_day", "rollover_hour": hour, "tz": tz}


class _Clock:
    def __init__(self) -> None:
        self.now = NOW

    def __call__(self) -> datetime:
        return self.now


@pytest.fixture
def clock() -> _Clock:
    return _Clock()


@pytest.fixture
def store(clock: _Clock) -> Iterator[Store]:
    with closing(Store(":memory:", clock=clock)) as db:
        yield db


def _ate(store: Store, action: str, day: dict[str, Any], payload: dict | None = None) -> dict:
    return store.save_manual_meal(
        instance=store.db_id,
        action_id=action,
        intent="ate",
        payload=payload or {},
        date_only=day,
    )


def _edit(store: Store, action: str, entry_id: str, version: int, payload: dict, **time: Any):
    return store.save_manual_meal(
        instance=store.db_id,
        action_id=action,
        intent="edit",
        entry_id=entry_id,
        expected_version=version,
        payload=payload,
        **time,
    )


# -- storage ------------------------------------------------------------------------------


def test_saves_the_chosen_date_with_a_half_open_envelope(store: Store) -> None:
    ack = _ate(store, "a1", _day("2030-03-07"))
    entry = store.latest_entry(ack["entry_id"])
    assert entry is not None
    assert ack["time_shape"] == entry.time_shape == "date_only"
    assert entry.local_date == date(2030, 3, 7)
    assert entry.precision == "part_of_day"
    assert entry.occurred_start == datetime(2030, 3, 7, 3, tzinfo=UTC)
    assert entry.occurred_end == datetime(2030, 3, 8, 3, tzinfo=UTC)
    assert json.loads(entry.time_meta or "") == _day("2030-03-07")
    assert entry.payload == {}
    assert store.current("food") == []
    assert store.current("food", include_date_only=True) == [entry]


@pytest.mark.parametrize(("text", "hours"), [("2026-03-07", 23), ("2026-10-31", 25)])
def test_envelope_follows_daylight_saving(text: str, hours: int) -> None:
    start, end = parse_date_only(_day(text, "America/New_York")).envelope()
    assert end - start == timedelta(hours=hours)


@pytest.mark.parametrize(
    "bad",
    [
        {},
        {"local_date": "2030-03-07"},
        _day("2030-3-7"),
        _day("2030-02-30"),
        _day("20300307"),
        _day("2030-03-07", "Not/AZone"),
        _day("2030-03-07", ""),
        _day("2030-03-07", hour=6),
        _day("2030-03-07") | {"rollover_hour": True},
        _day("2030-03-07") | {"basis": "guess"},
        _day("2030-03-07") | {"clock": "12:00"},
        _day("2030-03-07", hour=None) | {"rollover_hour": 3},
        _day("0001-01-01", "Asia/Tokyo", 0),
        _day("9999-12-31"),
    ],
)
def test_bad_dates_write_nothing(store: Store, bad: dict[str, Any]) -> None:
    with pytest.raises(PayloadError):
        _ate(store, "bad", bad)
    assert store.connection.execute("SELECT COUNT(*) FROM entry_versions").fetchone()[0] == 0
    assert store.diary_action("bad") is None


def test_today_is_allowed_and_tomorrow_is_not(store: Store, clock: _Clock) -> None:
    _ate(store, "today", _day("2030-03-10"))
    with pytest.raises(PayloadError, match="after today"):
        _ate(store, "tomorrow", _day("2030-03-11"))
    # 02:59 still belongs to the previous logical day; 03:00 opens the next one.
    clock.now = datetime(2030, 3, 11, 2, 59, tzinfo=UTC)
    with pytest.raises(PayloadError, match="after today"):
        _ate(store, "early", _day("2030-03-11"))
    clock.now = datetime(2030, 3, 11, 3, 0, tzinfo=UTC)
    _ate(store, "opened", _day("2030-03-11"))


def test_a_date_and_a_time_together_are_refused(store: Store) -> None:
    with pytest.raises(ValueError, match="not both"):
        store.save_manual_meal(
            instance=store.db_id,
            action_id="both",
            intent="ate",
            payload={},
            occurred=NOW,
            precision="exact",
            tz="UTC",
            date_only=_day("2030-03-07"),
        )


@pytest.mark.parametrize("meta", [None, "", "[]", "7", "{", '{"local_date":"2030-03-07"}'])
def test_unreadable_meta_reads_as_no_date(meta: str | None) -> None:
    assert read_date_only(meta) is None


# -- retries and edits --------------------------------------------------------------------


def test_retry_returns_the_first_save_and_a_changed_date_conflicts(store: Store) -> None:
    first = _ate(store, "a1", _day("2030-03-07"))
    again = _ate(store, "a1", _day("2030-03-07"))
    assert again["replayed"] is True
    assert (again["entry_id"], again["time_shape"]) == (first["entry_id"], "date_only")
    with pytest.raises(DiaryConflictError):
        _ate(store, "a1", _day("2030-03-08"))
    assert len(store.current("food", include_date_only=True)) == 1


def test_adding_details_keeps_the_date(store: Store) -> None:
    ack = _ate(store, "a1", _day("2030-03-07", "Asia/Tokyo"))
    _edit(store, "a2", ack["entry_id"], 1, FULL)
    entry = store.latest_entry(ack["entry_id"])
    assert entry is not None
    assert (entry.version, entry.payload, entry.tz) == (2, FULL, "Asia/Tokyo")
    assert entry.local_date == date(2030, 3, 7)


def test_date_to_time_and_back_with_history_and_as_of(store: Store, clock: _Clock) -> None:
    ack = _ate(store, "a1", _day("2030-03-07"), FULL)
    entry_id = ack["entry_id"]
    dated_at = clock.now
    clock.now += timedelta(minutes=5)
    timed = datetime(2030, 3, 7, 13, 0, tzinfo=UTC)
    _edit(store, "a2", entry_id, 1, FULL, occurred=timed, precision="exact", tz="UTC")
    now_timed = store.latest_entry(entry_id)
    assert now_timed is not None
    assert (now_timed.time_shape, now_timed.time_meta) == ("instant", None)
    assert now_timed.occurred_start == timed
    assert [e.entry_id for e in store.current("food")] == [entry_id]
    before = store.as_of(dated_at)
    assert before.current("food") == []
    assert before.current("food", include_date_only=True)[0].local_date == date(2030, 3, 7)

    _edit(store, "a3", entry_id, 2, FULL, date_only=_day("2030-03-06"))
    assert store.current("food") == []
    assert store.latest_entry(entry_id).local_date == date(2030, 3, 6)  # type: ignore[union-attr]
    assert [e.time_shape for e in store.history(entry_id)] == ["date_only", "instant", "date_only"]


@pytest.mark.parametrize(
    "partial",
    [{"precision": "exact"}, {"tz": "UTC"}, {"occurred": NOW}, {"occurred": NOW, "tz": "UTC"}],
)
def test_the_envelope_never_leaks_into_a_time(store: Store, partial: dict[str, Any]) -> None:
    ack = _ate(store, "a1", _day("2030-03-07"))
    with pytest.raises(ValueError, match="needs occurred, precision and tz"):
        _edit(store, "a2", ack["entry_id"], 1, {}, **partial)
    assert len(store.history(ack["entry_id"])) == 1


def test_generic_edit_is_refused_and_undo_restores_the_date(store: Store) -> None:
    ack = _ate(store, "a1", _day("2030-03-07"), FULL)
    entry_id = ack["entry_id"]
    with pytest.raises(ValueError, match="diary.save_meal"):
        store.edit(entry_id, {"payload": FULL})
    with pytest.raises(ConflictError):
        _edit(store, "stale", entry_id, 7, FULL)
    _edit(store, "a2", entry_id, 1, FULL, occurred=NOW, precision="exact", tz="UTC")
    undone = store.restore_version(entry_id, 1, 2)
    assert (undone.version, undone.local_date) == (3, date(2030, 3, 7))
    assert store.current("food") == []


def test_retract_and_replay(store: Store) -> None:
    ack = _ate(store, "a1", _day("2030-03-07"))
    gone = store.retract_meal(
        instance=store.db_id, action_id="r1", entry_id=ack["entry_id"], expected_version=1
    )
    assert (gone["retracted"], gone["time_shape"]) == (True, "date_only")
    replay = _ate(store, "a1", _day("2030-03-07"))
    assert (replay["replayed"], replay["retracted"], replay["version"]) == (True, True, 1)
    assert store.current("food", include_date_only=True) == []


# -- readers that need a time ---------------------------------------------------------------


def _readings(store: Store) -> tuple[Any, ...]:
    at = datetime(2030, 3, 8, 9, 0, tzinfo=UTC)
    foods = store.current("food")
    return (
        quality_reading(store, at),
        exposures(store, at - timedelta(days=3), at, "UTC"),
        [[e.entry_id for e in s] for s in group_sittings(foods)],
        food.recent_meals(foods),
    )


@pytest.mark.parametrize("payload", [{}, {"items": ["shali_rice"]}, FULL])
def test_timed_calculations_ignore_date_only_meals(store: Store, payload: dict[str, Any]) -> None:
    for hour in (7, 12):
        at = datetime(2030, 3, 7, hour, 0, tzinfo=UTC)
        store.record("food", FULL, at, "exact", "manual", "UTC")
    before = _readings(store)
    for i, text in enumerate(("2030-03-07", "2030-03-08")):
        _ate(store, f"d{i}", _day(text), payload)
    assert _readings(store) == before


def test_a_date_only_meal_never_proves_a_full_stomach(store: Store) -> None:
    ack = _ate(store, "a1", _day("2030-03-08"), FULL)
    entry = store.latest_entry(ack["entry_id"])
    # The envelope opens at 03:00; an unfiltered reader would say "fed" at 04:00.
    assert stomach_reading(datetime(2030, 3, 8, 4, 0, tzinfo=UTC), [entry]) == (None, False)


def test_linked_checks_have_no_elapsed_time(store: Store) -> None:
    ack = _ate(store, "a1", _day("2030-03-07"), FULL)
    meal = ack["entry_id"]
    at = datetime(2030, 3, 7, 15, 0, tzinfo=UTC)
    store.record("effect_check", {"exposure": meal, "body": 2}, at, "exact", "manual", "UTC")
    store.record("food_after", {"meal": meal, "effects": ["heavy"]}, at, "exact", "manual", "UTC")
    assert [r.elapsed for r in effect_checks.check_rows(store)] == [None]
    with pytest.raises(ValueError, match="without a time"):
        similar_exposures(store, meal)


def test_untimed_counts_and_names_still_include_them(store: Store) -> None:
    payload = {
        **FULL,
        "item_keys": ["K1"],
        "variations": {
            "version": 1,
            "observations": [
                {
                    "dimension": "pungency",
                    "scope": "item",
                    "item_key": "K1",
                    "comparison": "more",
                }
            ],
        },
    }
    _ate(store, "a1", _day("2030-03-07"), payload)
    summary = food_variations.variation_summary(store)
    assert [d["dish"] for d in summary["dishes"]] == ["shali_rice"]
    assert food.recent_items(store.current("food", include_date_only=True)) == ["shali_rice"]


# -- ADR-008 §4 and the calendar ------------------------------------------------------------


def _typical_span(store: Store) -> None:
    store.record(
        "food",
        {**FULL, "span": {"mode": "typical", "days_off": 0}},
        (datetime(2030, 3, 5, tzinfo=UTC), datetime(2030, 3, 9, tzinfo=UTC)),
        "day_span",
        "manual",
        "UTC",
    )


def _bases(store: Store, tz: str = "UTC") -> dict[str, str]:
    found = span_days(store, "food", date(2030, 3, 5), date(2030, 3, 8), tz)
    return {d.date.isoformat(): d.basis for d in found.days}


@pytest.mark.parametrize(
    "zone_and_hour",
    [("UTC", 3), ("UTC", None), ("Pacific/Kiritimati", 0), ("Pacific/Pago_Pago", 5)],
)
def test_overrides_a_span_on_the_chosen_date_only(
    store: Store, zone_and_hour: tuple[str, int | None]
) -> None:
    _typical_span(store)
    ack = _ate(store, "a1", _day("2030-03-07", *zone_and_hour))
    expected = {
        "2030-03-05": "span",
        "2030-03-06": "span",
        "2030-03-07": "entries",
        "2030-03-08": "span",
    }
    for tz in ("UTC", "Asia/Tokyo", "America/Los_Angeles"):
        assert _bases(store, tz) == expected
    rows = exposures(store, datetime(2030, 3, 5, tzinfo=UTC), NOW, "UTC").rows
    assert date(2030, 3, 7) not in {r.day for r in rows if r.from_span}
    assert date(2030, 3, 6) in {r.day for r in rows if r.from_span}
    view = calendar_view.day_view(store, date(2030, 3, 7), "UTC", 3)
    assert [s["overridden"] for s in view["spans"]] == [True]
    store.retract_meal(
        instance=store.db_id, action_id="r", entry_id=ack["entry_id"], expected_version=1
    )
    assert set(_bases(store).values()) == {"span"}


@pytest.mark.parametrize("tz", ["UTC", "Pacific/Kiritimati", "America/Los_Angeles"])
@pytest.mark.parametrize("rollover", [0, 5])
def test_calendar_keeps_the_date_in_any_zone_without_continuations(
    store: Store, tz: str, rollover: int
) -> None:
    ack = _ate(store, "a1", _day("2030-03-07", "Asia/Tokyo"))
    month = calendar_view.month(store, 2030, 3, tz, rollover)
    counted = [d["date"] for d in month["days"] if d["entries"]]
    assert counted == ["2030-03-07"]
    assert not any(d["continuations"] for d in month["days"])
    for day, n in ((date(2030, 3, 6), 0), (date(2030, 3, 7), 1), (date(2030, 3, 8), 0)):
        view = calendar_view.day_view(store, day, tz, rollover)
        assert len(view["entries"]) == n
        assert view["continuations"] == []
    item = calendar_view.day_view(store, date(2030, 3, 7), tz, rollover)["entries"][0]
    assert (item["entry_id"], item["time_shape"], item["local_date"]) == (
        ack["entry_id"],
        "date_only",
        "2030-03-07",
    )


def test_calendar_lists_date_only_meals_after_timed_ones(store: Store) -> None:
    _ate(store, "a1", _day("2030-03-07"))
    late = datetime(2030, 3, 7, 22, 0, tzinfo=UTC)
    store.record("note", {"text": "synthetic"}, late, "exact", "manual", "UTC")
    view = calendar_view.day_view(store, date(2030, 3, 7), "UTC", 3)
    assert [e["kind"] for e in view["entries"]] == ["note", "food"]


# -- search ---------------------------------------------------------------------------------


def test_search_finds_the_date_and_the_words(store: Store) -> None:
    ack = _ate(store, "a1", _day("2030-03-07", "Asia/Tokyo"), {"items": ["synthetic stew"]})

    def ids(query: str = "", **kw: Any) -> list[str]:
        return [r["entry_id"] for r in diary_search.search(store, query, **kw)["results"]]

    assert ids("stew") == ids("2030-03-07") == [ack["entry_id"]]
    assert ids("2030-03-06") == []  # the UTC day the envelope opens on
    for tz in ("UTC", "America/Los_Angeles"):
        assert ids(day=date(2030, 3, 7), tz=tz) == [ack["entry_id"]]
        assert ids(day=date(2030, 3, 6), tz=tz) == []
        assert ids(day=date(2030, 3, 8), tz=tz) == []
    result = diary_search.search(store, "stew")["results"][0]
    assert (result["time_shape"], result["local_date"]) == ("date_only", "2030-03-07")
    assert ids("stew", private_mode=True) == []
    store.retract_meal(
        instance=store.db_id, action_id="r", entry_id=ack["entry_id"], expected_version=1
    )
    assert ids("stew") == []
    assert ids("stew", include_retracted=True) == [ack["entry_id"]]


# -- bridge -----------------------------------------------------------------------------------


def _call(op: str, args: dict[str, Any] | None = None) -> dict[str, Any]:
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args or {}})))


@pytest.fixture
def instance(tmp_path: Path) -> Iterator[str]:
    assert _call("engine.open", {"path": str(tmp_path / "b.db"), "debug": True})["ok"]
    yield _call("engine.info")["result"]["db_id"]
    if bridge._engine.store is not None:
        bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None


def test_bridge_wire_shape(instance: str) -> None:
    args = {
        "instance": instance,
        "action_id": "act-003",
        "intent": "ate",
        "time": {"shape": "date_only", **_day("2026-03-07")},
        "payload": {},
    }
    saved = _call("diary.save_meal", args)["result"]
    assert saved["time_shape"] == "date_only"
    assert _call("store.current", {"kind": "food"})["result"]["entries"] == []
    listed = _call("store.current", {"kind": "food", "include_date_only": True})["result"]
    assert [e["local_date"] for e in listed["entries"]] == ["2026-03-07"]
    history = _call("store.history", {"entry_id": saved["entry_id"]})["result"]["versions"]
    assert history[0]["local_date"] == "2026-03-07"
    refused = _call(
        "diary.save_meal", args | {"action_id": "u", "time": {"shape": "unknown_time", "tz": "UTC"}}
    )
    assert refused["ok"] is False
    assert "unknown_time" in refused["error"]["message"]


# -- migration, backup and restore -------------------------------------------------------------


def _build(path: Path, version: int) -> None:
    with closing(sqlite3.connect(path, isolation_level=None)) as conn:
        for i in range(version):
            conn.executescript(
                f"BEGIN;\n{schema_mod.MIGRATIONS[i]}\nPRAGMA user_version = {i + 1};\nCOMMIT;"
            )


def _user_version(path: Path) -> int:
    with closing(sqlite3.connect(path)) as conn:
        return conn.execute("PRAGMA user_version").fetchone()[0]


def test_v14_file_migrates_and_a_failed_step_rolls_back(tmp_path: Path) -> None:
    good, bad = tmp_path / "good.db", tmp_path / "bad.db"
    for path in (good, bad):
        _build(path, 14)
    with Store(str(good), clock=lambda: NOW) as store:
        _ate(store, "a1", _day("2030-03-07"))
    assert _user_version(good) == 15
    with closing(sqlite3.connect(bad)) as conn:
        conn.execute("CREATE INDEX entry_versions_time_shape ON entry_versions (time_shape)")
        conn.commit()
    with pytest.raises(sqlite3.OperationalError):
        Store(str(bad))
    assert _user_version(bad) == 14


def test_a_v14_engine_refuses_a_v15_file(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    path, dest = tmp_path / "v15.db", tmp_path / "keep.gunabak"
    with Store(str(path), clock=lambda: NOW) as store:
        _ate(store, "a1", _day("2030-03-07"))
    dest.write_bytes(b"KEEP")
    monkeypatch.setattr(schema_mod, "SCHEMA_VERSION", 14)
    monkeypatch.setattr(backup, "SCHEMA_VERSION", 14)
    with pytest.raises(SchemaTooNewError):
        Store(str(path))
    with pytest.raises(SchemaTooNewError):
        backup.inspect(str(path))
    with pytest.raises(SchemaTooNewError):
        backup.snapshot(str(dest), source=str(path))
    assert dest.read_bytes() == b"KEEP"
    assert _user_version(path) == 15


def test_inspect_shows_the_date_not_the_envelope(tmp_path: Path) -> None:
    snap = str(tmp_path / "s.gunabak")
    with Store(str(tmp_path / "live.db"), clock=lambda: NOW) as store:
        backup.snapshot(snap, store=store)
        empty = backup.inspect(snap)
        assert (empty["entries"], empty["newest_entry"], empty["newest_date"]) == (0, None, None)
        _ate(store, "a1", _day("2030-03-07", "Asia/Tokyo"))
        backup.snapshot(snap, store=store)
        only = backup.inspect(snap)
        assert (only["entries"], only["newest_entry"]) == (1, None)
        assert only["newest_date"] == "2030-03-07"
        at = datetime(2030, 3, 6, 9, 0, tzinfo=UTC)
        store.record("note", {"text": "synthetic"}, at, "exact", "manual", "UTC")
        backup.snapshot(snap, store=store)
    mixed = backup.inspect(snap)
    assert mixed["entries"] == 2
    assert mixed["newest_entry"].startswith("2030-03-06T09:00")
    assert mixed["newest_date"] == "2030-03-07"


def test_inspect_still_reads_a_v13_backup(tmp_path: Path) -> None:
    path = tmp_path / "v13.db"
    _build(path, 13)
    found = backup.inspect(str(path))
    assert (found["schema_version"], found["newest_date"]) == (13, None)


def test_restore_and_export_keep_the_date_and_refuse_old_actions(tmp_path: Path) -> None:
    snap = str(tmp_path / "s.gunabak")
    with Store(str(tmp_path / "live.db"), clock=lambda: NOW) as live:
        old = live.db_id
        ack = _ate(live, "act-secret", _day("2030-03-07"))
        backup.snapshot(snap, store=live)
        rows = export.dump(live, {}, now=NOW)["tables"]["entry_versions"]
    assert json.loads(rows[0]["time_meta"]) == _day("2030-03-07")
    assert b"act-secret" not in Path(snap).read_bytes()
    with Store(str(tmp_path / "other.db"), clock=lambda: NOW) as target:
        backup.restore(target, snap)
        found = target.current("food", include_date_only=True)
        assert [(e.entry_id, e.local_date) for e in found] == [(ack["entry_id"], date(2030, 3, 7))]
        with pytest.raises(DiaryConflictError) as err:
            target.save_manual_meal(
                instance=old,
                action_id="act-secret",
                intent="ate",
                payload={},
                date_only=_day("2030-03-07"),
            )
        assert err.value.detail["reason"] == "stale_instance"
        (tmp_path / "broken").write_bytes(b"not a database")
        with pytest.raises(ValueError, match="not a Guna"):
            backup.restore(target, str(tmp_path / "broken"))
        assert target.current("food", include_date_only=True) == found


@pytest.mark.parametrize(("hour", "flagged"), [(13, True), (2, False)])
def test_a_food_draft_on_the_day_is_flagged_as_a_possible_repeat(
    store: Store, hour: int, flagged: bool
) -> None:
    # 02:00 is still the day before, with a rollover hour of 3.
    meal = _ate(store, "a1", _day("2030-03-07"))
    _, draft = store.record_passive(
        "food",
        dict(FULL),
        datetime(2030, 3, 7, hour, tzinfo=UTC),
        "order:synthetic:1",
        NOW,
        "UTC",
        source="draft",
    )
    found = [e.entry_id for e in store.draft_duplicates().get(draft.entry_id, [])]
    assert found == ([meal["entry_id"]] if flagged else [])
    if flagged:
        merged = store.merge_draft(draft.entry_id, meal["entry_id"])
        assert (merged.time_shape, merged.local_date) == ("date_only", date(2030, 3, 7))
        assert merged.payload == FULL
