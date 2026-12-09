"""Tests for the Benjamini–Hochberg flags on claims (ADR-006 §7)."""

from __future__ import annotations

import pytest

from guna_engine.analysis.claims import bh_filtered


def test_all_known_filters_the_large_p_value() -> None:
    result = bh_filtered({"a": 0.01, "b": 0.04, "c": 0.5}, q=0.10)
    assert result == {"a": False, "b": False, "c": True}


def test_unknown_p_value_stays_unknown() -> None:
    assert bh_filtered({"a": 0.01, "b": None}) == {"a": False, "b": None}


def test_exempt_claims_are_left_out_of_the_run() -> None:
    result = bh_filtered({"a": 0.5, "b": 0.01, "c": 0.02}, exempt={"b"})
    assert result == {"a": True, "b": False, "c": False}


def test_exempt_unknown_reads_as_not_filtered() -> None:
    assert bh_filtered({"a": None}, exempt={"a"}) == {"a": False}


def test_exempt_id_absent_from_keys_is_ignored() -> None:
    assert bh_filtered({"a": 0.01}, exempt={"zzz"}) == {"a": False}


def test_result_keeps_input_key_order() -> None:
    result = bh_filtered({"c": 0.9, "a": 0.01, "b": None})
    assert list(result) == ["c", "a", "b"]


def test_empty_mapping_returns_empty() -> None:
    assert bh_filtered({}) == {}


def test_empty_mapping_still_checks_q() -> None:
    with pytest.raises(ValueError):
        bh_filtered({}, q=0)


def test_q_outside_range_raises() -> None:
    with pytest.raises(ValueError):
        bh_filtered({"a": 0.01}, q=0)


def test_p_value_outside_range_raises() -> None:
    with pytest.raises(ValueError):
        bh_filtered({"a": 1.5})
