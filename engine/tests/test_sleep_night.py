"""sleep.night: his entry, the phone and Health Connect side by side (ADR-009 §4). Synthetic."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.sleep_bouts import sleep_night
from guna_engine.store import NotFoundError, Store

NOW = datetime(2026, 3, 10, 12, 0, tzinfo=UTC)
START = datetime(2026, 3, 1, 23, 0, tzinfo=UTC)
END = datetime(2026, 3, 2, 7, 0, tzinfo=UTC)


def at(h: int, m: int = 0, day: int = 2) -> datetime:
    return datetime(2026, 3, day, h, m, tzinfo=UTC)


def z(t: datetime) -> str:
    return t.strftime("%Y-%m-%dT%H:%M:%SZ")


def bout(a: datetime, b: datetime, src: str) -> dict:
    return {"start": z(a), "end": z(b), "from": src}


@pytest.fixture
def store():
    s = Store(":memory:", clock=lambda: NOW)
    yield s
    s.close()


def beats(store):
    t = START - timedelta(minutes=10)
    while t < END:
        store.heartbeat("collector", t, {"screen_session": "ok"})
        t += timedelta(minutes=15)


def entry(store, bouts=None, awakenings=None):
    payload: dict = {}
    if bouts is not None:
        payload["wake_bouts"] = bouts
    if awakenings is not None:
        payload["awakenings"] = awakenings
    return store.record("sleep", payload, (START, END), "exact", "manual", "Etc/UTC")


def hc(store, bouts, ref="hc:sleep:1", source="draft"):
    return store.record_passive(
        "sleep", {"wake_bouts": bouts}, (START, END), ref, NOW, "Etc/UTC", source=source
    )[1]


def screen(store, a, b):
    store.record_passive("screen_session", {"seconds": 1}, (a, b), "s" + z(a), b, "Etc/UTC")


def night(store, e, **kw):
    return sleep_night(store, e.entry_id, store.heartbeats(START - timedelta(hours=1), END), **kw)


def test_three_sources_side_by_side(store):
    beats(store)
    e = entry(store, [bout(at(3), at(3, 10), "manual")])
    screen(store, at(3, 2), at(3, 10))
    h = hc(
        store,
        [bout(at(3), at(3, 8), "health_connect"), bout(at(5), at(5, 5), "health_connect")],
    )
    r = night(store, e)
    assert r["interval_available"] is True
    assert r["entry"] == {
        "entry_id": e.entry_id,
        "version": e.version,
        "start": z(START),
        "end": z(END),
        "awakenings": 1,
        "wake_bouts": [bout(at(3), at(3, 10), "manual")],
        "confirmed": True,
        "source": "manual",
    }
    assert r["phone"]["bouts"] == [bout(at(3, 2), at(3, 12), "phone")]
    assert "input_report" not in r["phone"]
    assert r["health_connect"]["entry_id"] == h.entry_id
    assert r["health_connect"]["awakenings"] == 2 and r["health_connect"]["confirmed"] is False
    pairs = {tuple(a["pair"]): a for a in r["agreement"]}
    assert list(pairs) == [
        ("entry", "phone"),
        ("entry", "health_connect"),
        ("phone", "health_connect"),
    ]
    ep = pairs[("entry", "phone")]
    assert ep["counts"] == [1, 1] and ep["wake_minutes"] == [10.0, 10.0]
    assert ep["overlap_share"] == 0.67 and ep["disagree"] is False
    eh = pairs[("entry", "health_connect")]
    assert eh["counts"] == [1, 2] and eh["wake_minutes"] == [10.0, 13.0]
    assert eh["overlap_share"] == round(8 / 15, 2) and eh["disagree"] is False
    assert "health_connect_sleep" in [u["signal"] for u in r["input_report"]["used"]]
    json.dumps(r)


def test_disagree_on_count_or_low_overlap(store):
    e = entry(store, [bout(at(1), at(1, 10), "manual")])
    hc(store, [bout(at(2), at(2, 10), "health_connect")])
    r = night(store, e)
    pair = r["agreement"][0]
    assert pair["pair"] == ["entry", "health_connect"]
    assert pair["overlap_share"] == 0.0 and pair["disagree"] is True


def test_zero_length_bouts_give_an_unknown_share():
    # Stored bouts always have length; only a defensive guard, checked directly.
    from guna_engine.sleep_bouts import _agreement

    [item] = _agreement({"entry": [(at(3), at(3))], "phone": [(at(3), at(3))]})
    assert item["overlap_share"] is None
    assert item["disagree"] is False


def test_merge_and_margin_reach_the_phone_bouts(store):
    beats(store)
    e = entry(store)
    for t in (at(2), at(2, 20)):
        store.record_passive("unlock", {}, t, "u" + z(t), t, "Etc/UTC")
    assert len(night(store, e)["phone"]["bouts"]) == 2
    assert len(night(store, e, merge_minutes=30)["phone"]["bouts"]) == 1
    assert night(store, e, margin_minutes=0)["phone"]["bouts"][0]["end"] == z(at(2))


def test_unreadable_bouts_are_dropped_in_step(store):
    e = store.record(
        "sleep",
        {"wake_bouts": [bout(at(3), at(3, 10), "manual")]},
        (START, END),
        "exact",
        "manual",
        "Etc/UTC",
    )
    good = e.payload["wake_bouts"]
    e.payload["wake_bouts"] = [{"start": "bad", "end": "bad", "from": "x"}, *good]
    from guna_engine.sleep_bouts import _bouts_json

    assert _bouts_json(e) == [bout(at(3), at(3, 10), "manual")]


def test_disagree_when_counts_differ_by_more_than_one(store):
    three = [bout(at(h), at(h, 5), "manual") for h in (1, 2, 3)]
    e = entry(store, three)
    hc(store, [bout(at(1), at(1, 5), "health_connect")])
    pair = night(store, e)["agreement"][0]
    assert pair["counts"] == [3, 1] and pair["overlap_share"] == 0.33 and pair["disagree"] is True
    e2 = entry(store, three[:2])
    assert night(store, e2)["agreement"][0]["disagree"] is False  # [2, 1], share 0.5


def test_no_health_connect_is_null_and_missing(store):
    e = entry(store, [bout(at(3), at(3, 10), "manual")])
    r = night(store, e)
    assert r["health_connect"] is None
    assert [m["signal"] for m in r["input_report"]["missing"]].count("health_connect_sleep") == 1
    assert r["phone"]["status"] == "no_phone_data" and r["phone"]["awakenings"] is None
    assert r["phone"]["bouts"] == []
    assert r["agreement"] == []


def test_unknown_awakenings_is_null_and_bouts_empty(store):
    e = entry(store)
    r = night(store, e)
    assert r["entry"]["awakenings"] is None and r["entry"]["wake_bouts"] == []


def test_retracted_hc_and_self_are_ignored(store):
    e = entry(store)
    h = hc(store, [])
    store.retract(h.entry_id)
    assert night(store, e)["health_connect"] is None


def test_not_found(store):
    with pytest.raises(NotFoundError):
        sleep_night(store, "nope", [])
    gone = entry(store)
    store.retract(gone.entry_id)
    with pytest.raises(NotFoundError):
        sleep_night(store, gone.entry_id, [])


# -- bridge ------------------------------------------------------------------------------


def call(op, args):
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))


@pytest.fixture
def opened(tmp_path):
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    assert call("engine.open", {"path": str(tmp_path / "g.db")})["ok"]
    yield bridge._engine.store
    bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None


def test_bridge_op(opened):
    e = opened.record(
        "sleep",
        {"wake_bouts": [bout(at(3), at(3, 10), "manual")]},
        (START, END),
        "exact",
        "manual",
        "Etc/UTC",
    )
    resp = call("sleep.night", {"entry_id": e.entry_id, "merge_minutes": 10})
    assert resp["ok"], resp
    result = resp["result"]
    assert set(result) == {
        "entry",
        "interval_available",
        "phone",
        "health_connect",
        "agreement",
        "input_report",
    }
    assert result["interval_available"] is True
    assert result["entry"]["version"] == e.version
    assert result["health_connect"] is None and result["phone"]["status"] == "no_phone_data"


@pytest.mark.parametrize(
    ("args", "field"),
    [
        ({"merge_minutes": 0}, "merge_minutes"),
        ({"margin_minutes": 11}, "margin_minutes"),
        ({"margin_minutes": "x"}, "margin_minutes"),
        ({}, "entry_id"),
    ],
)
def test_bridge_bad_args(opened, args, field):
    e = opened.record("sleep", {}, (START, END), "exact", "manual", "Etc/UTC")
    base = {"entry_id": e.entry_id} if field != "entry_id" else {}
    resp = call("sleep.night", {**base, **args})
    assert not resp["ok"] and resp["error"]["code"] == "invalid_args"
    assert resp["error"]["detail"]["field"] == field


def test_bridge_not_found(opened):
    assert call("sleep.night", {"entry_id": "nope"})["error"]["code"] == "not_found"
    m = opened.record("steps", {"count": 3}, at(8), "exact", "manual", "Etc/UTC")
    assert call("sleep.night", {"entry_id": m.entry_id})["error"]["code"] == "not_found"


# -- H04a: missing-interval short-circuit and displayed version --------------------------

DAY = datetime(2026, 3, 8, tzinfo=UTC)


def _day_at(hours: float) -> datetime:
    return DAY + timedelta(hours=hours)


def _sleep_case(store: Store, case_id: str):
    specs = {
        "S1": ({"quality": 1}, _day_at(13), "within_30min"),
        "S2": ({"quality": 3}, (_day_at(13), _day_at(13.5)), "exact"),
        "S3": ({"quality": 4}, (_day_at(-1), _day_at(7)), "within_30min"),
        "S4": ({"quality": 2}, (_day_at(-3), _day_at(5)), "part_of_day"),
        "S8": ({"quality": 5}, _day_at(13), "exact"),
        "S9": ({"quality": 4}, (_day_at(-1), _day_at(7)), "exact"),
    }
    payload, occurred, precision = specs[case_id]
    return store.record("sleep", payload, occurred, precision, "manual", "UTC")


class _FailQueryView:
    """View double that only allows ``history`` and fails on any signal or HC query."""

    def __init__(self, store: Store) -> None:
        self._store = store

    def history(self, entry_id: str):
        return self._store.history(entry_id)

    def current(self, kind: str, start=None, end=None, **kw):
        raise AssertionError(f"unexpected current({kind!r}, ...) query")

    def drafts(self):
        raise AssertionError("unexpected drafts() query")


def _assert_unavailable(result: dict, e) -> None:
    assert result["interval_available"] is False
    assert result["entry"] == {
        "entry_id": e.entry_id,
        "version": e.version,
        "start": z(e.occurred_start),
        "end": z(e.occurred_end),
        "awakenings": None,
        "wake_bouts": [],
        "confirmed": e.confirmed,
        "source": e.source,
    }
    assert result["phone"] == {
        "status": "no_phone_data",
        "reason": "interval_unknown",
        "bouts": [],
        "awakenings": None,
        "unknown_minutes": None,
    }
    assert result["health_connect"] is None
    assert result["agreement"] == []
    assert result["input_report"] == {
        "used": [{"signal": "sleep", "sources": [e.source], "coverage": 0.0}],
        "missing": [
            {"signal": "sleep_interval", "reason": "interval_unknown", "unknown_hours": 0.0}
        ],
        "confidence": 0.0,
        "basis": "data",
    }


@pytest.mark.parametrize("case_id", ["S1", "S3", "S4", "S8"])
def test_ineligible_sleep_short_circuits_directly(store, case_id):
    e = _sleep_case(store, case_id)
    guard = _FailQueryView(store)
    r = sleep_night(guard, e.entry_id, [])
    _assert_unavailable(r, e)
    with pytest.raises(ValueError, match="merge_minutes"):
        sleep_night(guard, e.entry_id, [], merge_minutes=0)
    with pytest.raises(ValueError, match="margin_minutes"):
        sleep_night(guard, e.entry_id, [], margin_minutes=11)
    json.dumps(r)


@pytest.mark.parametrize("case_id", ["S1", "S3", "S4", "S8"])
def test_ineligible_sleep_short_circuits_bridge(opened, monkeypatch, case_id):
    e = _sleep_case(opened, case_id)

    def _fail_heartbeats(start, end):
        raise AssertionError("unexpected heartbeats() query")

    def _fail_current(kind, start=None, end=None, **kw):
        raise AssertionError(f"unexpected current({kind!r}, ...) query")

    def _fail_drafts():
        raise AssertionError("unexpected drafts() query")

    monkeypatch.setattr(opened, "heartbeats", _fail_heartbeats)
    monkeypatch.setattr(opened, "current", _fail_current)
    monkeypatch.setattr(opened, "drafts", _fail_drafts)

    resp = call("sleep.night", {"entry_id": e.entry_id})
    assert resp["ok"], resp
    _assert_unavailable(resp["result"], e)


def test_ineligible_sleep_reports_latest_displayed_version(store):
    e = _sleep_case(store, "S4")
    edited = store.edit(e.entry_id, {"payload": {"quality": 3}}, expected_version=e.version)
    assert edited.version == 2
    r = sleep_night(_FailQueryView(store), e.entry_id, [])
    _assert_unavailable(r, edited)


def test_s4_with_hc_draft_and_unlock_yields_no_comparison(opened, monkeypatch):
    s4 = _sleep_case(opened, "S4")
    opened.record_passive(
        "sleep",
        {"wake_bouts": [bout(_day_at(0), _day_at(0.25), "health_connect")]},
        (_day_at(-2), _day_at(4)),
        "hc:sleep:s4",
        NOW,
        "UTC",
        source="draft",
    )
    opened.record_passive("unlock", {}, _day_at(1), "u-s4", _day_at(1), "UTC")
    opened.heartbeat("collector", _day_at(0), {"screen_session": "ok"})

    direct = sleep_night(_FailQueryView(opened), s4.entry_id, [])
    _assert_unavailable(direct, s4)

    def _fail_heartbeats(start, end):
        raise AssertionError("unexpected heartbeats() query")

    def _fail_current(kind, start=None, end=None, **kw):
        raise AssertionError(f"unexpected current({kind!r}, ...) query")

    def _fail_drafts():
        raise AssertionError("unexpected drafts() query")

    monkeypatch.setattr(opened, "heartbeats", _fail_heartbeats)
    monkeypatch.setattr(opened, "current", _fail_current)
    monkeypatch.setattr(opened, "drafts", _fail_drafts)

    resp = call("sleep.night", {"entry_id": s4.entry_id})
    assert resp["ok"], resp
    _assert_unavailable(resp["result"], s4)


def test_eligible_s2_and_s9_preserve_interval_available_and_version(store):
    s2 = _sleep_case(store, "S2")
    s2_zero = store.edit(
        s2.entry_id, {"payload": {"quality": 3, "awakenings": 0}}, expected_version=s2.version
    )
    r2 = sleep_night(store, s2.entry_id, [])
    assert r2["interval_available"] is True
    assert r2["entry"]["version"] == s2_zero.version
    assert r2["entry"]["awakenings"] == 0

    s9 = _sleep_case(store, "S9")
    s9_empty = store.edit(
        s9.entry_id, {"payload": {"quality": 4, "wake_bouts": []}}, expected_version=s9.version
    )
    r9 = sleep_night(store, s9.entry_id, [])
    assert r9["interval_available"] is True
    assert r9["entry"]["version"] == s9_empty.version
    assert r9["entry"]["awakenings"] == 0
    assert r9["entry"]["wake_bouts"] == []


def test_eligible_sleep_ignores_imprecise_other_hc_record(store):
    exact_night = _sleep_case(store, "S9")
    store.record(
        "sleep",
        {"wake_bouts": [bout(_day_at(1), _day_at(1.25), "health_connect")]},
        (_day_at(-1), _day_at(7)),
        "within_30min",
        "draft",
        "UTC",
        external_ref="hc:sleep:approx-draft",
    )
    store.record(
        "sleep",
        {"quality": 3},
        (_day_at(-1), _day_at(7)),
        "within_30min",
        "import",
        "UTC",
        external_ref="hc:sleep:approx-confirmed",
    )

    r_none = sleep_night(store, exact_night.entry_id, [])
    assert r_none["interval_available"] is True
    assert r_none["health_connect"] is None
    assert [m["signal"] for m in r_none["input_report"]["missing"]].count(
        "health_connect_sleep"
    ) == 1

    exact_hc = store.record_passive(
        "sleep",
        {"wake_bouts": [bout(_day_at(1), _day_at(1.25), "health_connect")]},
        (_day_at(0), _day_at(2)),
        "hc:sleep:exact-short",
        NOW,
        "UTC",
        source="draft",
    )[1]
    r_exact = sleep_night(store, exact_night.entry_id, [])
    assert r_exact["health_connect"]["entry_id"] == exact_hc.entry_id


def test_bridge_retracted_sleep_skips_heartbeats_and_returns_not_found(opened, monkeypatch):
    e = _sleep_case(opened, "S9")
    opened.retract(e.entry_id, expected_version=e.version)

    def _fail_heartbeats(start, end):
        raise AssertionError("unexpected heartbeats() query")

    monkeypatch.setattr(opened, "heartbeats", _fail_heartbeats)
    resp = call("sleep.night", {"entry_id": e.entry_id})
    assert not resp["ok"] and resp["error"]["code"] == "not_found"
