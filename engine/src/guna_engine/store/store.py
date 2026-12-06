"""Bitemporal, append-only entry store (hard rule 4 in CLAUDE.md; ADR-001 §1, §5).

Every entry has two clocks: ``occurred_*`` (when it happened, with a precision) and
``logged_at`` (when the store wrote it, set by the store and never edited). An edit,
a retraction or a draft confirmation is a new version row; rows are never changed
or removed. ``as_of`` replays the store exactly as it stood at an earlier moment.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
import sqlite3
import uuid
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from dataclasses import dataclass, replace
from datetime import UTC, datetime, timedelta
from typing import Any

from ..kinds import PASSIVE_KINDS, PayloadError, entry_refs, validate
from .schema import migrate

PRECISIONS = ("exact", "within_30min", "part_of_day")
SOURCES = ("manual", "passive", "draft", "import")
EDITABLE = ("payload", "occurred", "precision", "tz")

_TS_FORMAT = "%Y-%m-%dT%H:%M:%S.%fZ"

Occurred = datetime | tuple[datetime, datetime]
Clock = Callable[[], datetime]


class StoreError(Exception):
    """Base class for store errors."""


class NotFoundError(StoreError):
    """No entry with that id (or none visible at that moment)."""


class ConflictError(StoreError):
    """The request clashes with the entry's current state."""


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


def _fmt(moment: datetime) -> str:
    """Canonical, lexically sortable UTC text for an aware datetime."""
    if moment.tzinfo is None or moment.utcoffset() is None:
        raise ValueError("datetimes must be timezone-aware")
    return moment.astimezone(UTC).strftime(_TS_FORMAT)


def _parse(text: str) -> datetime:
    return datetime.strptime(text, _TS_FORMAT).replace(tzinfo=UTC)


def _range(occurred: Occurred, precision: str) -> tuple[datetime, datetime]:
    """Turn ``occurred`` into a validated (start, end) range for ``precision``.

    A single datetime is a point for ``exact`` and is centred (+/- 15 minutes) for
    ``within_30min``. ``part_of_day`` needs an explicit (start, end) range, which the
    app works out in the phone's local time.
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
        raise ValueError("part_of_day needs an explicit (start, end) range")
    _fmt(start)
    _fmt(end)
    if end < start:
        raise ValueError("occurred end is before start")
    if precision == "exact" and start != end:
        raise ValueError("an exact time is a single instant")
    if precision == "within_30min" and end - start > timedelta(minutes=30):
        raise ValueError("within_30min spans at most 30 minutes")
    return start.astimezone(UTC), end.astimezone(UTC)


def _check_tz(tz: str) -> str:
    if not isinstance(tz, str) or not tz:
        raise ValueError("tz must be a non-empty IANA zone name")
    return tz


_COLUMNS = (
    "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
    "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref"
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
    )


class StoreView:
    """Read-only view of the store, optionally frozen at a ``logged_at`` cutoff."""

    def __init__(self, conn: sqlite3.Connection, cutoff: datetime | None = None) -> None:
        self._conn = conn
        self._cutoff = None if cutoff is None else _fmt(cutoff)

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
    ) -> list[Entry]:
        """Latest version of each entry, minus retracted ones and unconfirmed drafts.

        ``start`` and ``end`` keep entries whose occurred range overlaps them.
        Results are ordered by occurred start, then entry id.
        """
        cut = "" if self._cutoff is None else " AND logged_at <= :cut"
        sql = (
            f"SELECT {_COLUMNS} FROM entry_versions v WHERE retracted = 0 AND confirmed = 1"
            " AND version = (SELECT MAX(version) FROM entry_versions"
            f" WHERE entry_id = v.entry_id{cut})"
        )
        args: dict[str, Any] = {"cut": self._cutoff}
        if kind is not None:
            sql += " AND kind = :kind"
            args["kind"] = kind
        if start is not None:
            sql += " AND occurred_end >= :start"
            args["start"] = _fmt(start)
        if end is not None:
            sql += " AND occurred_start <= :end"
            args["end"] = _fmt(end)
        if self._cutoff is None:
            args.pop("cut")
        rows = self._conn.execute(sql + " ORDER BY occurred_start, entry_id", args).fetchall()
        return [_entry(r) for r in rows]

    def drafts(self) -> list[Entry]:
        """Latest versions that are unconfirmed drafts (not retracted)."""
        cut = "" if self._cutoff is None else " AND logged_at <= :cut"
        sql = (
            f"SELECT {_COLUMNS} FROM entry_versions v WHERE retracted = 0 AND confirmed = 0"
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
            " AND version = (SELECT MAX(version) FROM entry_versions"
            f" WHERE entry_id = v.entry_id{cut}) AND retracted = 0"
        )
        args: dict[str, Any] = {"ref": external_ref}
        if self._cutoff is not None:
            args["cut"] = self._cutoff
        row = self._conn.execute(sql, args).fetchone()
        return None if row is None else _entry(row)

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


class Store(StoreView):
    """The writable store. One instance per process (ADR-001 §1)."""

    def __init__(self, path: str, clock: Clock | None = None) -> None:
        conn = sqlite3.connect(path, isolation_level=None)
        conn.execute("PRAGMA journal_mode = WAL")
        conn.execute("PRAGMA foreign_keys = ON")
        migrate(conn)
        super().__init__(conn)
        self._clock: Clock = clock or (lambda: datetime.now(UTC))

    def close(self) -> None:
        self._conn.close()

    # -- writes -------------------------------------------------------------

    def _check_payload(self, kind: str, payload: dict[str, Any], source: str) -> None:
        """Refuse a payload that doesn't match its kind. Passive signals are exempt."""
        if source == "passive" or kind in PASSIVE_KINDS:
            return
        validate(kind, payload)
        for field, entry_id in entry_refs(kind, payload):
            if self._latest(entry_id) is None:
                raise PayloadError(field, f"{field} names no existing entry")

    def _now(self) -> datetime:
        """The clock's time, but never earlier than the last ``logged_at`` written.

        Phone clocks can jump backwards (manual change, network time). ``logged_at``
        must stay monotonic, or a frozen ``as_of`` view could gain rows after the fact.
        """
        now = self._clock()
        _fmt(now)
        now = now.astimezone(UTC)
        row = self._conn.execute(
            "SELECT MAX(logged_at) FROM (SELECT logged_at FROM entry_versions"
            " UNION ALL SELECT logged_at FROM profile_items)"
        ).fetchone()
        if row[0] is not None:
            last = _parse(row[0])
            if now <= last:
                now = last + timedelta(microseconds=1)
        return now

    def _append(self, entry: Entry) -> Entry:
        self._conn.execute(
            f"INSERT INTO entry_versions ({_COLUMNS}) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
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
        start, end = _range(occurred, precision)
        self._check_payload(kind, payload, source)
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
            logged_at=self._now(),
            supersedes=None,
            retracted=False,
            source=source,
            confirmed=source != "draft",
            backfilled=backfilled,
            external_ref=external_ref,
        )
        return self._append(entry)

    def edit(self, entry_id: str, changes: dict[str, Any]) -> Entry:
        """Write a new version with ``changes`` (payload, occurred, precision, tz)."""
        unknown = set(changes) - set(EDITABLE)
        if unknown:
            raise ValueError(f"cannot edit {sorted(unknown)}; editable: {list(EDITABLE)}")
        prev = self._live(entry_id)
        precision = changes.get("precision", prev.precision)
        if "occurred" in changes:
            start, end = _range(changes["occurred"], precision)
        elif "precision" in changes:
            start, end = _range((prev.occurred_start, prev.occurred_end), precision)
        else:
            start, end = prev.occurred_start, prev.occurred_end
        payload = changes.get("payload", prev.payload)
        self._check_payload(prev.kind, payload, prev.source)
        new = replace(
            prev,
            version=prev.version + 1,
            supersedes=prev.version,
            payload=dict(payload),
            occurred_start=start,
            occurred_end=end,
            precision=precision,
            tz=_check_tz(changes["tz"]) if "tz" in changes else prev.tz,
            logged_at=self._now(),
        )
        return self._append(new)

    def retract(self, entry_id: str) -> Entry:
        """Write a retraction version. The earlier versions stay in the history."""
        prev = self._live(entry_id)
        return self._append(
            replace(
                prev,
                version=prev.version + 1,
                supersedes=prev.version,
                retracted=True,
                logged_at=self._now(),
            )
        )

    def confirm_draft(self, entry_id: str) -> Entry:
        """Write a confirmed version of an unconfirmed draft."""
        prev = self._live(entry_id)
        if prev.source != "draft" or prev.confirmed:
            raise ConflictError(f"entry {entry_id} is not an unconfirmed draft")
        return self._append(
            replace(
                prev,
                version=prev.version + 1,
                supersedes=prev.version,
                confirmed=True,
                logged_at=self._now(),
            )
        )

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

    def profile_history(self, section: str, item_id: str) -> list[dict[str, Any]]:
        """Every version of a profile item's data, oldest first (empty if unknown)."""
        rows = self._conn.execute(
            "SELECT data FROM profile_items WHERE section = ? AND item_id = ? ORDER BY version",
            (section, item_id),
        ).fetchall()
        return [json.loads(r[0]) for r in rows]

    def profile_items(self, section: str) -> list[dict[str, Any]]:
        """Latest data of each non-retracted item in ``section``, in first-import order."""
        rows = self._conn.execute(
            "SELECT p.data FROM profile_items p WHERE p.section = ? AND p.retracted = 0"
            " AND p.version = (SELECT MAX(version) FROM profile_items"
            " WHERE section = p.section AND item_id = p.item_id)"
            " ORDER BY (SELECT MIN(row_id) FROM profile_items"
            " WHERE section = p.section AND item_id = p.item_id)",
            (section,),
        ).fetchall()
        return [json.loads(r[0]) for r in rows]

    # -- time travel and recomputation -----------------------------------------

    def as_of(self, logged_before: datetime) -> StoreView:
        """The store exactly as it stood at ``logged_before`` (versions logged at or before it)."""
        return StoreView(self._conn, logged_before)

    def earliest_change_since(self, logged_after: datetime) -> datetime | None:
        """Earliest occurred time touched by any counting version logged after the moment.

        A version touches its own occurred start and, when an edit moved the entry,
        the start of the version it replaced. Versions of unconfirmed drafts count for
        nothing, so they are ignored. Returns None when nothing changed.
        """
        rows = self._conn.execute(
            "SELECT v.occurred_start, p.occurred_start, p.confirmed"
            " FROM entry_versions v LEFT JOIN entry_versions p"
            " ON p.entry_id = v.entry_id AND p.version = v.supersedes"
            " WHERE v.logged_at > ? AND v.confirmed = 1",
            (_fmt(logged_after),),
        ).fetchall()
        times: list[str] = []
        for own, prev, prev_confirmed in rows:
            times.append(own)
            if prev is not None and prev_confirmed:
                times.append(prev)
        return _parse(min(times)) if times else None
