"""Event store tests. Synthetic data only."""

import re
import sqlite3
from datetime import UTC, datetime
from pathlib import Path

import pytest

import guna_engine.store as store_pkg
from guna_engine.store import (
    SCHEMA_VERSION,
    ConflictError,
    NotFoundError,
    SchemaTooNewError,
    Store,
)


def t(day: int, hour: int = 12, minute: int = 0) -> datetime:
    return datetime(2030, 1, day, hour, minute, tzinfo=UTC)


class FakeClock:
    def __init__(self, start: datetime) -> None:
        self.now = start

    def __call__(self) -> datetime:
        return self.now

    def set(self, moment: datetime) -> None:
        self.now = moment


@pytest.fixture
def clock() -> FakeClock:
    return FakeClock(t(10))


@pytest.fixture
def db(clock: FakeClock) -> Store:
    return Store(":memory:", clock=clock)


def rec(db: Store, kind: str = "phase_rating", when: datetime | None = None, **kw):
    args = {
        "payload": {"phase": 3},
        "occurred": when or t(1),
        "precision": "exact",
        "source": "manual",
        "tz": "Etc/UTC",
    }
    args.update(kw)
    return db.record(kind, **args)


def test_record_sets_both_clocks(db: Store, clock: FakeClock) -> None:
    e = rec(db, when=t(1, 8))
    assert e.version == 1 and e.supersedes is None
    assert e.occurred_start == e.occurred_end == t(1, 8)
    assert e.logged_at == t(10)
    assert e.confirmed and not e.retracted and not e.backfilled


def test_backdated_entry_keeps_logged_at(db: Store, clock: FakeClock) -> None:
    clock.set(t(20))
    e = rec(db, when=t(2))
    assert e.occurred_start == t(2) and e.logged_at == t(20)
    assert db.current() == [e]


def test_edit_keeps_history(db: Store, clock: FakeClock) -> None:
    e1 = rec(db)
    clock.set(t(11))
    e2 = db.edit(e1.entry_id, {"payload": {"phase": 4}})
    assert (e2.version, e2.supersedes, e2.payload) == (2, 1, {"phase": 4})
    assert e2.occurred_start == e1.occurred_start
    hist = db.history(e1.entry_id)
    assert [h.version for h in hist] == [1, 2]
    assert hist[0].payload == {"phase": 3} and hist[0].logged_at == t(10)
    assert db.current() == [e2]


def test_edit_time_and_precision(db: Store) -> None:
    e = rec(db)
    e2 = db.edit(e.entry_id, {"occurred": t(1, 9), "precision": "within_30min"})
    assert e2.occurred_start == t(1, 8, 45) and e2.occurred_end == t(1, 9, 15)
    e3 = db.edit(e.entry_id, {"occurred": (t(1, 6), t(1, 11)), "precision": "part_of_day"})
    assert (e3.occurred_start, e3.occurred_end) == (t(1, 6), t(1, 11))


def test_edit_rejects_unknown_fields_and_bad_times(db: Store) -> None:
    e = rec(db)
    with pytest.raises(ValueError):
        db.edit(e.entry_id, {"kind": "note"})
    with pytest.raises(ValueError):
        db.edit(e.entry_id, {"occurred": (t(2), t(1)), "precision": "part_of_day"})
    with pytest.raises(NotFoundError):
        db.edit("nope", {})


def test_retract(db: Store, clock: FakeClock) -> None:
    e = rec(db)
    clock.set(t(11))
    r = db.retract(e.entry_id)
    assert r.retracted and r.version == 2
    assert db.current() == []
    assert len(db.history(e.entry_id)) == 2
    with pytest.raises(ConflictError):
        db.edit(e.entry_id, {"payload": {}})
    with pytest.raises(ConflictError):
        db.retract(e.entry_id)


def test_drafts_hidden_until_confirmed(db: Store, clock: FakeClock) -> None:
    d = rec(db, "sleep", source="draft", payload={})
    assert not d.confirmed
    assert db.current() == [] and db.drafts() == [d]
    clock.set(t(11))
    c = db.confirm_draft(d.entry_id)
    assert c.confirmed and c.source == "draft" and c.version == 2
    assert db.current() == [c] and db.drafts() == []
    with pytest.raises(ConflictError):
        db.confirm_draft(d.entry_id)
    with pytest.raises(ConflictError):
        db.confirm_draft(rec(db).entry_id)


def test_dismissed_draft_never_counts(db: Store, clock: FakeClock) -> None:
    d = rec(db, source="draft")
    db.retract(d.entry_id)
    assert db.current() == [] and db.drafts() == []
    assert db.earliest_change_since(t(1)) is None


def test_current_filters_and_order(db: Store) -> None:
    a = rec(db, "note", t(3), payload={"text": "a"})
    b = rec(db, "phase_rating", t(1))
    c = rec(db, "phase_rating", t(2), precision="part_of_day", occurred=(t(2, 6), t(2, 11)))
    assert db.current() == [b, c, a]
    assert db.current(kind="phase_rating") == [b, c]
    assert db.current(start=t(2, 10), end=t(2, 20)) == [c]
    assert db.current(start=t(3, 13)) == []


def test_as_of_reproduces_the_past(db: Store, clock: FakeClock) -> None:
    e = rec(db)  # logged day 10
    clock.set(t(12))
    e2 = db.edit(e.entry_id, {"payload": {"phase": 1}})
    clock.set(t(14))
    late = rec(db, when=t(2))
    clock.set(t(15))
    db.retract(e.entry_id)

    assert db.current() == [late]
    assert db.as_of(t(9)).current() == []
    assert db.as_of(t(11)).current() == [e]
    assert db.as_of(t(12)).current() == [e2]
    assert db.as_of(t(13)).current() == [e2]
    assert db.as_of(t(14)).current() == [e2, late]
    assert [x.version for x in db.as_of(t(13)).history(e.entry_id)] == [1, 2]
    with pytest.raises(NotFoundError):
        db.as_of(t(9)).history(e.entry_id)


def test_earliest_change_since(db: Store, clock: FakeClock) -> None:
    old = rec(db, when=t(1))  # logged day 10
    rec(db, when=t(5))
    assert db.earliest_change_since(t(20)) is None
    clock.set(t(21))
    rec(db, when=t(7))
    assert db.earliest_change_since(t(20)) == t(7)
    clock.set(t(22))
    db.edit(old.entry_id, {"payload": {"phase": 4}})
    assert db.earliest_change_since(t(20)) == t(1)
    assert db.earliest_change_since(t(21, 12)) == t(1)
    assert db.earliest_change_since(t(22)) is None


def test_earliest_change_counts_where_an_entry_moved_from(db: Store, clock: FakeClock) -> None:
    e = rec(db, when=t(2))
    clock.set(t(20))
    db.edit(e.entry_id, {"occurred": t(8)})
    assert db.earliest_change_since(t(15)) == t(2)


def test_external_ref_one_live_entry(db: Store) -> None:
    a = rec(db, source="passive", external_ref="hc:sleep:1")
    with pytest.raises(ConflictError):
        rec(db, source="passive", external_ref="hc:sleep:1")
    db.retract(a.entry_id)
    b = rec(db, source="passive", external_ref="hc:sleep:1")
    assert b.entry_id != a.entry_id


def test_import_backfilled_flag(db: Store) -> None:
    e = rec(db, source="import", backfilled=True)
    assert e.backfilled and e.confirmed


def test_validation(db: Store) -> None:
    with pytest.raises(ValueError):
        rec(db, source="robot")
    with pytest.raises(ValueError):
        rec(db, precision="whenever")
    with pytest.raises(ValueError):
        rec(db, precision="part_of_day")
    with pytest.raises(ValueError):
        rec(db, occurred=datetime.fromisoformat("2030-01-01T00:00:00"))
    with pytest.raises(ValueError):
        rec(db, tz="")
    with pytest.raises(ValueError):
        rec(db, precision="within_30min", occurred=(t(1, 8), t(1, 9)))
    with pytest.raises(ValueError):
        rec(db, precision="exact", occurred=(t(1, 8), t(1, 9)))


def test_rows_cannot_be_updated_or_deleted(tmp_path: Path) -> None:
    path = str(tmp_path / "guna.db")
    s = Store(path)
    rec(s)
    s.close()
    raw = sqlite3.connect(path)
    with pytest.raises(sqlite3.DatabaseError):
        raw.execute("UPDATE entry_versions SET kind = 'x'")
    with pytest.raises(sqlite3.DatabaseError):
        raw.execute("DELETE FROM entry_versions")
    assert raw.execute("PRAGMA journal_mode").fetchone()[0] == "wal"
    raw.close()


def test_no_update_or_delete_statements_in_store_code() -> None:
    root = Path(store_pkg.__file__).parent
    pattern = re.compile(r"\b(UPDATE\s+\w+\s+SET|DELETE\s+FROM)\b", re.IGNORECASE)
    for source in root.glob("*.py"):
        assert not pattern.search(source.read_text()), source.name


def test_store_does_not_import_numpy() -> None:
    root = Path(store_pkg.__file__).parent
    for source in root.glob("*.py"):
        assert "numpy" not in source.read_text().replace("numpy (ADR", ""), source.name


def test_migration_sets_version_and_reopens(tmp_path: Path, clock: FakeClock) -> None:
    path = str(tmp_path / "guna.db")
    s = Store(path, clock=clock)
    e = rec(s)
    s.close()
    again = Store(path, clock=clock)
    assert again._conn.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION
    assert again.current() == [e]
    again.close()


def test_newer_schema_is_refused(tmp_path: Path) -> None:
    path = str(tmp_path / "guna.db")
    raw = sqlite3.connect(path)
    raw.execute(f"PRAGMA user_version = {SCHEMA_VERSION + 1}")
    raw.close()
    with pytest.raises(SchemaTooNewError):
        Store(path)


def test_logged_at_never_goes_backwards(db: Store, clock: FakeClock) -> None:
    a = rec(db)
    view = db.as_of(t(10))
    before = [e.entry_id for e in view.current()]
    clock.set(t(5))  # phone clock set back
    b = rec(db, when=t(2))
    assert b.logged_at > a.logged_at
    assert [e.entry_id for e in db.as_of(t(10)).current()] == before


def test_live_by_external_ref(db: Store, clock: FakeClock) -> None:
    assert db.live_by_external_ref("hc:sleep:9") is None
    d = rec(db, kind="sleep", payload={}, source="draft", external_ref="hc:sleep:9")
    assert db.live_by_external_ref("hc:sleep:9") == d
    clock.set(t(11))
    e2 = db.edit(d.entry_id, {"occurred": t(3)})
    assert db.live_by_external_ref("hc:sleep:9") == e2
    assert db.as_of(t(10)).live_by_external_ref("hc:sleep:9") == d
    clock.set(t(12))
    db.retract(d.entry_id)
    assert db.live_by_external_ref("hc:sleep:9") is None
