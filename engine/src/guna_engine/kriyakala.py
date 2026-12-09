"""Signs of accumulation (sañcaya), the first kriyākāla stage, per doṣa.

Suśruta's six stages run from accumulation to complication (Su. Sū. 21.36), and the
treatment window is the first. Its signs are listed in Su. Sū. 21 and shipped in
``data/kriyakala.json``. Which entry field stands for which sign, and every threshold
below, is our mapping. These are classical priors under test (CLAUDE.md hard rule 6):
a flag is something to watch, never a diagnosis.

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
WINDOW = timedelta(hours=72)
#: Cravings are compared with his own values in ``[at - BASELINE_START, at - WINDOW)``.
BASELINE_START = timedelta(days=31)
BASELINE_MIN_VALUES = 5
#: A craving direction counts when the window mean is at least this far from neutral ...
CRAVING_MIN_LEVEL = 1.0
#: ... and at least this much further toward that side than the baseline median.
CRAVING_MIN_SHIFT = 1.0
#: Present signs needed to flag a doṣa as ``watch``.
WATCH_PRESENT = 2
#: Known signs needed to call a doṣa ``quiet``.
QUIET_KNOWN = 2

DOSHAS = ("vata", "pitta", "kapha")
INPUT_KINDS = ("body_signs", "mood_moment", "cravings")
FIELD_MAPPING = "ours"


@dataclass(frozen=True)
class _Direct:
    """A sign read from one field: present when the extreme value reaches ``threshold``."""

    kind: str
    field: str
    #: +1: present when the window's maximum is >= threshold; -1: minimum <= threshold.
    side: int
    threshold: int


#: Sign id -> the field that stands for it. None: nothing asks for this sign yet.
DIRECT_SIGNS: dict[str, _Direct | None] = {
    "stiff_full_abdomen": _Direct("body_signs", "bloating", 1, 2),
    "yellowish_tinge": None,
    "low_warmth": _Direct("body_signs", "thermal", -1, -2),
    "heavy_limbs": _Direct("body_signs", "heaviness", 1, 2),
    "lassitude": _Direct("mood_moment", "energy", -1, -2),
}

AVERSION_SIGN = "aversion_to_causes"

#: (cravings field, craving side, quality he is averse to, doṣas carrying that quality).
#: ``company_solitude`` is not read.
AVERSIONS: tuple[tuple[str, int, str, tuple[str, ...]], ...] = (
    ("warm_cool", -1, "cold", ("vata", "kapha")),
    ("warm_cool", 1, "hot", ("pitta",)),
    ("heavy_light", -1, "light", ("vata",)),
    ("heavy_light", 1, "heavy", ("kapha",)),
    ("oily_dry", -1, "dry", ("vata",)),
    ("oily_dry", 1, "unctuous", ("kapha",)),
    ("still_moving", -1, "mobile", ("vata", "pitta")),
    ("still_moving", 1, "stable", ("kapha",)),
)


def body_sign_fields(dosha: str) -> tuple[tuple[str, int], ...]:
    """The ``body_signs`` fields read for ``dosha``'s signs, as ``(field, side)`` pairs.

    ``side`` +1: a high value counts (``heaviness``); -1: a low one (``thermal``). The same
    table ``sanchaya_signs`` reads; the mapping is ours (``FIELD_MAPPING``).
    """
    return tuple(
        (rule.field, rule.side)
        for sign in _sign_table()
        if sign["dosha"] == dosha
        if (rule := DIRECT_SIGNS.get(sign["id"])) is not None and rule.kind == "body_signs"
    )


@dataclass(frozen=True)
class SanchayaReading:
    """The signs of accumulation per doṣa at one moment, and what they rested on."""

    at: datetime
    doshas: dict[str, dict[str, Any]]
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        data = asdict(self)
        data["at"] = self.at.isoformat()
        return data


def _sign_table() -> list[dict[str, Any]]:
    text = resources.files("guna_engine.data").joinpath("kriyakala.json").read_text("utf-8")
    signs: list[dict[str, Any]] = json.loads(text)["sanchaya_signs"]
    return signs


def _in_window(view: StoreView, kind: str, start: datetime, end: datetime) -> list[Entry]:
    """Live, confirmed entries in ``[start, end)``, counted as ``entry_count`` does."""
    return [
        e
        for e in view.current(kind, start, end)
        if e.occurred_start < end and (e.occurred_end > start or e.occurred_start >= start)
    ]


def _values(entries: list[Entry], field: str) -> list[tuple[str, int]]:
    return [(e.entry_id, e.payload[field]) for e in entries if e.payload.get(field) is not None]


def _read_direct(rule: _Direct | None, window: dict[str, list[Entry]]) -> dict[str, Any]:
    if rule is None:
        return {"status": "unknown", "evidence": [], "reason": "not_asked"}
    found = _values(window[rule.kind], rule.field)
    if not found:
        return {"status": "unknown", "evidence": [], "reason": "not_logged"}
    # Multiplying by ``side`` turns "minimum <= threshold" into the same test as the maximum.
    present = max(value * rule.side for _, value in found) >= rule.threshold * rule.side
    evidence = [{"entry_id": i, "field": rule.field, "value": v} for i, v in found]
    return {"status": "present" if present else "absent", "evidence": evidence, "reason": None}


def _read_aversion(dosha: str, window: list[Entry], baseline: list[Entry]) -> dict[str, Any]:
    """A *new* aversion: the window leans further to one side than his own baseline."""
    known = present = short = False
    evidence: dict[tuple[str, str], dict[str, Any]] = {}
    for field, side, _quality, doshas in AVERSIONS:
        if dosha not in doshas:
            continue
        recent, earlier = _values(window, field), _values(baseline, field)
        if not recent:
            continue
        if len(earlier) < BASELINE_MIN_VALUES:
            short = True
            continue
        known = True
        mean = statistics.fmean(v for _, v in recent)
        usual = statistics.median(v for _, v in earlier)
        if mean * side >= CRAVING_MIN_LEVEL and (mean - usual) * side >= CRAVING_MIN_SHIFT:
            present = True
        for part, found in (("window", recent), ("baseline", earlier)):
            for entry_id, value in found:
                evidence[entry_id, field] = {
                    "entry_id": entry_id,
                    "field": field,
                    "value": value,
                    "part": part,
                }
    if known:
        status, reason = "present" if present else "absent", None
    else:
        status, reason = "unknown", "short_baseline" if short else "not_logged"
    return {"status": status, "evidence": list(evidence.values()), "reason": reason}


def _flag(present: int, known: int) -> str:
    if present >= WATCH_PRESENT:
        return "watch"
    return "quiet" if known >= QUIET_KNOWN else "unknown"


def sanchaya_signs(view: StoreView, at: datetime) -> SanchayaReading:
    """Read the signs of accumulation (Su. Sū. 21) per doṣa in the 72 hours before ``at``.

    A classical prior under test, not a diagnosis. A sign with nothing to read it from
    is ``unknown``, never ``absent`` (ADR-003).
    """
    if at.tzinfo is None or at.utcoffset() is None:
        raise ValueError("at must be timezone-aware")
    at = at.astimezone(UTC)
    start = at - WINDOW
    window = {kind: _in_window(view, kind, start, at) for kind in INPUT_KINDS}
    recent_ids = {e.entry_id for e in window["cravings"]}
    baseline = [
        e
        for e in _in_window(view, "cravings", at - BASELINE_START, start)
        if e.entry_id not in recent_ids
    ]

    doshas: dict[str, dict[str, Any]] = {}
    for dosha in DOSHAS:
        signs = []
        for sign in _sign_table():
            if sign["id"] == AVERSION_SIGN:
                reading = _read_aversion(dosha, window["cravings"], baseline)
            elif sign["dosha"] == dosha:
                reading = _read_direct(DIRECT_SIGNS[sign["id"]], window)
            else:
                continue
            signs.append(
                {
                    "id": sign["id"],
                    **reading,
                    "dosha_mapping": sign["dosha_mapping"],
                    "field_mapping": FIELD_MAPPING,
                    "source": sign["source"],
                }
            )
        present = sum(s["status"] == "present" for s in signs)
        known = sum(s["status"] != "unknown" for s in signs)
        doshas[dosha] = {
            "signs": signs,
            "present": present,
            "known": known,
            "flag": _flag(present, known),
        }

    total = sum(len(d["signs"]) for d in doshas.values())
    report = InputReport.build(
        {kind: coverage(view, kind, start, at, []) for kind in INPUT_KINDS},
        {kind: sorted({e.source for e in entries}) for kind, entries in window.items()},
        confidence=sum(d["known"] for d in doshas.values()) / total,
        entries={kind: entry_count(view, kind, start, at) for kind in INPUT_KINDS},
    )
    return SanchayaReading(at, doshas, report)
