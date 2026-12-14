"""Medicine exposure curves and expected effects (engine/docs/medicine.md).

Exposures are **inputs only**: they tell later estimators what a medicine may be doing,
so its effects are not misread as changes in state (CLAUDE.md hard rule 5). Nothing
here suggests, flags or scores a change to any medicine (gate G3).

Only logged doses count. The profile's usual doses are never assumed taken, so a medicine
with nothing logged is unknown, never zero (ADR-003). A dose logged as not taken (``taken``
false) counts as a logged zero for its slot, so a skip is recorded, not read as missing.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from dataclasses import asdict, dataclass
from datetime import UTC, date, datetime, timedelta
from typing import Any

from .coverage import InputReport, coverage, entry_count
from .store.store import Entry, StoreView

KIND = "medicine_dose"
#: The input report covers the doses in ``[at - REPORT_WINDOW, at)``.
REPORT_WINDOW = timedelta(hours=24)
#: Multiplier on the exposure level for an effect's size; an effect without one counts 1.0.
SIZE_FACTORS = {"small": 0.5, "medium": 1.0, "large": 1.5}


@dataclass(frozen=True)
class Exposure:
    """How much of one medicine's curve is acting at a moment.

    ``status`` is ``known`` (level above 0), ``zero`` (doses logged, none acting),
    ``not_logged``, ``no_curve`` or ``unknown_medicine``. ``level`` is None for the last
    three. A level of 1.0 is the peak of one dose of the profile's first amount.
    """

    medicine_id: str
    level: float | None
    status: str


@dataclass(frozen=True)
class MedicineState:
    """Every active medicine's exposure at one moment, and the effects to expect."""

    at: datetime
    exposures: list[Exposure]
    expected_effects: list[dict[str, Any]]
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        data = asdict(self)
        data["at"] = self.at.isoformat()
        return data


def _aware(at: datetime) -> datetime:
    if at.tzinfo is None or at.utcoffset() is None:
        raise ValueError("at must be timezone-aware")
    return at.astimezone(UTC)


def _profile(view: StoreView) -> dict[str, Mapping[str, Any]]:
    return {m["id"]: m for m in view.profile_items("medicines")}


def _curve(medicine: Mapping[str, Any]) -> tuple[timedelta, timedelta, timedelta] | None:
    """(onset, peak, duration) after a dose, or None when the profile has no valid curve."""
    curve = medicine.get("curve")
    if curve is None:
        return None
    onset, peak, duration = (curve[k] for k in ("onset_min", "peak_min", "duration_min"))
    if peak < onset or duration <= peak:
        return None
    return timedelta(minutes=onset), timedelta(minutes=peak), timedelta(minutes=duration)


def _shape(elapsed: timedelta, onset: timedelta, peak: timedelta, duration: timedelta) -> float:
    """The curve's height, 0 to 1, ``elapsed`` after one dose."""
    if elapsed < onset or elapsed >= duration:
        return 0.0
    if elapsed < peak:
        return (elapsed - onset) / (peak - onset)
    return (duration - elapsed) / (duration - peak)


def _relative_amount(payload: Mapping[str, Any], medicine: Mapping[str, Any]) -> float:
    """The logged amount over the profile's first dose; 1.0 when they can't be compared.

    A dose logged as not taken counts 0, so the slot reads ``zero`` rather than
    ``not_logged``: a skip is something he logged (ADR-003).
    """
    if payload.get("taken") is False:
        return 0.0
    doses = medicine.get("doses") or []
    amount = payload.get("amount")
    if amount is None or not doses or payload.get("unit") != doses[0]["unit"]:
        return 1.0
    return amount / doses[0]["amount"]


def _midpoint(entry: Entry) -> datetime:
    return entry.occurred_start + (entry.occurred_end - entry.occurred_start) / 2


def _exposure(
    view: StoreView, medicine_id: str, medicine: Mapping[str, Any], at: datetime
) -> Exposure:
    curve = _curve(medicine)
    if curve is None:
        return Exposure(medicine_id, None, "no_curve")
    onset, peak, duration = curve
    since = at - duration
    doses = [
        e
        for e in view.current(KIND, since, at)
        if e.payload.get("medicine_id") == medicine_id and since <= _midpoint(e) <= at
    ]
    if not doses:
        return Exposure(medicine_id, None, "not_logged")
    level = sum(
        _relative_amount(e.payload, medicine) * _shape(at - _midpoint(e), onset, peak, duration)
        for e in doses
    )
    return Exposure(medicine_id, level, "known" if level > 0 else "zero")


def exposure(view: StoreView, medicine_id: str, at: datetime) -> Exposure:
    """One medicine's exposure at ``at``, from the doses logged. An input only (G3).

    Each dose is 0 until its onset, rises linearly to its relative amount at the peak and
    falls linearly to 0 at the end of its duration. Doses add. The dose time is the
    midpoint of the entry's occurred range.
    """
    at = _aware(at)
    medicine = _profile(view).get(medicine_id)
    if medicine is None:
        return Exposure(medicine_id, None, "unknown_medicine")
    return _exposure(view, medicine_id, medicine, at)


def _active(medicine: Mapping[str, Any], day: date) -> bool:
    """Whether the profile has the medicine in use on ``day`` (both ends included)."""
    started, ended = medicine.get("started"), medicine.get("ended")
    if started is not None and day < date.fromisoformat(started):
        return False
    return ended is None or day <= date.fromisoformat(ended)


def _effects(
    exposures: Sequence[Exposure], profile: Mapping[str, Mapping[str, Any]]
) -> list[dict[str, Any]]:
    found = []
    for item in exposures:
        if item.level is None or item.level <= 0:
            continue
        for effect in profile[item.medicine_id].get("effects", []):
            size = effect.get("size")
            found.append(
                {
                    "medicine_id": item.medicine_id,
                    "signal": effect["signal"],
                    "direction": effect["direction"],
                    "size": size,
                    "weight": item.level * SIZE_FACTORS.get(size, 1.0),
                }
            )
    return found


def medicine_state(view: StoreView, at: datetime) -> MedicineState:
    """Exposures and expected effects at ``at``, as inputs to state reading only (G3).

    A medicine is listed when the profile has it in use on the date of ``at``, read in
    the offset ``at`` was given in. ``confidence`` is the share of those listed whose
    exposure is ``known`` or ``zero`` (1.0 when none are listed).
    """
    moment = _aware(at)
    profile = _profile(view)
    exposures = [
        _exposure(view, medicine_id, medicine, moment)
        for medicine_id, medicine in sorted(profile.items())
        if _active(medicine, at.date())
    ]
    read = sum(e.status in ("known", "zero") for e in exposures)
    start = moment - REPORT_WINDOW
    entries = view.current(KIND, start, moment)
    report = InputReport.build(
        {KIND: coverage(view, KIND, start, moment, [])},
        {KIND: sorted({e.source for e in entries})},
        confidence=read / len(exposures) if exposures else 1.0,
        entries={KIND: entry_count(view, KIND, start, moment)},
    )
    return MedicineState(moment, exposures, _effects(exposures, profile), report)
