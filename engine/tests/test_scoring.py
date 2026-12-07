"""Tests for guna_engine.analysis.scoring (#74)."""

import math
import subprocess
import sys

import pytest

from guna_engine.analysis.scoring import (
    bernoulli_log_score,
    brier,
    categorical_log_score,
    gaussian_crps,
    gaussian_log_score,
    gaussian_pit,
)

CASES = [
    (0.0, 1.0, 0.0, -0.918939, 0.233695, 0.5),
    (0.0, 1.0, 1.0, -1.418939, 0.602441, 0.841345),
    (5.0, 2.0, 1.0, -3.612086, 2.905584, 0.02275),
    (3.5, 0.5, 4.0, -0.725791, 0.301221, 0.841345),
]


@pytest.mark.parametrize(("mu", "sigma", "y", "log", "crps", "pit"), CASES)
def test_gaussian_rules(mu, sigma, y, log, crps, pit):
    assert gaussian_log_score(mu, sigma, y) == pytest.approx(log, abs=1e-6)
    assert gaussian_crps(mu, sigma, y) == pytest.approx(crps, abs=1e-6)
    assert gaussian_pit(mu, sigma, y) == pytest.approx(pit, abs=1e-6)


def test_bernoulli_log_score():
    assert bernoulli_log_score(0.8, True) == pytest.approx(math.log(0.8))
    assert bernoulli_log_score(0.8, False) == pytest.approx(math.log(0.2))
    assert bernoulli_log_score(1.0, False) == pytest.approx(math.log(1e-6))


def test_brier():
    assert brier(0.8, True) == pytest.approx(0.04)
    assert brier(0.8, False) == pytest.approx(0.64)


def test_categorical_log_score():
    probs = {"low": 0.2, "mid": 0.5, "high": 0.3}
    assert categorical_log_score(probs, "mid") == pytest.approx(math.log(0.5))
    assert categorical_log_score(probs, "rising") == pytest.approx(math.log(1e-6))


def test_sigma_zero_rejected():
    with pytest.raises(ValueError):
        gaussian_log_score(0.0, 0.0, 1.0)


def test_sigma_negative_rejected():
    with pytest.raises(ValueError):
        gaussian_crps(0.0, -1.0, 1.0)


def test_mu_nan_rejected():
    with pytest.raises(ValueError):
        gaussian_pit(float("nan"), 1.0, 1.0)


def test_p_out_of_range_rejected():
    with pytest.raises(ValueError):
        brier(1.5, True)


def test_probs_not_summing_to_one_rejected():
    with pytest.raises(ValueError):
        categorical_log_score({"low": 0.4, "mid": 0.5}, "mid")


def test_negative_probability_rejected():
    with pytest.raises(ValueError):
        categorical_log_score({"low": -0.1, "mid": 0.6, "high": 0.5}, "mid")


def test_scoring_does_not_import_numpy():
    code = "import sys, guna_engine.analysis.scoring; print('numpy' in sys.modules)"
    out = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, check=True)
    assert out.stdout.strip() == "False"
