"""Rating links, splitting and joining sleeps (ADR-015). Synthetic nights only."""

from __future__ import annotations

import json
from collections.abc import Iterator
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from guna_engine import bridge
from guna_engine.kinds import PayloadError
from guna_engine.sleep_sessions import Change, join, link_rating, split, undo, unlink_rating
from guna_engine.store.store import ConflictError, Entry, NotFoundError, Store

DAY = datetime(2031, 5, 3, tzinfo=UTC)
START, END = DAY + timedelta(hours=22), DAY + timedelta(hours=30)
NOW = DAY + timedelta(days=2)


def at(hours: float) -> datetime:
    return DAY + timedelta(hours=hours)


def z(hours: float) -> str:
    return at(hours).strftime("%Y-%m-%dT%H:%M:%SZ")


def bout(start: float, end: float) -> dict[str, str]:
    return {"start": z(start), "end": z(end), "from": "manual"}


@pytest.fixture
def store() -> Iterator[Store]:
    with Store(":memory:", clock=lambda: NOW) as opened:
        yield opened


def sleep(store: Store, start: float, end: float, **payload: object) -> Entry:
    return store.record("sleep", payload, (at(start), at(end)), "exact", "manual", "UTC")


def draft(store: Store, start: float, end: float, ref: str = "hc:sleep:1", modified: float = 31):
    return store.record_passive(
        "sleep", {}, (at(start), at(end)), ref, at(modified), "UTC", "draft", "app.synthetic"
    )


def rating(store: Store) -> Entry:
    span = (at(21), at(29))
    return store.record("sleep", {"quality": 4}, span, "part_of_day", "manual", "UTC")


def snapshot(store: Store, *ids: str) -> list[tuple[object, ...]]:
    found = [store.get(i) for i in ids]
    return [
        (e.payload, e.occurred_start, e.occurred_end, e.confirmed, e.retracted, e.source)
        for e in found
        if e is not None
    ]


def test_a_rating_names_one_sleep_and_nothing_is_copied(store: Store) -> None:
    session, rated = sleep(store, 22, 30, awakenings=1), rating(store)
    done = link_rating(store, rated.entry_id, 1, session.entry_id, 1)
    assert store.get(rated.entry_id).payload == {"quality": 4, "session": session.entry_id}
    assert store.get(session.entry_id) == session
    assert done.changes == (Change(rated.entry_id, 1, 2),)
    unlinked = unlink_rating(store, rated.entry_id, 2)
    assert unlinked.entries[0].payload == {"quality": 4}


def test_linking_a_draft_needs_his_confirmation_and_undoes_whole(store: Store) -> None:
    _, watch = draft(store, 22, 30)
    rated = rating(store)
    with pytest.raises(ConflictError):
        link_rating(store, rated.entry_id, 1, watch.entry_id, 1)
    before = snapshot(store, rated.entry_id, watch.entry_id)
    done = link_rating(store, rated.entry_id, 1, watch.entry_id, 1, confirm=True)
    assert store.get(watch.entry_id).confirmed
    undo(store, done.changes)
    assert snapshot(store, rated.entry_id, watch.entry_id) == before
    # The draft is the source's again, so a newer sync still reaches it.
    status, _ = draft(store, 22, 29.5, modified=32)
    assert status == "updated"


def test_a_stale_or_unfit_link_writes_nothing(store: Store) -> None:
    _, watch = draft(store, 22, 30)
    rated = rating(store)
    draft(store, 22, 29, modified=32)
    with pytest.raises(ConflictError):
        link_rating(store, rated.entry_id, 1, watch.entry_id, 1, confirm=True)
    session = sleep(store, 40, 41, quality=2)
    for wrong, version in ((session.entry_id, 1), (rated.entry_id, 2)):
        with pytest.raises(ConflictError):
            link_rating(store, wrong, version, session.entry_id, 1)
    with pytest.raises(ConflictError):  # a rating is not a session
        link_rating(store, rated.entry_id, 1, rated.entry_id, 1)
    with pytest.raises(NotFoundError):
        link_rating(store, "nope", 1, session.entry_id, 1)
    assert store.get(rated.entry_id).version == 1
    assert not store.get(watch.entry_id).confirmed


def test_a_link_failing_half_way_leaves_the_draft_unconfirmed(
    store: Store, monkeypatch: pytest.MonkeyPatch
) -> None:
    _, watch = draft(store, 22, 30)
    rated = rating(store)

    def broken(*_: object, **__: object) -> None:
        raise RuntimeError("disk")

    monkeypatch.setattr(store, "edit", broken)
    with pytest.raises(RuntimeError):
        link_rating(store, rated.entry_id, 1, watch.entry_id, 1, confirm=True)
    assert not store.get(watch.entry_id).confirmed


def test_only_a_rating_can_name_a_sleep(store: Store) -> None:
    session = sleep(store, 22, 30)
    with pytest.raises(PayloadError):
        sleep(store, 40, 41, session=session.entry_id)


def test_a_linked_rating_can_still_be_edited_after_the_sleep_is_removed(store: Store) -> None:
    session, rated = sleep(store, 22, 30), rating(store)
    link_rating(store, rated.entry_id, 1, session.entry_id, 1)
    store.retract(session.entry_id)
    payload = {"quality": 3, "session": session.entry_id}
    assert store.edit(rated.entry_id, {"payload": payload}).payload == payload


def test_split_shares_out_what_is_known_and_leaves_the_rest_unknown(store: Store) -> None:
    whole = sleep(
        store,
        22,
        30,
        quality=3,
        awakenings=2,
        wake_bouts=[bout(23, 23.5), bout(26, 26.5), bout(29, 29.25)],
    )
    done = split(store, whole.entry_id, 1, at(25.5), at(27))
    one, two = done.entries
    assert one.entry_id == whole.entry_id
    assert (one.occurred_start, one.occurred_end) == (START, at(25.5))
    assert one.payload == {"quality": 3, "wake_bouts": [bout(23, 23.5)]}
    assert (two.occurred_start, two.occurred_end) == (at(27), END)
    assert two.payload == {"split_from": whole.entry_id, "wake_bouts": [bout(29, 29.25)]}
    assert store.history(whole.entry_id)[0] == whole
    undo(store, done.changes)
    assert snapshot(store, whole.entry_id) == [(whole.payload, START, END, True, False, "manual")]
    assert store.get(two.entry_id).retracted


def test_split_keeps_an_explicit_zero_and_confirms_a_draft(store: Store) -> None:
    zero = sleep(store, 40, 44, awakenings=0)
    parts = split(store, zero.entry_id, 1, at(41), at(42)).entries
    assert [p.payload["awakenings"] for p in parts] == [0, 0]
    _, watch = draft(store, 22, 30)
    one, _ = split(store, watch.entry_id, 1, at(25), at(26)).entries
    assert one.confirmed and one.source == "draft" and one.external_ref == "hc:sleep:1"
    # The watch sends the night again: neither part changes and none comes back.
    status, _ = draft(store, 22, 30.5, modified=33)
    assert status == "unchanged"


@pytest.mark.parametrize(
    ("first_end", "second_start"), [(25, 25), (26, 25), (22, 25), (25, 30), (21, 25)]
)
def test_split_edges_lie_inside_in_order(store: Store, first_end: float, second_start: float):
    whole = sleep(store, 22, 30)
    with pytest.raises(PayloadError):
        split(store, whole.entry_id, 1, at(first_end), at(second_start))
    assert store.get(whole.entry_id) == whole


def test_split_refuses_to_trim_a_wake_time(store: Store) -> None:
    whole = sleep(store, 22, 30, wake_bouts=[bout(24.5, 25.5)])
    with pytest.raises(PayloadError) as err:
        split(store, whole.entry_id, 1, at(25), at(26))
    assert err.value.field == "wake_bouts"
    assert store.get(whole.entry_id) == whole


def test_join_makes_the_time_between_awake_and_undoes_whole(store: Store) -> None:
    _, first = draft(store, 22, 25)
    second = sleep(store, 26, 30, awakenings=1)
    rated = rating(store)
    link_rating(store, rated.entry_id, 1, second.entry_id, 1)
    ids = (first.entry_id, second.entry_id, rated.entry_id)
    before = snapshot(store, *ids)
    # The order he picks them in doesn't matter.
    done = join(store, second.entry_id, 1, first.entry_id, 1, awake_between=True)
    one = store.get(first.entry_id)
    assert (one.occurred_start, one.occurred_end, one.confirmed) == (START, END, True)
    assert one.payload == {"wake_bouts": [bout(25, 26)], "awakenings": 2}
    gone = store.get(second.entry_id)
    assert gone.retracted and gone.payload["joined_into"] == first.entry_id
    assert store.get(rated.entry_id).payload["session"] == first.entry_id
    precise = [e for e in store.current("sleep") if e.precision == "exact"]
    assert [e.entry_id for e in precise] == [first.entry_id]
    undo(store, done.changes)
    assert snapshot(store, *ids) == before


def test_an_unknown_gap_an_overlap_and_two_ratings_are_refused(store: Store) -> None:
    a, b = sleep(store, 22, 25), sleep(store, 26, 30)
    with pytest.raises(PayloadError) as err:
        join(store, a.entry_id, 1, b.entry_id, 1)
    assert err.value.field == "awake_between"
    c = sleep(store, 24, 27)
    with pytest.raises(PayloadError):
        join(store, a.entry_id, 1, c.entry_id, 1, awake_between=True)
    d, e = sleep(store, 40, 41, quality=1), sleep(store, 42, 43, quality=5)
    with pytest.raises(PayloadError):
        join(store, d.entry_id, 1, e.entry_id, 1, awake_between=True)
    with pytest.raises(ConflictError):
        join(store, a.entry_id, 1, a.entry_id, 1)
    assert all(store.get(x.entry_id).version == 1 for x in (a, b, c, d, e))


def test_joining_does_not_claim_what_one_sleep_never_said(store: Store) -> None:
    a, b = sleep(store, 22, 25, awakenings=0, wake_bouts=[]), sleep(store, 25, 30)
    one = join(store, a.entry_id, 1, b.entry_id, 1).entries[0]
    assert one.payload == {}


def test_a_dismissed_watch_sleep_stays_gone_after_joining(store: Store) -> None:
    a = sleep(store, 22, 25)
    _, watch = draft(store, 26, 30)
    join(store, a.entry_id, 1, watch.entry_id, 1, awake_between=True)
    status, _ = draft(store, 26, 30.5, modified=40)
    assert status == "unchanged"
    assert store.get(watch.entry_id).retracted


def test_undo_refuses_when_anything_changed_since(store: Store) -> None:
    whole = sleep(store, 22, 30)
    done = split(store, whole.entry_id, 1, at(25), at(26))
    store.edit(whole.entry_id, {"payload": {"quality": 2}})
    with pytest.raises(ConflictError):
        undo(store, done.changes)
    assert not store.get(done.entries[1].entry_id).retracted
    with pytest.raises(ValueError, match="empty"):
        undo(store, ())


def call(op: str, args: dict[str, object]) -> dict[str, object]:
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": "1", "op": op, "args": args})))


@pytest.fixture
def opened(tmp_path: Path) -> Iterator[None]:
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    assert call("engine.open", {"path": str(tmp_path / "s.db")})["ok"]
    yield
    bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None


def test_the_bridge_checks_the_database_and_round_trips_undo(opened: None) -> None:
    info = call("engine.info", {})["result"]["db_id"]
    saved = call(
        "store.record",
        {
            "kind": "sleep",
            "payload": {},
            "occurred": {"start": z(22), "end": z(30), "precision": "exact", "tz": "UTC"},
            "source": "manual",
        },
    )["result"]
    args = {"entry_id": saved["entry_id"], "version": 1, "first_end": z(25), "second_start": z(26)}
    stale = call("sleep.split", {**args, "instance": "other"})
    assert stale["error"]["detail"] == {"reason": "stale_instance"}
    done = call("sleep.split", {**args, "instance": info})
    assert done["ok"], done
    back = call("sleep.undo", {"instance": info, "changes": done["result"]["changes"]})
    assert back["ok"], back
    first, second = done["result"]["entries"]
    both = {
        "instance": info,
        "first_id": first["entry_id"],
        "first_version": 3,
        "second_id": second["entry_id"],
        "second_version": 2,
    }
    assert call("sleep.join", both)["error"]["code"] == "not_found"


def test_undoing_a_split_moves_a_rating_back_to_the_original(store: Store) -> None:
    whole = sleep(store, 22, 30, awakenings=0)
    done = split(store, whole.entry_id, 1, at(25), at(26))
    second = done.entries[1]
    rated = rating(store)
    link_rating(store, rated.entry_id, 1, second.entry_id, second.version)
    undo(store, done.changes)
    assert store.get(second.entry_id).retracted
    moved = store.get(rated.entry_id)
    assert moved.payload == {"quality": 4, "session": whole.entry_id}
    assert moved.version == 3
    assert store.get(whole.entry_id).retracted is False


def test_joining_keeps_sleep_aid_unknown_unless_both_said_no(store: Store) -> None:
    a, b = sleep(store, 22, 25, sleep_aid=False), sleep(store, 25, 30)
    assert "sleep_aid" not in join(store, a.entry_id, 1, b.entry_id, 1).entries[0].payload
    c, d = sleep(store, 40, 42, sleep_aid=False), sleep(store, 42, 45, sleep_aid=False)
    assert join(store, c.entry_id, 1, d.entry_id, 1).entries[0].payload["sleep_aid"] is False
    e, f = sleep(store, 50, 52, sleep_aid=True), sleep(store, 52, 55, sleep_aid=False)
    assert join(store, e.entry_id, 1, f.entry_id, 1).entries[0].payload["sleep_aid"] is True


def test_joining_refuses_two_ratings_when_one_is_linked(store: Store) -> None:
    a, b = sleep(store, 22, 25, quality=3), sleep(store, 25, 30)
    rated = rating(store)
    link_rating(store, rated.entry_id, 1, b.entry_id, 1)
    with pytest.raises(PayloadError) as err:
        join(store, a.entry_id, 1, b.entry_id, 1)
    assert err.value.field == "quality"
    assert store.get(a.entry_id).version == 1 and store.get(b.entry_id).version == 1


def test_joining_refuses_two_separately_linked_ratings(store: Store) -> None:
    a, b = sleep(store, 22, 25), sleep(store, 25, 30)
    link_rating(store, rating(store).entry_id, 1, a.entry_id, 1)
    link_rating(store, rating(store).entry_id, 1, b.entry_id, 1)
    with pytest.raises(PayloadError) as err:
        join(store, a.entry_id, 1, b.entry_id, 1)
    assert err.value.field == "quality"
    assert not store.get(b.entry_id).retracted
