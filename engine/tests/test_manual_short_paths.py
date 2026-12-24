"""What a manual entry may leave out (E1-E6), and how readers treat the gap. All synthetic."""

from __future__ import annotations

import json
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta
from importlib import resources
from typing import Any

import pytest

from guna_engine import kinds
from guna_engine.agni import agni_estimate
from guna_engine.gunas import guna_reading
from guna_engine.habituation import place
from guna_engine.quality_ledger import quality_reading
from guna_engine.settings import set_home_land
from guna_engine.store.store import Store

AT = datetime(2030, 3, 9, 18, tzinfo=UTC)


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:", clock=lambda: AT)) as opened:
        yield opened


def put(
    store: Store, kind: str, hours_ago: float = 2, source: str = "manual", **payload: Any
) -> str:
    when = AT - timedelta(hours=hours_ago)
    return store.record(kind, payload, when, "exact", source, "UTC").entry_id


SHORT = [
    ("bowel", {"gas": True}),
    ("bowel", {"attempt": True}),
    ("bowel", {"after": "better"}),
    ("mood_moment", {"energy": -2}),
    ("mood_moment", {"mood": 1}),
    ("exercise", {"type": "walk"}),
    ("fresh_air", {}),
]


@pytest.mark.parametrize(("kind", "payload"), SHORT)
def test_a_manual_entry_saves_only_what_he_knows(
    store: Store, kind: str, payload: dict[str, Any]
) -> None:
    entry_id = put(store, kind, **payload)
    assert store.history(entry_id)[-1].payload == payload


@pytest.mark.parametrize(("kind", "payload"), SHORT)
def test_drafts_and_imports_stay_strict(store: Store, kind: str, payload: dict[str, Any]) -> None:
    for source in ("draft", "import"):
        with pytest.raises(kinds.PayloadError):
            put(store, kind, source=source, **payload)
    with pytest.raises(kinds.PayloadError):
        kinds.validate(kind, payload)


@pytest.mark.parametrize("kind", ["bowel", "mood_moment", "exercise"])
def test_an_empty_entry_is_refused(store: Store, kind: str) -> None:
    with pytest.raises(kinds.PayloadError):
        put(store, kind)


def test_a_detail_can_be_added_and_taken_back(store: Store) -> None:
    entry_id = put(store, "bowel", gas=True)
    store.edit(entry_id, {"payload": {"gas": True, "bristol": 4}}, expected_version=1)
    store.edit(entry_id, {"payload": {"gas": True}}, expected_version=2)
    assert store.history(entry_id)[-1].payload == {"gas": True}
    with pytest.raises(kinds.PayloadError):
        store.edit(entry_id, {"payload": {}}, expected_version=3)


@pytest.mark.parametrize(
    "payload",
    [{"attempt": True, "bristol": 4}, {"bristol_2": 6}, {"attempt": True, "bristol_2": 6}],
)
def test_contradicting_bowel_answers_are_refused(store: Store, payload: dict[str, Any]) -> None:
    with pytest.raises(kinds.PayloadError):
        put(store, "bowel", **payload)


def test_an_attempt_is_no_movement(store: Store) -> None:
    before = agni_estimate(store, AT)
    for hours in (1, 2, 3):
        put(store, "bowel", hours, attempt=True)
    after = agni_estimate(store, AT)
    assert after.label == before.label
    assert after.scores == before.scores
    pieces = {p["id"]: p["value"] for p in guna_reading(store, AT).pieces}
    assert pieces["vata.bowel"] is None
    assert pieces["pitta.bowel"] is None


def test_gas_alone_is_read_and_named(store: Store) -> None:
    missing = {m.signal for m in guna_reading(store, AT).input_report.missing}
    assert {"bowel.bristol", "bowel.gas"} <= missing
    put(store, "bowel", gas=True)
    reading = guna_reading(store, AT)
    pieces = {p["id"]: p["value"] for p in reading.pieces}
    assert pieces["vata.bowel"] == 1.0
    assert pieces["pitta.bowel"] is None
    assert "bowel.gas" not in {m.signal for m in reading.input_report.missing}


def test_a_walk_without_effort_adds_nothing_and_says_so(store: Store) -> None:
    before = quality_reading(store, AT)
    put(store, "exercise", type="walk")
    after = quality_reading(store, AT)
    assert after.ledger == before.ledger
    assert ("exercise", "intensity_unknown") in {
        (m.signal, m.reason) for m in after.input_report.missing
    }


def test_a_fan_on_and_off_gets_no_invented_hours(store: Store) -> None:
    start = AT - timedelta(hours=5)
    fan = {"device": "fan", "use": "on_and_off"}
    before = quality_reading(store, AT)
    entry = store.record(
        "ac_fan", fan, (start, AT - timedelta(hours=1)), "part_of_day", "manual", "UTC"
    )
    after = quality_reading(store, AT)
    assert after.ledger == before.ledger
    assert ("ac_fan", "amount_unknown") in {
        (m.signal, m.reason) for m in after.input_report.missing
    }
    store.edit(entry.entry_id, {"payload": {"device": "fan", "use": "steady"}}, expected_version=1)
    assert quality_reading(store, AT).ledger != before.ledger


def test_a_stay_on_unnamed_land_is_not_read_as_home(store: Store) -> None:
    set_home_land(store, "dry")
    assert place(store, AT).land == "dry"
    span = (AT - timedelta(days=2), AT + timedelta(days=1))
    store.record("stay", {}, span, "part_of_day", "manual", "UTC")
    now = place(store, AT)
    assert now.land is None
    assert now.away is None


def test_new_detail_fields_are_never_offered_to_intake() -> None:
    def load(name: str) -> dict[str, Any]:
        return json.loads(resources.files("guna_engine.data").joinpath(name).read_text("utf-8"))

    local = {
        (k["id"], f["name"])
        for k in load("entry_kinds.json")["kinds"]
        for f in k["fields"]
        if f.get("local_only")
    }
    offered = {
        (k["id"], f["name"])
        for k in load("public_extraction_schema.json")["kinds"]
        for f in k["fields"]
    }
    assert ("bowel", "attempt") in local
    assert not local & offered
