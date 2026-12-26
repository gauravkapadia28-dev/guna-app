"""The guṇa reading: rajas and tamas as the mind's doṣas, and the body doṣa channels.

Rajas and tamas are the mind's own doṣas, sattva the balanced mind (Ca. Sū. 1.57;
A.H. Sū. 1.21). Body doṣas show through the mind as well, so the reading also scores the
vāta, pitta and kapha channels from the same window (ADR-012 §3-4). Which field stands for
which sign, and every threshold, is our mapping: a classical prior under test
(CLAUDE.md hard rule 6). The thresholds ship in ``data/mahagunas.json``.

This only weighs the signs. It never decides a state, offers a measure or loosens a gate.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
import statistics
from collections.abc import Callable
from dataclasses import asdict, dataclass, replace
from datetime import UTC, datetime, timedelta
from importlib import resources
from typing import Any

from .coverage import InputReport, MissingInput, coverage, entry_count
from .sleep_bouts import sleep_awakenings
from .store.store import Entry, StoreView

#: Logged sign values run from 0 to this.
SIGN_MAX = 3
#: Absorbs float rounding, so a value exactly on a threshold counts as reaching it.
TOLERANCE = 1e-9

GUNAS = ("rajas", "tamas")
CHANNELS = ("vata", "pitta", "kapha")
#: Tie order for the candidates (ADR-012 §4).
CHANNEL_ORDER = CHANNELS
INPUT_KINDS = ("mind", "low_signs", "body_signs", "bowel", "sleep")
ABOUT_SOMETHING = "about_something"
ABOUT_NOTHING = "about_nothing"
REASON = "not_logged"


@dataclass(frozen=True)
class Thresholds:
    """The numbers of the reading, from ``mahagunas.json`` (all ours)."""

    window: timedelta
    min_known_pieces: int
    guna_label_min: float
    sattva_below: float
    channel_min: float
    pitta_label_min: float
    racing_min: int
    mapping: str


def thresholds() -> Thresholds:
    """The thresholds shipped in ``data/mahagunas.json``."""
    text = resources.files("guna_engine.data").joinpath("mahagunas.json").read_text("utf-8")
    t = json.loads(text)["thresholds"]
    return Thresholds(
        window=timedelta(hours=t["window_hours"]),
        min_known_pieces=t["min_known_pieces"],
        guna_label_min=t["guna_label_min"],
        sattva_below=t["sattva_below"],
        channel_min=t["channel_min"],
        pitta_label_min=t["pitta_label_min"],
        racing_min=t["racing_min"],
        mapping=t["mapping"],
    )


@dataclass(frozen=True)
class GunaReading:
    """What the logged signs weigh toward at one moment, and what that rested on."""

    at: datetime
    label: str
    mind: dict[str, Any]
    channels: dict[str, float | None]
    candidates: list[str]
    pieces: list[dict[str, Any]]
    thresholds_mapping: str
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        data = asdict(self)
        data["at"] = self.at.isoformat()
        return data


@dataclass(frozen=True)
class _Piece:
    id: str
    counts_toward: str
    value: float | None
    #: ``kind.field`` names this piece reads, so a field two pieces share counts once.
    fields: tuple[str, ...]


def _unit(value: float) -> float:
    return min(max(value / SIGN_MAX, 0.0), 1.0)


def _latest(entries: list[Entry], field: str) -> int | float | str | None:
    """The value of ``field`` in the latest entry that logged it, else ``None``."""
    found = [e for e in entries if e.payload.get(field) is not None]
    if not found:
        return None
    return max(found, key=lambda e: (e.occurred_start, e.entry_id)).payload[field]


def _window(view: StoreView, kind: str, start: datetime, end: datetime) -> list[Entry]:
    """Confirmed, live, non-span, not back-filled entries starting in ``[start, end)``."""
    return [
        e
        for e in view.current(kind, start, end)
        if e.precision != "day_span" and not e.backfilled and start <= e.occurred_start < end
    ]


def _scaled(entries: list[Entry], field: str) -> float | None:
    value = _latest(entries, field)
    return None if value is None else _unit(float(value))


def _flag(known: bool, hit: bool) -> float | None:
    return None if not known else (1.0 if hit else 0.0)


def _pieces(window: dict[str, list[Entry]]) -> list[_Piece]:
    mind, low, body = window["mind"], window["low_signs"], window["body_signs"]
    bowel, sleeps = window["bowel"], window["sleep"]
    racing = _scaled(mind, "racing")
    obj = _latest(mind, "racing_object")
    racing_fields = ("mind.racing", "mind.racing_object")
    # Racing needs its object to say whose piece it is; "unsure" or none leaves both unknown.
    r_something = racing if obj == ABOUT_SOMETHING else None
    r_nothing = racing if obj == ABOUT_NOTHING else None
    thermal = _latest(body, "thermal")
    cold = None if thermal is None else _unit(max(-float(thermal), 0.0))
    hot = None if thermal is None else _unit(max(float(thermal), 0.0))
    bristols = [e.payload["bristol"] for e in bowel if e.payload.get("bristol") is not None]
    gases = [e.payload["gas"] for e in bowel if e.payload.get("gas") is not None]
    dry_bowel = any(g is True for g in gases) or any(b <= 2 for b in bristols)
    loose = any(b >= 6 for b in bristols)
    counts = [n for e in sleeps if (n := sleep_awakenings(e)) is not None]
    return [
        _Piece("rajas.wanting", "rajas", _scaled(mind, "wanting"), ("mind.wanting",)),
        _Piece("rajas.irritation", "rajas", _scaled(mind, "irritation"), ("mind.irritation",)),
        _Piece("rajas.racing", "rajas", r_something, racing_fields),
        _Piece("tamas.inertia", "tamas", _scaled(mind, "inertia"), ("mind.inertia",)),
        _Piece("tamas.fog", "tamas", _scaled(low, "fog"), ("low_signs.fog",)),
        _Piece("tamas.slow_start", "tamas", _scaled(low, "slow_start"), ("low_signs.slow_start",)),
        _Piece("vata.dryness", "vata", _scaled(body, "dryness"), ("body_signs.dryness",)),
        _Piece("vata.cold", "vata", cold, ("body_signs.thermal",)),
        _Piece(
            "vata.bowel",
            "vata",
            _flag(bool(bristols) or bool(gases), dry_bowel),
            ("bowel.bristol", "bowel.gas"),
        ),
        _Piece(
            "vata.awakenings",
            "vata",
            _flag(bool(counts), any(n >= 2 for n in counts)),
            ("sleep.awakenings",),
        ),
        _Piece("vata.racing", "vata", r_nothing, racing_fields),
        _Piece("pitta.heat", "pitta", hot, ("body_signs.thermal",)),
        _Piece("pitta.thirst", "pitta", _scaled(body, "thirst"), ("body_signs.thirst",)),
        _Piece("pitta.bowel", "pitta", _flag(bool(bristols), loose), ("bowel.bristol",)),
        _Piece("kapha.heaviness", "kapha", _scaled(body, "heaviness"), ("body_signs.heaviness",)),
        _Piece("kapha.slow_start", "kapha", _scaled(low, "slow_start"), ("low_signs.slow_start",)),
    ]


def _mean(pieces: list[_Piece], where: Callable[[_Piece], bool]) -> float | None:
    values = [p.value for p in pieces if p.value is not None and where(p)]
    return statistics.fmean(values) if values else None


def _reaches(value: float | None, threshold: float) -> bool:
    return value is not None and value >= threshold - TOLERANCE


def _below(value: float | None, threshold: float) -> bool:
    return value is not None and value < threshold - TOLERANCE


def _label(
    t: Thresholds,
    scores: dict[str, float | None],
    body_vata: float | None,
    racing: float | None,
    about_nothing: bool,
) -> str:
    """ADR-012 §4, in order. ``body_vata`` is vāta without its racing piece."""
    rajas, tamas = scores["rajas"], scores["tamas"]
    if about_nothing and racing is not None and _reaches(racing * SIGN_MAX, t.racing_min):
        return "vata" if _reaches(body_vata, t.channel_min) else "mixed"
    if _reaches(rajas, t.guna_label_min) and (tamas is None or rajas >= tamas):  # type: ignore[operator]
        return "rajas"
    if _reaches(tamas, t.guna_label_min):
        return "kapha" if _reaches(scores["kapha"], t.channel_min) else "tamas"
    if _below(rajas, t.sattva_below) and _below(tamas, t.sattva_below):
        return "sattva"
    pitta = scores["pitta"]
    if _reaches(pitta, t.pitta_label_min) and all(
        scores[c] is None or pitta > scores[c]
        for c in ("vata", "kapha")  # type: ignore[operator]
    ):
        return "pitta"
    return "mixed"


def _logged(window: dict[str, list[Entry]], name: str) -> bool:
    """Whether the window holds a value for the field ``kind.field``."""
    kind, field = name.split(".")
    if kind == "sleep":
        return any(sleep_awakenings(e) is not None for e in window[kind])
    return any(e.payload.get(field) is not None for e in window[kind])


def _candidates(t: Thresholds, channels: dict[str, float | None]) -> list[str]:
    named = [c for c in CHANNEL_ORDER if _reaches(channels[c], t.channel_min)]
    # sorted is stable, so ties keep the vāta, pitta, kapha order.
    return sorted(named, key=lambda c: -(channels[c] or 0.0))


def guna_reading(view: StoreView, at: datetime) -> GunaReading:
    """Weigh rajas, tamas and the body channels from the 24 hours before ``at`` (ADR-012 §3-4).

    A classical prior under test, not a diagnosis. A piece with nothing to read it from is
    unknown, never zero (ADR-003). Fewer than two known fields gives ``unknown``.
    """
    if at.tzinfo is None or at.utcoffset() is None:
        raise ValueError("at must be timezone-aware")
    at = at.astimezone(UTC)
    t = thresholds()
    start = at - t.window
    window = {kind: _window(view, kind, start, at) for kind in INPUT_KINDS}
    pieces = _pieces(window)

    scores = {
        name: _mean(pieces, lambda p, n=name: p.counts_toward == n) for name in (*GUNAS, *CHANNELS)
    }
    body_vata = _mean(pieces, lambda p: p.counts_toward == "vata" and p.id != "vata.racing")
    racing = _scaled(window["mind"], "racing")
    about_nothing = _latest(window["mind"], "racing_object") == ABOUT_NOTHING

    known = [p for p in pieces if p.value is not None]
    # A field two pieces share (slow_start, thermal) counts once toward the minimum.
    # A piece can also be known from just one of its fields (Bristol or gas).
    fields = dict.fromkeys(f for p in pieces for f in p.fields)
    missing_fields = [f for f in fields if not _logged(window, f)]
    known_fields = {f for p in known for f in p.fields}.difference(missing_fields)
    label = (
        "unknown"
        if len(known_fields) < t.min_known_pieces
        else _label(t, scores, body_vata, racing, about_nothing)
    )
    channels = {c: scores[c] for c in CHANNELS}
    mind = {
        "rajas": scores["rajas"],
        "tamas": scores["tamas"],
        "sattva_balanced": label == "sattva",
    }

    used_kinds = sorted({f.split(".")[0] for p in known for f in p.fields}, key=INPUT_KINDS.index)
    report = InputReport.build(
        {kind: coverage(view, kind, start, at, []) for kind in used_kinds},
        {kind: sorted({e.source for e in window[kind]}) for kind in used_kinds},
        confidence=len(known) / len(pieces),
        entries={kind: entry_count(view, kind, start, at) for kind in used_kinds},
    )
    report = replace(
        report,
        missing=[MissingInput(f, REASON, 0.0) for f in missing_fields],
        basis="prior" if label == "unknown" else "data",
    )
    return GunaReading(
        at=at,
        label=label,
        mind=mind,
        channels=channels,
        candidates=_candidates(t, channels),
        pieces=[
            {
                "id": p.id,
                "value": p.value,
                "counts_toward": p.counts_toward,
                "known": p.value is not None,
            }
            for p in pieces
        ],
        thresholds_mapping=t.mapping,
        input_report=report,
    )
