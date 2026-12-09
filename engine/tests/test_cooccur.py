"""Tests for the co-occurrence helper (ADR-006 §4). Synthetic ids only."""

from __future__ import annotations

import pytest

from guna_engine.analysis.cooccur import co_occurring_pairs


def _rep(group: list[str | None] | set[str], n: int) -> list[list[str | None]]:
    return [list(group) for _ in range(n)]


def test_pair_kept_at_thresholds() -> None:
    groups = _rep({"a", "b"}, 8) + _rep({"a"}, 8) + _rep({"b"}, 8)
    assert co_occurring_pairs(groups) == [
        {"a": "a", "b": "b", "together": 8, "a_alone": 8, "b_alone": 8}
    ]


def test_pair_dropped_when_together_below_threshold() -> None:
    groups = _rep({"a", "b"}, 7) + _rep({"a"}, 8) + _rep({"b"}, 8)
    assert co_occurring_pairs(groups) == []


def test_pair_dropped_when_one_id_not_alone_enough() -> None:
    groups = _rep({"a", "b"}, 8) + _rep({"a"}, 8) + _rep({"b"}, 7)
    assert co_occurring_pairs(groups) == []


def test_duplicates_and_none_are_ignored() -> None:
    groups = _rep(["b", "a", "a", None], 8) + _rep({"a"}, 8) + _rep({"b"}, 8)
    assert co_occurring_pairs(groups) == [
        {"a": "a", "b": "b", "together": 8, "a_alone": 8, "b_alone": 8}
    ]


def test_three_ids_give_three_pairs_in_order() -> None:
    groups = _rep({"a", "b", "c"}, 8) + _rep({"a"}, 8) + _rep({"b"}, 8) + _rep({"c"}, 8)
    result = co_occurring_pairs(groups)
    assert [(p["a"], p["b"]) for p in result] == [("a", "b"), ("a", "c"), ("b", "c")]
    for pair in result:
        assert pair["together"] == 8
        assert pair["a_alone"] == 8
        assert pair["b_alone"] == 8


def test_custom_thresholds() -> None:
    groups = [["x", "y"], ["x", "y"], ["x"], ["y"]]
    assert co_occurring_pairs(groups, min_co=2, min_alone=1) == [
        {"a": "x", "b": "y", "together": 2, "a_alone": 1, "b_alone": 1}
    ]


def test_empty_input_gives_nothing() -> None:
    assert co_occurring_pairs([]) == []
    assert co_occurring_pairs([[], [None]]) == []


def test_invalid_thresholds_raise() -> None:
    with pytest.raises(ValueError):
        co_occurring_pairs([], min_co=0)
    with pytest.raises(ValueError):
        co_occurring_pairs([], min_alone=-1)


def test_generator_input_is_read_once() -> None:
    def gen():  # type: ignore[no-untyped-def]
        yield from _rep({"a", "b"}, 8)
        yield from _rep({"a"}, 8)
        yield from _rep({"b"}, 8)

    result = co_occurring_pairs(gen())
    assert len(result) == 1
    assert result[0]["together"] == 8
