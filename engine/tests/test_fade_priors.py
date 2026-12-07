"""The modern fade-time priors data file (ADR-005 §5, #123)."""

from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "data" / "modern" / "fade_priors.json"
COPY = ROOT / "engine" / "src" / "guna_engine" / "data" / "fade_priors.json"
KEYS = {
    "input",
    "fade_class",
    "basis",
    "median_hours",
    "low_hours",
    "high_hours",
    "derivation",
    "sources",
}


def _data() -> dict:
    return json.loads(SOURCE.read_text(encoding="utf-8"))


def test_file_loads_with_version_and_approval() -> None:
    data = _data()
    assert data["version"] == 1
    assert data["approved"].strip()


def test_exactly_the_four_agreed_inputs() -> None:
    inputs = [p["input"] for p in _data()["priors"]]
    assert sorted(inputs) == ["alcohol", "bright_light", "caffeine", "sleep_loss"]


def test_every_prior_is_a_modern_effect_prior() -> None:
    for prior in _data()["priors"]:
        assert prior["fade_class"] == "effect", prior["input"]
        assert prior["basis"] == "modern", prior["input"]


def test_low_median_high_are_ordered() -> None:
    for prior in _data()["priors"]:
        assert 0 < prior["low_hours"] < prior["median_hours"] < prior["high_hours"], prior["input"]


def test_every_prior_has_https_sources() -> None:
    for prior in _data()["priors"]:
        assert prior["sources"], prior["input"]
        for source in prior["sources"]:
            assert source["url"].startswith("https://"), prior["input"]


def test_package_copy_is_identical() -> None:
    assert SOURCE.read_bytes() == COPY.read_bytes()


def test_each_prior_has_exactly_the_expected_keys() -> None:
    for prior in _data()["priors"]:
        assert set(prior) == KEYS, prior["input"]
