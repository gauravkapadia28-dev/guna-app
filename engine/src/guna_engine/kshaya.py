"""Read signs of a doṣa running low (ADR-013 §3).

Caraka describes normal doṣa functions and how their decrease may show up
(Ca. Sū. 18.49–52, also 17.62). The app's pieces and thresholds are our mapping:
a prior to test, not a diagnosis or a recommendation.
"""

from __future__ import annotations

import json
import statistics
from dataclasses import asdict, dataclass
from datetime import UTC, datetime, timedelta
from importlib import resources
from typing import Any

from . import agni, pack
from .coverage import InputReport, MissingInput, UsedInput
from .store import Entry, StoreView

_AGNI_FIELD = "agni.manda"
_AGNI_VALUES = {"manda": 1.0, "sama": 0.0, "tikshna": 0.0, "vishama": 0.0}


@dataclass(frozen=True)
class _Piece:
    id: str
    value: float | None
    known: bool


@dataclass(frozen=True)
class _Dosha:
    label: str
    score: float | None
    basis: str | None
    pieces: list[_Piece]


@dataclass(frozen=True)
class KshayaReading:
    """Each doṣa's reading at one instant and the inputs it rested on."""

    at: datetime
    doshas: dict[str, _Dosha]
    low: list[str]
    thresholds_mapping: str
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """Return a JSON-ready copy, with the instant expressed in UTC."""
        data = asdict(self)
        data["at"] = self.at.isoformat().replace("+00:00", "Z")
        return data


@dataclass(frozen=True)
class _WindowView:
    """Restrict entry reads for both direct pieces and the agni estimate."""

    view: StoreView
    start: datetime
    end: datetime

    def __getattr__(self, name: str) -> Any:
        # Keep the underlying view's profile and other read methods available to agni.
        return getattr(self.view, name)

    def current(
        self, kind: str | None = None, start: datetime | None = None, end: datetime | None = None
    ) -> list[Entry]:
        first = self.start if start is None else max(self.start, start)
        last = self.end if end is None else min(self.end, end)
        if first >= last:
            return []
        return [
            e
            for e in self.view.current(kind, first, last)
            if first <= e.occurred_start < last
            and e.confirmed
            and not e.retracted
            and not e.backfilled
            and e.precision != "day_span"
        ]


def _logged_value(signal: str, cutoff: str, mean: float) -> float:
    if cutoff and mean > int(cutoff):
        return 0.0
    if signal == "mood_moment.energy":
        value = (-mean - 1) / 2
    elif signal == "body_signs.appetite":
        value = 1 - mean
    elif signal == "body_signs.thermal":
        value = -mean / 3
    else:
        value = mean / 3
    return min(max(value, 0.0), 1.0)


def _label(score: float | None, known: int, thresholds: dict[str, Any]) -> str:
    if score is None or known < thresholds["min_known"]:
        return "unknown"
    if score >= thresholds["low_min"]:
        return "low"
    if score < thresholds["not_low_below"]:
        return "not_low"
    return "unknown"


def kshaya_reading(view: StoreView, at: datetime) -> KshayaReading:
    """Read doṣas running low from recent signs and the optional pack baseline."""
    if at.tzinfo is None or at.utcoffset() is None:
        raise ValueError("at must be timezone-aware")
    at = at.astimezone(UTC)
    text = resources.files("guna_engine.data").joinpath("kshaya.json").read_text("utf-8")
    data = json.loads(text)
    thresholds = data["thresholds"]
    days = thresholds["window_days"]
    start = at - timedelta(days=days)
    window = _WindowView(view, start, at)
    digestion = agni.agni_estimate(window, at)
    baseline = set(pack.baseline_low_doshas(view))

    entries: dict[str, list[Entry]] = {}
    pieces: dict[str, list[_Piece]] = {dosha: [] for dosha in data["functions"]}
    used: list[UsedInput] = []
    missing: list[MissingInput] = []
    for spec in data["app_pieces"]:
        signal, _, cutoff = spec["field"].partition("<=")
        if signal == _AGNI_FIELD:
            signal = "agni.label"
            value = _AGNI_VALUES.get(digestion.label)
            if value is not None:
                used.extend(digestion.input_report.used)
        else:
            kind, field = signal.split(".")
            if kind not in entries:
                entries[kind] = window.current(kind)
            rows = [e for e in entries[kind] if e.payload.get(field) is not None]
            value = None
            if rows:
                mean = statistics.fmean(e.payload[field] for e in rows)
                value = _logged_value(signal, cutoff, mean)
                sources = sorted({e.source for e in rows})
                days_used = len({(e.occurred_start - start).days for e in rows})
                used.append(UsedInput(signal, sources, days_used / days))
        if value is None:
            missing.append(MissingInput(signal, "not_logged", 0.0))
        pieces[spec["dosha"]].append(_Piece(spec["reads"], value, value is not None))

    doshas: dict[str, _Dosha] = {}
    baseline_used = False
    for dosha, group in pieces.items():
        values = [piece.value for piece in group if piece.value is not None]
        score = statistics.fmean(values) if values else None
        label = _label(score, len(values), thresholds)
        basis = None if label == "unknown" else "signs"
        if dosha in baseline and label != "not_low":
            baseline_used |= label != "low"
            label, basis = "low", "baseline"
        doshas[dosha] = _Dosha(label, score, basis, group)

    if baseline_used:
        used.append(UsedInput("pack.baseline", ["import"], 1.0))
    report = InputReport(
        used,
        missing,
        1 - len(missing) / len(data["app_pieces"]),
        "data" if any(d.score is not None for d in doshas.values()) else "prior",
    )
    return KshayaReading(
        at, doshas, [d for d in doshas if doshas[d].label == "low"], thresholds["mapping"], report
    )
