"""Stretches and period summaries stored as ``day_span`` entries (#319, ADR-008 §1-3, §6).

Synthetic data only.
"""

from __future__ import annotations

import hashlib
import importlib.util
import json
import os
import sqlite3
from datetime import UTC, datetime, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

import pytest

from guna_engine import backup, bridge, export
from guna_engine.kinds import PayloadError, span_modes, validate_span
from guna_engine.store import SCHEMA_VERSION, SpanError, Store
from guna_engine.store.schema import MIGRATIONS

TZ = "Asia/Kolkata"
ZONE = ZoneInfo(TZ)
#: The store's clock: 10:00 local on 10 March 2030.
NOW = datetime(2030, 3, 10, 10, 0, tzinfo=ZONE).astimezone(UTC)


def days(first: tuple[int, int], count: int) -> tuple[datetime, datetime]:
    """A local-midnight range of ``count`` days from ``first`` (month, day) in 2030."""
    start = datetime(2030, first[0], first[1], tzinfo=ZONE)
    return start.astimezone(UTC), (start + timedelta(days=count)).astimezone(UTC)


TYPICAL = {"mode": "typical", "low": 20, "high": 30, "days_off": 1}


@pytest.fixture
def store(tmp_path: Path):
    opened = Store(str(tmp_path / "guna.db"), clock=lambda: NOW)
    yield opened
    opened.close()


def fresh_air(store: Store, span: dict, rng=None, precision: str = "day_span", **payload):
    return store.record(
        "fresh_air",
        {"source": "window", **payload, "span": span},
        rng or days((3, 1), 3),
        precision,
        "manual",
        TZ,
    )


# --- The catalogue and the span check -----------------------------------------------------


def test_only_the_listed_kinds_take_spans():
    assert span_modes("ac_fan") == ("holds",)
    assert span_modes("fresh_air") == ("typical",)
    assert span_modes("sleep") == ()


@pytest.mark.parametrize(
    "span",
    [
        {"mode": "holds"},
        {"mode": "typical", "low": 20},
        {"mode": "typical", "low": 30, "high": 20},
        {"mode": "typical", "low": -1, "high": 2},
        {"mode": "typical", "days_off": 4},
        {"mode": "typical", "days_off": True},
        {"mode": "typical", "except_days": ["2030-02-28"]},
        {"mode": "typical", "except_days": ["2030-03-02", "2030-03-01"]},
        {"mode": "typical", "except_days": ["2030-3-01"]},
        {"mode": "typical", "confidence": "maybe"},
        {"mode": "typical", "other": 1},
        "typical",
    ],
)
def test_bad_spans_are_refused(span):
    first, last = datetime(2030, 3, 1).date(), datetime(2030, 3, 3).date()
    with pytest.raises(PayloadError) as err:
        validate_span("fresh_air", span, first, last)
    assert err.value.field == "span"


def test_a_full_span_validates():
    first, last = datetime(2030, 3, 1).date(), datetime(2030, 3, 3).date()
    span = {**TYPICAL, "except_days": ["2030-03-01", "2030-03-03"], "confidence": "rough"}
    validate_span("fresh_air", span, first, last)
    validate_span("ac_fan", {"mode": "holds", "confidence": "sure"}, first, last)


# --- The store ------------------------------------------------------------------------------


def test_a_three_day_typical_span_records(store):
    entry = fresh_air(store, TYPICAL)
    assert entry.precision == "day_span"
    assert entry.payload["span"] == TYPICAL
    assert (entry.occurred_end - entry.occurred_start) == timedelta(days=3)


@pytest.mark.parametrize(
    ("make", "field"),
    [
        # Ends not at local midnight.
        (
            lambda s: fresh_air(
                s, TYPICAL, rng=(days((3, 1), 3)[0] + timedelta(hours=1), days((3, 1), 3)[1])
            ),
            "occurred",
        ),
        # 93 days.
        (lambda s: fresh_air(s, TYPICAL, rng=days((1, 1), 93)), "occurred"),
        # Typical ending tomorrow.
        (lambda s: fresh_air(s, TYPICAL, rng=days((3, 9), 3)), "occurred"),
        # except_days outside the span.
        (lambda s: fresh_air(s, {**TYPICAL, "except_days": ["2030-03-05"]}), "span"),
        # days_off 4 on a 3-day span.
        (lambda s: fresh_air(s, {**TYPICAL, "days_off": 4}), "span"),
        # A day_span without a span.
        (
            lambda s: s.record(
                "fresh_air", {"source": "window"}, days((3, 1), 3), "day_span", "manual", TZ
            ),
            "span",
        ),
        # sleep takes no spans.
        (
            lambda s: s.record("sleep", {"quality": 3}, days((3, 1), 3), "day_span", "manual", TZ),
            "precision",
        ),
        # A holds span ending 31 days after today.
        (
            lambda s: s.record(
                "ac_fan",
                {"device": "fan", "span": {"mode": "holds"}},
                days((3, 10), 32),
                "day_span",
                "manual",
                TZ,
            ),
            "occurred",
        ),
    ],
)
def test_bad_day_spans_are_refused(store, make, field):
    with pytest.raises(SpanError) as err:
        make(store)
    assert err.value.field == field
    assert store.current(include_spans=True) == []


def test_a_holds_span_may_run_30_days_ahead(store):
    entry = store.record(
        "ac_fan",
        {"device": "fan", "span": {"mode": "holds"}},
        days((3, 10), 31),
        "day_span",
        "manual",
        TZ,
    )
    assert entry.payload["span"]["mode"] == "holds"


def test_a_span_on_an_exact_entry_is_refused(store):
    with pytest.raises(SpanError) as err:
        store.record("fresh_air", {"source": "window", "span": TYPICAL}, NOW, "exact", "manual", TZ)
    assert err.value.field == "span"


def test_readers_leave_spans_out_unless_asked(store):
    span = fresh_air(store, TYPICAL)
    single = store.record(
        "fresh_air", {"source": "window"}, NOW - timedelta(hours=1), "exact", "manual", TZ
    )
    assert [e.entry_id for e in store.current("fresh_air")] == [single.entry_id]
    found = {e.entry_id for e in store.current("fresh_air", include_spans=True)}
    assert found == {span.entry_id, single.entry_id}


def test_editing_a_span_to_end_a_day_earlier_makes_version_2(store):
    entry = fresh_air(store, TYPICAL)
    edited = store.edit(entry.entry_id, {"occurred": days((3, 1), 2)})
    assert edited.version == 2
    assert [e.version for e in store.history(entry.entry_id)] == [1, 2]
    with pytest.raises(SpanError):  # 1 day off fits 2 days; 4 never does
        store.edit(
            entry.entry_id, {"payload": {"source": "window", "span": {**TYPICAL, "days_off": 4}}}
        )


# --- Migration ------------------------------------------------------------------------------


def test_v9_rows_migrate_to_the_current_version_unchanged(tmp_path: Path):
    path = str(tmp_path / "v9.db")
    raw = sqlite3.connect(path)
    raw.executescript("\n".join(MIGRATIONS[:9]) + "\nPRAGMA user_version = 9;")
    rows = []
    for i, (precision, source) in enumerate(
        [
            ("exact", "manual"),
            ("within_30min", "passive"),
            ("part_of_day", "draft"),
            ("exact", "import"),
        ]
    ):
        rows.append(
            (
                f"e{i}",
                1,
                "note",
                json.dumps({"text": "synthetic"}),
                "2030-01-01T08:00:00.000000Z",
                "2030-01-01T08:30:00.000000Z",
                precision,
                "UTC",
                "2030-01-01T09:00:00.000000Z",
                None,
                0,
                source,
                int(source != "draft"),
                0,
                f"ref{i}" if source == "passive" else None,
                "2030-01-01T09:00:00.000000Z" if source == "passive" else None,
            )
        )
    raw.executemany(
        "INSERT INTO entry_versions (entry_id, version, kind, payload, occurred_start,"
        " occurred_end, precision, tz, logged_at, supersedes, retracted, source, confirmed,"
        " backfilled, external_ref, source_modified_at)"
        " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        rows,
    )
    raw.commit()
    legacy_columns = (
        "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz,"
        " logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref,"
        " source_modified_at"
    )
    before = raw.execute(f"SELECT {legacy_columns} FROM entry_versions ORDER BY row_id").fetchall()
    raw.close()

    store = Store(path, clock=lambda: NOW)
    try:
        conn = store.connection
        assert conn.execute("PRAGMA user_version").fetchone()[0] == SCHEMA_VERSION == 12
        assert (
            conn.execute(f"SELECT {legacy_columns} FROM entry_versions ORDER BY row_id").fetchall()
            == before
        )
        assert all(
            row == (0, None)
            for row in conn.execute("SELECT draft_incomplete, source_origin FROM entry_versions")
        )
        names = {r[0] for r in conn.execute("SELECT name FROM sqlite_master")}
        assert {
            "entry_versions_logged",
            "entry_versions_ref",
            "entry_versions_kind_time",
            "entry_versions_no_update",
            "entry_versions_no_delete",
        } <= names
        assert "entry_versions_v10" not in names
        with pytest.raises(sqlite3.DatabaseError, match="append-only"):
            conn.execute("UPDATE entry_versions SET kind = 'x'")
        with pytest.raises(sqlite3.DatabaseError, match="append-only"):
            conn.execute("DELETE FROM entry_versions")
        # New rows continue after the old ones, and a span can now be stored.
        entry = fresh_air(store, TYPICAL)
        row_id = conn.execute(
            "SELECT row_id FROM entry_versions WHERE entry_id = ?", (entry.entry_id,)
        ).fetchone()[0]
        assert row_id > len(before)
    finally:
        store.close()


# --- Bridge, backup and export ----------------------------------------------------------


def call(op: str, args: dict) -> dict:
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": "r1", "op": op, "args": args})))


def test_the_bridge_records_spans_and_names_the_field(tmp_path: Path):
    assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
    today = datetime.now(ZONE).date()
    first = datetime(today.year, today.month, today.day, tzinfo=ZONE) - timedelta(days=10)
    start, end = first.astimezone(UTC), (first + timedelta(days=3)).astimezone(UTC)
    occurred = {
        "start": start.isoformat(),
        "end": end.isoformat(),
        "precision": "day_span",
        "tz": TZ,
    }
    # The bridge store uses the real clock: the span ends a week before today.
    ok = call(
        "store.record",
        {
            "kind": "fresh_air",
            "payload": {"source": "window", "span": TYPICAL},
            "occurred": occurred,
            "source": "manual",
        },
    )
    assert ok["ok"], ok
    assert ok["result"]["occurred"]["precision"] == "day_span"
    bad = call(
        "store.record",
        {"kind": "sleep", "payload": {}, "occurred": occurred, "source": "manual"},
    )
    assert bad["error"]["code"] == "invalid_args"
    assert bad["error"]["detail"]["field"] == "precision"
    no_span = call(
        "store.record",
        {
            "kind": "fresh_air",
            "payload": {"source": "window"},
            "occurred": occurred,
            "source": "manual",
        },
    )
    assert no_span["error"]["detail"]["field"] == "span"


def test_a_span_survives_backup_and_export(store, tmp_path: Path):
    entry = fresh_air(store, TYPICAL)
    copy = str(tmp_path / "copy.db")
    backup.snapshot(copy, store)
    store.record("fresh_air", {"source": "window"}, NOW, "exact", "manual", TZ)
    backup.restore(store, copy)
    restored = store.current("fresh_air", include_spans=True)
    assert [(e.entry_id, e.precision, e.payload) for e in restored] == [
        (entry.entry_id, "day_span", entry.payload)
    ]

    doc = export.dump(store, {"engine": "test"}, NOW)
    rows = doc["tables"]["entry_versions"]
    assert [r["precision"] for r in rows] == ["day_span"]


def test_an_exported_span_decrypts_intact(store):
    crypto = pytest.importorskip("cryptography.hazmat.primitives.ciphers.aead")
    root = Path(__file__).resolve().parents[2]
    spec = importlib.util.spec_from_file_location(
        "decrypt_export", root / "tools/decrypt_export.py"
    )
    tool = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(tool)

    fresh_air(store, TYPICAL)
    plain = json.dumps(export.dump(store, {"engine": "test"}, NOW)).encode()
    salt, nonce = os.urandom(tool.SALT_BYTES), os.urandom(tool.NONCE_BYTES)
    key = hashlib.pbkdf2_hmac("sha256", b"synthetic", salt, tool.ITERATIONS, dklen=32)
    blob = tool.MAGIC + salt + nonce + crypto.AESGCM(key).encrypt(nonce, plain, None)
    back = json.loads(tool.decrypt(blob, "synthetic"))
    assert back["tables"]["entry_versions"][0]["precision"] == "day_span"


def test_the_92_day_limit_holds_on_its_own(store):
    # Both spans end on 9 March, the day before today, so only their length differs.
    end = datetime(2030, 3, 10, tzinfo=ZONE).astimezone(UTC)
    ok = fresh_air(store, TYPICAL, rng=(end - timedelta(days=92), end))
    assert ok.precision == "day_span"
    with pytest.raises(SpanError, match="1 to 92 days"):
        fresh_air(store, TYPICAL, rng=(end - timedelta(days=93), end))
