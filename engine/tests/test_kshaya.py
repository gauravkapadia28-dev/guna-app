"""Kṣaya readings and their bridge contract, using synthetic entries only."""

import json
from collections.abc import Iterator
from contextlib import closing
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest

from guna_engine import agni, bridge
from guna_engine.kshaya import kshaya_reading
from guna_engine.pack import import_pack
from guna_engine.store import Entry, Store

AT = datetime(2030, 3, 10, 18, tzinfo=UTC)


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:", clock=lambda: AT + timedelta(days=1))) as db:
        yield db


def _put(
    store: Store,
    kind: str,
    payload: dict[str, Any],
    days_ago: float = 1,
    *,
    source: str = "manual",
    **extra: Any,
) -> Entry:
    moment = AT - timedelta(days=days_ago)
    return store.record(kind, payload, (moment, moment), "exact", source, "UTC", **extra)


def _baseline(store: Store, *doshas: str) -> None:
    import_pack(
        store,
        {
            "pack_version": 1,
            "created": "2030-03-01",
            "baseline": {"low_doshas": {"doshas": list(doshas)}},
        },
    )


def _kapha_signs(store: Store, dryness: int, weakness: int, irritation: int) -> None:
    _put(store, "body_signs", {"dryness": dryness}, 3)
    _put(store, "low_signs", {"weakness": weakness}, 2)
    _put(store, "mind", {"irritation": irritation}, 1)


def test_kapha_reads_low_from_three_days_of_signs(store: Store) -> None:
    _kapha_signs(store, 3, 2, 2)
    reading = kshaya_reading(store, AT)
    kapha = reading.doshas["kapha"]
    assert (kapha.label, kapha.basis) == ("low", "signs")
    assert kapha.score == pytest.approx(7 / 9)
    assert reading.low == ["kapha"]
    assert reading.input_report.basis == "data"


def test_zeros_override_a_kapha_baseline(store: Store) -> None:
    _baseline(store, "kapha")
    _kapha_signs(store, 0, 0, 0)
    reading = kshaya_reading(store, AT)
    kapha = reading.doshas["kapha"]
    assert (kapha.label, kapha.basis, kapha.score) == ("not_low", "signs", 0.0)
    assert reading.low == []
    assert "pack.baseline" not in {u.signal for u in reading.input_report.used}


def test_baseline_only_keeps_signs_unknown(store: Store) -> None:
    _baseline(store, "kapha")
    reading = kshaya_reading(store, AT)
    kapha = reading.doshas["kapha"]
    assert (kapha.label, kapha.basis, kapha.score) == ("low", "baseline", None)
    assert reading.low == ["kapha"]
    assert reading.input_report.basis == "prior"
    assert [u.signal for u in reading.input_report.used] == ["pack.baseline"]
    assert all(not piece.known for piece in kapha.pieces)


def test_baseline_changes_basis_even_when_signs_already_read_low(store: Store) -> None:
    _baseline(store, "kapha")
    _kapha_signs(store, 3, 2, 2)
    reading = kshaya_reading(store, AT)
    assert reading.doshas["kapha"].basis == "baseline"
    assert "pack.baseline" not in {u.signal for u in reading.input_report.used}


def test_empty_store_and_json_contract(store: Store) -> None:
    result = kshaya_reading(store, AT).to_json()
    assert set(result) == {"at", "doshas", "low", "thresholds_mapping", "input_report"}
    assert result["at"] == "2030-03-10T18:00:00Z"
    assert result["thresholds_mapping"] == "ours"
    assert result["low"] == []
    assert set(result["doshas"]) == {"vata", "pitta", "kapha"}
    for dosha in result["doshas"].values():
        assert set(dosha) == {"label", "score", "basis", "pieces"}
        assert (dosha["label"], dosha["score"], dosha["basis"]) == ("unknown", None, None)
        for piece in dosha["pieces"]:
            assert set(piece) == {"id", "value", "known"}
            assert piece["value"] is None and piece["known"] is False
    report = result["input_report"]
    assert report["used"] == [] and report["basis"] == "prior"
    assert {m["signal"] for m in report["missing"]} == {
        "mood_moment.energy",
        "low_signs.slow_start",
        "body_signs.heaviness",
        "agni.label",
        "body_signs.appetite",
        "body_signs.thermal",
        "low_signs.fog",
        "body_signs.dryness",
        "low_signs.weakness",
        "mind.irritation",
        "mind.wanting",
    }
    assert all(m["reason"] == "not_logged" for m in report["missing"])


def test_manda_with_no_appetite_reads_as_low_pitta(store: Store) -> None:
    for day, hunger in enumerate([0, 1, 0, 1, 0], start=1):
        _put(
            store,
            "food",
            {
                "items": ["rice"],
                "portion": "usual",
                "hunger_before": hunger,
                "previous_digested": "not_yet",
            },
            day,
        )
    _put(store, "body_signs", {"appetite": 0})
    assert agni.agni_estimate(store, AT).label == "manda"
    reading = kshaya_reading(store, AT)
    pitta = reading.doshas["pitta"]
    assert (pitta.label, pitta.basis, pitta.score) == ("low", "signs", 1.0)
    assert {p.id: p.value for p in pitta.pieces} == {
        "pakti": 1.0,
        "kshut": 1.0,
        "ushma": None,
        "medha": None,
    }
    assert {u.signal for u in reading.input_report.used} >= {"food", "body_signs.appetite"}


@pytest.mark.parametrize(
    ("label", "value"), [("sama", 0.0), ("tikshna", 0.0), ("vishama", 0.0), ("mixed", None)]
)
def test_agni_piece_distinguishes_known_zero_from_unknown(
    store: Store, monkeypatch: pytest.MonkeyPatch, label: str, value: float | None
) -> None:
    digestion = replace(agni.agni_estimate(store, AT), label=label)
    monkeypatch.setattr(agni, "agni_estimate", lambda view, at: digestion)
    reading = kshaya_reading(store, AT)
    pakti = next(p for p in reading.doshas["pitta"].pieces if p.id == "pakti")
    assert (pakti.value, pakti.known) == (value, value is not None)
    assert reading.doshas["pitta"].label == "unknown"
    assert reading.input_report.basis == ("prior" if value is None else "data")


def test_logged_pieces_transform_the_mean_and_clip(store: Store) -> None:
    _put(store, "mood_moment", {"mood": 1, "energy": -3}, 2)
    _put(store, "mood_moment", {"mood": 1, "energy": -1}, 1)
    _put(store, "body_signs", {"heaviness": 2, "appetite": 3, "thermal": -3}, 2)
    _put(store, "body_signs", {"thermal": 1}, 1)
    _put(store, "low_signs", {"slow_start": 1, "fog": 3})
    _put(store, "mind", {"wanting": 1})
    reading = kshaya_reading(store, AT)
    values = {p.id: p.value for d in reading.doshas.values() for p in d.pieces if p.known}
    assert values == pytest.approx(
        {
            "utsaha": 0.5,
            "cheshta": 1 / 3,
            "gaurava": 2 / 3,
            "kshut": 0.0,
            "ushma": 1 / 3,
            "medha": 1.0,
            "alobha": 1 / 3,
        }
    )
    assert reading.input_report.confidence == pytest.approx(7 / 11)


def test_mean_above_energy_and_thermal_cutoffs_is_known_zero(store: Store) -> None:
    _put(store, "mood_moment", {"mood": 1, "energy": -1})
    _put(store, "body_signs", {"thermal": 0})
    reading = kshaya_reading(store, AT)
    values = {p.id: p.value for d in reading.doshas.values() for p in d.pieces if p.known}
    assert values == {"utsaha": 0.0, "ushma": 0.0}
    assert reading.doshas["vata"].label == "unknown"
    assert reading.doshas["vata"].score == 0.0
    assert reading.input_report.basis == "data"


def test_intermediate_score_is_unknown_even_with_enough_pieces(store: Store) -> None:
    _kapha_signs(store, 1, 1, 1)
    kapha = kshaya_reading(store, AT).doshas["kapha"]
    assert (kapha.label, kapha.basis) == ("unknown", None)
    assert kapha.score == pytest.approx(1 / 3)


def test_window_filters_by_start_and_entry_status(
    store: Store, monkeypatch: pytest.MonkeyPatch
) -> None:
    eligible = _put(store, "body_signs", {"dryness": 3}, 7)
    omitted = replace(eligible, payload={"dryness": 0})
    rows = [
        eligible,
        replace(omitted, occurred_start=AT),
        replace(omitted, occurred_start=eligible.occurred_start - timedelta(hours=1)),
        replace(omitted, backfilled=True),
        replace(omitted, confirmed=False),
        replace(omitted, retracted=True),
        replace(omitted, precision="day_span"),
    ]
    # Deliberately return overlapping and ineligible rows to exercise the reading's filter.
    monkeypatch.setattr(
        Store,
        "current",
        lambda self, kind=None, start=None, end=None: [
            row for row in rows if kind is None or row.kind == kind
        ],
    )
    reading = kshaya_reading(store, AT)
    assert reading.doshas["kapha"].score == 1.0
    assert reading.doshas["kapha"].label == "unknown"  # only one known piece
    assert [u.signal for u in reading.input_report.used] == ["body_signs.dryness"]


def test_naive_at_is_refused(store: Store) -> None:
    with pytest.raises(ValueError, match="timezone-aware"):
        kshaya_reading(store, AT.replace(tzinfo=None))


def test_bridge(store: Store, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(bridge._engine, "store", store)

    def call(args: dict[str, Any]) -> dict[str, Any]:
        request = {"v": 1, "id": "r", "op": "state.kshaya", "args": args}
        return json.loads(bridge.handle(json.dumps(request)))

    response = call({"at": "2030-03-10T20:00:00+02:00"})
    assert response["ok"], response
    assert response["result"] == kshaya_reading(store, AT).to_json()
    assert call({})["ok"]
    bad = call({"at": "2030-03-10T18:00:00"})
    assert bad["error"]["code"] == "invalid_args"
    assert bad["error"]["detail"] == {"field": "at"}
