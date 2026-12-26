"""Linking a restedness rating to a sleep, and splitting or joining sleeps (ADR-015).

Nothing is copied between entries and nothing is lost: each action writes new versions in one
transaction and returns the ``changes`` that :func:`undo` takes back, also in one transaction.
Time between two sleeps is awake only because he said so; it is never worked out here.

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Any

from .kinds import PayloadError, parse_utc
from .sleep_bouts import sleep_awakenings
from .sleep_time import has_precise_sleep_interval
from .store.store import ConflictError, Entry, NotFoundError, Store

#: A joined sleep longer than this is a mistake, not a night.
MAX_JOINED = timedelta(hours=24)


@dataclass(frozen=True)
class Change:
    """One entry an action touched. ``before`` is None for an entry the action created."""

    entry_id: str
    before: int | None
    after: int

    def to_json(self) -> dict[str, Any]:
        """The bridge shape, as :func:`undo` takes it back."""
        return {"entry_id": self.entry_id, "before": self.before, "after": self.after}


@dataclass(frozen=True)
class SleepAction:
    """What an action left behind: the entries as they are now, and how to undo it."""

    entries: tuple[Entry, ...]
    changes: tuple[Change, ...]


def _z(moment: datetime) -> str:
    return moment.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def _reviewed(store: Store, entry_id: str, version: int) -> Entry:
    """The live sleep at the version he was looking at."""
    if isinstance(version, bool) or not isinstance(version, int) or version < 1:
        raise ValueError("version must be a positive integer")
    entry = store.get(entry_id)
    if entry is None or entry.retracted:
        raise NotFoundError(entry_id)
    if entry.kind != "sleep":
        raise ConflictError(f"entry {entry_id} is not a sleep")
    if entry.version != version:
        raise ConflictError(f"entry {entry_id} is at version {entry.version}, expected {version}")
    return entry


def _session(store: Store, entry_id: str, version: int) -> Entry:
    entry = _reviewed(store, entry_id, version)
    if not has_precise_sleep_interval(entry):
        raise ConflictError(f"entry {entry_id} has no exact start and end")
    return entry


def _write(
    store: Store, entry: Entry, payload: dict[str, Any], span: tuple[datetime, datetime]
) -> Entry:
    """A new confirmed version of ``entry``; a draft is confirmed in the same step."""
    if entry.confirmed:
        return store.edit(
            entry.entry_id,
            {"payload": payload, "occurred": span},
            expected_version=entry.version,
        )
    return store.confirm_draft(
        entry.entry_id, payload, expected_version=entry.version, occurred=span
    )


def link_rating(
    store: Store,
    rating_id: str,
    rating_version: int,
    session_id: str,
    session_version: int,
    *,
    confirm: bool = False,
) -> SleepAction:
    """Point his standalone rating at one sleep. The rating stays its own entry.

    An unconfirmed draft needs ``confirm``: a rating never counts on something he has not
    accepted, and linking never accepts it silently.
    """
    with store.transaction():
        rating = _reviewed(store, rating_id, rating_version)
        if (
            rating.source != "manual"
            or "quality" not in rating.payload
            or has_precise_sleep_interval(rating)
        ):
            raise ConflictError(f"entry {rating_id} is not a restedness rating of its own")
        session = _session(store, session_id, session_version)
        changes: list[Change] = []
        if not session.confirmed:
            if not confirm:
                raise ConflictError(f"entry {session_id} is an unconfirmed draft")
            confirmed = store.confirm_draft(session_id, expected_version=session.version)
            changes.append(Change(session_id, session.version, confirmed.version))
            session = confirmed
        linked = store.edit(
            rating_id,
            {"payload": {**rating.payload, "session": session_id}},
            expected_version=rating.version,
        )
        changes.append(Change(rating_id, rating.version, linked.version))
    return SleepAction((linked, session), tuple(changes))


def unlink_rating(store: Store, rating_id: str, rating_version: int) -> SleepAction:
    """Take the link off a rating. The sleep it named is left as it is."""
    with store.transaction():
        rating = _reviewed(store, rating_id, rating_version)
        if "session" not in rating.payload:
            raise ConflictError(f"entry {rating_id} is not linked to a sleep")
        payload = {k: v for k, v in rating.payload.items() if k != "session"}
        entry = store.edit(rating_id, {"payload": payload}, expected_version=rating.version)
    return SleepAction((entry,), (Change(rating_id, rating.version, entry.version),))


def _bouts(entry: Entry) -> list[tuple[datetime, datetime, Mapping[str, Any]]]:
    found = []
    for item in entry.payload.get("wake_bouts") or []:
        start, end = parse_utc(item["start"]), parse_utc(item["end"])
        if start is None or end is None:
            raise PayloadError("wake_bouts", "a wake time can't be read")
        found.append((start, end, item))
    return found


def split(
    store: Store, entry_id: str, version: int, first_end: datetime, second_start: datetime
) -> SleepAction:
    """Make two sleeps of one, awake or up from ``first_end`` to ``second_start``.

    The original keeps the first part, its source and its ratings; the second is a new entry
    of his that names it. A count of awakenings can't be shared out, so unless it was zero it
    is left unknown on both. A wake time across a new edge is refused, never trimmed.
    """
    with store.transaction():
        whole = _session(store, entry_id, version)
        start, end = whole.occurred_start, whole.occurred_end
        if not start < first_end < second_start < end:
            raise PayloadError("occurred", "both sleeps need to lie inside the original, in order")
        first: list[Mapping[str, Any]] = []
        second: list[Mapping[str, Any]] = []
        for bout_start, bout_end, item in _bouts(whole):
            if bout_end <= first_end:
                first.append(item)
            elif bout_start >= second_start:
                second.append(item)
            elif not (bout_start >= first_end and bout_end <= second_start):
                raise PayloadError(
                    "wake_bouts",
                    "a wake time crosses the edge of one of the new sleeps; adjust it first",
                )
        kept = {k: v for k, v in whole.payload.items() if k not in ("wake_bouts", "awakenings")}
        rest: dict[str, Any] = {"split_from": entry_id}
        if "wake_bouts" in whole.payload:
            kept["wake_bouts"], rest["wake_bouts"] = first, second
        if whole.payload.get("awakenings") == 0:
            kept["awakenings"] = rest["awakenings"] = 0
        one = _write(store, whole, kept, (start, first_end))
        two = store.record("sleep", rest, (second_start, end), "exact", "manual", whole.tz)
    return SleepAction(
        (one, two),
        (Change(entry_id, whole.version, one.version), Change(two.entry_id, None, two.version)),
    )


def _joined_payload(first: Entry, second: Entry, awake: bool) -> dict[str, Any]:
    a, b = first.payload, second.payload
    payload: dict[str, Any] = {}
    for name in ("quality", "split_from"):
        if name in a or (name == "quality" and name in b):
            payload[name] = a.get(name, b.get(name))
    # Unknown stays unknown: yes if either said so, no only if both said no, else nothing.
    aids = [a.get("sleep_aid"), b.get("sleep_aid")]
    if any(aid is True for aid in aids):
        payload["sleep_aid"] = True
    elif all(aid is False for aid in aids):
        payload["sleep_aid"] = False
    if a.get("nap") is True and b.get("nap") is True:
        payload["nap"] = True
    gap: list[Any] = []
    if awake:
        start, end = _z(first.occurred_end), _z(second.occurred_start)
        gap = [{"start": start, "end": end, "from": "manual"}]
    bouts = [*(a.get("wake_bouts") or []), *gap, *(b.get("wake_bouts") or [])]
    # An empty list says "looked, and none": only when both sleeps said so.
    if bouts or ("wake_bouts" in a and "wake_bouts" in b):
        payload["wake_bouts"] = bouts
    if "awakenings" in a or "awakenings" in b:
        counts = [sleep_awakenings(first), sleep_awakenings(second)]
        total = sum(n for n in counts if n is not None) + len(gap)
        # Zero for one sleep says nothing about the other.
        if total or None not in counts:
            payload["awakenings"] = total
    return payload


def join(
    store: Store,
    first_id: str,
    first_version: int,
    second_id: str,
    second_version: int,
    *,
    awake_between: bool = False,
) -> SleepAction:
    """Make one sleep of two, kept on the earlier entry; the later one is removed.

    Time between them needs ``awake_between``, his own statement that he was awake: it becomes
    a wake time, never sleep. Ratings that named the later sleep follow to the joined one.
    """
    if first_id == second_id:
        raise ConflictError("a sleep can't be joined with itself")
    with store.transaction():
        first = _session(store, first_id, first_version)
        second = _session(store, second_id, second_version)
        if first.occurred_start > second.occurred_start:
            first, second = second, first
        if second.occurred_start < first.occurred_end:
            raise PayloadError("occurred", "these sleeps overlap; dismiss or correct one instead")
        gap = second.occurred_start - first.occurred_end
        if gap and not awake_between:
            raise PayloadError("awake_between", "what happened between these sleeps isn't known")
        span = (first.occurred_start, second.occurred_end)
        if span[1] - span[0] > MAX_JOINED:
            raise PayloadError("occurred", "a joined sleep can't be longer than 24 hours")
        linked = [
            r
            for r in store.current("sleep")
            if r.payload.get("session") in (first.entry_id, second.entry_id)
        ]
        # One restedness rating per joined sleep: his own, or one linked to either sleep.
        ratings = ("quality" in first.payload) + ("quality" in second.payload) + len(linked)
        if ratings > 1:
            raise PayloadError("quality", "both sleeps have a restedness rating; remove one first")
        one = _write(store, first, _joined_payload(first, second, bool(gap)), span)
        changes = [Change(one.entry_id, first.version, one.version)]
        for rating in linked:
            if rating.payload.get("session") == second.entry_id:
                moved = store.edit(
                    rating.entry_id,
                    {"payload": {**rating.payload, "session": one.entry_id}},
                    expected_version=rating.version,
                )
                changes.append(Change(rating.entry_id, rating.version, moved.version))
        named = store.edit(
            second.entry_id,
            {"payload": {**second.payload, "joined_into": one.entry_id}},
            expected_version=second.version,
        )
        gone = store.retract(second.entry_id, expected_version=named.version)
        changes.append(Change(second.entry_id, second.version, gone.version))
    return SleepAction((one, gone), tuple(changes))


def undo(store: Store, changes: Sequence[Change]) -> tuple[Entry, ...]:
    """Take back a whole action, or nothing of it when any entry has changed since."""
    if not changes:
        raise ValueError("changes is empty")
    done: list[Entry] = []
    with store.transaction():
        for change in reversed(changes):
            latest = store.get(change.entry_id)
            if latest is None:
                raise NotFoundError(change.entry_id)
            if latest.kind != "sleep":
                raise ConflictError(f"entry {change.entry_id} is not a sleep")
            if change.before is None:
                # A split's second half is going: ratings linked to it go back to the original.
                back = latest.payload.get("split_from")
                for rating in store.current("sleep"):
                    if rating.payload.get("session") != change.entry_id:
                        continue
                    if not isinstance(back, str):
                        raise ConflictError(f"a rating is linked to {change.entry_id}")
                    done.append(
                        store.edit(
                            rating.entry_id,
                            {"payload": {**rating.payload, "session": back}},
                            expected_version=rating.version,
                        )
                    )
                done.append(store.retract(change.entry_id, expected_version=change.after))
            else:
                done.append(
                    store.restore_version(change.entry_id, change.before, change.after, reopen=True)
                )
    return tuple(done)
