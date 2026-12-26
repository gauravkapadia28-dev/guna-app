"""The guṇa reading (ADR-012 §3-4) from synthetic entries."""

from __future__ import annotations

import json
from collections.abc import Iterator
from contextlib import closing
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

import pytest

from guna_engine import bridge
from guna_engine.gunas import GunaReading, guna_reading, thresholds
from guna_engine.store import Entry, Store

AT = datetime(2026, 3, 1, 12, tzinfo=UTC)
NOW = datetime(2026, 4, 1, tzinfo=UTC)


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:", clock=lambda: NOW)) as s:
        yield s


def log(store: Store, kind: str, hours_ago: float = 1, **payload: Any) -> str:
    at = AT - timedelta(hours=hours_ago)
    return store.record(kind, payload, at, "exact", "manual", "UTC").entry_id


def piece(reading: GunaReading, piece_id: str) -> dict[str, Any]:
    return next(p for p in reading.pieces if p["id"] == piece_id)


def test_racing_with_an_object_is_rajas(store: Store) -> None:
    log(store, "mind", racing=3, racing_object="about_something", wanting=2)
    reading = guna_reading(store, AT)
    assert reading.label == "rajas"
    assert reading.mind["rajas"] == pytest.approx((1 + 2 / 3) / 2)
    assert reading.mind["tamas"] is None
    assert reading.input_report.basis == "data"
    assert reading.thresholds_mapping == "ours"


def test_racing_about_nothing_with_vata_body_signs_is_vata(store: Store) -> None:
    log(store, "mind", racing=3, racing_object="about_nothing")
    log(store, "body_signs", dryness=3)
    log(store, "bowel", bristol=1)
    reading = guna_reading(store, AT)
    assert reading.label == "vata"
    assert reading.candidates[0] == "vata"


def test_racing_about_nothing_without_body_signs_is_mixed(store: Store) -> None:
    log(store, "mind", racing=3, racing_object="about_nothing")
    reading = guna_reading(store, AT)
    assert reading.label == "mixed"
    assert reading.channels["vata"] == 1.0  # racing still counts toward the channel score


def test_inertia_with_heaviness_is_kapha_without_is_tamas(store: Store) -> None:
    log(store, "mind", inertia=3)
    log(store, "low_signs", fog=2)
    log(store, "body_signs", heaviness=3)
    assert guna_reading(store, AT).label == "kapha"
    log(store, "body_signs", 0.5, heaviness=0)  # later entry is the latest value
    reading = guna_reading(store, AT)
    assert reading.label == "tamas"
    assert reading.channels["kapha"] == 0.0


def test_zeros_are_sattva(store: Store) -> None:
    log(store, "mind", wanting=0, irritation=0, inertia=0)
    reading = guna_reading(store, AT)
    assert reading.label == "sattva"
    assert reading.mind["sattva_balanced"] is True


def test_one_logged_field_is_unknown_with_prior_basis(store: Store) -> None:
    log(store, "mind", wanting=3)
    reading = guna_reading(store, AT)
    assert reading.label == "unknown"
    assert reading.input_report.basis == "prior"
    assert reading.mind["sattva_balanced"] is False


def test_empty_store_is_unknown_with_null_scores(store: Store) -> None:
    reading = guna_reading(store, AT)
    assert reading.label == "unknown"
    assert reading.mind["rajas"] is None
    assert reading.channels == {"vata": None, "pitta": None, "kapha": None}
    assert reading.candidates == []
    assert reading.input_report.used == []
    assert len(reading.input_report.missing) > 0


def test_shared_slow_start_counts_once_toward_the_minimum(store: Store) -> None:
    log(store, "low_signs", slow_start=3)
    reading = guna_reading(store, AT)
    assert reading.label == "unknown"
    assert piece(reading, "tamas.slow_start")["known"]
    assert piece(reading, "kapha.slow_start")["known"]


def test_pitta_label_and_thermal_pieces(store: Store) -> None:
    log(store, "body_signs", thermal=3, thirst=2)
    reading = guna_reading(store, AT)
    assert reading.label == "pitta"
    assert piece(reading, "vata.cold")["value"] == 0.0
    assert piece(reading, "pitta.heat")["value"] == 1.0
    assert reading.candidates == ["pitta"]


def test_cold_counts_toward_vata_not_pitta(store: Store) -> None:
    log(store, "body_signs", thermal=-2)
    reading = guna_reading(store, AT)
    assert piece(reading, "vata.cold")["value"] == pytest.approx(2 / 3)
    assert piece(reading, "pitta.heat")["value"] == 0.0


@pytest.mark.parametrize(
    ("payload", "missing"),
    [
        ({"gas": True}, "bowel.bristol"),
        ({"gas": False}, "bowel.bristol"),
        ({"bristol": 6}, "bowel.gas"),
    ],
)
def test_one_bowel_field_counts_once(store: Store, payload: dict[str, Any], missing: str) -> None:
    log(store, "bowel", **payload)
    reading = guna_reading(store, AT)
    assert reading.label == "unknown"
    assert reading.input_report.basis == "prior"
    assert [
        (m.signal, m.reason) for m in reading.input_report.missing if m.signal.startswith("bowel.")
    ] == [(missing, "not_logged")]


def test_bowel_fields_can_come_from_separate_entries(store: Store) -> None:
    log(store, "bowel", 2, gas=False)
    log(store, "bowel", bristol=6)
    reading = guna_reading(store, AT)
    assert reading.label == "pitta"
    assert not any(m.signal.startswith("bowel.") for m in reading.input_report.missing)


def test_bowel_pieces(store: Store) -> None:
    log(store, "bowel", bristol=6)
    reading = guna_reading(store, AT)
    assert piece(reading, "vata.bowel")["value"] == 0.0
    assert piece(reading, "pitta.bowel")["value"] == 1.0
    log(store, "bowel", 2, bristol=4, gas=True)
    assert piece(guna_reading(store, AT), "vata.bowel")["value"] == 1.0


def test_sleep_awakenings_from_count_or_wake_bouts(store: Store) -> None:
    log(store, "sleep", awakenings=3)
    assert piece(guna_reading(store, AT), "vata.awakenings")["value"] == 1.0
    with closing(Store(":memory:", clock=lambda: NOW)) as other:
        log(other, "sleep", quality=2)
        assert piece(guna_reading(other, AT), "vata.awakenings")["known"] is False


def test_racing_unsure_leaves_both_racing_pieces_unknown(store: Store) -> None:
    log(store, "mind", racing=3, racing_object="unsure", wanting=0)
    reading = guna_reading(store, AT)
    assert not piece(reading, "rajas.racing")["known"]
    assert not piece(reading, "vata.racing")["known"]
    assert reading.label == "unknown"


def test_window_edges_and_excluded_entries(store: Store) -> None:
    log(store, "mind", 25, wanting=3, irritation=3)  # before the window
    log(store, "mind", -1, wanting=3, irritation=3)  # after `at`
    assert guna_reading(store, AT).label == "unknown"
    log(store, "mind", 24, wanting=3, irritation=3)  # exactly at the start counts
    assert guna_reading(store, AT).label == "rajas"


def test_backfilled_entry_inside_window_is_ignored(store: Store) -> None:
    store.record(
        "mind",
        {"wanting": 3, "irritation": 3},
        AT - timedelta(hours=1),
        "exact",
        "manual",
        "UTC",
        backfilled=True,
    )
    reading = guna_reading(store, AT)
    assert reading.label == "unknown"
    assert reading.mind["rajas"] is None
    assert reading.input_report.used == []


def test_day_span_inside_window_is_ignored(store: Store, monkeypatch: pytest.MonkeyPatch) -> None:
    hours_ago = 12  # This window contains midnight UTC.
    entry_id = log(store, "mind", hours_ago, wanting=3, irritation=3)
    assert guna_reading(store, AT).label == "rajas"
    original_current = Store.current

    def current(self: Store, *args: Any, **kwargs: Any) -> list[Entry]:
        # Supply a span at the read boundary without depending on kind-specific span validation.
        return [
            replace(e, precision="day_span", occurred_end=e.occurred_start + timedelta(days=1))
            if e.entry_id == entry_id
            else e
            for e in original_current(self, *args, **kwargs)
        ]

    monkeypatch.setattr(Store, "current", current)
    reading = guna_reading(store, AT)
    assert reading.label == "unknown"
    assert reading.mind["rajas"] is None
    assert reading.input_report.used == []


def test_draft_and_retracted_entries_count_for_nothing(store: Store) -> None:
    store.record_passive(
        "mind", {"wanting": 3, "irritation": 3}, AT - timedelta(hours=2), "x:1", AT, "UTC", "draft"
    )
    assert guna_reading(store, AT).label == "unknown"
    entry_id = log(store, "mind", wanting=3, irritation=3)
    assert guna_reading(store, AT).label == "rajas"
    store.retract(entry_id)
    assert guna_reading(store, AT).label == "unknown"


def test_latest_value_wins(store: Store) -> None:
    log(store, "mind", 5, wanting=3)
    log(store, "mind", 2, wanting=0, irritation=0)
    reading = guna_reading(store, AT)
    assert piece(reading, "rajas.wanting")["value"] == 0.0


def test_candidates_order_and_ties(store: Store) -> None:
    log(store, "body_signs", dryness=3, thirst=3, heaviness=3)
    assert guna_reading(store, AT).candidates == ["vata", "pitta", "kapha"]
    log(store, "body_signs", 0.5, dryness=1, thirst=2, heaviness=3)
    assert guna_reading(store, AT).candidates == ["kapha", "pitta", "vata"]


def test_input_report_used_missing_and_confidence(store: Store) -> None:
    log(store, "mind", wanting=3, irritation=3)
    reading = guna_reading(store, AT)
    assert [u.signal for u in reading.input_report.used] == ["mind"]
    missing = {m.signal: m for m in reading.input_report.missing}
    assert "mind.wanting" not in missing
    assert "mind.inertia" in missing
    assert missing["mind.inertia"].reason == "not_logged"
    assert missing["mind.inertia"].unknown_hours == 0.0
    assert reading.input_report.confidence == pytest.approx(2 / 16)


def test_naive_at_is_refused(store: Store) -> None:
    with pytest.raises(ValueError):
        guna_reading(store, datetime(2026, 3, 1, 12))


def test_thresholds_come_from_the_data() -> None:
    t = thresholds()
    assert (t.guna_label_min, t.sattva_below, t.channel_min) == (0.4, 0.2, 0.33)
    assert t.window == timedelta(hours=24)
    assert t.mapping == "ours"


def test_to_json_shape(store: Store) -> None:
    log(store, "mind", wanting=1, irritation=1)
    data = guna_reading(store, AT).to_json()
    assert set(data) == {
        "at",
        "label",
        "mind",
        "channels",
        "candidates",
        "pieces",
        "thresholds_mapping",
        "input_report",
    }
    assert data["at"] == AT.isoformat()
    assert set(data["pieces"][0]) == {"id", "value", "counts_toward", "known"}


def _call(op: str, args: dict[str, Any]) -> dict[str, Any]:
    out: dict[str, Any] = json.loads(
        bridge.handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args}))
    )
    return out


@pytest.fixture
def opened(tmp_path: Path) -> Iterator[None]:
    assert _call("engine.open", {"path": str(tmp_path / "g.db")})["ok"]
    yield
    if bridge._engine.store is not None:
        bridge._engine.store.close()
    bridge._engine.store = None
    bridge._engine.path = None


def test_bridge_op_state_gunas(opened: None) -> None:
    log(bridge._store(), "mind", wanting=3, irritation=3)
    resp = _call("state.gunas", {"at": "2026-03-01T12:00:00Z"})
    assert resp["ok"], resp
    assert resp["result"]["label"] == "rajas"
    assert resp["result"]["input_report"]["basis"] == "data"
    assert _call("state.gunas", {})["result"]["label"] == "unknown"


def test_bridge_op_state_gunas_rejects_a_bad_at(opened: None) -> None:
    resp = _call("state.gunas", {"at": "2026-03-01T12:00:00"})
    assert resp["error"]["code"] == "invalid_args"
    assert resp["error"]["detail"]["field"] == "at"
    resp = _call("state.gunas", {"at": 5})
    assert resp["error"]["detail"]["field"] == "at"
