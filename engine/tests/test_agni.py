"""agni_estimate: the four states from logged signs. Synthetic data only."""

import json
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest

from guna_engine import bridge
from guna_engine.agni import SIGN_SOURCE, agni_data, agni_estimate
from guna_engine.bridge import handle
from guna_engine.pack import import_pack
from guna_engine.store import Store

NOW = datetime(2020, 3, 10, 18, 0, tzinfo=UTC)
PACK = {"pack_version": 1, "created": "2020-02-01"}
PACK_MANDA = {**PACK, "baseline": {"agni": {"state": "manda"}}}


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:", clock=lambda: NOW + timedelta(days=1))) as s:
        yield s


def put(store: Store, kind: str, payload: dict[str, Any], days_ago: float = 1, **extra: Any):
    at = NOW - timedelta(days=days_ago)
    return store.record(kind, payload, (at, at), "exact", "manual", "UTC", **extra)


def meals(store: Store, hungers, **fields: Any) -> None:
    for number, hunger in enumerate(hungers):
        extra = {k: (v[number] if isinstance(v, list) else v) for k, v in fields.items()}
        put(
            store,
            "food",
            {"items": ["rice"], "portion": "usual", "hunger_before": hunger, **extra},
            days_ago=1 + number * 0.1,
        )


def after(store: Store, effects: list[str], count: int = 3) -> None:
    meal = put(store, "food", {"items": ["rice"], "portion": "usual"}, days_ago=3).entry_id
    for number in range(count):
        put(store, "food_after", {"meal": meal, "effects": effects}, days_ago=0.5 + number * 0.1)


def bowels(store: Store, count: int = 3, **payload: Any) -> None:
    for number in range(count):
        put(store, "bowel", dict(payload), days_ago=0.5 + number * 0.1)


def test_slow(store):
    meals(store, [0, 1, 0, 1, 0], previous_digested=["not_yet"] * 3 + ["yes"] * 2)
    after(store, ["heavy"])
    reading = agni_estimate(store, NOW)
    assert (reading.label, reading.strong) == ("manda", False)
    assert reading.scores["manda"] == pytest.approx((0.6 + 0.6 + 1.0) / 3)


def test_sharp(store):
    meals(store, [3, 3, 2, 3, 3], since_last_meal="1h_to_3h")
    bowels(store, bristol=6)
    reading = agni_estimate(store, NOW)
    assert (reading.label, reading.strong) == ("tikshna", True)


def test_irregular(store):
    meals(store, [0, 3, 0, 3])
    bowels(store, bristol=1, gas=True)
    assert agni_estimate(store, NOW).label == "vishama"


def test_balanced(store):
    meals(store, [2] * 5, previous_digested="yes")
    after(store, ["fine"])
    bowels(store, bristol=4)
    reading = agni_estimate(store, NOW)
    assert (reading.label, reading.strong) == ("sama", True)
    assert reading.input_report.basis == "data"
    assert {u.signal for u in reading.input_report.used} == {"food", "food_after", "bowel"}


def test_too_few_signs_is_unknown(store):
    meals(store, [1, 1])
    reading = agni_estimate(store, NOW)
    assert reading.label == "unknown" and reading.strong is None
    assert reading.input_report.basis == "prior"
    assert not any(s["known"] for s in reading.signs)
    assert all(s["evidence"] == {} and s["value"] is None for s in reading.signs)
    signals = {m.signal for m in reading.input_report.missing}
    assert {"food.hunger_before", "food_after.effects", "bowel.bristol"} <= signals
    assert {"body_signs.appetite", "body_signs.bloating"} <= signals
    assert reading.input_report.confidence == 0.0


def test_empty_store_is_unknown_and_all_kinds_missing(store):
    reading = agni_estimate(store, NOW)
    assert reading.label == "unknown"
    assert {m.signal for m in reading.input_report.missing} == {
        f"{kind}.{field}" for kind, field in SIGN_SOURCE.values()
    }
    assert all(m.reason == "not_logged" for m in reading.input_report.missing)


def test_known_signs_below_the_minimum_keep_basis_prior(store):
    for number in range(3):
        put(store, "body_signs", {"appetite": 0, "bloating": 2}, days_ago=0.5 + number * 0.1)
    reading = agni_estimate(store, NOW)
    assert reading.label == "unknown"
    assert any(s["known"] for s in reading.signs)
    assert reading.input_report.basis == "prior"
    assert [u.signal for u in reading.input_report.used] == ["body_signs"]


def test_agni_data_is_the_shipped_file():
    data = agni_data()
    assert {s["id"] for s in data["signs"]} == set(SIGN_SOURCE)
    assert data["thresholds"]["mapping"] == "ours"


def test_min_entries_is_respected(store):
    meals(store, [0, 3, 0])
    swings = next(s for s in agni_estimate(store, NOW).signs if s["id"] == "hunger_swings")
    assert swings["known"] is False and swings["entries"] == 3


def test_baseline_adds_half_weight_evidence_but_label_stays_sama(store):
    import_pack(store, PACK_MANDA)
    meals(store, [2] * 5, previous_digested="yes")
    after(store, ["fine"])
    reading = agni_estimate(store, NOW)
    assert reading.label == "sama"
    assert reading.baseline == "manda"
    # manda signs known: hunger_low, not_digested, heavy_after -> 0.5 / 3.5
    assert reading.scores["manda"] == pytest.approx(0.5 / 3.5)


def test_baseline_never_makes_signs_known_or_scores_an_unread_state(store):
    import_pack(store, PACK_MANDA)
    meals(store, [2, 2])
    reading = agni_estimate(store, NOW)
    assert reading.label == "unknown"
    assert reading.baseline == "manda"
    assert reading.scores == {"tikshna": None, "manda": None, "vishama": None}


def test_baseline_sama_adds_nothing(store):
    import_pack(store, {**PACK, "baseline": {"agni": {"state": "sama"}}})
    meals(store, [0, 1, 0, 1, 0])
    assert agni_estimate(store, NOW).scores["manda"] == pytest.approx(0.6)


def test_window_excludes_old_future_backfilled_and_drafts(store):
    put(store, "food", {"items": ["rice"], "portion": "usual", "hunger_before": 0}, days_ago=8)
    put(store, "food", {"items": ["rice"], "portion": "usual", "hunger_before": 0}, days_ago=-1)
    put(store, "food", {"items": ["rice"], "portion": "usual", "hunger_before": 0}, backfilled=True)
    meals(store, [0, 0])
    hunger = next(s for s in agni_estimate(store, NOW).signs if s["id"] == "hunger_low")
    assert hunger["entries"] == 2 and not hunger["known"]


def test_mixed_when_two_states_are_close(store):
    meals(store, [0, 1, 0, 1, 0], previous_digested="not_yet")
    bowels(store, bristol=1, gas=True)
    reading = agni_estimate(store, NOW)
    assert reading.label == "mixed" and reading.strong is None


def test_appetite_and_bloating_signs(store):
    for number in range(3):
        put(store, "body_signs", {"appetite": 3, "bloating": 0}, days_ago=1 + number * 0.1)
    reading = agni_estimate(store, NOW)
    by_id = {s["id"]: s for s in reading.signs}
    assert by_id["appetite"]["evidence"] == {"tikshna": 1.0, "manda": 0.0}
    assert by_id["bloating"]["evidence"] == {"vishama": 0.0}
    assert reading.label == "unknown"


def test_naive_at_is_refused(store):
    with pytest.raises(ValueError):
        agni_estimate(store, datetime(2020, 3, 10))


def test_to_json_shape(store):
    meals(store, [2] * 5)
    data = agni_estimate(store, NOW).to_json()
    assert set(data) == {
        "at",
        "label",
        "strong",
        "scores",
        "signs",
        "baseline",
        "thresholds_mapping",
        "input_report",
    }
    assert data["thresholds_mapping"] == "ours"
    assert set(data["signs"][0]) == {"id", "value", "evidence", "entries", "known"}
    assert data["input_report"]["basis"] == "data"


def test_bridge_op(tmp_path):
    def call(op, args):
        return json.loads(handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))

    previous = bridge._engine.store, bridge._engine.path
    bridge._engine.store, bridge._engine.path = None, None
    try:
        assert call("engine.open", {"path": str(tmp_path / "s.db")})["ok"]
        response = call("state.agni", {"at": "2020-03-10T18:00:00Z"})
        assert response["ok"], response
        assert response["result"]["label"] == "unknown"
        assert response["result"]["strong"] is None
        assert response["result"]["input_report"]["basis"] == "prior"
        assert call("state.agni", {})["ok"]
        bad = call("state.agni", {"at": "yesterday"})
        assert bad["error"]["code"] == "invalid_args"
        assert bad["error"]["detail"]["field"] == "at"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous
