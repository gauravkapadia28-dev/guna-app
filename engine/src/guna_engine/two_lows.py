"""Which of Vāta's two lows the logged signs point to: depletion or obstruction.

Caraka says Vāta is provoked either by tissue depletion (dhātukṣaya) or by obstruction
of its pathway (āvaraṇa) (Ca. Ci. 28.59), and the two are treated in opposite directions.
The depletion signs follow the signs of ojas depletion (Ca. Sū. 17.73). The signs and
lows are shipped in ``data/two_lows.json``. Which field stands for which sign, and every
threshold below, is our mapping: a classical prior under test (CLAUDE.md hard rule 6).

This only weighs the signs. It never decides whether he is in a low and never builds a
menu.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
import statistics
from dataclasses import asdict, dataclass
from datetime import UTC, datetime, timedelta
from importlib import resources
from typing import Any

from .coverage import InputReport, coverage, entry_count
from .store.store import Entry, StoreView

#: The signs are read from ``[at - WINDOW, at)``.
WINDOW = timedelta(hours=24)
#: Logged sign values run from 0 to this.
SIGN_MAX = 3
#: Days before the window that give the usual length of a night.
BASELINE_DAYS = 28
BASELINE_MIN_NIGHTS = 7
#: Hours beyond the usual night that make the oversleeping value 1.
OVERSLEEP_FULL_HOURS = 2.0
#: Known signs a low needs before it gets a score.
MIN_KNOWN_SIGNS = 2
#: Both scores below this: neither low.
NEITHER_BELOW = 0.2
#: A score at least this high can name a low ...
LABEL_MIN_SCORE = 0.33
#: ... when it leads the other by at least this much.
LABEL_MARGIN = 0.25
#: Absorbs float rounding, so a value exactly on a threshold counts as reaching it.
TOLERANCE = 1e-9
THRESHOLDS_MAPPING = "ours"

DEPLETION = "dhatu_kshaya"
OBSTRUCTION = "avarana"
INPUT_KINDS = ("low_signs", "body_signs", "sleep")
OVERSLEEPING = "oversleeping"
#: Sign id -> the entry kind whose field of the same name holds it.
LOGGED_SIGNS: dict[str, str] = {
    "fear": "low_signs",
    "weakness": "low_signs",
    "brooding": "low_signs",
    "dejection": "low_signs",
    "tired_but_wired": "low_signs",
    "fog": "low_signs",
    "slow_start": "low_signs",
    "dryness": "body_signs",
    "heaviness": "body_signs",
}


@dataclass(frozen=True)
class LowReading:
    """What the signs weigh toward at one moment, and what that rested on."""

    at: datetime
    label: str
    scores: dict[str, float | None]
    signs: list[dict[str, Any]]
    #: Informational, from the data, only for a depletion or obstruction label.
    correction_class: dict[str, Any] | None
    misread_cost: str | None
    thresholds_mapping: str
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        data = asdict(self)
        data["at"] = self.at.isoformat()
        return data


def _lows() -> list[dict[str, Any]]:
    text = resources.files("guna_engine.data").joinpath("two_lows.json").read_text("utf-8")
    lows: list[dict[str, Any]] = json.loads(text)["lows"]
    return lows


def _in_window(view: StoreView, kind: str, start: datetime, end: datetime) -> list[Entry]:
    """Live, confirmed entries in ``[start, end)``, counted as ``entry_count`` does."""
    return [
        e
        for e in view.current(kind, start, end)
        if e.occurred_start < end and (e.occurred_end > start or e.occurred_start >= start)
    ]


def _logged(entries: list[Entry], field: str) -> tuple[float | None, list[str]]:
    found = [(e.entry_id, e.payload[field]) for e in entries if e.payload.get(field) is not None]
    if not found:
        return None, []
    return max(value for _, value in found) / SIGN_MAX, [entry_id for entry_id, _ in found]


def _night(sleeps: list[Entry], start: datetime, end: datetime) -> tuple[float, str] | None:
    """Hours and entry id of the longest night's sleep that ends in ``[start, end)``.

    Naps are left out. Only a measured interval (``exact``, with a length) has a duration:
    a ``within_30min`` or ``part_of_day`` range says when it happened, not how long it
    lasted (ADR-003).
    """
    nights = [
        ((e.occurred_end - e.occurred_start) / timedelta(hours=1), e.entry_id)
        for e in sleeps
        if e.payload.get("nap") is not True
        and e.precision == "exact"
        and e.occurred_end > e.occurred_start
        and start <= e.occurred_end < end
    ]
    return max(nights, default=None)


def _oversleeping(view: StoreView, at: datetime) -> tuple[float | None, list[str]]:
    """How far the last night ran past his usual one; unknown without a usual one."""
    start = at - WINDOW
    first = start - timedelta(days=BASELINE_DAYS)
    sleeps = view.current("sleep", first, at)
    last = _night(sleeps, start, at)
    if last is None:
        return None, []
    day = timedelta(days=1)
    earlier = [
        night
        for number in range(BASELINE_DAYS)
        if (night := _night(sleeps, first + number * day, first + (number + 1) * day))
    ]
    if len(earlier) < BASELINE_MIN_NIGHTS:
        return None, []
    usual = statistics.median(hours for hours, _ in earlier)
    value = min(max((last[0] - usual) / OVERSLEEP_FULL_HOURS, 0.0), 1.0)
    return value, [last[1], *(entry_id for _, entry_id in earlier)]


def _score(values: list[float]) -> float | None:
    return statistics.fmean(values) if len(values) >= MIN_KNOWN_SIGNS else None


def _reaches(value: float, threshold: float) -> bool:
    return value >= threshold - TOLERANCE


def _label(depletion: float | None, obstruction: float | None) -> str:
    if depletion is None or obstruction is None:
        return "unclear"
    if not (_reaches(depletion, NEITHER_BELOW) or _reaches(obstruction, NEITHER_BELOW)):
        return "neither"
    if _reaches(depletion - obstruction, LABEL_MARGIN) and _reaches(depletion, LABEL_MIN_SCORE):
        return "depletion"
    if _reaches(obstruction - depletion, LABEL_MARGIN) and _reaches(obstruction, LABEL_MIN_SCORE):
        return "obstruction"
    if (
        _reaches(depletion, LABEL_MIN_SCORE)
        and _reaches(obstruction, LABEL_MIN_SCORE)
        and not _reaches(abs(depletion - obstruction), LABEL_MARGIN)
    ):
        return "mixed"
    return "unclear"


def classify_low(view: StoreView, at: datetime) -> LowReading:
    """Weigh depletion against obstruction signs (Ca. Ci. 28.59, Ca. Sū. 17.73) at ``at``.

    A classical prior under test, not a diagnosis. A sign with nothing to read it from is
    unknown, never zero (ADR-003).
    """
    if at.tzinfo is None or at.utcoffset() is None:
        raise ValueError("at must be timezone-aware")
    at = at.astimezone(UTC)
    start = at - WINDOW
    window = {kind: _in_window(view, kind, start, at) for kind in INPUT_KINDS}

    lows = {low["id"]: low for low in _lows()}
    signs: list[dict[str, Any]] = []
    for low_id, low in lows.items():
        for sign in low["signs"]:
            if sign["id"] == OVERSLEEPING:
                value, evidence = _oversleeping(view, at)
            else:
                value, evidence = _logged(window[LOGGED_SIGNS[sign["id"]]], sign["id"])
            signs.append(
                {
                    "id": sign["id"],
                    "low": low_id,
                    "value": value,
                    "evidence": evidence,
                    "mapping": sign["mapping"],
                }
            )

    scores = {
        low_id: _score([s["value"] for s in signs if s["low"] == low_id and s["value"] is not None])
        for low_id in lows
    }
    label = _label(scores[DEPLETION], scores[OBSTRUCTION])
    named = {"depletion": DEPLETION, "obstruction": OBSTRUCTION}.get(label)
    report = InputReport.build(
        {kind: coverage(view, kind, start, at, []) for kind in INPUT_KINDS},
        {kind: sorted({e.source for e in entries}) for kind, entries in window.items()},
        confidence=sum(s["value"] is not None for s in signs) / len(signs),
        entries={kind: entry_count(view, kind, start, at) for kind in INPUT_KINDS},
    )
    return LowReading(
        at=at,
        label=label,
        scores=scores,
        signs=signs,
        correction_class=lows[named]["correction_class"] if named else None,
        misread_cost=lows[named]["misread_cost"] if named else None,
        thresholds_mapping=THRESHOLDS_MAPPING,
        input_report=report,
    )
