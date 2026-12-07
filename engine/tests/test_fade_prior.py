"""Fade-time priors as two-piece log-normals (ADR-005 §5)."""

from __future__ import annotations

import json
import math
from collections.abc import Iterator
from pathlib import Path

import pytest

from guna_engine.fade_prior import (
    Z95,
    FadePrior,
    from_record,
    wide_default,
    wide_default_problems,
)

ROOT = Path(__file__).resolve().parents[2]

#: The four modern rows Gaurav agreed on 7 Dec 2026 (ADR-005 §5): median, low, high.
AGREED_MODERN = {
    "caffeine": (7, 2, 14),
    "alcohol": (6, 3, 12),
    "sleep_loss": (48, 24, 120),
    "bright_light": (24, 12, 72),
}

#: Class medians for the wide default (ADR-005 §5).
CLASS_MEDIANS = {"taste": 3, "potency": 24, "post_digestive": 48, "effect": 12}


@pytest.mark.parametrize("name", sorted(AGREED_MODERN))
def test_agreed_rows_keep_all_three_numbers(name: str) -> None:
    median, low, high = AGREED_MODERN[name]
    prior = FadePrior(median, low, high)
    assert prior.quantile(0.5) == pytest.approx(median)
    assert prior.quantile(0.05) == pytest.approx(low)
    assert prior.quantile(0.95) == pytest.approx(high)


@pytest.mark.parametrize("median", sorted(CLASS_MEDIANS.values()))
def test_wide_default_is_an_ordinary_log_normal(median: float) -> None:
    prior = wide_default(median)
    assert prior.low_hours == pytest.approx(median / 4)
    assert prior.high_hours == pytest.approx(median * 4)
    assert prior.is_symmetric
    assert prior.sigma_low == pytest.approx(math.log(4) / Z95)


def test_alcohol_is_symmetric_and_the_other_three_are_skewed() -> None:
    shapes = {name: FadePrior(*row).is_symmetric for name, row in AGREED_MODERN.items()}
    assert shapes == {
        "caffeine": False,
        "alcohol": True,
        "sleep_loss": False,
        "bright_light": False,
    }


def test_caffeine_has_the_longer_lower_tail() -> None:
    prior = FadePrior(*AGREED_MODERN["caffeine"])
    assert prior.sigma_low == pytest.approx(math.log(3.5) / Z95)
    assert prior.sigma_high == pytest.approx(math.log(2) / Z95)
    assert prior.sigma_low > prior.sigma_high


@pytest.mark.parametrize(
    "row",
    [(5, 5, 10), (5, 2, 5), (5, 6, 10), (0, -1, 3), (5, 0, 10)],
)
def test_out_of_order_numbers_are_refused(row: tuple[float, float, float]) -> None:
    with pytest.raises(ValueError, match="low_hours < median_hours < high_hours"):
        FadePrior(*row)


def test_quantile_refuses_p_outside_the_open_interval() -> None:
    prior = wide_default(12)
    for p in (0, 1, -0.1, 1.5):
        with pytest.raises(ValueError):
            prior.quantile(p)


@pytest.mark.parametrize("name", sorted(AGREED_MODERN))
def test_cdf_inverts_quantile_and_halves_hold_half_the_mass(name: str) -> None:
    prior = FadePrior(*AGREED_MODERN[name])
    for p in (0.01, 0.05, 0.25, 0.5, 0.75, 0.95, 0.99):
        assert prior.cdf(prior.quantile(p)) == pytest.approx(p)
    assert prior.cdf(prior.median_hours) == pytest.approx(0.5)
    assert prior.cdf(0) == 0.0


@pytest.mark.parametrize("name", sorted(AGREED_MODERN))
def test_density_of_log_tau_integrates_to_one(name: str) -> None:
    prior = FadePrior(*AGREED_MODERN[name])
    lo, hi, steps = prior.mu - 10, prior.mu + 10, 40_000
    width = (hi - lo) / steps
    total = sum(
        math.exp(prior.log_density_log_tau(math.exp(lo + (i + 0.5) * width))) * width
        for i in range(steps)
    )
    assert total == pytest.approx(1.0, abs=1e-6)


def test_density_refuses_non_positive_tau() -> None:
    with pytest.raises(ValueError):
        wide_default(12).log_density_log_tau(0)


def test_from_record_reads_the_three_numbers() -> None:
    record = {"basis": "modern", "median_hours": 7, "low_hours": 2, "high_hours": 14}
    assert from_record(record) == FadePrior(7, 2, 14)


def test_wide_default_problems_names_each_wrong_bound() -> None:
    good = {"basis": "wide_default", "median_hours": 24, "low_hours": 6, "high_hours": 96}
    assert wide_default_problems(good) == []
    bad = {"basis": "wide_default", "median_hours": 24, "low_hours": 8, "high_hours": 72}
    problems = wide_default_problems(bad)
    assert len(problems) == 2
    assert "median/4" in problems[0]
    assert "median×4" in problems[1]


# --- Every fade prior stored in the repo follows the rule ---------------------------------


def _fade_priors(node: object, where: str) -> Iterator[tuple[str, dict]]:
    if isinstance(node, dict):
        if isinstance(node.get("median_hours"), (int, float)) and "basis" in node:
            yield where, node
        for key, value in node.items():
            yield from _fade_priors(value, f"{where}.{key}")
    elif isinstance(node, list):
        for index, value in enumerate(node):
            yield from _fade_priors(value, f"{where}[{index}]")


def _stored_priors() -> list[tuple[str, dict]]:
    found: list[tuple[str, dict]] = []
    for path in sorted((ROOT / "data").rglob("*.json")):
        if "schemas" in path.parts:
            continue
        data = json.loads(path.read_text(encoding="utf-8"))
        found.extend(_fade_priors(data, str(path.relative_to(ROOT))))
    return found


def test_every_stored_fade_prior_is_a_valid_two_piece_log_normal() -> None:
    problems = []
    for where, record in _stored_priors():
        try:
            prior = from_record(record)
        except ValueError as error:
            problems.append(f"{where}: {error}")
            continue
        for p, expected in ((0.05, prior.low_hours), (0.5, prior.median_hours)):
            if not math.isclose(prior.quantile(p), expected, rel_tol=1e-9):
                problems.append(f"{where}: quantile {p} is not {expected}")
        if record["basis"] == "wide_default":
            problems.extend(f"{where}: {p}" for p in wide_default_problems(record))
    assert problems == []


def test_stored_modern_priors_match_the_agreed_rows() -> None:
    path = ROOT / "data" / "modern" / "fade_priors.json"
    if not path.exists():
        pytest.skip("data/modern/fade_priors.json is added by #123")
    rows = json.loads(path.read_text(encoding="utf-8"))["priors"]
    stored = {r["input"]: (r["median_hours"], r["low_hours"], r["high_hours"]) for r in rows}
    assert stored == AGREED_MODERN
