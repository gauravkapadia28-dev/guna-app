"""Tests for the claim id format (ADR-006 §7)."""

from __future__ import annotations

import pytest

from guna_engine.analysis.claims import claim_id, parse_claim_id


def test_each_table_row_builds_its_id() -> None:
    assert claim_id("property", "rasa") == "property:rasa"
    assert claim_id("measure", "m1", "vata") == "measure:m1:vata"
    assert claim_id("pair", "r7") == "pair:r7"
    assert claim_id("pair", "a", "b") == "pair:a+b"
    assert claim_id("kind", "k1") == "kind:k1"
    assert claim_id("season", "m1", "do") == "season:m1:do"
    assert claim_id("season", "m1", "avoid") == "season:m1:avoid"


def test_pair_items_are_sorted() -> None:
    assert claim_id("pair", "b", "a") == "pair:a+b"


@pytest.mark.parametrize(
    ("kind", "parts"),
    [
        ("property", ("rasa",)),
        ("measure", ("m1", "pitta")),
        ("pair", ("r7",)),
        ("pair", ("a", "b")),
        ("kind", ("k1",)),
        ("season", ("m1", "avoid")),
    ],
)
def test_round_trip(kind: str, parts: tuple[str, ...]) -> None:
    text = claim_id(kind, *parts)
    assert parse_claim_id(text) == (kind, parts)


@pytest.mark.parametrize(
    ("kind", "parts"),
    [
        ("rule", ("x",)),
        ("property", ("guna",)),
        ("measure", ("m1",)),
        ("measure", ("m1", "air")),
        ("season", ("m1", "maybe")),
        ("pair", ("a", "a")),
        ("pair", ("a", "b", "c")),
        ("kind", ("",)),
        ("kind", ("x:y",)),
        ("kind", ("x+y",)),
    ],
)
def test_invalid_claims_raise(kind: str, parts: tuple[str, ...]) -> None:
    with pytest.raises(ValueError):
        claim_id(kind, *parts)


@pytest.mark.parametrize("text", ["pair:b+a", "property", "property:", "nope:x"])
def test_parse_rejects_bad_ids(text: str) -> None:
    with pytest.raises(ValueError):
        parse_claim_id(text)
