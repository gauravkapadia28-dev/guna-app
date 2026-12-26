"""Bitemporal, append-only entry store (hard rule 4 in CLAUDE.md; ADR-001 §1, §5).

Every entry has two clocks: ``occurred_*`` (when it happened, with a precision) and
``logged_at`` (when the store wrote it, set by the store and never edited). An edit,
a retraction or a draft confirmation is a new version row; rows are never changed
or removed. ``as_of`` replays the store exactly as it stood at an earlier moment.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import hashlib
import hmac
import json
import secrets
import sqlite3
import uuid
from collections.abc import Callable, Iterator, Mapping
from contextlib import contextmanager
from dataclasses import dataclass, replace
from datetime import UTC, date, datetime, time, timedelta
from typing import Any, Self
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from ..kinds import (
    PASSIVE_KINDS,
    SPAN_KEY,
    PayloadError,
    check_food_edit,
    date_fields,
    entry_refs,
    field_spec,
    interval_fields,
    is_interval,
    parse_date,
    parse_utc,
    set_fields,
    span_modes,
    validate,
    validate_incomplete,
    validate_span,
    validate_sparse_food,
)
from .analysis import TIMESTAMP_COLUMNS, AnalysisReads, AnalysisWrites
from .common import ConflictError, DiaryConflictError, NotFoundError
from .common import fmt as _fmt
from .common import parse as _parse
from .schema import DIARY_ACTION_PREFIX, DIARY_ACTION_SECRET_KEY, migrate
from .time_shape import (
    DATE_ONLY,
    ENVELOPE_PRECISION,
    INSTANT,
    DateOnly,
    parse_date_only,
    read_date_only,
)

PRECISIONS = ("exact", "within_30min", "part_of_day", "day_span")
#: The longest day span, in local days (ADR-008 §1).
SPAN_MAX_DAYS = 92
#: How far past the day it was logged a ``holds`` span may run (ADR-008 §3).
SPAN_HOLDS_AHEAD_DAYS = 30
SOURCES = ("manual", "passive", "draft", "import")
EDITABLE = ("payload", "occurred", "precision", "tz", "clear_variations")
#: What a heartbeat may say about one signal (ADR-003 §3).
SIGNAL_STATUSES = ("ok", "no_permission", "no_sensor", "no_source", "error")
# The earliest local midnight anywhere (UTC+14) falls 14 hours before 00:00 UTC of the same
# date. Marking from that bound may over-mark but never under-mark (hard rule 4).
EARLIEST_LOCAL_MIDNIGHT_OFFSET = timedelta(hours=14)

Occurred = datetime | tuple[datetime, datetime]
Clock = Callable[[], datetime]


@dataclass(frozen=True)
class Entry:
    """One version of an entry. All instants are timezone-aware UTC."""

    entry_id: str
    version: int
    kind: str
    payload: dict[str, Any]
    occurred_start: datetime
    occurred_end: datetime
    precision: str
    tz: str
    logged_at: datetime
    supersedes: int | None
    retracted: bool
    source: str
    confirmed: bool
    backfilled: bool
    external_ref: str | None
    #: The source record's last-modified time, set only on versions a collector wrote.
    source_modified_at: datetime | None = None
    #: Minimal provenance: the Health Connect data origin package of a collector version.
    source_origin: str | None = None
    #: True only for an unconfirmed draft allowed to lack required fields (G-MIG-1).
    draft_incomplete: bool = False
    #: Why a retracted version was retracted ('user' or 'external'); None on legacy/live rows.
    retract_reason: str | None = None
    #: Time shape tag: 'instant', or 'date_only' (v15). 'unknown_time' is never written.
    time_shape: str = "instant"
    #: JSON metadata of a 'date_only' row (``store.time_shape``); None for 'instant'.
    time_meta: str | None = None

    @property
    def local_date(self) -> date | None:
        """The calendar date he chose for a ``date_only`` entry, else None (ADR-014).

        ``occurred_start``/``occurred_end`` of such an entry are only a lookup envelope.
        """
        if self.time_shape != DATE_ONLY:
            return None
        found = read_date_only(self.time_meta)
        return None if found is None else found.local_date


def _shape_ok(entry: Entry) -> bool:
    """True for a plain instant row or a readable date-only manual meal; else fail closed."""
    if entry.time_shape == INSTANT:
        return entry.time_meta is None
    return entry.kind == "food" and entry.source == "manual" and entry.local_date is not None


def _need_instant(entry: Entry) -> None:
    """Refuse a write that would treat a non-instant row's envelope as its time."""
    if entry.time_shape != INSTANT or entry.time_meta is not None:
        raise ValueError(
            f"time_shape {entry.time_shape!r} is not supported here; use diary.save_meal"
        )


#: Kinds whose references outlive the entry they name (ADR-015, ADR-016).
KEPT_REF_KINDS = frozenset({"sleep", "measure_log"})


def _range(
    occurred: Occurred, precision: str, measured: bool = False, interval: bool = False
) -> tuple[datetime, datetime]:
    """Turn ``occurred`` into a validated (start, end) range for ``precision``.

    A single datetime is a point for ``exact`` and is centred (+/- 15 minutes) for
    ``within_30min``. ``part_of_day`` needs an explicit (start, end) range, which the
    app works out in the phone's local time.

    ``measured`` marks a sensed interval (a ``passive`` or ``draft`` entry), whose
    ``exact`` time may be a range: a sleep or a step count has an exact start and end.
    ``interval`` marks a kind he may enter as from-to: its ``exact`` range is allowed, and
    its ``within_30min`` range may be long, each end carrying that precision.
    """
    if precision not in PRECISIONS:
        raise ValueError(f"precision must be one of {PRECISIONS}")
    if isinstance(occurred, tuple):
        start, end = occurred
    elif precision == "exact":
        start = end = occurred
    elif precision == "within_30min":
        start, end = occurred - timedelta(minutes=15), occurred + timedelta(minutes=15)
    else:
        raise ValueError(f"{precision} needs an explicit (start, end) range")
    _fmt(start)
    _fmt(end)
    if end < start:
        raise ValueError("occurred end is before start")
    if precision == "exact" and start != end and not (measured or interval):
        raise ValueError("an exact time is a single instant")
    if precision == "within_30min" and end - start > timedelta(minutes=30) and not interval:
        raise ValueError("within_30min spans at most 30 minutes")
    return start.astimezone(UTC), end.astimezone(UTC)


class SpanError(ValueError):
    """A day span the store refuses. ``field`` is ``occurred``, ``precision`` or ``span``."""

    def __init__(self, field: str, message: str) -> None:
        super().__init__(message)
        self.field = field
        self.message = message


def _span_days(start: datetime, end: datetime, tz: str) -> tuple[date, date, ZoneInfo]:
    """The first and last local day of a ``day_span`` range, both included (ADR-008 §1)."""
    try:
        zone = ZoneInfo(tz)
    except (ZoneInfoNotFoundError, ValueError) as err:
        raise SpanError("occurred", f"unknown time zone {tz!r}") from err
    local_start, local_end = start.astimezone(zone), end.astimezone(zone)
    if local_start.timetz().replace(tzinfo=None) != time(0) or local_end.timetz().replace(
        tzinfo=None
    ) != time(0):
        raise SpanError("occurred", "a day span starts and ends at local midnight")
    days = (local_end.date() - local_start.date()).days
    if not 1 <= days <= SPAN_MAX_DAYS:
        raise SpanError("occurred", f"a day span covers 1 to {SPAN_MAX_DAYS} days")
    return local_start.date(), local_end.date() - timedelta(days=1), zone


def check_intervals(kind: str, payload: dict[str, Any], start: datetime, end: datetime) -> None:
    """Refuse an ``interval_list`` item outside the entry's ``[start, end]`` (ADR-009 §3).

    The shape (sorted, no overlap) is ``kinds.validate``'s check; this one needs the entry's
    own range, so it runs on record and on every edit, including one that only moves the time.
    """
    for name in interval_fields(kind):
        for idx, item in enumerate(payload.get(name) or []):
            bout_start, bout_end = parse_utc(item["start"]), parse_utc(item["end"])
            if bout_start is None or bout_end is None or bout_start < start or bout_end > end:
                raise PayloadError(
                    name,
                    f"every {name} item lies inside the entry's time"
                    f" ({name}[{idx}] {item.get('start')}..{item.get('end')} is outside)",
                )


def check_dates(kind: str, payload: dict[str, Any], start: datetime, tz: str) -> None:
    """Refuse a ``date`` field outside its ``min_days_after``/``max_days_after`` (ADR-010).

    Days are counted from the entry's local occurred date in its own ``tz``.
    """
    bounded = [
        f
        for f in date_fields(kind)
        if f["name"] in payload and ("min_days_after" in f or "max_days_after" in f)
    ]
    if not bounded:
        return
    try:
        zone = ZoneInfo(tz)
    except (ZoneInfoNotFoundError, ValueError) as err:
        raise ValueError(f"unknown time zone {tz!r}") from err
    occurred_day = start.astimezone(zone).date()
    for field in bounded:
        name = field["name"]
        value = parse_date(payload[name])
        if value is None:
            continue  # validate() has refused it already
        after = (value - occurred_day).days
        if "min_days_after" in field and after < field["min_days_after"]:
            raise PayloadError(
                name,
                f"{name} must be at least {field['min_days_after']} day(s) after the entry's date",
            )
        if "max_days_after" in field and after > field["max_days_after"]:
            raise PayloadError(
                name,
                f"{name} must be at most {field['max_days_after']} day(s) after the entry's date",
            )


def check_span(
    kind: str,
    payload: dict[str, Any],
    precision: str,
    start: datetime,
    end: datetime,
    tz: str,
    logged_at: datetime,
) -> None:
    """Refuse a stretch or period summary that breaks ADR-008 §1-3 (``SpanError``).

    A ``day_span`` entry needs a kind with ``span_modes``, a ``span`` in its payload and a
    range of 1 to 92 whole local days in ``tz``. A ``holds`` span may end at most 30 days
    after the local day it is logged; a ``typical`` span may not end after it. Any other
    precision must not carry a ``span``.
    """
    if precision != "day_span":
        if SPAN_KEY in payload:
            raise SpanError("span", "only a day_span entry carries a span")
        return
    if not span_modes(kind):
        raise SpanError("precision", f"{kind} takes no day spans")
    if SPAN_KEY not in payload:
        raise SpanError("span", "a day_span entry needs a span")
    for name in set_fields(kind):
        if name in payload:
            raise SpanError(name, f"{name} are one session, not a span of days")
    first, last, zone = _span_days(start, end, tz)
    try:
        validate_span(kind, payload[SPAN_KEY], first, last)
    except PayloadError as err:
        raise SpanError("span", err.message) from err
    today = logged_at.astimezone(zone).date()
    if payload[SPAN_KEY]["mode"] == "holds":
        if last > today + timedelta(days=SPAN_HOLDS_AHEAD_DAYS):
            raise SpanError(
                "occurred", f"a holds span ends at most {SPAN_HOLDS_AHEAD_DAYS} days ahead"
            )
    elif last > today:
        raise SpanError("occurred", "a typical span can't end after today")


def _day_envelope(chosen: DateOnly, logged_at: datetime) -> tuple[datetime, datetime]:
    """The lookup envelope of a chosen date, refusing a day that has not begun."""
    start, end = chosen.envelope()
    if start > logged_at:
        raise PayloadError("time.local_date", "a meal's date can't be after today")
    return start, end


def _check_tz(tz: str) -> str:
    if not isinstance(tz, str) or not tz:
        raise ValueError("tz must be a non-empty IANA zone name")
    return tz


_COLUMNS = (
    "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
    "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
    "source_modified_at, source_origin, draft_incomplete, retract_reason, "
    "time_shape, time_meta"
)


def _entry(row: sqlite3.Row | tuple[Any, ...]) -> Entry:
    return Entry(
        entry_id=row[0],
        version=row[1],
        kind=row[2],
        payload=json.loads(row[3]),
        occurred_start=_parse(row[4]),
        occurred_end=_parse(row[5]),
        precision=row[6],
        tz=row[7],
        logged_at=_parse(row[8]),
        supersedes=row[9],
        retracted=bool(row[10]),
        source=row[11],
        confirmed=bool(row[12]),
        backfilled=bool(row[13]),
        external_ref=row[14],
        source_modified_at=None if row[15] is None else _parse(row[15]),
        source_origin=row[16],
        draft_incomplete=bool(row[17]),
        retract_reason=row[18],
        time_shape=row[19],
        time_meta=row[20],
    )


@dataclass(frozen=True)
class Heartbeat:
    """One sign of life. ``signals`` is None when the beat tried no signal."""

    what: str
    at: datetime
    signals: dict[str, str] | None = None


class StoreView(AnalysisReads):
    """Read-only view of the store, optionally frozen at a ``logged_at`` cutoff."""

    def __init__(self, conn: sqlite3.Connection, cutoff: datetime | None = None) -> None:
        self._conn = conn
        self._cutoff = None if cutoff is None else _fmt(cutoff)

    def get(self, entry_id: str) -> Entry | None:
        """The latest version of an entry, retracted or not, or None if there is none."""
        return self._latest(entry_id)

    def _latest(self, entry_id: str) -> Entry | None:
        sql = f"SELECT {_COLUMNS} FROM entry_versions WHERE entry_id = ?"
        args: list[Any] = [entry_id]
        if self._cutoff is not None:
            sql += " AND logged_at <= ?"
            args.append(self._cutoff)
        row = self._conn.execute(sql + " ORDER BY version DESC LIMIT 1", args).fetchone()
        return None if row is None else _entry(row)

    def current(
        self,
        kind: str | None = None,
        start: datetime | None = None,
        end: datetime | None = None,
        *,
        include_spans: bool = False,
        include_date_only: bool = False,
    ) -> list[Entry]:
        """Latest version of each entry, minus retracted ones and unconfirmed drafts.

        ``start`` and ``end`` keep entries whose occurred range overlaps them.
        Results are ordered by occurred start, then entry id. ``day_span`` entries
        (stretches and period summaries) are left out unless ``include_spans`` is set, so
        no reader takes a span for an event (ADR-008 §6). ``date_only`` meals are left out
        unless ``include_date_only`` is set (ADR-014): only readers that place them by
        ``Entry.local_date`` may ask for them, because their occurred range is a lookup
        envelope and not a time.
        """
        cut = "" if self._cutoff is None else " AND logged_at <= :cut"
        shapes = "('instant', 'date_only')" if include_date_only else "('instant')"
        sql = (
            f"SELECT {_COLUMNS} FROM entry_versions v WHERE retracted = 0 AND confirmed = 1"
            f" AND time_shape IN {shapes}"
            " AND version = (SELECT MAX(version) FROM entry_versions"
            f" WHERE entry_id = v.entry_id{cut})"
        )
        args: dict[str, Any] = {"cut": self._cutoff}
        if kind is not None:
            sql += " AND kind = :kind"
            args["kind"] = kind
        if not include_spans:
            sql += " AND precision != 'day_span'"
        if start is not None:
            sql += " AND occurred_end >= :start"
            args["start"] = _fmt(start)
        if end is not None:
            sql += " AND occurred_start <= :end"
            args["end"] = _fmt(end)
        if self._cutoff is None:
            args.pop("cut")
        rows = self._conn.execute(sql + " ORDER BY occurred_start, entry_id", args).fetchall()
        found = [_entry(r) for r in rows]
        return [e for e in found if _shape_ok(e)] if include_date_only else found

    def drafts(self) -> list[Entry]:
        """Latest versions that are unconfirmed drafts (not retracted)."""
        cut = "" if self._cutoff is None else " AND logged_at <= :cut"
        sql = (
            f"SELECT {_COLUMNS} FROM entry_versions v WHERE retracted = 0 AND confirmed = 0"
            " AND time_shape = 'instant'"
            " AND version = (SELECT MAX(version) FROM entry_versions"
            f" WHERE entry_id = v.entry_id{cut}) ORDER BY occurred_start, entry_id"
        )
        args = {} if self._cutoff is None else {"cut": self._cutoff}
        return [_entry(r) for r in self._conn.execute(sql, args).fetchall()]

    def live_by_external_ref(self, external_ref: str) -> Entry | None:
        """The latest version of the live (not retracted) entry with this ref, if any.

        Drafts are included: collectors use this to version or retract the entry
        when the source record changes or disappears (ADR-001 §5).
        """
        cut = "" if self._cutoff is None else " AND logged_at <= :cut"
        sql = (
            f"SELECT {_COLUMNS} FROM entry_versions v WHERE external_ref = :ref"
            " AND time_shape = 'instant'"
            " AND version = (SELECT MAX(version) FROM entry_versions"
            f" WHERE entry_id = v.entry_id{cut}) AND retracted = 0"
        )
        args: dict[str, Any] = {"ref": external_ref}
        if self._cutoff is not None:
            args["cut"] = self._cutoff
        row = self._conn.execute(sql, args).fetchone()
        return None if row is None else _entry(row)

    def latest_entry(self, entry_id: str) -> Entry | None:
        """Latest version of an entry, even if retracted or unconfirmed, or None."""
        return self._latest(entry_id)

    def history(self, entry_id: str) -> list[Entry]:
        """Every version of an entry, oldest first."""
        sql = f"SELECT {_COLUMNS} FROM entry_versions WHERE entry_id = ?"
        args: list[Any] = [entry_id]
        if self._cutoff is not None:
            sql += " AND logged_at <= ?"
            args.append(self._cutoff)
        rows = self._conn.execute(sql + " ORDER BY version", args).fetchall()
        if not rows:
            raise NotFoundError(entry_id)
        return [_entry(r) for r in rows]

    def profile_history(self, section: str, item_id: str) -> list[dict[str, Any]]:
        """Every version of a profile item's data, oldest first (empty if unknown)."""
        sql = "SELECT data FROM profile_items WHERE section = ? AND item_id = ?"
        args: list[Any] = [section, item_id]
        if self._cutoff is not None:
            sql += " AND logged_at <= ?"
            args.append(self._cutoff)
        rows = self._conn.execute(sql + " ORDER BY version", args).fetchall()
        return [json.loads(r[0]) for r in rows]

    def profile_items(self, section: str) -> list[dict[str, Any]]:
        """Latest data of each non-retracted item in ``section``, in first-import order."""
        cut = "" if self._cutoff is None else " AND logged_at <= :cut"
        sql = (
            "SELECT p.data FROM profile_items p WHERE p.section = :section AND p.retracted = 0"
            " AND p.version = (SELECT MAX(version) FROM profile_items"
            f" WHERE section = p.section AND item_id = p.item_id{cut})"
            " ORDER BY (SELECT MIN(row_id) FROM profile_items"
            " WHERE section = p.section AND item_id = p.item_id)"
        )
        args = {"section": section}
        if self._cutoff is not None:
            args["cut"] = self._cutoff
        return [json.loads(r[0]) for r in self._conn.execute(sql, args).fetchall()]


class Store(AnalysisWrites, StoreView):
    """The writable store. One instance per process (ADR-001 §1)."""

    def __init__(self, path: str, clock: Clock | None = None) -> None:
        conn = sqlite3.connect(path, isolation_level=None)
        conn.execute("PRAGMA journal_mode = WAL")
        conn.execute("PRAGMA foreign_keys = ON")
        migrate(conn)
        conn.execute(
            "INSERT OR IGNORE INTO local_state (key, value) VALUES ('db_id', ?)",
            (uuid.uuid4().hex,),
        )
        super().__init__(conn)
        self.path = path
        self._clock: Clock = clock or (lambda: datetime.now(UTC))

    @property
    def db_id(self) -> str:
        """Opaque identifier for this database instance (rotated on restore)."""
        row = self._conn.execute("SELECT value FROM local_state WHERE key = 'db_id'").fetchone()
        if row is not None and isinstance(row[0], str) and row[0]:
            return row[0]
        new_id = uuid.uuid4().hex
        self._conn.execute(
            "INSERT OR REPLACE INTO local_state (key, value) VALUES ('db_id', ?)",
            (new_id,),
        )
        return new_id

    def local_secret(self, key: str) -> str:
        """A device-local secret kept in local_state (never exported or backed up)."""
        row = self._conn.execute("SELECT value FROM local_state WHERE key = ?", (key,)).fetchone()
        if row is not None and isinstance(row[0], str) and row[0]:
            return row[0]
        value = secrets.token_hex(32)
        self._conn.execute(
            "INSERT OR REPLACE INTO local_state (key, value) VALUES (?, ?)", (key, value)
        )
        return value

    def intake_action(self, action_id: str) -> tuple[str, str] | None:
        """The keyed fingerprint and minimal replay result of an intake action, if any."""
        row = self._conn.execute(
            "SELECT fingerprint, result FROM intake_actions WHERE action_id = ?", (action_id,)
        ).fetchone()
        return None if row is None else (row[0], row[1])

    def put_intake_action(self, action_id: str, fingerprint: str, result: dict[str, Any]) -> None:
        """Append one local-only intake receipt; call inside the write transaction."""
        self._conn.execute(
            "INSERT INTO intake_actions (action_id, fingerprint, result, logged_at)"
            " VALUES (?, ?, ?, ?)",
            (
                action_id,
                fingerprint,
                json.dumps(result, sort_keys=True, separators=(",", ":")),
                _fmt(self._now()),
            ),
        )

    def diary_action(self, action_id: str) -> tuple[str, dict[str, Any]] | None:
        """Return ``(fingerprint, ack)`` for a ``diary_action:`` receipt in ``local_state``."""
        row = self._conn.execute(
            "SELECT value FROM local_state WHERE key = ?",
            (f"{DIARY_ACTION_PREFIX}{action_id}",),
        ).fetchone()
        if row is None:
            return None
        parsed = json.loads(row[0])
        return parsed["fingerprint"], parsed["ack"]

    def put_diary_action(self, action_id: str, fingerprint: str, ack: dict[str, Any]) -> None:
        """Insert one immutable ``diary_action:`` receipt inside ``local_state``."""
        self._conn.execute(
            "INSERT INTO local_state (key, value) VALUES (?, ?)",
            (
                f"{DIARY_ACTION_PREFIX}{action_id}",
                json.dumps(
                    {"fingerprint": fingerprint, "ack": ack},
                    sort_keys=True,
                    separators=(",", ":"),
                ),
            ),
        )

    def _diary_fingerprint(self, canonical: str) -> str:
        secret = self.local_secret(DIARY_ACTION_SECRET_KEY)
        return hmac.new(
            secret.encode("utf-8"), canonical.encode("utf-8"), hashlib.sha256
        ).hexdigest()

    def _replay_diary_action(self, action_id: str, fingerprint: str) -> dict[str, Any] | None:
        receipt = self.diary_action(action_id)
        if receipt is None:
            return None
        stored_fingerprint, ack = receipt
        if not hmac.compare_digest(stored_fingerprint, fingerprint):
            raise DiaryConflictError(
                "action_id was already used for a different diary action",
                {"reason": "action_id_reused"},
            )
        # Tombstone-safe replay: use _latest (not _live) so retracted entries still replay.
        latest = self._latest(ack["entry_id"])
        return {
            "action_id": action_id,
            "entry_id": ack["entry_id"],
            "version": ack["version"],
            "current_version": latest.version if latest is not None else ack["version"],
            "time_shape": ack["time_shape"],
            "retracted": bool(latest.retracted)
            if latest is not None
            else bool(ack.get("retracted")),
            "replayed": True,
        }

    def _check_diary_envelope(self, instance: Any, action_id: Any) -> tuple[str, str]:
        if not isinstance(instance, str) or not instance.strip():
            raise ValueError("instance is required")
        if not isinstance(action_id, str) or not action_id.strip() or len(action_id) > 100:
            raise ValueError("action_id must be a short non-empty text")
        return instance, action_id

    def save_manual_meal(
        self,
        *,
        instance: str,
        action_id: str,
        intent: str,
        payload: dict[str, Any],
        entry_id: str | None = None,
        expected_version: int | None = None,
        occurred: Occurred | None = None,
        precision: str | None = None,
        tz: str | None = None,
        date_only: Mapping[str, Any] | None = None,
        clear_variations: bool = False,
        backfilled: bool = False,
    ) -> dict[str, Any]:
        """Idempotently save or edit a deliberate manual sparse ``food`` entry (ADR-014).

        The time is either ``occurred``/``precision``/``tz`` or ``date_only``
        (``{local_date, basis, rollover_hour?, tz}``), never both. An edit that gives
        neither keeps the entry's time shape and date. Changing shape takes an explicit
        ``date_only``, or all three of ``occurred``, ``precision`` and ``tz``. ``instance``
        must match ``self.db_id`` before receipt lookup so post-restore stale commands fail
        with ``stale_instance``.
        """
        instance, action_id = self._check_diary_envelope(instance, action_id)
        if intent not in ("ate", "edit"):
            raise ValueError("intent must be 'ate' or 'edit'")
        if not isinstance(payload, dict):
            raise PayloadError("payload", "payload must be an object")
        if (
            clear_variations not in (True, False)
            or isinstance(clear_variations, int)
            and not isinstance(clear_variations, bool)
        ):
            raise ValueError("clear_variations must be a boolean")
        if (
            backfilled not in (True, False)
            or isinstance(backfilled, int)
            and not isinstance(backfilled, bool)
        ):
            raise ValueError("backfilled must be a boolean")
        chosen_day = None if date_only is None else parse_date_only(date_only)
        if chosen_day is not None and not (occurred is None and precision is None and tz is None):
            raise ValueError("give either a date_only time or occurred, not both")
        canonical_occurred: dict[str, Any] | None = None
        if intent == "ate":
            if entry_id is not None or expected_version is not None:
                raise ValueError("entry_id and expected_version are not used with intent='ate'")
            if chosen_day is None:
                if occurred is None or precision is None or tz is None:
                    raise ValueError("occurred, precision, and tz are required with intent='ate'")
                if precision == "day_span":
                    raise ValueError("day_span is not supported on diary.save_meal")
                req_start, req_end = _range(occurred, precision, interval=False)
                canonical_occurred = {
                    "start": _fmt(req_start),
                    "end": _fmt(req_end),
                    "precision": precision,
                    "tz": _check_tz(tz),
                }
        else:
            if not isinstance(entry_id, str) or not entry_id.strip():
                raise ValueError("entry_id is required with intent='edit'")
            if (
                isinstance(expected_version, bool)
                or not isinstance(expected_version, int)
                or expected_version < 1
            ):
                raise ValueError("expected_version must be a positive integer with intent='edit'")
            if precision == "day_span":
                raise ValueError("day_span is not supported on diary.save_meal")
            if occurred is not None or precision is not None or tz is not None:
                canonical_occurred = {
                    "occurred": None
                    if occurred is None
                    else (
                        [_fmt(occurred[0]), _fmt(occurred[1])]
                        if isinstance(occurred, tuple)
                        else _fmt(occurred)
                    ),
                    "precision": precision,
                    "tz": tz,
                }
        request: dict[str, Any] = {
            "op": "diary.save_meal",
            "intent": intent,
            "entry_id": entry_id,
            "expected_version": expected_version,
            "occurred": canonical_occurred,
            "time_shape": INSTANT,
            "payload": payload,
            "clear_variations": clear_variations,
            "backfilled": backfilled,
        }
        if chosen_day is not None:  # other requests keep their v14 fingerprint
            request["time_shape"] = DATE_ONLY
            request["time_meta"] = chosen_day.meta()
        canonical = json.dumps(
            request,
            ensure_ascii=False,
            sort_keys=True,
            separators=(",", ":"),
        )

        def _do() -> dict[str, Any]:
            if instance != self.db_id:
                raise DiaryConflictError(
                    "database instance changed since this action started; review again",
                    {"reason": "stale_instance"},
                )
            fingerprint = self._diary_fingerprint(canonical)
            replayed = self._replay_diary_action(action_id, fingerprint)
            if replayed is not None:
                return replayed
            if intent == "ate":
                logged_at = self._now()
                if chosen_day is not None:
                    start, end = _day_envelope(chosen_day, logged_at)
                    new_precision, valid_tz = ENVELOPE_PRECISION, chosen_day.tz
                else:
                    assert occurred is not None and precision is not None and tz is not None
                    start, end = _range(occurred, precision, interval=False)
                    new_precision, valid_tz = precision, _check_tz(tz)
                validate_sparse_food(payload)
                check_span("food", payload, new_precision, start, end, valid_tz, logged_at)
                check_intervals("food", payload, start, end)
                check_dates("food", payload, start, valid_tz)
                entry = Entry(
                    entry_id=uuid.uuid4().hex,
                    version=1,
                    kind="food",
                    payload=dict(payload),
                    occurred_start=start,
                    occurred_end=end,
                    precision=new_precision,
                    tz=valid_tz,
                    logged_at=logged_at,
                    supersedes=None,
                    retracted=False,
                    source="manual",
                    confirmed=True,
                    backfilled=backfilled,
                    external_ref=None,
                    time_shape=INSTANT if chosen_day is None else DATE_ONLY,
                    time_meta=None if chosen_day is None else chosen_day.meta(),
                )
                self._append(entry)
                ack = {
                    "entry_id": entry.entry_id,
                    "version": 1,
                    "op": "create",
                    "time_shape": entry.time_shape,
                    "retracted": False,
                }
            else:
                assert entry_id is not None and expected_version is not None
                prev = self._live(entry_id)
                if prev.kind != "food" or prev.source != "manual" or not prev.confirmed:
                    raise ConflictError(f"entry {entry_id} is not a confirmed manual food entry")
                if not _shape_ok(prev):
                    raise ValueError(f"time_shape {prev.time_shape!r} is not supported")
                if prev.version != expected_version:
                    raise DiaryConflictError(
                        f"entry {entry_id} is at version {prev.version}, expected {expected_version}",
                        {
                            "entry_id": entry_id,
                            "expected_version": expected_version,
                            "actual_version": prev.version,
                        },
                    )
                logged_at = self._now()
                new_precision = prev.precision if precision is None else precision
                if new_precision == "day_span":
                    raise ValueError("day_span is not supported on diary.save_meal")
                shape, meta = prev.time_shape, prev.time_meta
                retimed = (occurred, precision, tz)
                if shape == DATE_ONLY and any(part is not None for part in retimed):
                    # The envelope must never leak into a stated time.
                    if any(part is None for part in retimed):
                        raise ValueError(
                            "giving a date-only meal a time needs occurred, precision and tz"
                        )
                    shape, meta = INSTANT, None
                if chosen_day is not None:
                    start, end = _day_envelope(chosen_day, logged_at)
                    new_precision = ENVELOPE_PRECISION
                    shape, meta = DATE_ONLY, chosen_day.meta()
                elif occurred is not None:
                    start, end = _range(occurred, new_precision, False, False)
                elif precision is not None:
                    start, end = _range(
                        (prev.occurred_start, prev.occurred_end), new_precision, False, False
                    )
                else:
                    start, end = prev.occurred_start, prev.occurred_end
                if chosen_day is not None:
                    new_tz = chosen_day.tz
                else:
                    new_tz = prev.tz if tz is None else _check_tz(tz)
                check_food_edit(prev.payload, payload, allow_clear_variations=clear_variations)
                validate_sparse_food(payload)
                check_span("food", payload, new_precision, start, end, new_tz, logged_at)
                check_intervals("food", payload, start, end)
                check_dates("food", payload, start, new_tz)
                entry = replace(
                    prev,
                    version=prev.version + 1,
                    supersedes=prev.version,
                    payload=dict(payload),
                    occurred_start=start,
                    occurred_end=end,
                    precision=new_precision,
                    tz=new_tz,
                    logged_at=logged_at,
                    source_modified_at=None,
                    retract_reason=None,
                    time_shape=shape,
                    time_meta=meta,
                )
                self._append(entry)
                ack = {
                    "entry_id": entry.entry_id,
                    "version": entry.version,
                    "op": "edit",
                    "time_shape": entry.time_shape,
                    "retracted": False,
                }
            self.put_diary_action(action_id, fingerprint, ack)
            return {
                "action_id": action_id,
                "entry_id": ack["entry_id"],
                "version": ack["version"],
                "current_version": ack["version"],
                "time_shape": ack["time_shape"],
                "retracted": False,
                "replayed": False,
            }

        if self._conn.in_transaction:
            return _do()
        with self.transaction():
            return _do()

    def retract_meal(
        self,
        *,
        instance: str,
        action_id: str,
        entry_id: str,
        expected_version: int,
    ) -> dict[str, Any]:
        """Idempotently retract a confirmed manual ``food`` entry (ADR-014 §2)."""
        instance, action_id = self._check_diary_envelope(instance, action_id)
        if not isinstance(entry_id, str) or not entry_id.strip():
            raise ValueError("entry_id is required")
        if (
            isinstance(expected_version, bool)
            or not isinstance(expected_version, int)
            or expected_version < 1
        ):
            raise ValueError("expected_version must be a positive integer")
        canonical = json.dumps(
            {
                "op": "diary.retract_meal",
                "entry_id": entry_id,
                "expected_version": expected_version,
            },
            sort_keys=True,
            separators=(",", ":"),
        )

        def _do() -> dict[str, Any]:
            if instance != self.db_id:
                raise DiaryConflictError(
                    "database instance changed since this action started; review again",
                    {"reason": "stale_instance"},
                )
            fingerprint = self._diary_fingerprint(canonical)
            replayed = self._replay_diary_action(action_id, fingerprint)
            if replayed is not None:
                return replayed
            prev = self._live(entry_id)
            if prev.kind != "food" or prev.source != "manual" or not prev.confirmed:
                raise ConflictError(f"entry {entry_id} is not a confirmed manual food entry")
            if not _shape_ok(prev):
                raise ValueError(f"time_shape {prev.time_shape!r} is not supported")
            if prev.version != expected_version:
                raise DiaryConflictError(
                    f"entry {entry_id} is at version {prev.version}, expected {expected_version}",
                    {
                        "entry_id": entry_id,
                        "expected_version": expected_version,
                        "actual_version": prev.version,
                    },
                )
            entry = self._append(
                replace(
                    prev,
                    version=prev.version + 1,
                    supersedes=prev.version,
                    retracted=True,
                    logged_at=self._now(),
                    source_modified_at=None,
                    retract_reason="user",
                )
            )
            ack = {
                "entry_id": entry.entry_id,
                "version": entry.version,
                "op": "retract",
                "time_shape": entry.time_shape,
                "retracted": True,
            }
            self.put_diary_action(action_id, fingerprint, ack)
            return {
                "action_id": action_id,
                "entry_id": ack["entry_id"],
                "version": ack["version"],
                "current_version": ack["version"],
                "time_shape": ack["time_shape"],
                "retracted": True,
                "replayed": False,
            }

        if self._conn.in_transaction:
            return _do()
        with self.transaction():
            return _do()

    def close(self) -> None:
        self._conn.close()

    def __enter__(self) -> Self:
        """Use the store as a context manager, closing it on exit."""
        return self

    def __exit__(self, *exc: object) -> None:
        self.close()

    @property
    def connection(self) -> sqlite3.Connection:
        """The open connection, for whole-database copies (``backup``)."""
        return self._conn

    # -- writes -------------------------------------------------------------

    def _check_entry_ref(
        self,
        kind: str,
        field: str,
        ref_id: Any,
        *,
        allow_span_meal_ref: bool = False,
        allow_retracted_meal_ref: bool = False,
    ) -> None:
        target = self._latest(ref_id) if isinstance(ref_id, str) else None
        if target is None:
            raise PayloadError(field, f"{field} names no existing entry")
        ref_kinds = (field_spec(kind, field) or {}).get("ref_kinds")
        if ref_kinds is not None and target.kind not in ref_kinds:
            raise PayloadError(field, f"{field} must name an entry of kind {ref_kinds}")
        if (
            ref_kinds is not None
            and target.retracted
            and not (kind == "food_after" and field == "meal" and allow_retracted_meal_ref)
        ):
            raise PayloadError(field, f"{field} names a retracted entry")
        if ref_kinds is not None and not target.confirmed:
            raise PayloadError(field, f"{field} names an unconfirmed draft")
        if kind == "food_after" and field == "meal":
            if target.precision == "day_span" and not allow_span_meal_ref:
                raise PayloadError(
                    field, f"{field} must name a single meal occurrence, not a day_span"
                )
            if target.source == "passive":
                raise PayloadError(field, f"{field} names a legacy passive food entry")
            try:
                validate("food", target.payload)
            except PayloadError as err:
                raise PayloadError(
                    field, f"{field} names an invalid food entry: {err.message}"
                ) from err

    def _check_payload(
        self,
        kind: str,
        payload: dict[str, Any],
        source: str,
        *,
        incomplete: bool = False,
        strict: bool = False,
        allow_span_meal_ref: bool = False,
        allow_retracted_meal_ref: bool = False,
        kept: Mapping[str, Any] | None = None,
    ) -> None:
        """Refuse a payload that doesn't match its kind. Passive signals are exempt.

        A manual entry may leave out what the catalogue's ``manual`` allows, unless ``strict``.
        ``kept`` is the payload being edited: a reference on a sleep or a practice carried
        over unchanged stands even if what it names has since been removed.
        """
        if kind in ("food", "food_after") and source == "passive":
            raise PayloadError("source", f"{kind} cannot be recorded with source passive")
        if source == "passive" or kind in PASSIVE_KINDS:
            return
        if incomplete:
            validate_incomplete(kind, payload)
        else:
            validate(kind, payload, manual=source == "manual" and not strict)
        for field, entry_id in entry_refs(kind, payload):
            if kind in KEPT_REF_KINDS and kept is not None and kept.get(field) == entry_id:
                continue
            self._check_entry_ref(
                kind,
                field,
                entry_id,
                allow_span_meal_ref=allow_span_meal_ref,
                allow_retracted_meal_ref=allow_retracted_meal_ref,
            )

    def _now(self) -> datetime:
        """The clock's time, but always later than the last time the store stamped.

        Phone clocks can jump backwards (manual change, network time). ``logged_at``
        and the other stamps must stay monotonic, or a frozen ``as_of`` view could gain
        rows after the fact.
        """
        now = self._clock()
        _fmt(now)
        now = now.astimezone(UTC)
        stamped = (("entry_versions", "logged_at"), ("profile_items", "logged_at"))
        union = " UNION ALL ".join(
            f"SELECT MAX({column}) AS at FROM {table}"
            for table, column in stamped + TIMESTAMP_COLUMNS
        )
        row = self._conn.execute(f"SELECT MAX(at) FROM ({union})").fetchone()
        if row[0] is not None:
            last = _parse(row[0])
            if now <= last:
                now = last + timedelta(microseconds=1)
        return now

    def _append(self, entry: Entry) -> Entry:
        self._conn.execute(
            f"INSERT INTO entry_versions ({_COLUMNS})"
            " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            (
                entry.entry_id,
                entry.version,
                entry.kind,
                json.dumps(entry.payload, sort_keys=True, separators=(",", ":")),
                _fmt(entry.occurred_start),
                _fmt(entry.occurred_end),
                entry.precision,
                entry.tz,
                _fmt(entry.logged_at),
                entry.supersedes,
                int(entry.retracted),
                entry.source,
                int(entry.confirmed),
                int(entry.backfilled),
                entry.external_ref,
                None if entry.source_modified_at is None else _fmt(entry.source_modified_at),
                entry.source_origin,
                int(entry.draft_incomplete),
                entry.retract_reason,
                entry.time_shape,
                entry.time_meta,
            ),
        )
        return entry

    def _live(self, entry_id: str) -> Entry:
        latest = self._latest(entry_id)
        if latest is None:
            raise NotFoundError(entry_id)
        if latest.retracted:
            raise ConflictError(f"entry {entry_id} is retracted")
        return latest

    def record(
        self,
        kind: str,
        payload: dict[str, Any],
        occurred: Occurred,
        precision: str,
        source: str,
        tz: str,
        external_ref: str | None = None,
        backfilled: bool = False,
    ) -> Entry:
        """Write version 1 of a new entry. ``draft`` entries start unconfirmed."""
        if source not in SOURCES:
            raise ValueError(f"source must be one of {SOURCES}")
        if not kind:
            raise ValueError("kind is required")
        start, end = _range(occurred, precision, interval=is_interval(kind))
        self._check_payload(kind, payload, source)
        logged_at = self._now()
        check_span(kind, payload, precision, start, end, _check_tz(tz), logged_at)
        check_intervals(kind, payload, start, end)
        check_dates(kind, payload, start, tz)
        if external_ref is not None and self.live_by_external_ref(external_ref) is not None:
            raise ConflictError(f"external_ref {external_ref} already has a live entry")
        entry = Entry(
            entry_id=uuid.uuid4().hex,
            version=1,
            kind=kind,
            payload=dict(payload),
            occurred_start=start,
            occurred_end=end,
            precision=precision,
            tz=_check_tz(tz),
            logged_at=logged_at,
            supersedes=None,
            retracted=False,
            source=source,
            confirmed=source != "draft",
            backfilled=backfilled,
            external_ref=external_ref,
        )
        return self._append(entry)

    def edit(
        self, entry_id: str, changes: dict[str, Any], expected_version: int | None = None
    ) -> Entry:
        """Write a new version with ``changes`` (payload, occurred, precision, tz).

        When ``expected_version`` is given, the check and write run atomically inside one
        ``BEGIN IMMEDIATE`` transaction (unless already in a transaction).
        """
        unknown = set(changes) - set(EDITABLE)
        if unknown:
            raise ValueError(f"cannot edit {sorted(unknown)}; editable: {list(EDITABLE)}")
        if expected_version is not None and (
            isinstance(expected_version, bool) or not isinstance(expected_version, int)
        ):
            raise ValueError("expected_version must be an integer")

        def _do() -> Entry:
            prev = self._live(entry_id)
            _need_instant(prev)
            if expected_version is not None and prev.version != expected_version:
                raise ConflictError(
                    f"entry {entry_id} is at version {prev.version}, expected {expected_version}"
                )
            precision = changes.get("precision", prev.precision)
            measured = prev.source in ("passive", "draft")
            interval = is_interval(prev.kind)
            if "occurred" in changes:
                start, end = _range(changes["occurred"], precision, measured, interval)
            elif "precision" in changes:
                start, end = _range(
                    (prev.occurred_start, prev.occurred_end), precision, measured, interval
                )
            else:
                start, end = prev.occurred_start, prev.occurred_end
            clear_variations = bool(changes.get("clear_variations", False))
            if "clear_variations" in changes and not isinstance(changes["clear_variations"], bool):
                raise ValueError("clear_variations must be a boolean")
            payload = changes.get("payload", prev.payload)
            if prev.kind == "food":
                check_food_edit(prev.payload, payload, allow_clear_variations=clear_variations)
            still_incomplete = prev.draft_incomplete and not prev.confirmed
            keep_legacy_meal_ref = prev.kind == "food_after" and payload.get(
                "meal"
            ) == prev.payload.get("meal")
            self._check_payload(
                prev.kind,
                payload,
                prev.source,
                incomplete=still_incomplete,
                allow_span_meal_ref=keep_legacy_meal_ref,
                allow_retracted_meal_ref=keep_legacy_meal_ref,
                kept=prev.payload,
            )
            draft_incomplete = prev.draft_incomplete
            if still_incomplete and "payload" in changes:
                # Clear incomplete only when the missing answer is genuinely supplied (E1/E2-1).
                # Keep it set if a legacy placeholder 'moderate' on an exercise draft was merely
                # round-tripped unchanged while editing other fields.
                kept_placeholder = (
                    prev.kind == "exercise"
                    and prev.payload.get("intensity") == "moderate"
                    and payload.get("intensity") == "moderate"
                )
                if not kept_placeholder:
                    try:
                        self._check_payload(prev.kind, payload, prev.source, incomplete=False)
                    except PayloadError:
                        draft_incomplete = True
                    else:
                        draft_incomplete = False
            tz = _check_tz(changes["tz"]) if "tz" in changes else prev.tz
            logged_at = self._now()
            check_span(prev.kind, payload, precision, start, end, tz, logged_at)
            check_intervals(prev.kind, payload, start, end)
            check_dates(prev.kind, payload, start, tz)
            new = replace(
                prev,
                version=prev.version + 1,
                supersedes=prev.version,
                payload=dict(payload),
                occurred_start=start,
                occurred_end=end,
                precision=precision,
                tz=tz,
                logged_at=logged_at,
                source_modified_at=None,
                draft_incomplete=draft_incomplete,
                retract_reason=None,
            )
            return self._append(new)

        if self._conn.in_transaction:
            return _do()
        with self.transaction():
            return _do()

    def _retract_with_reason(
        self, entry_id: str, reason: str, expected_version: int | None = None
    ) -> Entry:
        def _do() -> Entry:
            prev = self._live(entry_id)
            if not _shape_ok(prev):
                raise ValueError(f"time_shape {prev.time_shape!r} is not supported")
            if expected_version is not None and prev.version != expected_version:
                raise ConflictError(
                    f"entry {entry_id} is at version {prev.version}, expected {expected_version}"
                )
            return self._append(
                replace(
                    prev,
                    version=prev.version + 1,
                    supersedes=prev.version,
                    retracted=True,
                    logged_at=self._now(),
                    source_modified_at=None,
                    retract_reason=reason,
                )
            )

        if self._conn.in_transaction:
            return _do()
        with self.transaction():
            return _do()

    def retract(self, entry_id: str, expected_version: int | None = None) -> Entry:
        """Write a user retraction version. The earlier versions stay in the history.

        When ``expected_version`` is given, the check and write run atomically inside one
        ``BEGIN IMMEDIATE`` transaction (unless already in a transaction), refusing stale
        undo/retract attempts with ``ConflictError`` (B2-1).
        """
        if expected_version is not None and (
            isinstance(expected_version, bool) or not isinstance(expected_version, int)
        ):
            raise ValueError("expected_version must be an integer")
        return self._retract_with_reason(entry_id, "user", expected_version=expected_version)

    def confirm_draft(
        self,
        entry_id: str,
        payload: dict[str, Any] | None = None,
        expected_version: int | None = None,
        *,
        occurred: Occurred | None = None,
        precision: str | None = None,
        tz: str | None = None,
    ) -> Entry:
        """Write a confirmed version of an unconfirmed draft (G-MIG-1).

        A draft marked incomplete must supply its missing details in this call, so a legacy
        placeholder never becomes confirmed history by accident. Optional ``occurred``,
        ``precision`` and ``tz`` update the entry's time in the same transaction; omitted
        parts reuse the previous version's values. The resulting entry is always validated
        strictly before the confirmed version is appended. When ``expected_version`` is
        given, the check and write run atomically inside one ``BEGIN IMMEDIATE`` transaction
        (unless already in a transaction).
        """
        if expected_version is not None and (
            isinstance(expected_version, bool) or not isinstance(expected_version, int)
        ):
            raise ValueError("expected_version must be an integer")

        def _do() -> Entry:
            prev = self._live(entry_id)
            _need_instant(prev)
            if expected_version is not None and prev.version != expected_version:
                raise ConflictError(
                    f"entry {entry_id} is at version {prev.version}, expected {expected_version}"
                )
            if prev.source != "draft" or prev.confirmed:
                raise ConflictError(f"entry {entry_id} is not an unconfirmed draft")
            if prev.draft_incomplete and payload is None:
                raise PayloadError(
                    "payload",
                    f"{prev.kind} draft needs its missing details chosen before confirming",
                )
            new_precision = prev.precision if precision is None else precision
            measured = prev.source in ("passive", "draft")
            interval = is_interval(prev.kind)
            if occurred is not None:
                start, end = _range(occurred, new_precision, measured, interval)
            elif precision is not None:
                start, end = _range(
                    (prev.occurred_start, prev.occurred_end), new_precision, measured, interval
                )
            else:
                start, end = prev.occurred_start, prev.occurred_end
            new_tz = prev.tz if tz is None else _check_tz(tz)
            chosen = prev.payload if payload is None else payload
            if prev.kind == "food":
                check_food_edit(prev.payload, chosen)
            self._check_payload(prev.kind, chosen, prev.source)
            logged_at = self._now()
            check_span(prev.kind, chosen, new_precision, start, end, new_tz, logged_at)
            check_intervals(prev.kind, chosen, start, end)
            check_dates(prev.kind, chosen, start, new_tz)
            return self._append(
                replace(
                    prev,
                    version=prev.version + 1,
                    supersedes=prev.version,
                    confirmed=True,
                    payload=dict(chosen),
                    occurred_start=start,
                    occurred_end=end,
                    precision=new_precision,
                    tz=new_tz,
                    draft_incomplete=False,
                    logged_at=logged_at,
                    source_modified_at=None,
                    retract_reason=None,
                )
            )

        if self._conn.in_transaction:
            return _do()
        with self.transaction():
            return _do()

    def restore_version(
        self, entry_id: str, to_version: int, expected_version: int, *, reopen: bool = False
    ) -> Entry:
        """Atomically append a new version restoring ``to_version`` if still at ``expected_version``.

        Used for safe compensating undo (e.g. undoing a morning rating restores the prior
        unconfirmed Watch sleep draft with its source linkage, wake info and modification
        time intact, or restores a confirmed entry's previous payload). Refuses stale
        attempts with ``ConflictError`` so a later edit is never overwritten (de06204 #2).
        With ``reopen`` the latest version may be a retraction: only for undoing an action
        that made it (ADR-015).
        """
        for name, value in (("to_version", to_version), ("expected_version", expected_version)):
            if isinstance(value, bool) or not isinstance(value, int) or value < 1:
                raise ValueError(f"{name} must be a positive integer")
        if to_version >= expected_version:
            raise ValueError("to_version must precede expected_version")

        def _do() -> Entry:
            prev = self._latest(entry_id) if reopen else self._live(entry_id)
            if prev is None:
                raise NotFoundError(entry_id)
            if prev.version != expected_version:
                raise ConflictError(
                    f"entry {entry_id} is at version {prev.version}, expected {expected_version}"
                )
            row = self._conn.execute(
                f"SELECT {_COLUMNS} FROM entry_versions WHERE entry_id = ? AND version = ?",
                (entry_id, to_version),
            ).fetchone()
            if row is None:
                raise NotFoundError(f"{entry_id} v{to_version}")
            target = _entry(row)
            if target.retracted:
                raise ConflictError(f"version {to_version} of {entry_id} is retracted")
            if target.kind != prev.kind:
                raise ConflictError(f"version {to_version} kind does not match latest version")
            # Undo may go back across an explicit date-only <-> timed edit: the target's own
            # shape, date and time come back together, never a mix.
            for version in (prev, target):
                if not _shape_ok(version):
                    raise ValueError(f"time_shape {version.time_shape!r} is not supported")
            for field, ref_id in entry_refs(target.kind, target.payload):
                if ref_id == prev.payload.get(field):
                    continue
                self._check_entry_ref(target.kind, field, ref_id)
            return self._append(
                replace(
                    target,
                    version=prev.version + 1,
                    supersedes=prev.version,
                    logged_at=self._now(),
                    retracted=False,
                    retract_reason=None,
                )
            )

        if self._conn.in_transaction:
            return _do()
        with self.transaction():
            return _do()

    # -- collectors and drafts (ADR-001 §5, ADR-003 §7) -----------------------

    def record_passive(
        self,
        kind: str,
        payload: dict[str, Any],
        occurred: Occurred,
        external_ref: str,
        modified_at: datetime,
        tz: str,
        source: str = "passive",
        origin: str | None = None,
        incomplete: bool = False,
    ) -> tuple[str, Entry]:
        """Mirror one source record. Returns ``(status, latest version)``.

        ``added``: the ref was never seen. ``updated``: the source record is newer and
        its payload or time differs. ``unchanged``: anything else, including every ref
        he has since edited, confirmed or dismissed, so his values are never overwritten
        and a dismissed draft never comes back. ``source`` is ``passive`` for a
        measurement (a kind in ``PASSIVE_KINDS``) or ``draft`` for a detected event.

        ``origin`` is the minimal local provenance package name of the source record.
        ``incomplete=True`` allows an unconfirmed draft to lack required fields (G-MIG-1);
        the resulting payload is validated strictly when confirmed or merged.
        """
        if source not in ("passive", "draft"):
            raise ValueError("source must be passive or draft")
        if (source == "passive") != (kind in PASSIVE_KINDS):
            raise ValueError(f"{kind} cannot be recorded as {source}")
        if incomplete and source != "draft":
            raise ValueError("only a draft can be incomplete")
        if origin is not None and (
            not isinstance(origin, str) or not origin.strip() or len(origin) > 200
        ):
            raise ValueError("origin must be a non-empty package name")
        if not external_ref:
            raise ValueError("external_ref is required")
        _fmt(modified_at)
        start, end = _range(occurred, "exact", measured=True)
        mod_utc = modified_at.astimezone(UTC)
        row = self._conn.execute(
            f"SELECT {_COLUMNS} FROM entry_versions WHERE external_ref = ?"
            " ORDER BY row_id DESC LIMIT 1",
            (external_ref,),
        ).fetchone()
        prev = None if row is None else _entry(row)
        if prev is not None and prev.retracted:
            # Only system reconciliation retractions ('external') may reappear; user removals
            # ('user') and legacy rows (NULL) stay retracted. Confirmed/edited entries stay put.
            if prev.retract_reason != "external" or prev.kind != kind or prev.source != source:
                return "unchanged", prev
            prior_live_row = self._conn.execute(
                f"SELECT {_COLUMNS} FROM entry_versions"
                " WHERE entry_id = ? AND retracted = 0"
                " ORDER BY version DESC LIMIT 1",
                (prev.entry_id,),
            ).fetchone()
            prior_live = None if prior_live_row is None else _entry(prior_live_row)
            if (
                prior_live is None
                or prior_live.source_modified_at is None
                or (prior_live.source == "draft" and prior_live.confirmed)
            ):
                return "unchanged", prev
            same_record = (
                prior_live.payload,
                prior_live.occurred_start,
                prior_live.occurred_end,
                prior_live.tz,
                prior_live.source_origin,
            ) == (payload, start, end, tz, origin)
            # Accept newer source revisions or an unchanged exact record reappearing (e.g.
            # priority reversal A -> B -> A with the same upstream lastModifiedTime).
            if mod_utc < prior_live.source_modified_at or (
                mod_utc == prior_live.source_modified_at and not same_record
            ):
                return "unchanged", prev
        elif prev is not None and (
            prev.source_modified_at is None
            or mod_utc <= prev.source_modified_at
            or (prev.payload, prev.occurred_start, prev.occurred_end, prev.tz, prev.source_origin)
            == (payload, start, end, tz, origin)
        ):
            return "unchanged", prev
        self._check_payload(kind, payload, source, incomplete=incomplete)
        check_intervals(kind, payload, start, end)
        entry = Entry(
            entry_id=uuid.uuid4().hex if prev is None else prev.entry_id,
            version=1 if prev is None else prev.version + 1,
            kind=kind,
            payload=dict(payload),
            occurred_start=start,
            occurred_end=end,
            precision="exact",
            tz=_check_tz(tz),
            logged_at=self._now(),
            supersedes=None if prev is None else prev.version,
            retracted=False,
            source=source,
            confirmed=source == "passive",
            backfilled=False,
            external_ref=external_ref,
            source_modified_at=mod_utc,
            source_origin=origin,
            draft_incomplete=incomplete,
            retract_reason=None,
        )
        return ("added" if prev is None else "updated"), self._append(entry)

    def retract_external(self, external_ref: str, keep: tuple[str, ...] = ()) -> int:
        """Retract what a deleted source record left behind. Returns how many entries.

        Covers the ref itself and its parts (``<ref>:<part>``, for a record split into
        time buckets), except those in ``keep``. A draft he has confirmed is his entry
        and stays. Versions written here carry ``retract_reason='external'`` so a later
        legitimate reappearance or priority reversal can restore them without reviving
        user dismissals.
        """
        if not external_ref:
            raise ValueError("external_ref is required")

        def _do() -> int:
            rows = self._conn.execute(
                f"SELECT {_COLUMNS} FROM entry_versions v WHERE"
                " (external_ref = ? OR (external_ref >= ? AND external_ref < ?))"
                " AND version = (SELECT MAX(version) FROM entry_versions"
                " WHERE entry_id = v.entry_id) AND retracted = 0",
                (external_ref, external_ref + ":", external_ref + ";"),
            ).fetchall()
            count = 0
            for entry in map(_entry, rows):
                if (
                    entry.external_ref in keep
                    or (entry.source == "draft" and entry.confirmed)
                    or entry.source_modified_at is None
                ):
                    continue
                self._retract_with_reason(
                    entry.entry_id, "external", expected_version=entry.version
                )
                count += 1
            return count

        if self._conn.in_transaction:
            return _do()
        with self.transaction():
            return _do()

    def draft_duplicates(self) -> dict[str, list[Entry]]:
        """For each draft, the live confirmed entries of its kind that overlap it.

        A date-only meal matches a food draft that falls on its day. This only flags a
        possible repeat: no time is inferred for the meal (ADR-014).
        """
        found = {
            draft.entry_id: self.current(
                draft.kind,
                draft.occurred_start,
                draft.occurred_end,
                include_date_only=draft.kind == "food",
            )
            for draft in self.drafts()
        }
        return {draft_id: entries for draft_id, entries in found.items() if entries}

    def merge_draft(
        self,
        draft_id: str,
        entry_id: str,
        expected_draft_version: int | None = None,
        expected_entry_version: int | None = None,
    ) -> Entry:
        """Give his entry the payload fields it lacks from a draft, then dismiss the draft.

        His values and time are never overwritten. Returns the entry's latest version.
        When ``expected_draft_version`` or ``expected_entry_version`` is given, the checks
        and writes run atomically inside one ``BEGIN IMMEDIATE`` transaction.
        """
        for name, value in (
            ("expected_draft_version", expected_draft_version),
            ("expected_entry_version", expected_entry_version),
        ):
            if value is not None and (isinstance(value, bool) or not isinstance(value, int)):
                raise ValueError(f"{name} must be an integer")
        with self.transaction():
            draft = self._live(draft_id)
            if expected_draft_version is not None and draft.version != expected_draft_version:
                raise ConflictError(
                    f"entry {draft_id} is at version {draft.version}, "
                    f"expected {expected_draft_version}"
                )
            if draft.source != "draft" or draft.confirmed:
                raise ConflictError(f"entry {draft_id} is not an unconfirmed draft")
            target = self._live(entry_id)
            if expected_entry_version is not None and target.version != expected_entry_version:
                raise ConflictError(
                    f"entry {entry_id} is at version {target.version}, "
                    f"expected {expected_entry_version}"
                )
            if not target.confirmed or target.kind != draft.kind:
                raise ConflictError(f"entry {entry_id} cannot take this draft")
            # Never copy placeholder effort from an incomplete exercise draft (E1/E2-1).
            draft_payload = (
                {k: v for k, v in draft.payload.items() if k != "intensity"}
                if draft.draft_incomplete and draft.kind == "exercise"
                else draft.payload
            )
            extra = {k: v for k, v in draft_payload.items() if k not in target.payload}
            merged = {**target.payload, **extra}
            # Strict validation of the result, even when the draft adds nothing.
            self._check_payload(draft.kind, merged, target.source, strict=True)
            if extra and target.time_shape == DATE_ONLY and _shape_ok(target):
                # Only the food is added: the meal keeps its day and gets no time (ADR-014).
                check_food_edit(target.payload, merged, allow_clear_variations=False)
                target = self._append(
                    replace(
                        target,
                        version=target.version + 1,
                        supersedes=target.version,
                        payload=merged,
                        logged_at=self._now(),
                        source_modified_at=None,
                        retract_reason=None,
                    )
                )
            elif extra:
                target = self.edit(entry_id, {"payload": merged}, expected_version=target.version)
            self.retract(draft_id, expected_version=draft.version)
        return target

    # -- profile items (ADR-001 §6) --------------------------------------------

    @contextmanager
    def transaction(self) -> Iterator[None]:
        """Make the writes inside all land, or none of them. Do not nest."""
        self._conn.execute("BEGIN IMMEDIATE")
        try:
            yield
            self._conn.execute("COMMIT")
        except BaseException:
            self._conn.execute("ROLLBACK")
            raise

    def put_profile_item(self, section: str, item_id: str, data: dict[str, Any]) -> str:
        """Append a version of a profile item if ``data`` differs from the latest one.

        Returns ``added``, ``updated`` or ``unchanged``.
        """
        row = self._conn.execute(
            "SELECT version, data FROM profile_items WHERE section = ? AND item_id = ?"
            " ORDER BY version DESC LIMIT 1",
            (section, item_id),
        ).fetchone()
        if row is not None and json.loads(row[1]) == data:
            return "unchanged"
        self._conn.execute(
            "INSERT INTO profile_items (section, item_id, version, data, logged_at, retracted)"
            " VALUES (?,?,?,?,?,0)",
            (
                section,
                item_id,
                1 if row is None else row[0] + 1,
                json.dumps(data, sort_keys=True, separators=(",", ":")),
                _fmt(self._now()),
            ),
        )
        return "added" if row is None else "updated"

    # -- heartbeats (ADR-001 §5, ADR-003 §3) -------------------------------------

    def heartbeat(
        self, what: str, at: datetime, signals: dict[str, str] | None = None
    ) -> Heartbeat:
        """Append a heartbeat. It is not an entry and is never edited or removed."""
        if not isinstance(what, str) or not what:
            raise ValueError("what must be a non-empty string")
        if signals is not None and not all(
            isinstance(k, str) and k and v in SIGNAL_STATUSES for k, v in signals.items()
        ):
            raise ValueError(f"signals must map signal names to one of {SIGNAL_STATUSES}")
        self._conn.execute(
            "INSERT INTO heartbeats (what, at, signals) VALUES (?,?,?)",
            (
                what,
                _fmt(at),
                None if signals is None else json.dumps(signals, sort_keys=True),
            ),
        )
        return Heartbeat(what, at.astimezone(UTC), None if signals is None else dict(signals))

    def heartbeats(self, start: datetime, end: datetime) -> list[Heartbeat]:
        """Heartbeats with ``start <= at <= end``, oldest first."""
        rows = self._conn.execute(
            "SELECT what, at, signals FROM heartbeats WHERE at >= ? AND at <= ?"
            " ORDER BY at, row_id",
            (_fmt(start), _fmt(end)),
        ).fetchall()
        return [
            Heartbeat(what, _parse(at), None if signals is None else json.loads(signals))
            for what, at, signals in rows
        ]

    # -- export (ADR-001 §6) ------------------------------------------------------

    def dump_tables(
        self, *, exclude: frozenset[str] = frozenset()
    ) -> dict[str, list[dict[str, Any]]]:
        """Every row of every table (except ``exclude``), in insertion order, keyed by name."""
        names = [
            r[0]
            for r in self._conn.execute(
                "SELECT name FROM sqlite_master WHERE type = 'table'"
                " AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\' ORDER BY name"
            )
            if r[0] not in exclude
        ]
        tables: dict[str, list[dict[str, Any]]] = {}
        for name in names:
            quoted = name.replace('"', '""')
            cursor = self._conn.execute(f'SELECT * FROM "{quoted}" ORDER BY rowid')
            columns = [d[0] for d in cursor.description]
            tables[name] = [dict(zip(columns, row, strict=True)) for row in cursor]
        return tables

    # -- time travel and recomputation -----------------------------------------

    def as_of(self, logged_before: datetime) -> StoreView:
        """The store exactly as it stood at ``logged_before`` (rows stamped at or before it)."""
        return StoreView(self._conn, logged_before)

    def earliest_change_since(self, logged_after: datetime) -> datetime | None:
        """Earliest occurred time touched by anything counting logged after the moment.

        An entry version touches its own occurred start and, when an edit moved the
        entry, the start of the version it replaced. Versions of unconfirmed drafts
        count for nothing, so they are ignored.

        A medicine profile version touches 00:00 UTC of its ``started`` date (the
        earlier of its own and the replaced version's). If it or the version it
        replaced has no start, it can affect everything, so it touches the earliest
        entry in the store. A first version with a start touches its start day. Other profile
        sections touch nothing here: phase rows arrive as ``phase_rating`` entries,
        and dishes are lookup data.

        Returns None when nothing changed.
        """
        rows = self._conn.execute(
            "SELECT v.occurred_start, p.occurred_start, p.confirmed"
            " FROM entry_versions v LEFT JOIN entry_versions p"
            " ON p.entry_id = v.entry_id AND p.version = v.supersedes"
            " WHERE v.logged_at > ? AND (v.confirmed = 1 OR p.confirmed = 1)",
            (_fmt(logged_after),),
        ).fetchall()
        times: list[str] = []
        for own, prev, prev_confirmed in rows:
            times.append(own)
            if prev is not None and prev_confirmed:
                times.append(prev)
        times.extend(self._medicine_changes_since(logged_after))
        return _parse(min(times)) if times else None

    def _medicine_changes_since(self, logged_after: datetime) -> list[str]:
        """Stored-format times touched by medicine versions logged after the moment."""
        rows = self._conn.execute(
            "SELECT v.data, p.data FROM profile_items v LEFT JOIN profile_items p"
            " ON p.section = v.section AND p.item_id = v.item_id AND p.version = v.version - 1"
            " WHERE v.section = 'medicines' AND v.logged_at > ?",
            (_fmt(logged_after),),
        ).fetchall()
        first = self._conn.execute("SELECT MIN(occurred_start) FROM entry_versions").fetchone()[0]
        times: list[str] = []
        for pair in rows:
            started = [json.loads(d).get("started") for d in pair if d is not None]
            # A version without a start may have applied to all time, so only a start on
            # every existing version bounds the change (hard rule 4).
            if None not in started:
                day = date.fromisoformat(min(started))
                midnight = datetime(day.year, day.month, day.day, tzinfo=UTC)
                times.append(_fmt(midnight - EARLIEST_LOCAL_MIDNIGHT_OFFSET))
            elif first is not None:
                times.append(first)
        return times
