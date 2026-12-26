"""Registry of functions that promise to tolerate missing data (ADR-003).

Register every public estimation or menu function here, naming the entry kinds it reads::

    tolerates_missing("sleep", "steps")(my_estimator)

``test_missing_data.py`` then runs it against full, gappy, one-sided and empty weeks.
"""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import replace
from datetime import datetime, timedelta
from types import SimpleNamespace
from typing import Any

from guna_engine.agni import agni_estimate
from guna_engine.analysis.methods import CLIMATOLOGY, PERSISTENCE
from guna_engine.analysis.targets import target
from guna_engine.coverage import MissingInput
from guna_engine.gunas import guna_reading
from guna_engine.kriyakala import sanchaya_signs
from guna_engine.kshaya import kshaya_reading
from guna_engine.medicine import medicine_state
from guna_engine.night_hr import night_heart_rate
from guna_engine.quality_ledger import quality_reading
from guna_engine.sleep_bouts import phone_bouts
from guna_engine.state_now import state_now
from guna_engine.store import StoreView
from guna_engine.two_lows import classify_low

Tolerant = Callable[[StoreView, datetime, datetime], Any]

#: Each function returns an object with an ``input_report`` (``coverage.InputReport``).
TOLERANT: list[Tolerant] = []

#: The entry kinds each registered function declares as its inputs.
INPUTS: dict[Tolerant, frozenset[str]] = {}


def tolerates_missing(*inputs: str) -> Callable[[Tolerant], Tolerant]:
    """Register ``function(view, start, end)`` as reading the entry kinds ``inputs``."""
    if not inputs:
        raise ValueError("name at least one input kind")

    def register(function: Tolerant) -> Tolerant:
        TOLERANT.append(function)
        INPUTS[function] = frozenset(inputs)
        return function

    return register


# -- registered engine functions ---------------------------------------------------------
# Each is wrapped to the harness signature: a forecast made at ``end`` from what ``view`` holds.


def _forecaster(method: Any, target_id: str) -> Tolerant:
    tgt = target(target_id)

    def forecast(view: StoreView, start: datetime, end: datetime) -> Any:
        return method.forecast(view, end, tgt)

    forecast.__name__ = f"{method.name}_{target_id.replace('.', '_')}"
    return forecast


# Targets the synthetic week holds (the phase forecast targets are not registered here).
for _method in (CLIMATOLOGY, PERSISTENCE):
    tolerates_missing("mood_moment")(_forecaster(_method, "mood.next_day"))
    tolerates_missing("sleep")(_forecaster(_method, "sleep_quality.night"))
    tolerates_missing("sleep")(_forecaster(_method, "sleep_hours.night"))


def comparison_analysis(view: StoreView, start: datetime, end: datetime) -> Any:
    """``analyse_schedule`` on a synthetic day-unit comparison laid over the range."""
    from guna_engine.comparisons import MeasureRef, draw_schedule, validate_spec
    from guna_engine.comparisons_analysis import analyse_schedule

    catalogue = {m: MeasureRef(m, "G0") for m in ("measure-a", "measure-b")}
    raw = {
        "arms": ["measure-a", "measure-b"],
        "unit": {"type": "day"},
        "start": start.date().isoformat(),
        "tz": "UTC",
        "outcomes": [
            {"kind": "mood_moment", "field": "energy", "better": "higher", "role": "primary"},
            {"kind": "steps", "agg": "sum", "better": "higher", "role": "secondary"},
        ],
        "target_blocks": 4,
    }
    spec = validate_spec(raw, catalogue)
    units = draw_schedule(spec, 7, 0, spec.target_blocks)
    stored = {**spec.to_dict(), "seed": 7}
    return analyse_schedule(view, "synthetic", stored, "active", units, end, draws=200)


tolerates_missing("mood_moment", "steps", "measure_log")(comparison_analysis)


def accumulation_signs(view: StoreView, start: datetime, end: datetime) -> Any:
    """``sanchaya_signs`` as read at the end of the range."""
    return sanchaya_signs(view, end)


tolerates_missing("body_signs", "mood_moment", "cravings")(accumulation_signs)


def quality_ledger(view: StoreView, start: datetime, end: datetime) -> Any:
    """``quality_reading`` as read at the end of the range."""
    return quality_reading(view, end)


tolerates_missing(
    "food", "ac_fan", "fresh_air", "exercise", "sleep", "substance", "daylight", "company"
)(quality_ledger)


def night_hr_reading(view: StoreView, start: datetime, end: datetime) -> Any:
    """``night_heart_rate`` as read at the end of the range."""
    return night_heart_rate(view, end)


tolerates_missing("sleep", "heart_rate")(night_hr_reading)


def phone_wake_bouts(view: StoreView, start: datetime, end: datetime) -> Any:
    """``phone_bouts`` over the range read as one sleep."""
    return phone_bouts(view, start, end, view.heartbeats(start - timedelta(hours=1), end))


tolerates_missing("screen_session", "unlock")(phone_wake_bouts)


def medicine_exposure(view: StoreView, start: datetime, end: datetime) -> Any:
    """``medicine_state`` at the last day of the synthetic week.

    ``end`` is a day past the week and the report only looks back 24 hours, so read one
    day earlier.
    """
    return medicine_state(view, end - timedelta(days=1))


tolerates_missing("medicine_dose")(medicine_exposure)


def low_kind(view: StoreView, start: datetime, end: datetime) -> Any:
    """``classify_low`` as read at the end of the range."""
    return classify_low(view, end)


tolerates_missing("low_signs", "body_signs", "sleep")(low_kind)


def doshas_running_low(view: StoreView, start: datetime, end: datetime) -> Any:
    """Fold the kṣaya reading's missing fields to kinds for the harness."""
    report = kshaya_reading(view, end).input_report
    kinds = dict.fromkeys(m.signal.split(".")[0] for m in report.missing)
    folded = [MissingInput(kind, "not_logged", 0.0) for kind in kinds]
    return SimpleNamespace(input_report=replace(report, missing=folded))


tolerates_missing("mood_moment", "low_signs", "body_signs", "mind")(doshas_running_low)


def guna_kind(view: StoreView, start: datetime, end: datetime) -> Any:
    """``guna_reading`` a day before the end of the range, with missing fields named by kind.

    Like ``medicine_exposure``: the reading looks back 24 hours and ``end`` is a day past the
    week. The reading names each missing field as ``kind.field`` (ADR-012); the harness
    compares kinds, so the report is folded to kind names here.
    """
    reading = guna_reading(view, end - timedelta(days=1))
    report = reading.input_report
    kinds = dict.fromkeys(m.signal.split(".")[0] for m in report.missing)
    folded = replace(report, missing=[MissingInput(kind, "not_logged", 0.0) for kind in kinds])
    return SimpleNamespace(input_report=folded)


tolerates_missing("mind", "low_signs", "body_signs", "bowel", "sleep")(guna_kind)


def state_reading(view: StoreView, start: datetime, end: datetime) -> Any:
    """``state_now`` as read at the end of the range."""
    return state_now(view, end)


# Only ``phase_rating`` is declared: ``state_now`` consults the two-lows inputs only in the low
# band, and its report names only what the result rested on. The low band is checked in
# ``test_missing_data.py`` (``test_a_low_state_reading_reports_the_two_lows_inputs``).
tolerates_missing("phase_rating")(state_reading)


def agni_reading(view: StoreView, start: datetime, end: datetime) -> Any:
    """``agni_estimate`` as read at the end of the range, with missing signs named by kind.

    The reading names each missing sign as ``kind.field`` (ADR-011 §2); the harness compares
    kinds, so the report is folded to kind names here.
    """
    report = agni_estimate(view, end).input_report
    kinds = dict.fromkeys(m.signal.split(".")[0] for m in report.missing)
    folded = [MissingInput(kind, "not_logged", 0.0) for kind in kinds]
    return SimpleNamespace(input_report=replace(report, missing=folded))


tolerates_missing("food", "food_after", "bowel", "body_signs")(agni_reading)
