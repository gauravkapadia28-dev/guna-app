"""The agni estimate: which of the four states of digestion the logged signs point to.

The texts name four states: sama (balanced), tīkṣṇa (sharp), manda (slow) and viṣama
(irregular), tied to pitta, kapha and vāta (A.H. Sū. 1.8; Ca. Vi. 6.12). The four states
and their doṣa links are classical. Which logged field stands for which sign, the weights,
the window and every threshold are ours, shipped in ``data/agni.json``: priors to test
(CLAUDE.md hard rule 6; ADR-011 §1-3). Sama has no signs of its own: it is the reading when
enough signs are known and none points anywhere.

This only reads signs. It never decides a meal is allowed and never builds a menu.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
import statistics
from collections.abc import Callable
from dataclasses import asdict, dataclass
from datetime import UTC, datetime, timedelta
from importlib import resources
from typing import Any

from .coverage import InputReport, MissingInput, UsedInput, coverage, covered_fraction
from .pack import baseline_agni
from .store.store import Entry, StoreView

DEVIANT = ("tikshna", "manda", "vishama")
INPUT_KINDS = ("food", "food_after", "bowel", "body_signs")
#: Absorbs float rounding, so a value exactly on a threshold counts as reaching it.
TOLERANCE = 1e-9
#: Hunger or appetite above this reads as sharp ...
HUNGER_FLOOR = 2.0
#: ... and below this as slow (both logged 0 to 3).
SLOW_CEILING = 1.0
#: Hunger SD that gives full viṣama evidence.
SWING_SD = 1.5
BLOATING_MAX = 3.0
#: A meal this soon after the last one, still hungry, counts as quick hunger.
QUICK_SINCE = ("under_1h", "1h_to_3h")
QUICK_HUNGER_MIN = 2
HEAVY_EFFECTS = ("heavy", "sleepy")
HARD_BRISTOL = 2
LOOSE_BRISTOL = 6

#: Sign id -> (entry kind, field) it is read from, for the missing list.
SIGN_SOURCE: dict[str, tuple[str, str]] = {
    "hunger_high": ("food", "hunger_before"),
    "hunger_low": ("food", "hunger_before"),
    "hunger_swings": ("food", "hunger_before"),
    "not_digested": ("food", "previous_digested"),
    "quick_hunger": ("food", "since_last_meal"),
    "heavy_after": ("food_after", "effects"),
    "bloated_after": ("food_after", "effects"),
    "hard_or_gas": ("bowel", "bristol"),
    "loose": ("bowel", "bristol"),
    "appetite": ("body_signs", "appetite"),
    "bloating": ("body_signs", "bloating"),
}

Window = dict[str, list[Entry]]
#: A reader returns ``(value, evidence by state, entries used)``; value None: nothing to read.
Reading = tuple[float | None, dict[str, float], int]


@dataclass(frozen=True)
class AgniReading:
    """What the logged signs weigh toward at one moment, and what that rested on."""

    at: datetime
    label: str
    strong: bool | None
    scores: dict[str, float | None]
    signs: list[dict[str, Any]]
    #: His usual state from the personal pack, or None when unset.
    baseline: str | None
    thresholds_mapping: str
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        data = asdict(self)
        data["at"] = self.at.isoformat()
        return data


def agni_data() -> dict[str, Any]:
    """The shipped ``agni.json``."""
    text = resources.files("guna_engine.data").joinpath("agni.json").read_text("utf-8")
    data: dict[str, Any] = json.loads(text)
    return data


def _clip(value: float) -> float:
    return min(max(value, 0.0), 1.0)


def _reaches(value: float, threshold: float) -> bool:
    return value >= threshold - TOLERANCE


def _share(flags: list[bool]) -> float:
    return sum(flags) / len(flags)


def _hungers(window: Window) -> list[int]:
    return [
        e.payload["hunger_before"]
        for e in window["food"]
        if e.payload.get("hunger_before") is not None
    ]


def _hunger_high(window: Window) -> Reading:
    values = _hungers(window)
    if not values:
        return None, {}, 0
    mean = statistics.fmean(values)
    return mean, {"tikshna": _clip(mean - HUNGER_FLOOR)}, len(values)


def _hunger_low(window: Window) -> Reading:
    values = _hungers(window)
    if not values:
        return None, {}, 0
    mean = statistics.fmean(values)
    return mean, {"manda": _clip(SLOW_CEILING - mean)}, len(values)


def _hunger_swings(window: Window) -> Reading:
    values = _hungers(window)
    if not values:
        return None, {}, 0
    sd = statistics.pstdev(values)
    return sd, {"vishama": _clip(sd / SWING_SD)}, len(values)


def _not_digested(window: Window) -> Reading:
    answers = [
        e.payload["previous_digested"]
        for e in window["food"]
        if e.payload.get("previous_digested") in ("yes", "not_yet")
    ]
    if not answers:
        return None, {}, 0
    share = _share([a == "not_yet" for a in answers])
    return share, {"manda": share}, len(answers)


def _quick_hunger(window: Window) -> Reading:
    meals = [
        e
        for e in window["food"]
        if e.payload.get("since_last_meal") is not None
        and e.payload.get("hunger_before") is not None
    ]
    if not meals:
        return None, {}, 0
    share = _share(
        [
            e.payload["since_last_meal"] in QUICK_SINCE
            and e.payload["hunger_before"] >= QUICK_HUNGER_MIN
            for e in meals
        ]
    )
    return share, {"tikshna": share}, len(meals)


def _after_effects(window: Window) -> list[list[str]]:
    return [e.payload["effects"] for e in window["food_after"] if e.payload.get("effects")]


def _heavy_after(window: Window) -> Reading:
    rated = _after_effects(window)
    if not rated:
        return None, {}, 0
    share = _share([any(x in HEAVY_EFFECTS for x in effects) for effects in rated])
    return share, {"manda": share}, len(rated)


def _bloated_after(window: Window) -> Reading:
    rated = _after_effects(window)
    if not rated:
        return None, {}, 0
    share = _share(["bloated" in effects for effects in rated])
    return share, {"vishama": share}, len(rated)


def _movements(window: Window) -> list[Entry]:
    """The bowel entries that say something about the stool or gas; an attempt alone doesn't."""
    signs = ("bristol", "strain", "gas")
    return [e for e in window["bowel"] if any(e.payload.get(s) is not None for s in signs)]


def _hard_or_gas(window: Window) -> Reading:
    bowels = _movements(window)
    if not bowels:
        return None, {}, 0
    share = _share(
        [
            (e.payload.get("bristol") is not None and e.payload["bristol"] <= HARD_BRISTOL)
            or e.payload.get("strain") is True
            or e.payload.get("gas") is True
            for e in bowels
        ]
    )
    return share, {"vishama": share}, len(bowels)


def _loose(window: Window) -> Reading:
    scales = [e.payload["bristol"] for e in window["bowel"] if e.payload.get("bristol") is not None]
    if not scales:
        return None, {}, 0
    share = _share([b >= LOOSE_BRISTOL for b in scales])
    return share, {"tikshna": share}, len(scales)


def _body(window: Window, field: str) -> list[int]:
    return [e.payload[field] for e in window["body_signs"] if e.payload.get(field) is not None]


def _appetite(window: Window) -> Reading:
    values = _body(window, "appetite")
    if not values:
        return None, {}, 0
    mean = statistics.fmean(values)
    evidence = {"tikshna": _clip(mean - HUNGER_FLOOR), "manda": _clip(SLOW_CEILING - mean)}
    return mean, evidence, len(values)


def _bloating(window: Window) -> Reading:
    values = _body(window, "bloating")
    if not values:
        return None, {}, 0
    mean = statistics.fmean(values)
    return mean, {"vishama": _clip(mean / BLOATING_MAX)}, len(values)


READERS: dict[str, Callable[[Window], Reading]] = {
    "hunger_high": _hunger_high,
    "hunger_low": _hunger_low,
    "hunger_swings": _hunger_swings,
    "not_digested": _not_digested,
    "quick_hunger": _quick_hunger,
    "heavy_after": _heavy_after,
    "bloated_after": _bloated_after,
    "hard_or_gas": _hard_or_gas,
    "loose": _loose,
    "appetite": _appetite,
    "bloating": _bloating,
}


def _window(view: StoreView, kind: str, start: datetime, end: datetime) -> list[Entry]:
    """Live, confirmed, non-back-filled entries that start in ``[start, end)``."""
    return [
        e
        for e in view.current(kind, start, end)
        if start <= e.occurred_start < end and not e.backfilled
    ]


def _read_signs(window: Window, defs: list[dict[str, Any]]) -> list[dict[str, Any]]:
    signs: list[dict[str, Any]] = []
    for sign in defs:
        value, evidence, count = READERS[sign["id"]](window)
        known = value is not None and count >= sign["min_entries"]
        signs.append(
            {
                "id": sign["id"],
                "value": value if known else None,
                "evidence": (
                    {s: v for s, v in evidence.items() if s in sign["states"]} if known else {}
                ),
                "entries": count,
                "known": known,
            }
        )
    return signs


def _scores(
    signs: list[dict[str, Any]], weights: dict[str, float], baseline: str | None, weight: float
) -> dict[str, float | None]:
    """Weighted mean of each deviant state's evidence; None without a known sign for it.

    His usual state joins as evidence 1.0 at ``weight``, but only for a state that already
    has a known sign: a stored belief never stands in for data (ADR-011 Rejected).
    """
    scores: dict[str, float | None] = {}
    for state in DEVIANT:
        pairs = [
            (s["evidence"][state], weights[s["id"]])
            for s in signs
            if s["known"] and state in s["evidence"]
        ]
        if pairs and baseline == state:
            pairs.append((1.0, weight))
        total = sum(w for _, w in pairs)
        scores[state] = sum(v * w for v, w in pairs) / total if total > 0 else None
    return scores


def _label(scores: dict[str, float | None], known: int, thresholds: dict[str, Any]) -> str:
    if known < thresholds["min_known_signs"]:
        return "unknown"
    ranked = sorted(((s or 0.0, state) for state, s in scores.items()), reverse=True)
    (top, state), (second, _) = ranked[0], ranked[1]
    if (
        scores[state] is not None
        and _reaches(top, thresholds["label_min_score"])
        and _reaches(top - second, thresholds["label_margin"])
    ):
        return str(state)
    if all(s < thresholds["sama_below"] - TOLERANCE for s in scores.values() if s is not None):
        return "sama"
    return "mixed"


def _report(
    view: StoreView,
    window: Window,
    signs: list[dict[str, Any]],
    span: tuple[datetime, datetime],
    label: str,
) -> InputReport:
    """Kinds that gave a known sign; each unknown sign's ``kind.field`` once (ADR-011 §2)."""
    start, at = span
    known_kinds = {SIGN_SOURCE[s["id"]][0] for s in signs if s["known"]}
    used = [
        UsedInput(
            kind,
            sorted({e.source for e in window[kind]}),
            covered_fraction(coverage(view, kind, start, at, [])),
        )
        for kind in INPUT_KINDS
        if kind in known_kinds
    ]
    missing: list[MissingInput] = []
    seen: set[str] = set()
    for sign in signs:
        if sign["known"]:
            continue
        kind, field = SIGN_SOURCE[sign["id"]]
        signal = f"{kind}.{field}"  # signs read from one field share its signal
        if signal not in seen:
            seen.add(signal)
            missing.append(MissingInput(signal, "not_logged", 0.0))
    known = sum(s["known"] for s in signs)
    basis = "prior" if label == "unknown" else "data"
    return InputReport(used, missing, known / len(signs), basis)


def agni_estimate(view: StoreView, at: datetime) -> AgniReading:
    """Weigh the logged signs of digestion over the 7 days before ``at`` (A.H. Sū. 1.8).

    A classical prior under test, not a diagnosis. A sign with too few entries is unknown,
    never zero (ADR-003). His usual state from the pack adds half-weight evidence but never
    counts toward the known-sign minimum (ADR-011 §3).
    """
    if at.tzinfo is None or at.utcoffset() is None:
        raise ValueError("at must be timezone-aware")
    at = at.astimezone(UTC)
    data = agni_data()
    thresholds = data["thresholds"]
    start = at - timedelta(days=data["window_days"])
    window = {kind: _window(view, kind, start, at) for kind in INPUT_KINDS}
    signs = _read_signs(window, data["signs"])
    baseline = baseline_agni(view)
    weights = {s["id"]: float(s["weight"]) for s in data["signs"]}
    scores = _scores(
        signs, weights, baseline if baseline in DEVIANT else None, thresholds["baseline_weight"]
    )
    label = _label(scores, sum(s["known"] for s in signs), thresholds)
    return AgniReading(
        at=at,
        label=label,
        strong=data["strong"].get(label),
        scores=scores,
        signs=signs,
        baseline=baseline,
        thresholds_mapping=thresholds["mapping"],
        input_report=_report(view, window, signs, (start, at), label),
    )
