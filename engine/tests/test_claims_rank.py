"""Tests for ranking the property claims (ADR-006 §7)."""

from __future__ import annotations

import pytest

from guna_engine.analysis.claims import rank_properties

RASA = "property:rasa"
VIPAKA = "property:vipaka"
VIRYA = "property:virya"


def test_known_estimates_rank_highest_first() -> None:
    rows = rank_properties({RASA: 0.02, VIPAKA: 0.10, VIRYA: -0.05})
    assert [(r["claim_id"], r["rank"]) for r in rows] == [(VIPAKA, 1), (RASA, 2), (VIRYA, 3)]
    assert rows[0]["estimate"] == 0.10


def test_unknown_estimates_are_never_ranked() -> None:
    rows = rank_properties({RASA: None, VIPAKA: 0.10, VIRYA: None})
    assert [(r["claim_id"], r["rank"]) for r in rows] == [
        (VIPAKA, 1),
        (RASA, None),
        (VIRYA, None),
    ]
    assert rows[1]["estimate"] is None


def test_ties_are_broken_by_claim_id_with_consecutive_ranks() -> None:
    rows = rank_properties({VIRYA: 0.1, RASA: 0.1})
    assert [(r["claim_id"], r["rank"]) for r in rows] == [(RASA, 1), (VIRYA, 2)]


def test_empty_mapping_gives_empty_list() -> None:
    assert rank_properties({}) == []


@pytest.mark.parametrize("bad_id", ["measure:abc:vata", "nonsense"])
def test_non_property_or_malformed_ids_raise(bad_id: str) -> None:
    with pytest.raises(ValueError):
        rank_properties({bad_id: 0.1})
