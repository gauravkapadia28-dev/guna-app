"""Checks the two kinds of Vāta low reference data (build issue #87).

Caraka, Cikitsāsthāna 28.59: Vāta provoked by depletion or by obstruction.
Plain Python, standard library plus pytest. Files are loaded by path from data/.
"""

import json
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

import pytest

from guna_engine.store import Store
from guna_engine.two_lows import _night

REPO_ROOT = Path(__file__).resolve().parents[2]
DATA = REPO_ROOT / "data"
TWO_LOWS = DATA / "classical" / "two_lows.json"
SCHEMA = DATA / "schemas" / "two_lows.schema.json"

LOW_KEYS = {
    "id",
    "sanskrit",
    "english",
    "classical_treatment",
    "signs",
    "correction_class",
    "misread_cost",
}
FORBIDDEN = ("fast", "skip", "medic")


def _load(path: Path) -> Any:
    with path.open(encoding="utf-8") as handle:
        return json.load(handle)


def _strings(node: Any) -> list[str]:
    """Collect every string in a JSON value, recursively."""
    if isinstance(node, str):
        return [node]
    if isinstance(node, list):
        return [s for item in node for s in _strings(item)]
    if isinstance(node, dict):
        return [s for value in node.values() for s in _strings(value)]
    return []


@pytest.fixture(scope="module")
def data() -> dict[str, Any]:
    loaded: dict[str, Any] = _load(TWO_LOWS)
    return loaded


def test_both_files_load_and_version_is_one(data: dict[str, Any]) -> None:
    assert _load(SCHEMA)["title"]
    assert data["version"] == 1
    assert [low["id"] for low in data["lows"]] == ["dhatu_kshaya", "avarana"]


def test_sign_ids_are_unique_and_match_the_tables(data: dict[str, Any]) -> None:
    expected = {
        "dhatu_kshaya": [
            "fear",
            "weakness",
            "brooding",
            "dryness",
            "dejection",
            "tired_but_wired",
        ],
        "avarana": ["heaviness", "fog", "oversleeping", "slow_start"],
    }
    for low in data["lows"]:
        ids = [sign["id"] for sign in low["signs"]]
        assert len(ids) == len(set(ids))
        assert ids == expected[low["id"]]


def test_mapping_values_are_allowed(data: dict[str, Any]) -> None:
    for low in data["lows"]:
        assert low["classical_treatment"]["mapping"] == "classical"
        assert low["correction_class"]["mapping"] == "ours"
        for sign in low["signs"]:
            assert sign["mapping"] in {"classical", "ours"}


def test_classical_signs_cite_a_source(data: dict[str, Any]) -> None:
    for low in data["lows"]:
        for sign in low["signs"]:
            if sign["mapping"] == "classical":
                assert sign["source"] is not None


def test_no_fasting_skipping_or_medicine_wording(data: dict[str, Any]) -> None:
    # Hard rule 5 (G3): nothing in this file may suggest fasting, skipped
    # meals or medicine changes.
    for text in _strings(data):
        lowered = text.lower()
        for word in FORBIDDEN:
            assert word not in lowered, text


def test_each_low_has_exactly_the_listed_keys(data: dict[str, Any]) -> None:
    for low in data["lows"]:
        assert set(low.keys()) == LOW_KEYS


# -- H03d characterization: docs/recording-evidence.md sleep cases (S1-S12) ------------

_EVIDENCE_DAY = datetime(2026, 3, 8, tzinfo=UTC)
_EVIDENCE_NOW = _EVIDENCE_DAY + timedelta(hours=18)
_AROUND = (13, "within_30min", {"quality": 1})
_EXACT = ((-1, 7), "exact", {"quality": 4})


def _evidence_at(hour: float) -> datetime:
    return _EVIDENCE_DAY + timedelta(hours=hour)


_SLEEP_EVIDENCE_CASES = [
    ("S1", [_AROUND], None, None),
    ("S2", [((13, 13.5), "exact", {"quality": 3})], 0.5, 0),
    ("S3", [((-1, 7), "within_30min", {"quality": 4})], None, None),
    ("S4", [((-3, 5), "part_of_day", {"quality": 2})], None, None),
    ("S5", [_EXACT, _AROUND], 8.0, 0),
    ("S6", [_EXACT, ((13, 14), "exact", {"quality": 1, "nap": True})], 8.0, 0),
    # S7: longest exact non-nap sleep is 7.0 h (diverges from sleep_hours.night sum of 8.0 h).
    ("S7", [((3, 4), "exact", {"quality": 1, "awakenings": 2}), ((5, 12), "exact", {})], 7.0, 1),
    ("S8", [(13, "exact", {"quality": 5})], None, None),
    ("S9", [_EXACT], 8.0, 0),
    ("S10", [((-1, 7), "exact", {}), _AROUND], 8.0, 0),
    ("S11", [((13, 14), "exact", {"quality": 3, "nap": True})], None, None),
    ("S12", [((13, 14), "exact", {"wake_bouts": []})], 1.0, 0),
]


@pytest.mark.parametrize(
    ("case_id", "rows", "expected_hours", "expected_index"),
    _SLEEP_EVIDENCE_CASES,
    ids=[case[0] for case in _SLEEP_EVIDENCE_CASES],
)
def test_night_characterizes_evidence_cases(
    case_id: str,
    rows: list[tuple[Any, str, dict[str, Any]]],
    expected_hours: float | None,
    expected_index: int | None,
) -> None:
    """Characterizes ``twoLowsHours`` (``_night``) on docs/recording-evidence.md S1-S12."""
    store = Store(":memory:", clock=lambda: _EVIDENCE_NOW)
    try:
        recorded = []
        for when, precision, payload in rows:
            bounds = (
                (_evidence_at(when[0]), _evidence_at(when[1]))
                if isinstance(when, tuple)
                else _evidence_at(when)
            )
            recorded.append(store.record("sleep", payload, bounds, precision, "manual", "UTC"))
        low = _night(store.current("sleep"), _evidence_at(-4), _EVIDENCE_NOW)
        if expected_hours is None:
            assert low is None, case_id
        else:
            assert expected_index is not None, case_id
            assert low == (expected_hours, recorded[expected_index].entry_id), case_id
    finally:
        store.close()
