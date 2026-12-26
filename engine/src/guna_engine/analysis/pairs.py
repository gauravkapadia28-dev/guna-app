"""Pair effects learned from his entries: where two things together differ from their sum (ADR-006 §4).

Effects add up by default (ADR-005 §6). Each candidate pair gets its own model: the two main
effects, one interaction that starts at zero (``analysis.priors``), phase and the state at the
time. The model and every number here are ours, not classical. Candidates are:

- every ``pair`` rule and ``taste_clash`` (Ca. Sū. 26.82-84, 26.98; Su. Sū. 20.8, 20.13-16),
  where a co-occurrence is a sitting whose verdict is ``conflict`` and the contrast is ``clear``;
- any two food ids that share a sitting, or two measure ids done on one local day, often enough
  (``analysis.cooccur``).

Food pairs are judged on whether the sitting's after-meal rating was heavy
(``outcomes.meal_heavy``, logistic); measure pairs on each doṣa's sign target the next day
(Gaussian). An unknown outcome or verdict is left out and counted, never read as zero; a measure
with no log on a day is unknown, not "not done" (ADR-003, ADR-006 §5). All results are tier C.
Nothing here warns: severity pairs stay cautions, and learned warnings are the monthly check's.

Numpy is imported inside ``analysis.ridge`` only (ADR-001 §3).
"""

from __future__ import annotations

import statistics
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from datetime import datetime, timedelta
from typing import Any

from .. import __version__
from ..coverage import InputReport, MissingInput, UsedInput
from ..exposures import MEASURE, SET_WINDOW, exposures
from ..incompatibility import DERIVED_TAGS, _names, _plate, check_sittings
from ..items import load_items
from ..quality_ledger import _eaten, _is_exact_food
from ..rules import Rule, load_rules
from ..store import Store, StoreView
from .claims import (
    REGISTRATION_SUBJECT,
    claim_id,
    empty_evidence,
    record_evidence,
    register_claims,
)
from .cooccur import MIN_CO, co_occurring_pairs
from .covariates import dummy_columns
from .methods.baselines import SIGMA_FLOOR
from .outcomes import meal_heavy
from .priors import LOGIT_INTERACTION_PRIOR, interaction_prior, text_direction_prior
from .ridge import logistic_ridge_posterior, normal_interval, ridge_posterior
from .targets import TARGETS, history, local_zone

#: Prior on every logistic coefficient but the interaction and the intercept (ours).
LOGIT_MAIN_PRIOR = (0.0, 1.0)
#: Known units needed per free parameter (ADR-004 §4).
UNITS_PER_PARAMETER = 10
#: Free parameters of the smallest model: intercept, two mains, one interaction.
CORE_PARAMETERS = 4
#: Days of measure days and sign targets read (ours).
MEASURE_DAYS = 365
#: How far back a phase rating still describes a unit (ours; as ``dlr``).
PHASE_REACH = timedelta(days=30)
MEAL_OUTCOME = "meal_after.heavy"
TIER = "C"


@dataclass(frozen=True)
class PairUnit:
    """One sitting or day as one pair sees it. ``None`` is unknown, never 0."""

    at: datetime
    outcome: float | None
    a: float | None
    b: float | None
    both: float | None
    phase: float | None = None
    state: str = "none"


def fit_pair(units: Sequence[PairUnit], binary: bool) -> dict[str, Any]:
    """The interaction of one pair on one outcome (ADR-006 §4).

    Returns ``status`` (``ok``, ``too_few_together``, ``too_little_data`` or
    ``not_identifiable``), ``estimate``, ``low80``, ``high80`` (``None`` unless ``ok``),
    ``together`` (co-occurrences with a known outcome), ``n`` (units used),
    ``unknown_outcome``, ``unknown_inputs`` and ``missing`` (covariates left out). No estimate
    is given before ``MIN_CO`` co-occurrences, or with fewer than 10 units per free parameter;
    covariates are added only while that guard allows. A unit with no phase gets a flag column
    of its own, so its phase is never read as 0 (ADR-003).
    """
    known = [u for u in units if u.outcome is not None]
    rows = [u for u in known if u.a is not None and u.b is not None and u.both is not None]
    together = sum(1 for u in rows if u.both == 1.0)
    result: dict[str, Any] = {
        "estimate": None,
        "low80": None,
        "high80": None,
        "together": together,
        "n": len(rows),
        "unknown_outcome": len(units) - len(known),
        "unknown_inputs": len(known) - len(rows),
        "missing": [],
    }
    if together < MIN_CO:
        return {"status": "too_few_together", **result}
    spare = len(rows) // UNITS_PER_PARAMETER - CORE_PARAMETERS
    if spare < 0:
        return {"status": "too_little_data", **result}

    columns: list[list[float]] = [[1.0, u.a, u.b, u.both] for u in rows]  # type: ignore[list-item]
    extra = 0

    def add(name: str, block: Sequence[Sequence[float]]) -> None:
        nonlocal spare, extra
        width = len(block[0])
        if width > spare:
            result["missing"].append(f"{name}:guard")
            return
        spare -= width
        extra += width
        for row, values in zip(columns, block, strict=True):
            row.extend(values)

    if all(u.phase is None for u in rows):
        result["missing"].append("phase")
    elif any(u.phase is None for u in rows):
        add("phase", [[u.phase or 0.0, float(u.phase is None)] for u in rows])
    else:
        add("phase", [[float(u.phase)] for u in rows])  # type: ignore[arg-type]
    names, dummies = dummy_columns("state", [u.state for u in rows])
    if names:
        add("state_at_offer", dummies)  # type: ignore[arg-type]

    inf = float("inf")
    y = [u.outcome for u in rows]
    try:
        if binary:
            priors = [(0.0, inf), LOGIT_MAIN_PRIOR, LOGIT_MAIN_PRIOR, LOGIT_INTERACTION_PRIOR]
            priors += [LOGIT_MAIN_PRIOR] * extra
            post = logistic_ridge_posterior(
                columns,
                [int(v) for v in y],  # type: ignore[arg-type]
                [m for m, _ in priors],
                [s for _, s in priors],
            )
        else:
            values = [float(v) for v in y]  # type: ignore[arg-type]
            span = 3.0  # the sign targets run 0 to 3
            sd = max(statistics.stdev(values), SIGMA_FLOOR * span)
            main = text_direction_prior(None, sd)
            priors = [(statistics.fmean(values), inf), main, main, interaction_prior(sd)]
            priors += [main] * extra
            post = ridge_posterior(
                columns, values, [m for m, _ in priors], [s for _, s in priors], sd
            )
    except ValueError:
        return {"status": "not_identifiable", **result}

    estimate, sd = post["mean"][3], post["sd"][3]
    low, high = normal_interval(estimate, sd, 0.8)
    return {**result, "status": "ok", "estimate": estimate, "low80": low, "high80": high}


def _phase_at(phases: Sequence[tuple[datetime, float]], at: datetime) -> float | None:
    before = [v for when, v in phases if at - PHASE_REACH <= when <= at]
    return before[-1] if before else None


def _state_at(sets: Sequence[Any], at: datetime) -> str:
    """The state frozen on the newest set offered in the 24 hours before ``at``, else ``none``."""
    near = [s for s in sets if s.offered_at <= at and at - s.offered_at <= SET_WINDOW]
    newest = max(near, key=lambda s: s.offered_at, default=None)
    return "none" if newest is None else newest.record["state"] or "none"


def _phases(view: StoreView, now: datetime) -> list[tuple[datetime, float]]:
    return [
        (e.occurred_start, float(e.payload["phase"]))
        for e in view.current("phase_rating", None, now)
        if isinstance(e.payload.get("phase"), (int, float))
    ]


def _meal_outcomes(view: StoreView, now: datetime) -> dict[str, list[str]]:
    """The readable after-meal effects of each live valid food entry id up to ``now``."""
    valid_meals = {e.entry_id for e in view.current("food", None, now) if _is_exact_food(e)}
    found: dict[str, list[str]] = {}
    for rating in view.current("food_after", None, now):
        meal_id = rating.payload.get("meal")
        if not isinstance(meal_id, str) or meal_id not in valid_meals:
            continue
        effects = rating.payload.get("effects")
        if not isinstance(effects, list):
            continue
        try:
            meal_heavy(effects)
        except ValueError:
            continue
        found.setdefault(meal_id, []).extend(effects)
    return found


@dataclass(frozen=True)
class _Sitting:
    at: datetime
    outcome: float | None
    phase: float | None
    state: str
    #: Food ids eaten, dishes read as their ingredients (as ``exposures``).
    foods: frozenset[str]
    tags: frozenset[str]
    maybe_tags: frozenset[str]
    tastes: frozenset[str]
    tasteless: bool
    untagged: bool
    verdicts: Mapping[str, str]


def _sittings(view: StoreView, now: datetime) -> list[_Sitting]:
    """Every sitting up to ``now``, with its outcome and what ``check_sittings`` found."""
    rules = load_rules("rules_incompatibility")
    vocabulary = frozenset(rules.tag_vocabulary) - set(DERIVED_TAGS)
    catalogue = [
        {"id": r.id, "english": r.english, "sanskrit": r.sanskrit or r.english, "record": r}
        for r in load_items("items_ca_su_27")
    ]
    dishes = view.profile_items("dishes")
    meals = {e.entry_id: e for e in view.current("food", None, now) if _is_exact_food(e)}
    effects = _meal_outcomes(view, now)
    phases = _phases(view, now)
    sets = view.offered_sets()
    found = []
    for _, result, _ in check_sittings(view, end=now):
        entries = [meals[i] for i in result["entry_ids"]]
        plate = _plate(entries, dishes, catalogue, vocabulary)
        at = min(e.occurred_start for e in entries)
        rating = meal_heavy([v for e in entries for v in effects.get(e.entry_id, ())])
        sure = frozenset(t.tag for t in plate.tags if not t.doubt)
        found.append(
            _Sitting(
                at=at,
                outcome=None if rating is None else float(rating),
                phase=_phase_at(phases, at),
                state=_state_at(sets, at),
                foods=frozenset(
                    food
                    for e in entries
                    for name in _names(e)
                    for _, _, food in _eaten(name, dishes)
                ),
                tags=sure,
                maybe_tags=frozenset(t.tag for t in plate.tags) - sure,
                tastes=plate.tastes,
                tasteless=plate.tasteless,
                untagged=plate.untagged,
                verdicts={r["rule_id"]: r["verdict"] for r in result["pairs"]}
                | {r["rule_id"]: r["verdict"] for r in result["taste_clashes"]},
            )
        )
    return found


def _side(sitting: _Sitting, rule: Rule, side: int) -> float | None:
    """Whether one side of a classical rule was on the plate; ``None`` when it can't be said."""
    if rule.kind == "taste_clash":
        if rule.data["tastes"][side] in sitting.tastes:
            return 1.0
        return None if sitting.tasteless else 0.0
    tags = set(rule.data[("tags_a", "tags_b")[side]])
    if tags & sitting.tags:
        return 1.0
    if tags & sitting.maybe_tags or (sitting.untagged and tags - set(DERIVED_TAGS)):
        return None
    return 0.0


def _rule_units(sittings: Sequence[_Sitting], rule: Rule) -> list[PairUnit]:
    flags = {"conflict": 1.0, "clear": 0.0}
    return [
        PairUnit(
            s.at,
            s.outcome,
            _side(s, rule, 0),
            _side(s, rule, 1),
            flags.get(s.verdicts[rule.id]),
            s.phase,
            s.state,
        )
        for s in sittings
    ]


def _food_units(sittings: Sequence[_Sitting], a: str, b: str) -> list[PairUnit]:
    return [
        PairUnit(
            s.at,
            s.outcome,
            float(a in s.foods),
            float(b in s.foods),
            float(a in s.foods and b in s.foods),
            s.phase,
            s.state,
        )
        for s in sittings
    ]


def _classical_rules() -> list[Rule]:
    rules = load_rules("rules_incompatibility")
    return [*rules.of_kind("pair"), *rules.of_kind("taste_clash")]


def _food_pairs(sittings: Sequence[_Sitting]) -> list[tuple[str, str]]:
    return [(p["a"], p["b"]) for p in co_occurring_pairs(s.foods for s in sittings)]


def _measure_results(view: StoreView, now: datetime) -> tuple[list[dict[str, Any]], int]:
    """Each eligible measure pair on each sign target of the following day."""
    zone = local_zone(view, now)
    tz = getattr(zone, "key", "UTC")
    done: dict[Any, dict[str, float]] = {}
    state: dict[Any, str] = {}
    span_measure_days: set[Any] = set()
    for row in exposures(view, now - timedelta(days=MEASURE_DAYS), now, tz).rows:
        if row.from_span:
            span_measure_days.add(row.day)
            continue
        if row.kind != MEASURE or row.item_id is None or row.dose is None:
            continue
        done.setdefault(row.day, {})[row.item_id] = float(row.dose > 0)
        if row.state_at_offer:
            state[row.day] = row.state_at_offer
    pairs = co_occurring_pairs([i for i, v in day.items() if v] for day in done.values())
    if not pairs:
        return [], len(span_measure_days)
    phases = _phases(view, now)
    found = []
    for tgt in (t for t in TARGETS if t.dosha):
        outcome = {d: float(v) for d, v in history(view, tgt, now, MEASURE_DAYS).days}
        for pair in pairs:
            units = []
            for day, logged in sorted(done.items()):
                at = datetime(day.year, day.month, day.day, 12, tzinfo=zone)
                a, b = logged.get(pair["a"]), logged.get(pair["b"])
                units.append(
                    PairUnit(
                        at,
                        outcome.get(day + timedelta(days=1)),
                        a,
                        b,
                        None if a is None or b is None else a * b,
                        _phase_at(phases, at),
                        state.get(day, "none"),
                    )
                )
            found.append(
                {
                    "claim_id": claim_id("pair", pair["a"], pair["b"]),
                    "source": "measure",
                    "outcome": tgt.id,
                    "tier": TIER,
                    **fit_pair(units, binary=False),
                }
            )
    return found, len(span_measure_days)


def pair_effects(view: StoreView, now: datetime) -> dict[str, Any]:
    """Every candidate pair's estimate on each of its outcomes, from entries up to ``now``.

    Returns ``results`` (``claim_id``, ``source`` of ``classical``, ``food`` or ``measure``,
    ``outcome``, ``tier`` and the keys of :func:`fit_pair`) and the ``input_report``.
    """
    if now.tzinfo is None:
        raise ValueError("now must be timezone-aware")
    sittings = _sittings(view, now)
    results = [
        {
            "claim_id": claim_id("pair", rule.id),
            "source": "classical",
            "outcome": MEAL_OUTCOME,
            "tier": TIER,
            **fit_pair(_rule_units(sittings, rule), binary=True),
        }
        for rule in _classical_rules()
    ]
    results += [
        {
            "claim_id": claim_id("pair", a, b),
            "source": "food",
            "outcome": MEAL_OUTCOME,
            "tier": TIER,
            **fit_pair(_food_units(sittings, a, b), binary=True),
        }
        for a, b in _food_pairs(sittings)
    ]
    measures, span_measure_days = _measure_results(view, now)
    results += measures

    rated = sum(s.outcome is not None for s in sittings)
    used = [UsedInput("food", [], 0.0)] if sittings else []
    missing = [] if sittings else [MissingInput("food", "not_logged", 0.0)]
    if rated:
        used.append(UsedInput("food_after", [], rated / len(sittings)))
    if rated < len(sittings) or not sittings:
        share = rated / len(sittings) if sittings else 0.0
        missing.append(MissingInput("food_after", "not_logged", share))
    if measures:
        used.append(UsedInput("measure_log", [], 0.0))
    if span_measure_days:
        missing.append(MissingInput("exposures", "span_no_time", 24.0 * span_measure_days))
    if any(s.phase is None for s in sittings):
        missing.append(MissingInput("phase_rating", "not_logged", 0.0))
    confidence = rated / len(sittings) if sittings else 0.0
    report = InputReport(used, missing, confidence, "data" if rated else "prior")
    return {"results": results, "input_report": report}


def _part(units: Sequence[PairUnit]) -> dict[str, Any]:
    fit = fit_pair(units, binary=True)
    return {
        "n": fit["together"],
        "estimate": fit["estimate"],
        "low80": fit["low80"],
        "high80": fit["high80"],
        "p": interval_p(fit["estimate"], fit["low80"], fit["high80"]),
    }


def interval_p(estimate: float | None, low80: float | None, high80: float | None) -> float | None:
    """Two-sided p-value of an estimate whose 80% interval is normal (ours, for the BH step).

    The standard error is the interval's half-width over z(0.90). Unknown parts give ``None``
    (ADR-003); an interval of zero width gives ``0.0`` for a non-zero estimate, else ``1.0``.
    """
    if estimate is None or low80 is None or high80 is None:
        return None
    se = (high80 - low80) / (2 * statistics.NormalDist().inv_cdf(0.9))
    if se <= 0:
        return 1.0 if estimate == 0 else 0.0
    return 2 * (1 - statistics.NormalDist().cdf(abs(estimate) / se))


def record_pair_claims(store: Store, now: datetime) -> dict[str, str]:
    """Write the next version of every food pair claim and return ``{claim_id: state}``.

    The evidence is :func:`pair_claim_evidence`'s. The monthly check (``analysis.monthly``)
    writes these versions itself, with the BH flag; this writes them alone.
    """
    return {
        cid: record_evidence(store, cid, evidence)
        for cid, evidence in pair_claim_evidence(store, now).items()
    }


def pair_claim_evidence(store: Store, now: datetime) -> dict[str, dict[str, Any]]:
    """The evidence of every food pair claim, by claim id, registering new learned pairs.

    For the monthly check (ADR-006 §7). Classical rules are registered by
    ``claims.register_claims``; a learned food pair is registered the first time it is eligible,
    with no direction. Sittings before a claim's registration are retrospective evidence, later
    ones prospective, each fitted on its own; ``n`` counts co-occurrences with a known outcome.
    Measure pairs have one outcome per doṣa and are not written as claims yet
    (:func:`pair_effects` reports them).
    """
    if now.tzinfo is None:
        raise ValueError("now must be timezone-aware")
    register_claims(store, now)
    sittings = _sittings(store, now)
    units = {claim_id("pair", r.id): _rule_units(sittings, r) for r in _classical_rules()}
    known = {r.subject_id for r in store.registrations(REGISTRATION_SUBJECT)}
    for a, b in _food_pairs(sittings):
        cid = claim_id("pair", a, b)
        units[cid] = _food_units(sittings, a, b)
        if cid in known:
            continue
        spec = {
            "rule_id": "learned",
            "source": {"text": "learned from your entries"},
            "outcome": MEAL_OUTCOME,
            "direction": None,
            "tier": TIER,
            "mapping": "ours",
        }
        with store.transaction():
            reg_id = store.register(REGISTRATION_SUBJECT, cid, {**spec, "as_of": now.isoformat()})
            store.put_claim(cid, {**spec, "reg_id": reg_id}, "open", empty_evidence(), __version__)

    registered = {r.subject_id: r.registered_at for r in store.registrations(REGISTRATION_SUBJECT)}
    # A learned pair that is no longer eligible still gets its evidence recomputed.
    for cid in registered:
        if cid.startswith("pair:") and "+" in cid and cid not in units:
            units[cid] = _food_units(sittings, *cid.removeprefix("pair:").split("+"))

    return {
        cid: {
            "prospective": _part([u for u in rows if u.at >= registered[cid]]),
            "retrospective": _part([u for u in rows if u.at < registered[cid]]),
        }
        for cid, rows in units.items()
    }
