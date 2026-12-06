"""Checks the crisis phrase list and its matcher cases (CLAUDE.md hard rule 5).

The list is this app's own, not classical. The reference matcher here is only
a test oracle for the data; the production matcher is written separately.
"""

import json
import re
from pathlib import Path

DATA = Path(__file__).resolve().parents[2] / "data" / "safety"


def _normalise(text: str) -> str:
    return re.sub(r"[^a-z]+", " ", text.lower()).strip()


def _matches(text: str, phrase: str) -> bool:
    return " " + phrase + " " in " " + _normalise(text) + " "


def _load(name: str) -> dict:
    return json.loads((DATA / name).read_text(encoding="utf-8"))


def test_phrase_file_loads_with_version_one() -> None:
    assert _load("crisis_phrases.json")["version"] == 1


def test_there_are_30_unique_phrases() -> None:
    phrases = _load("crisis_phrases.json")["phrases"]
    assert len(phrases) == 30
    assert len(set(phrases)) == 30


def test_each_phrase_is_already_normalised() -> None:
    for phrase in _load("crisis_phrases.json")["phrases"]:
        assert phrase == _normalise(phrase), phrase


def test_case_file_loads_with_version_one() -> None:
    assert _load("crisis_cases.json")["version"] == 1


def test_there_are_16_well_formed_cases() -> None:
    cases = _load("crisis_cases.json")["cases"]
    assert len(cases) == 16
    for case in cases:
        assert isinstance(case["text"], str)
        assert isinstance(case["expected"], bool)


def test_reference_matcher_gives_expected_result_for_every_case() -> None:
    phrases = _load("crisis_phrases.json")["phrases"]
    for case in _load("crisis_cases.json")["cases"]:
        got = any(_matches(case["text"], p) for p in phrases)
        assert got is case["expected"], case["text"]
