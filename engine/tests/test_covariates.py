"""Tests for dummy coding of categorical covariates (ADR-006 §5, ADR-003)."""

from __future__ import annotations

import subprocess
import sys

import pytest

from guna_engine.analysis.covariates import dummy_columns


def test_sorted_levels_first_is_reference() -> None:
    columns, rows = dummy_columns("season", ["b", "a", None, "c", "a"])
    assert columns == ["season=b", "season=c"]
    assert rows == [[1.0, 0.0], [0.0, 0.0], None, [0.0, 1.0], [0.0, 0.0]]


def test_explicit_levels_set_the_reference() -> None:
    columns, rows = dummy_columns("season", ["b", "a", None, "c", "a"], levels=["c", "a", "b"])
    assert columns == ["season=a", "season=b"]
    assert rows == [[0.0, 1.0], [1.0, 0.0], None, [0.0, 0.0], [1.0, 0.0]]


def test_single_level_gives_no_columns_and_empty_rows() -> None:
    assert dummy_columns("season", ["a", None], levels=["a"]) == ([], [[], None])


def test_all_none_without_levels_gives_no_columns() -> None:
    assert dummy_columns("season", [None, None]) == ([], [None, None])


def test_value_outside_explicit_levels_raises() -> None:
    with pytest.raises(ValueError):
        dummy_columns("season", ["d"], levels=["a", "b"])


def test_repeated_levels_raise() -> None:
    with pytest.raises(ValueError):
        dummy_columns("season", ["a"], levels=["a", "a"])


def test_no_values_gives_no_rows() -> None:
    assert dummy_columns("season", []) == ([], [])


def test_module_does_not_import_numpy() -> None:
    code = "import sys; import guna_engine.analysis.covariates; print('numpy' in sys.modules)"
    result = subprocess.run(
        [sys.executable, "-c", code], capture_output=True, text=True, check=True
    )
    assert result.stdout.strip() == "False"
