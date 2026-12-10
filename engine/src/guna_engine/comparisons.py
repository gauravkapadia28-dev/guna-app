"""Personal randomised comparisons: register, draw and freeze the schedule (ADR-004 §2).

A comparison tests two or three G0 measures, or one against ``none``, in permuted
blocks: each randomisation block holds every arm once, in a random order. The whole
schedule is drawn when he registers it and never changed (hard rule 4). Extending
appends blocks from the same seeded stream; stopping writes a new version.

Nothing here prompts or notifies him (hard rule 3), and registration needs no data.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import math
import random
import re
import secrets
import uuid
from collections.abc import Iterable, Mapping
from dataclasses import asdict, dataclass, replace
from datetime import UTC, date, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from . import kinds
from .store import ComparisonUnitIn, ConflictError, ParameterFit, Store, StoreView

ANALYSIS_PLAN = "ADR-004 §2 v1"
NO_MEASURE = "none"
MIN_BLOCKS, MAX_BLOCKS = 2, 60
MAX_WASHOUT_HOURS = 72
#: The one fade class a measure has (``measures.validate_measures``).
MEASURE_FADE_CLASS = "effect"

_SPEC_KEYS = {"arms", "unit", "start", "tz", "washout_hours", "outcomes", "target_blocks"}
_OUTCOME_KEYS = {"kind", "field", "agg", "better", "role"}


class SpecError(ValueError):
    """A comparison can't be registered or changed as asked. ``field`` says why."""

    def __init__(self, field: str, message: str) -> None:
        super().__init__(message)
        self.field = field
        self.message = message


@dataclass(frozen=True)
class MeasureRef:
    """A measure as the catalogue knows it: its id and safety gate (hard rule 5)."""

    id: str
    gate: str


@dataclass(frozen=True)
class Outcome:
    """One outcome: a manual kind's numeric ``field``, or a passive kind's ``agg``."""

    kind: str
    role: str
    better: str
    field: str | None = None
    agg: str | None = None


@dataclass(frozen=True)
class ComparisonSpec:
    """A validated comparison. ``block_days`` is set only for ``unit == "block"``."""

    arms: tuple[str, ...]
    unit: str
    block_days: int | None
    start: date
    tz: str
    washout_hours: int
    outcomes: tuple[Outcome, ...]
    target_blocks: int

    def to_dict(self) -> dict[str, Any]:
        """The JSON shape ``validate_spec`` accepts and the store keeps."""
        unit: dict[str, Any] = {"type": self.unit}
        if self.block_days is not None:
            unit["days"] = self.block_days
        return {
            "arms": list(self.arms),
            "unit": unit,
            "start": self.start.isoformat(),
            "tz": self.tz,
            "washout_hours": self.washout_hours,
            "outcomes": [
                {k: v for k, v in asdict(outcome).items() if v is not None}
                for outcome in self.outcomes
            ],
            "target_blocks": self.target_blocks,
        }


_measures: dict[str, MeasureRef] = {}


def set_catalogue(measures: Mapping[str, MeasureRef]) -> None:
    """Replace the measure catalogue the bridge uses.

    It stays empty, so every arm is refused, until the stage-4 measure library fills
    it. Tests fill it with synthetic measures.
    """
    _measures.clear()
    _measures.update(measures)


def catalogue() -> Mapping[str, MeasureRef]:
    """The current measure catalogue, by id."""
    return dict(_measures)


def _is_int(value: Any, low: int, high: int) -> bool:
    return isinstance(value, int) and not isinstance(value, bool) and low <= value <= high


def _check_arms(raw: Any, measures: Mapping[str, MeasureRef]) -> tuple[str, ...]:
    if not isinstance(raw, list) or not all(isinstance(arm, str) for arm in raw):
        raise SpecError("arms", "arms must be a list of measure ids")
    if len(set(raw)) != len(raw):
        raise SpecError("arms", "arms must be distinct")
    if len(raw) not in (2, 3) or (NO_MEASURE in raw and len(raw) != 2):
        raise SpecError("arms", 'arms are two or three measures, or one measure and "none"')
    _check_gates(raw, measures)
    return tuple(raw)


def _check_gates(arms: list[str] | tuple[str, ...], measures: Mapping[str, MeasureRef]) -> None:
    """Only G0 measures are randomised (ADR-004 §2); free text can't be gated."""
    for arm in arms:
        if arm == NO_MEASURE:
            continue
        if arm not in measures:
            raise SpecError("arms", f"{arm!r} is not in the measure catalogue")
        if measures[arm].gate != "G0":
            raise SpecError("arms", f"{arm!r} is not a G0 measure")


def _check_unit(raw: Any) -> tuple[str, int | None]:
    if isinstance(raw, dict):
        if raw.get("type") in ("half_day", "day") and set(raw) == {"type"}:
            return raw["type"], None
        if (
            raw.get("type") == "block"
            and set(raw) == {"type", "days"}
            and _is_int(raw["days"], 2, 7)
        ):
            return "block", raw["days"]
    raise SpecError("unit", "unit is half_day, day, or a block of 2 to 7 days")


def _check_start(raw: Any) -> date:
    if isinstance(raw, str) and re.fullmatch(r"2\d{3}-\d{2}-\d{2}", raw):
        try:
            return date.fromisoformat(raw)
        except ValueError:
            pass
    raise SpecError("start", "start must be a date, YYYY-MM-DD")


def _check_tz(raw: Any) -> str:
    if isinstance(raw, str) and raw:
        try:
            ZoneInfo(raw)
            return raw
        except (ZoneInfoNotFoundError, ValueError, OSError):
            pass
    raise SpecError("tz", "tz must be an IANA time zone name")


def _check_outcome(raw: Any, field: str) -> Outcome:
    if not isinstance(raw, dict) or set(raw) - _OUTCOME_KEYS:
        raise SpecError(field, "an outcome has kind, field or agg, better and role")
    kind, role, better = raw.get("kind"), raw.get("role"), raw.get("better")
    if role not in ("primary", "secondary"):
        raise SpecError(f"{field}.role", "role is primary or secondary")
    if better not in ("higher", "lower"):
        raise SpecError(f"{field}.better", "better is higher or lower")
    if not isinstance(kind, str):
        raise SpecError(f"{field}.kind", "kind must be a string")
    if kind in kinds.PASSIVE_KINDS:
        if "field" in raw or raw.get("agg") not in ("sum", "mean"):
            raise SpecError(f"{field}.agg", f"{kind} needs agg sum or mean, and no field")
        return Outcome(kind, role, better, agg=raw["agg"])
    spec = kinds._catalogue().get(kind)
    if spec is None:
        raise SpecError(f"{field}.kind", f"unknown kind {kind!r}")
    numeric = {f["name"] for f in spec["fields"] if f["type"] in ("int", "number")}
    name = raw.get("field")
    if "agg" in raw or not isinstance(name, str) or name not in numeric:
        raise SpecError(f"{field}.field", f"{kind} needs one of its numeric fields, and no agg")
    return Outcome(kind, role, better, field=name)


def _check_outcomes(raw: Any) -> tuple[Outcome, ...]:
    if not isinstance(raw, list) or not 1 <= len(raw) <= 4:
        raise SpecError("outcomes", "give one primary and up to three secondary outcomes")
    outcomes = tuple(_check_outcome(item, f"outcomes[{i}]") for i, item in enumerate(raw))
    if sum(o.role == "primary" for o in outcomes) != 1:
        raise SpecError("outcomes", "exactly one outcome is primary")
    if len({(o.kind, o.field, o.agg) for o in outcomes}) != len(outcomes):
        raise SpecError("outcomes", "an outcome is listed twice")
    return outcomes


def washout_from_tau(tau_hours: float | None, unit_type: str) -> dict[str, Any]:
    """Three τ leaves about 5% of an effect (ours). ADR-006 §6; defaults from ADR-004 §2.

    A prior never sets a washout (ADR-005 §5): pass only a learned τ.
    """
    if unit_type not in ("half_day", "day", "block"):
        raise SpecError("unit", "unit is half_day, day, or a block of 2 to 7 days")
    if tau_hours is None:
        return {
            "hours": 24 if unit_type == "block" else 0,
            "basis": "default",
            "tau_hours": None,
        }
    if (
        isinstance(tau_hours, bool)
        or not isinstance(tau_hours, int | float)
        or not math.isfinite(tau_hours)
        or tau_hours <= 0
    ):
        raise ValueError("tau_hours must be a positive number")
    return {
        "hours": min(MAX_WASHOUT_HOURS, math.ceil(3 * tau_hours)),
        "basis": "learned",
        "tau_hours": tau_hours,
    }


def longest_learned_tau(fits: Iterable[ParameterFit], keys: Iterable[str]) -> ParameterFit | None:
    """Longest learned τ among the keys (ADR-006 §6). Prior fits never count (ADR-005 §5)."""
    wanted = {"tau." + key for key in keys}
    best: ParameterFit | None = None
    for fit in fits:
        if fit.name not in wanted or fit.basis != "learned":
            continue
        value = fit.value
        if isinstance(value, bool) or not math.isfinite(value) or value <= 0:
            continue
        if best is None or value > best.value or (value == best.value and fit.name < best.name):
            best = fit
    return best


def proposed_washout(view: Store | StoreView, arms: Iterable[str], unit: str) -> dict[str, Any]:
    """The washout to offer when a comparison is set up (ADR-006 §6). Never forced.

    Each arm measure lasts by its own learned τ or, without one, by the learned τ of
    the measures' fade class; the longest of these sets the hours. Only learned fits
    count (ADR-005 §5). ``n`` is that fit's days (0 for the default), and
    ``arms_unlearned`` names the arms with no learned τ (ADR-003).
    """
    # An item's own fit is stored as ("tau", item id); a class fit as "tau.<class>".
    fits = [
        replace(fit, name=f"tau.{fit.scope}") if fit.name == "tau" else fit
        for fit in view.parameter_fits()
    ]
    used: list[ParameterFit] = []
    unlearned: list[str] = []
    for arm in arms:
        if arm == NO_MEASURE:
            continue
        fit = longest_learned_tau(fits, [arm]) or longest_learned_tau(fits, [MEASURE_FADE_CLASS])
        if fit is None:
            unlearned.append(arm)
        else:
            used.append(fit)
    longest = max(used, key=lambda fit: fit.value, default=None)
    return {
        **washout_from_tau(None if longest is None else longest.value, unit),
        "n": 0 if longest is None else longest.n,
        "arms_unlearned": unlearned,
    }


def check_washout_request(
    arms: Any, unit: Any, catalogue: Mapping[str, MeasureRef]
) -> tuple[tuple[str, ...], str]:
    """The arms and unit type of a washout request, checked as ``validate_spec`` does."""
    return _check_arms(arms, catalogue), _check_unit(unit)[0]


def validate_spec(raw: dict[str, Any], catalogue: Mapping[str, MeasureRef]) -> ComparisonSpec:
    """Check a comparison as asked for, and fill the washout default (ADR-004 §2)."""
    if not isinstance(raw, dict):
        raise SpecError("spec", "spec must be an object")
    unknown = sorted(str(key) for key in set(raw) - _SPEC_KEYS)
    if unknown:
        raise SpecError(unknown[0], f"unknown field {unknown[0]!r}")
    arms = _check_arms(raw.get("arms"), catalogue)
    unit, block_days = _check_unit(raw.get("unit"))
    washout = raw.get("washout_hours")
    if washout is None:
        washout = 24 if unit == "block" else 0
    if not _is_int(washout, 0, MAX_WASHOUT_HOURS):
        raise SpecError("washout_hours", "washout_hours is a whole number from 0 to 72")
    target = raw.get("target_blocks")
    if not _is_int(target, MIN_BLOCKS, MAX_BLOCKS):
        raise SpecError("target_blocks", "target_blocks is a whole number from 2 to 60")
    return ComparisonSpec(
        arms=arms,
        unit=unit,
        block_days=block_days,
        start=_check_start(raw.get("start")),
        tz=_check_tz(raw.get("tz")),
        washout_hours=washout,
        outcomes=_check_outcomes(raw.get("outcomes")),
        target_blocks=target,
    )


def _stored_spec(data: Mapping[str, Any]) -> ComparisonSpec:
    """Rebuild a spec that was validated when it was registered."""
    return ComparisonSpec(
        arms=tuple(data["arms"]),
        unit=data["unit"]["type"],
        block_days=data["unit"].get("days"),
        start=date.fromisoformat(data["start"]),
        tz=data["tz"],
        washout_hours=data["washout_hours"],
        outcomes=tuple(Outcome(**o) for o in data["outcomes"]),
        target_blocks=data["target_blocks"],
    )


def _unit_times(spec: ComparisonSpec, index: int) -> tuple[datetime, datetime]:
    """UTC start and end of unit ``index``, tiled in local time from ``start``.

    Neighbouring units share a boundary computed the same way, so a DST change
    shortens or lengthens a unit and never leaves a gap.
    """
    zone = ZoneInfo(spec.tz)

    def boundary(n: int) -> datetime:
        if spec.unit == "half_day":
            day, hour = n // 2, 12 * (n % 2)
        else:
            day, hour = n * (spec.block_days or 1), 0
        local = datetime.combine(spec.start + timedelta(days=day), time(hour), zone)
        return local.astimezone(UTC)

    return boundary(index), boundary(index + 1)


def draw_schedule(
    spec: ComparisonSpec, seed: int, first_block: int, n_blocks: int
) -> list[ComparisonUnitIn]:
    """Draw randomisation blocks ``first_block`` onwards from the stream of ``seed``.

    The generator is re-created and the earlier blocks are shuffled and dropped, so
    drawing in parts gives the same schedule as drawing at once.
    """
    rng = random.Random(seed)
    units: list[ComparisonUnitIn] = []
    for block in range(first_block + n_blocks):
        order = list(spec.arms)
        rng.shuffle(order)
        if block < first_block:
            continue
        for position, arm in enumerate(order):
            index = block * len(order) + position
            units.append(ComparisonUnitIn(index, block, *_unit_times(spec, index), arm))
    return units


def register(store: Store, raw: dict[str, Any], catalogue: Mapping[str, MeasureRef]) -> str:
    """Validate, freeze the registration and the whole schedule, and return the new id.

    ``start`` may not be before today in its zone: a comparison is registered before
    the data it is judged on exists (ADR-004 §4).
    """
    spec = validate_spec(raw, catalogue)
    seed = secrets.randbits(64)
    stored = {**spec.to_dict(), "seed": seed, "analysis_plan": ANALYSIS_PLAN}
    comparison_id = uuid.uuid4().hex
    with store.transaction():
        store.register("comparison", comparison_id, stored)
        registered_at = store.registrations("comparison")[-1].registered_at
        if spec.start < registered_at.astimezone(ZoneInfo(spec.tz)).date():
            raise SpecError("start", "start can't be in the past")
        store.put_comparison(comparison_id, stored, "active")
        store.add_comparison_units(comparison_id, draw_schedule(spec, seed, 0, spec.target_blocks))
    return comparison_id


def extend(store: Store, comparison_id: str, extra_blocks: int) -> int:
    """Append blocks from the same stream; return the new comparison version.

    Arms are gated again against the current catalogue, so a measure that is no
    longer G0 is not scheduled further. Extending is refused once the new blocks
    would start in the past: units drawn after they began can't be analysed
    prospectively (ADR-004 §4).
    """
    with store.transaction():
        current = store.comparison(comparison_id)
        if current.status == "stopped":
            raise ConflictError("a stopped comparison can't be extended")
        spec = _stored_spec(current.spec)
        _check_gates(spec.arms, catalogue())
        room = MAX_BLOCKS - spec.target_blocks
        if not _is_int(extra_blocks, 1, room):
            raise SpecError("extra_blocks", f"a comparison holds at most {MAX_BLOCKS} blocks")
        units = draw_schedule(spec, current.spec["seed"], spec.target_blocks, extra_blocks)
        store.add_comparison_units(comparison_id, units)
        drawn_at = store.comparison_units(comparison_id)[-1].drawn_at
        if units[0].unit_start < drawn_at:
            raise SpecError("extra_blocks", "the schedule has run out; register a new comparison")
        target = spec.target_blocks + extra_blocks
        return store.put_comparison(
            comparison_id, {**current.spec, "target_blocks": target}, "active"
        )


def stop(store: Store, comparison_id: str) -> int:
    """Write a ``stopped`` version and return its number. The schedule stays as drawn."""
    with store.transaction():
        current = store.comparison(comparison_id)
        if current.status != "active":
            raise ConflictError(f"the comparison is already {current.status}")
        return store.put_comparison(comparison_id, current.spec, "stopped")


def today(store: Store, comparison_id: str, now: datetime) -> dict[str, Any] | None:
    """The unit of an active comparison that contains ``now``, or None.

    The arm's gate is checked again against the current catalogue (hard rule 5): if
    the measure is no longer G0, the unit comes back with ``arm`` None and
    ``withheld`` set to ``"gate"``, so a re-gated measure is never shown as today's
    assignment. Otherwise ``withheld`` is None.
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    if store.comparison(comparison_id).status != "active":
        return None
    for unit in store.comparison_units(comparison_id):
        if unit.unit_start <= now < unit.unit_end:
            ref = catalogue().get(unit.arm)
            regated = unit.arm != NO_MEASURE and (ref is None or ref.gate != "G0")
            return {
                "arm": None if regated else unit.arm,
                "withheld": "gate" if regated else None,
                "unit_index": unit.unit_index,
                "start": unit.unit_start,
                "end": unit.unit_end,
            }
    return None
