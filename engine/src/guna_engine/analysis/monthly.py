"""The monthly claim check: evidence for every claim, the BH step and the best property (ADR-006 §7).

Once a local calendar month (``analysis.schedule.monthly_due``) the background run computes each
registered claim's evidence, marks the claims the Benjamini–Hochberg step filters as possibly
chance (``claims.bh_filtered``, q = 0.10, tier-A primary outcomes exempt), writes one new version
per claim (``claims.record_evidence``, whose state rule is ``claims.decide_state``) and records
which property predicts best as the ``best_property`` parameter fit.

Evidence per claim kind (each split into prospective and retrospective parts at the claim's
registration, ``claims.split_by_registration``):

- ``property:*``: the paired log-score test (``rotation.paired_test``) of ``ledger_<property>``
  against ``ledger_quality`` on prospective forecasts of the same target and origin. The estimate
  is the mean log-score difference; ``n`` is the number of paired forecasts. The unit's time is
  the forecast origin.
- ``measure:<id>:<doṣa>``: the summed lag effect of the measure in the distributed-lag regression
  (``analysis.methods.dlr``) on that doṣa's sign target, fitted over the regression's trailing
  days on each side of the registration.
- ``pair:*``: the interaction estimates of ``analysis.pairs``.
- ``kind:*``: the next day's sign level after sittings whose verdict for the kind is ``conflict``
  against ``clear`` (``claims.contrast_part``, a Welch interval). The sittings' after-meal rating
  (``outcomes.meal_heavy``) is a second outcome, kept under ``after_meal``; the state rests on the
  first.
- ``season:<measure>:<do|avoid>``: the regression with the measure's dose split into days in the
  named seasons and days outside them. The estimate is the effect outside minus the effect inside,
  so a positive value means the measure lowers the sign level more in its seasons; a ``do`` claim
  (direction +1) holds when that is so, an ``avoid`` claim (direction -1) when the reverse is.

The sign level of a day (for ``kind`` and ``season``, whose outcome is ``signs.next_day``) is the
mean of the doṣa sign targets known that day; a day with none is unknown, never zero (ADR-003).

A learned pair (``pair:<food>+<food>``) that is ``holding``, worsens the after-meal outcome, and
was ``holding`` at the previous check too (``claims.learned_pair_warning_due``) is marked
``learned_warning`` in its evidence; ``residual`` turns it into a ``food_learned`` warning.

Every number and rule here is ours, not classical: the texts give the claims' directions only
(hard rule 6). A claim with too little evidence stays ``open``; a filtered one is labelled "may
be chance", never hidden (ADR-003). Standard library only; the regression imports numpy inside
``analysis.ridge`` (ADR-001 §3).
"""

from __future__ import annotations

import math
import statistics
from collections.abc import Mapping, Sequence
from datetime import date, datetime, timedelta
from typing import Any

from .. import __version__
from ..store import Store, StoreView
from ..store.common import parse
from . import claims, pairs, rotation
from .methods import dlr
from .outcomes import meal_heavy
from .stats import t_ppf
from .targets import TARGETS, history, local_zone, origin_day

#: The parameter fit that records which property predicts best.
BEST_PROPERTY = "best_property"
#: The method each property variant is compared against.
QUALITY_METHOD = "ledger_quality"
#: FDR level of the BH step (ours; ADR-006 §7).
BH_Q = 0.10
SIGN_TARGETS = tuple(t for t in TARGETS if t.dosha)
_Z80 = statistics.NormalDist().inv_cdf(0.9)


# --- Small pure helpers -------------------------------------------------------------------


def empty_part(n: int = 0) -> dict[str, Any]:
    """An evidence part with nothing estimated: all statistics ``None`` (ADR-003)."""
    return {"n": n, "estimate": None, "low80": None, "high80": None, "p": None}


def normal_part(estimate: float, sd: float, n: int) -> dict[str, Any]:
    """An evidence part from a normal estimate: 80% interval and two-sided p-value."""
    if not math.isfinite(sd) or sd < 0:
        return empty_part(n)
    if sd == 0:
        return {
            "n": n,
            "estimate": estimate,
            "low80": estimate,
            "high80": estimate,
            "p": 1.0 if estimate == 0 else 0.0,
        }
    p = 2 * (1 - statistics.NormalDist().cdf(abs(estimate) / sd))
    return {
        "n": n,
        "estimate": estimate,
        "low80": estimate - _Z80 * sd,
        "high80": estimate + _Z80 * sd,
        "p": p,
    }


def paired_part(a: Mapping[object, float], b: Mapping[object, float]) -> dict[str, Any]:
    """An evidence part from ``rotation.paired_test`` of ``a`` against ``b``.

    The estimate is the mean difference a − b on shared keys, with an 80% Student-t interval
    on the autocorrelation-inflated standard error and a two-sided p-value. Fewer than two
    shared keys give no interval.
    """
    test = rotation.paired_test(a, b)
    if test.n < 2:
        return {**empty_part(test.n), "estimate": test.mean_diff if test.n else None}
    if test.se is None:  # no spread: the difference is the same every day
        return normal_part(test.mean_diff, 0.0, test.n)
    t = t_ppf(0.9, test.n - 1)
    return {
        "n": test.n,
        "estimate": test.mean_diff,
        "low80": test.mean_diff - t * test.se,
        "high80": test.mean_diff + t * test.se,
        "p": 2 * min(test.confidence, 1 - test.confidence),
    }


def chosen_p(evidence: Mapping[str, Any]) -> float | None:
    """The p-value of the part a claim's state rests on, or ``None`` when there is none."""
    _, chosen = claims._chosen_evidence(evidence)
    return None if chosen is None else chosen.get("p")


def _contrast(
    units: Sequence[tuple[datetime, str, float | None]], registered_at: datetime
) -> dict[str, Any]:
    """Prospective and retrospective ``contrast_part`` from ``(at, verdict, outcome)`` units."""
    found = {}
    for part in ("prospective", "retrospective"):
        sides = {
            verdict: claims.split_by_registration(
                [(at, value) for at, v, value in units if v == verdict], registered_at
            )[part]["values"]
            for verdict in ("conflict", "clear")
        }
        found[part] = claims.contrast_part(sides["conflict"], sides["clear"])
    return found


# --- Evidence per claim kind --------------------------------------------------------------


def property_evidence(
    view: StoreView, registered: Mapping[str, datetime]
) -> dict[str, dict[str, Any]]:
    """Evidence of each registered ``property:*`` claim from paired prospective log scores."""
    series: dict[str, dict[tuple[datetime, str], float]] = {}
    for tgt in SIGN_TARGETS:
        for (method, _version), scored in rotation.scored_series(view, tgt.id).items():
            pooled = series.setdefault(method, {})
            for (origin, mode), score in scored.items():
                if mode == "prospective":
                    pooled[(origin, tgt.id)] = score
    reference = series.get(QUALITY_METHOD, {})
    found = {}
    for cid, since in registered.items():
        kind, parts = claims.parse_claim_id(cid)
        if kind != "property":
            continue
        own = series.get(f"ledger_{parts[0]}", {})
        found[cid] = {
            "prospective": paired_part(
                {k: v for k, v in own.items() if k[0] >= since},
                {k: v for k, v in reference.items() if k[0] >= since},
            ),
            "retrospective": paired_part(
                {k: v for k, v in own.items() if k[0] < since},
                {k: v for k, v in reference.items() if k[0] < since},
            ),
        }
    return found


def _regression_data(view: StoreView, now: datetime) -> dict[str, Any] | None:
    """What the regression reads, once: days, doses, covariates and every sign series."""
    tgt = SIGN_TARGETS[0]
    zone = local_zone(view, now, tgt.kind)
    data = dlr._gather(view, now, tgt, zone)
    outcomes: dict[str, dict[date, float | None]] = {tgt.dosha: data["outcome"]}
    for other in SIGN_TARGETS[1:]:
        past = history(view, other, now, dlr.TRAIL_DAYS)
        outcomes[other.dosha] = {d: float(v) for d, v in past.days}
    data["outcomes"] = outcomes
    data["zone"] = zone
    return data


def _sd(series: Mapping[date, float | None]) -> float | None:
    known = [v for v in series.values() if v is not None]
    if len(known) < 3:
        return None
    return max(statistics.stdev(known), dlr.SIGMA_FLOOR * SIGN_TARGETS[0].span)


def _split_days(days: Sequence[date], since: datetime, zone: Any) -> dict[str, list[date]]:
    first = origin_day(since, zone)
    return {
        "prospective": [d for d in days if d >= first],
        "retrospective": [d for d in days if d < first],
    }


def _fit(
    data: Mapping[str, Any],
    days: Sequence[date],
    outcome: Mapping[date, float | None],
    doses: Mapping[str, Mapping[date, float | None]],
    directions: Mapping[str, int | None],
) -> dict[str, Any] | None:
    sd = _sd({d: outcome.get(d) for d in days})
    if not days or sd is None:
        return None
    return dlr.fit_dlr(
        days,
        outcome,
        doses,
        target_sd=sd,
        directions=directions,
        habit=data["habit"],
        numeric=data["numeric"],
        categorical=data["categorical"],
    )


def _known_dose_days(doses: Mapping[date, float | None], days: Sequence[date]) -> int:
    return sum(1 for d in days if doses.get(d) is not None)


def measure_evidence(
    view: StoreView, now: datetime, registered: Mapping[str, datetime], data: Mapping[str, Any]
) -> dict[str, dict[str, Any]]:
    """Evidence of each registered ``measure:*`` claim: the regression's summed lag effect."""
    found: dict[str, dict[str, Any]] = {}
    fits: dict[tuple[str, str, date], dict[str, Any] | None] = {}
    for cid, since in registered.items():
        kind, parts = claims.parse_claim_id(cid)
        if kind != "measure":
            continue
        measure_id, dosha = parts
        evidence: dict[str, Any] = {}
        for part, days in _split_days(data["days"], since, data["zone"]).items():
            key = (dosha, part, days[0] if days else now.date())
            if key not in fits:
                fits[key] = _fit(
                    data, days, data["outcomes"][dosha], data["doses"], dlr.item_directions(dosha)
                )
            fit = fits[key]
            effect = None
            if fit is not None and fit["status"] == "ok":
                effect = next((e for e in fit["effects"] if e["item"] == measure_id), None)
            if effect is None:
                n = _known_dose_days(data["doses"].get(measure_id, {}), days)
                evidence[part] = empty_part(n if n < claims.MIN_UNITS else 0)
            else:
                evidence[part] = normal_part(effect["effect"], effect["sd"], effect["n"])
        found[cid] = evidence
    return found


def sign_level(outcomes: Mapping[str, Mapping[date, float | None]]) -> dict[date, float | None]:
    """The mean of the doṣa sign values known each day; a day with none is left out."""
    days = sorted({d for series in outcomes.values() for d in series})
    found: dict[date, float | None] = {}
    for day in days:
        known = [v for s in outcomes.values() if (v := s.get(day)) is not None]
        if known:
            found[day] = statistics.fmean(known)
    return found


def season_contrast(fit: Mapping[str, Any], measure_id: str) -> tuple[float, float] | None:
    """``(estimate, sd)`` of the summed effect outside the seasons minus inside them."""
    if fit.get("status") != "ok":
        return None
    columns = fit["columns"]
    lag = fit["lag"]
    names = [f"dose:{measure_id}@{side}:lag{k}" for side in ("in", "out") for k in range(lag + 1)]
    if any(name not in columns for name in names):
        return None
    weights = [0.0] * len(columns)
    for k in range(lag + 1):
        weights[columns.index(f"dose:{measure_id}@in:lag{k}")] = -1.0
        weights[columns.index(f"dose:{measure_id}@out:lag{k}")] = 1.0
    mean, cov = fit["mean"], fit["cov"]
    estimate = sum(w * m for w, m in zip(weights, mean, strict=True))
    var = sum(
        weights[i] * cov[i][j] * weights[j]
        for i in range(len(weights))
        for j in range(len(weights))
        if weights[i] and weights[j]
    )
    return estimate, math.sqrt(max(var, 0.0))


def _split_by_season(
    doses: Mapping[date, float | None], season: Mapping[date, str | None], seasons: Sequence[str]
) -> tuple[dict[date, float | None], dict[date, float | None]]:
    """The dose inside and outside ``seasons``; a day of unknown season is unknown on both."""
    inside: dict[date, float | None] = {}
    outside: dict[date, float | None] = {}
    for day, dose in doses.items():
        name = season.get(day)
        if name is None or dose is None:
            inside[day] = outside[day] = None
        elif name in seasons:
            inside[day], outside[day] = dose, 0.0
        else:
            inside[day], outside[day] = 0.0, dose
    return inside, outside


def season_evidence(
    registered: Mapping[str, datetime],
    specs: Mapping[str, Mapping[str, Any]],
    data: Mapping[str, Any],
) -> dict[str, dict[str, Any]]:
    """Evidence of each registered ``season:*`` claim: outside-minus-inside regression effect."""
    level = sign_level(data["outcomes"])
    season = data["categorical"]["season"]
    found: dict[str, dict[str, Any]] = {}
    for cid, since in registered.items():
        kind, parts = claims.parse_claim_id(cid)
        if kind != "season":
            continue
        measure_id = parts[0]
        doses = dict(data["doses"])
        own = doses.pop(measure_id, None)
        evidence: dict[str, Any] = {}
        for part, days in _split_days(data["days"], since, data["zone"]).items():
            if own is None:
                evidence[part] = empty_part()
                continue
            inside, outside = _split_by_season(own, season, specs[cid].get("seasons", ()))
            split = {**doses, f"{measure_id}@in": inside, f"{measure_id}@out": outside}
            fit = _fit(data, days, level, split, {})
            contrast = None if fit is None else season_contrast(fit, measure_id)
            if contrast is None:
                evidence[part] = empty_part()
            else:
                evidence[part] = normal_part(contrast[0], contrast[1], fit["n"])  # type: ignore[index]
        found[cid] = evidence
    return found


def kind_evidence(
    view: StoreView, now: datetime, registered: Mapping[str, datetime]
) -> dict[str, dict[str, Any]]:
    """Evidence of each registered ``kind:*`` claim from the stored sitting checks."""
    sittings = view.sitting_results()  # type: ignore[attr-defined]
    zone = local_zone(view, now, "body_signs")
    starts = [parse(s.result["start"]) for s in sittings]
    span = (origin_day(now, zone) - origin_day(min(starts), zone)).days + 2 if starts else 0
    outcomes = {
        t.dosha: dict(history(view, t, now, span).days) if span > 0 else {} for t in SIGN_TARGETS
    }
    level = sign_level(outcomes)  # type: ignore[arg-type]
    effects = pairs._meal_outcomes(view, now)
    found: dict[str, dict[str, Any]] = {}
    for cid, since in registered.items():
        kind, parts = claims.parse_claim_id(cid)
        if kind != "kind":
            continue
        signs: list[tuple[datetime, str, float | None]] = []
        meals: list[tuple[datetime, str, float | None]] = []
        for at, sitting in zip(starts, sittings, strict=True):
            verdict = next(
                (r["verdict"] for r in sitting.result["kinds"] if r["rule_id"] == parts[0]), None
            )
            if verdict not in ("conflict", "clear"):
                continue
            day = origin_day(at, zone) + timedelta(days=1)
            signs.append((at, verdict, level.get(day)))
            rating = meal_heavy(
                [e for i in sitting.result["entry_ids"] for e in effects.get(i, ())]
            )
            meals.append((at, verdict, None if rating is None else float(rating)))
        found[cid] = {**_contrast(signs, since), "after_meal": _contrast(meals, since)}
    return found


# --- The check ----------------------------------------------------------------------------


def _ledger_weights(view: StoreView) -> dict[str, dict[str, float]]:
    """Each ledger variant's current weight per sign target (0 when it has none)."""
    names = [QUALITY_METHOD, *(f"ledger_{p}" for p in claims.PROPERTIES)]
    found: dict[str, dict[str, float]] = {name: {} for name in names}
    for tgt in SIGN_TARGETS:
        weights = rotation.current_weights(view, tgt.id)
        for name in names:
            found[name][tgt.id] = weights.get(name, 0.0)
    return found


def learned_warning(store: Store, cid: str, evidence: Mapping[str, Any]) -> bool:
    """Whether this check makes a learned pair a warning: its last check and this one hold.

    The claim's first version is its registration, not a check, so it is left out.
    """
    state, basis = claims.next_state(store, cid, evidence)
    estimate = evidence.get(basis, {}).get("estimate") if basis != "none" else None
    checks = claims.previous_versions(store, cid)[1:]
    return claims.learned_pair_warning_due([*checks, {"state": state, "estimate": estimate}])


def monthly_check(store: Store, now: datetime) -> dict[str, Any]:
    """Run the monthly claim check at ``now`` and return what it wrote.

    Registers any new claims first, then writes one version per registered claim (all in one
    transaction) and one ``best_property`` fit. Returns ``claims`` (versions written),
    ``states`` (claim id to state), ``filtered`` (ids the BH step filtered) and ``warnings``
    (learned pairs now warned about).
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    claims.register_claims(store, now)
    evidence: dict[str, dict[str, Any]] = dict(pairs.pair_claim_evidence(store, now))
    registered = {
        r.subject_id: r.registered_at for r in store.registrations(claims.REGISTRATION_SUBJECT)
    }
    specs = {cid: store.claim_history(cid)[0].spec for cid in registered}
    evidence |= property_evidence(store, registered)
    evidence |= kind_evidence(store, now, registered)
    needs_fit = [c for c in registered if c.startswith(("measure:", "season:"))]
    if needs_fit:
        data = _regression_data(store, now)
        evidence |= measure_evidence(store, now, registered, data)  # type: ignore[arg-type]
        evidence |= season_evidence(registered, specs, data)  # type: ignore[arg-type]
    for cid in registered:
        evidence.setdefault(cid, claims.empty_evidence())

    exempt = {cid for cid, spec in specs.items() if spec.get("tier") == "A"}
    flags = claims.bh_filtered({cid: chosen_p(ev) for cid, ev in evidence.items()}, exempt, BH_Q)
    states: dict[str, str] = {}
    warnings: list[str] = []
    with store.transaction():
        for cid in registered:
            ev = {**evidence[cid], "bh_filtered": flags[cid]}
            if specs[cid].get("rule_id") == "learned":
                ev["learned_warning"] = learned_warning(store, cid, ev)
                if ev["learned_warning"]:
                    warnings.append(cid)
            states[cid] = claims.record_evidence(store, cid, ev)

        estimates = {}
        for cid in registered:
            if cid.startswith("property:"):
                _, chosen = claims._chosen_evidence(evidence[cid])
                estimates[cid] = None if chosen is None else chosen["estimate"]
        ranked = claims.rank_properties(estimates)
        top = ranked[0] if ranked and ranked[0]["rank"] == 1 else None
        store.put_parameter_fit(
            name=BEST_PROPERTY,
            scope="global",
            value=top["estimate"] if top else 0.0,
            low80=None,
            high80=None,
            n=sum(1 for r in ranked if r["rank"] is not None),
            basis="data" if top else "prior",
            prior={
                "ranked": ranked,
                "best": top["claim_id"] if top else None,
                "weights": _ledger_weights(store),
            },
            input_report={
                "used": [r["claim_id"] for r in ranked if r["rank"] is not None],
                "missing": [r["claim_id"] for r in ranked if r["rank"] is None],
            },
            engine_version=__version__,
        )
    return {
        "claims": len(states),
        "states": states,
        "filtered": sorted(c for c, f in flags.items() if f),
        "warnings": warnings,
    }
