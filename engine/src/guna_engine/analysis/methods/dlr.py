"""Distributed-lag regression of sign targets on exposures: the method ``dlr`` (ADR-004 roster; ADR-006 §5).

For one target and each day::

    y_day = intercept + Σ_items Σ_{lag=0..L} β_{item,lag} · dose_{item, day−lag} + γ · covariates

``L`` is at most 3. Covariates: the latest ``phase_rating``, each medicine's curve value
(``medicine.py``), a season id (dummy columns) and the sandhi flag (``seasons``), ``away`` from
home land (``habituation.place``), ``state_at_offer`` (dummy columns) and ``others_done``.
Habit is one extra term per item, ``dose_{item,0} · habit_level``; its prior mean has the opposite
sign to the item's stated effect (a weaker acute effect once the habit is established,
Ca. Vi. 1.18, 1.22), and it is the only habit term.

Priors are ridge (ADR-006 §5, ADR-005 §7). They come from ``analysis.priors.text_direction_prior``:
a coefficient of an item whose catalogue entry states a doṣa effect for the target's doṣa has
mean 0.25 × the target's SD in that direction (a text sets it, our factor); every other
coefficient has mean 0. A study never sets a prior. The intercept is flat.

Guard (ours; ADR-006 §5): items with fewer than 8 known exposure days are pooled into ``other``;
free parameters never exceed known days ÷ 10, so lags 3, then 2, then 1 are dropped
(``analysis.lags``) and the result says so. Unknown dose days are left out, never zeroed, and a
covariate with no known value is listed in ``missing`` and left out (ADR-003).

The fit is tier C evidence (ADR-004 §4). The method forecasts in shadow like any new method
(ADR-004 §3). Numpy is imported inside ``analysis.ridge`` only (ADR-001 §3).
"""

from __future__ import annotations

import math
import statistics
from collections.abc import Collection, Mapping, Sequence
from dataclasses import replace
from datetime import date, datetime, timedelta
from typing import Any

from ...coverage import InputReport, MissingInput, UsedInput
from ...store import StoreView
from ..covariates import dummy_columns
from ..lags import MAX_LAG, lag_guard, lagged_rows, pool_sparse
from ..priors import text_direction_prior
from ..ridge import normal_interval, ridge_posterior, summed_effect
from ..targets import TARGETS, Target, history, local_zone, origin_day, window_for
from .base import Forecast
from .baselines import SIGMA_FLOOR, prior

#: Days of past days the regression reads.
TRAIL_DAYS = 90
#: Tier of the evidence this method gives (ADR-004 §4).
TIER = "C"
OTHER = "other"
#: Only these targets: the sign targets of #163.
SIGN_TARGETS = tuple(t.id for t in TARGETS if t.dosha)

Series = Mapping[date, float | None]
Text = Mapping[date, str | None]


def _known(series: Series | Text | None, days: Sequence[date]) -> int:
    return 0 if series is None else sum(1 for d in days if series.get(d) is not None)


def _pooled_series(
    items: Sequence[str], doses: Mapping[str, Series], first: date, last: date
) -> tuple[dict[date, float | None], dict[date, float | None]]:
    """The ``other`` dose and its known flag from ``first`` to ``last``.

    The dose is the sum of the pooled items' known doses on a day; the flag is ``1.0`` when at
    least one pooled item is known that day, else ``0.0``. Pooled items are by definition rarely
    known, so leaving unknown days out would drop almost every row. Instead the fit carries a
    known-flag column per lag next to ``other`` (a missing-indicator term, ours): on unknown days
    the dose column holds a placeholder 0 and the flag column absorbs their level, so the
    ``other`` slope is learned from known days only and an unknown day is never read as a zero
    dose (ADR-003). Unknown days are listed as ``other_unknown_days`` in ``missing``.
    """
    dose: dict[date, float | None] = {}
    flag: dict[date, float | None] = {}
    for n in range((last - first).days + 1):
        day = first + timedelta(days=n)
        known = [v for item in items if (v := doses[item].get(day)) is not None]
        dose[day] = float(sum(known))
        flag[day] = 1.0 if known else 0.0
    return dose, flag


def fit_dlr(
    days: Sequence[date],
    outcome: Series,
    doses: Mapping[str, Series],
    *,
    target_sd: float,
    directions: Mapping[str, int | None] | None = None,
    habit: Mapping[str, Series] | None = None,
    numeric: Mapping[str, Series] | None = None,
    categorical: Mapping[str, Text] | None = None,
    exclude: Collection[str] = (),
    max_lag: int = MAX_LAG,
) -> dict[str, Any]:
    """Fit the distributed-lag regression of one target over ``days`` (ADR-006 §5).

    ``outcome`` is the target's daily value; ``doses[item]`` the dose per day (``doses`` may
    reach back before ``days`` for the lags); ``directions[item]`` is ``1`` or ``-1`` when the
    catalogue states a doṣa effect for the target's doṣa, else ``None``; ``habit[item]`` the
    habit level per day; ``numeric`` and ``categorical`` are covariates by name (``exclude``
    drops the ones named, as missing). A ``None`` value is unknown, never zero.

    Returns a dict with ``status`` (``ok``, ``too_little_data`` or ``not_identifiable``),
    ``effects`` (per item: ``item``, ``effect``, ``sd``, ``interval80``, ``interval95``, ``n``,
    ``tier``), ``lag`` (the largest lag used), ``lags_dropped``, ``pooled``, ``missing``,
    ``n``, ``dropped``, ``unknown_dose_days`` (per item) and, for prediction, ``columns``,
    ``mean``, ``cov`` and ``noise_sd``.

    Raises ``ValueError`` if ``target_sd`` is not positive or ``max_lag`` is outside 0..3.
    """
    if target_sd <= 0 or not math.isfinite(target_sd):
        raise ValueError("target_sd must be positive and finite")
    if not 0 <= max_lag <= MAX_LAG:
        raise ValueError(f"max_lag must be between 0 and {MAX_LAG}")
    directions = directions or {}
    habit = habit or {}
    days = list(days)
    known_y = [d for d in days if outcome.get(d) is not None]
    missing: list[str] = []

    known_days = {item: _known(series, days) for item, series in doses.items()}
    unknown_dose_days = {item: len(days) - n for item, n in known_days.items()}
    kept, pooled = pool_sparse({i: n for i, n in known_days.items() if n > 0})
    series_by_term: dict[str, Series] = {item: doses[item] for item in kept}
    other_flag: dict[date, float | None] | None = None
    if pooled:
        dose, flag = _pooled_series(pooled, doses, min(days) - timedelta(days=MAX_LAG), max(days))
        series_by_term[OTHER] = dose
        if any(v == 0.0 for v in flag.values()):
            other_flag = flag
            missing.append("other_unknown_days")
    terms = list(series_by_term)

    covariate_columns: list[tuple[str, list[float | None]]] = []
    for name in sorted(numeric or {}):
        series = (numeric or {})[name]
        if name in exclude or not _known(series, known_y):
            missing.append(name)
            continue
        covariate_columns.append((f"cov:{name}", [series.get(d) for d in days]))
    for name in sorted(categorical or {}):
        text = (categorical or {})[name]
        if name in exclude or not _known(text, known_y):
            missing.append(name)
            continue
        names, rows = dummy_columns(name, [text.get(d) for d in days])
        for j, column in enumerate(names):
            covariate_columns.append(
                (f"cat:{column}", [None if row is None else row[j] for row in rows])
            )
    habit_terms = [
        item for item in kept if f"habit:{item}" not in exclude and _known(habit.get(item), known_y)
    ]
    for item in kept:
        if item in habit and item not in habit_terms:
            missing.append(f"habit:{item}")

    n_cov = len(covariate_columns) + len(habit_terms)
    # The known flag of ``other`` has one column per lag, like an item term.
    n_lagged = len(terms) + (1 if other_flag is not None else 0)
    lag = lag_guard(len(known_y), n_lagged, n_cov, max_lag)
    base: dict[str, Any] = {
        "effects": [],
        "lag": lag,
        "lags_dropped": None if lag is None else max_lag - lag,
        "pooled": pooled,
        "missing": missing,
        "unknown_dose_days": unknown_dose_days,
        "n": 0,
        "dropped": 0,
    }
    if lag is None:
        return {"status": "too_little_data", **base}

    lagged = {t: lagged_rows(series_by_term[t], days, lag) for t in terms}
    columns = ["intercept"]
    for t in terms:
        columns += [f"dose:{t}:lag{k}" for k in range(lag + 1)]
    flag_rows = None if other_flag is None else lagged_rows(other_flag, days, lag)
    if flag_rows is not None:
        columns += [f"known:{OTHER}:lag{k}" for k in range(lag + 1)]
    columns += [f"habit:{item}" for item in habit_terms]
    columns += [name for name, _ in covariate_columns]
    width = len(columns)

    rows: list[list[float | None]] = []
    for i, day in enumerate(days):
        row: list[float | None] = [1.0]
        for t in terms:
            lagged_row = lagged[t][i]
            row += [None] * (lag + 1) if lagged_row is None else lagged_row
        if flag_rows is not None:
            flag_row = flag_rows[i]
            row += [None] * (lag + 1) if flag_row is None else flag_row
        for item in habit_terms:
            level, dose = habit[item].get(day), lagged[item][i]
            row.append(None if level is None or dose is None else level * dose[0])
        row += [values[i] for _, values in covariate_columns]
        rows.append(row)

    y = [outcome.get(d) for d in days]
    mean_y = statistics.fmean(float(outcome[d]) for d in known_y)  # type: ignore[arg-type]
    prior_mean = [mean_y]
    prior_sd = [math.inf]
    for t in terms:
        mu, sd = text_direction_prior(directions.get(t), target_sd)
        prior_mean += [mu] * (lag + 1)
        prior_sd += [sd] * (lag + 1)
    if flag_rows is not None:
        mu, sd = text_direction_prior(None, target_sd)
        prior_mean += [mu] * (lag + 1)
        prior_sd += [sd] * (lag + 1)
    for item in habit_terms:
        stated = directions.get(item)
        mu, sd = text_direction_prior(-(stated or 1), target_sd)
        prior_mean.append(mu)
        prior_sd.append(sd)
    for _ in covariate_columns:
        mu, sd = text_direction_prior(None, target_sd)
        prior_mean.append(mu)
        prior_sd.append(sd)

    try:
        post = ridge_posterior(rows, y, prior_mean, prior_sd, target_sd)
    except ValueError:
        return {"status": "not_identifiable", **base}

    effects = []
    for t in terms:
        first = columns.index(f"dose:{t}:lag0")
        total, sd = summed_effect(post["mean"], post["cov"], list(range(first, first + lag + 1)))
        effects.append(
            {
                "item": t,
                "effect": total,
                "sd": sd,
                "interval80": normal_interval(total, sd, 0.8),
                "interval95": normal_interval(total, sd, 0.95),
                "n": post["n"],
                "tier": TIER,
            }
        )
    if post["n"] == 0 or width == 0:
        return {"status": "too_little_data", **base}
    return {
        **base,
        "status": "ok",
        "effects": effects,
        "n": post["n"],
        "dropped": post["dropped"],
        "columns": columns,
        "mean": post["mean"],
        "cov": post["cov"],
        "noise_sd": target_sd,
    }


def predict_dlr(fit: Mapping[str, Any], values: Mapping[str, float]) -> tuple[float, float]:
    """Predictive ``(mu, sigma)`` for one new day from a fit and the new day's column values.

    ``values`` gives every column of ``fit["columns"]`` except ``intercept``. Raises
    ``ValueError`` if the fit is not ``ok`` or a column has no value (never filled with zero).
    """
    if fit["status"] != "ok":
        raise ValueError("the fit has no coefficients")
    row = [1.0]
    for name in fit["columns"][1:]:
        if name not in values:
            raise ValueError(f"no value for {name}")
        row.append(float(values[name]))
    mean, cov = fit["mean"], fit["cov"]
    mu = sum(a * b for a, b in zip(row, mean, strict=True))
    var = sum(row[i] * cov[i][j] * row[j] for i in range(len(row)) for j in range(len(row)))
    return mu, math.sqrt(fit["noise_sd"] ** 2 + var)


def item_directions(target_dosha: str) -> dict[str, int | None]:
    """Per catalogue item (measures and foods): the net push on ``target_dosha`` as ``1``, ``-1`` or ``None``.

    ``None`` when no text states a direction for that doṣa (ADR-005 §3, through
    ``items.action_profile``); missing reference data gives an empty map (ADR-003).
    """
    from ...items import action_profile, item_from_record, load_items
    from ...measures import load_measures
    from ...rules import load_rules

    try:
        rules = load_rules("rules_dosha_mapping")
    except FileNotFoundError:
        rules = None
    items = [item_from_record(m.data["item"]) for m in load_measures().measures]
    try:
        items += load_items("items_ca_su_27")
    except FileNotFoundError:
        pass
    found: dict[str, int | None] = {}
    for item in items:
        push = sum(p.push for p in action_profile(item, rules).pushes if p.dosha == target_dosha)
        found[item.id] = 1 if push > 0 else -1 if push < 0 else None
    return found


# --- Reading the store -------------------------------------------------------------------


def _noon(day: date, zone: Any) -> datetime:
    return datetime(day.year, day.month, day.day, 12, tzinfo=zone)


def _gather(view: StoreView, origin: datetime, tgt: Target, zone: Any) -> dict[str, Any]:
    """Everything the regression reads, day by day, from ``view`` (already frozen at the origin)."""
    from ...exposures import exposures
    from ...habituation import place
    from ...medicine import medicine_state
    from ...seasons import season_on

    today = origin_day(origin, zone)
    days = [today - timedelta(days=n) for n in range(TRAIL_DAYS - 1, -1, -1)]
    tz = getattr(zone, "key", "UTC")
    lo = _noon(days[0], zone) - timedelta(hours=12)
    past = history(view, tgt, origin, TRAIL_DAYS)
    outcome: dict[date, float | None] = {d: float(v) for d, v in past.days}

    doses: dict[str, dict[date, float | None]] = {}
    habit: dict[str, dict[date, float | None]] = {}
    state: dict[date, str | None] = {}
    others: dict[date, float | None] = {}
    rows = exposures(view, lo, origin, tz).rows
    for row in rows:
        if row.item_id is None:
            continue
        have = doses.setdefault(row.item_id, {})
        # An unknown dose makes the whole day unknown, whatever order the rows come in.
        so_far = have.get(row.day, 0.0)
        weighted = None if row.dose is None else row.dose * row.weight
        have[row.day] = None if weighted is None or so_far is None else so_far + weighted
        if row.habit_level is not None:
            habit.setdefault(row.item_id, {})[row.day] = row.habit_level
    for day in {r.day for r in rows}:
        day_rows = [r for r in rows if r.day == day]
        offered = [r.state_at_offer for r in day_rows if r.state_at_offer]
        state[day] = offered[0] if offered else "none"
        others[day] = float(max(len(r.others_done) for r in day_rows))

    phases = sorted(
        view.current("phase_rating", lo - timedelta(days=30), origin),
        key=lambda e: e.occurred_start,
    )
    phase: dict[date, float | None] = {}
    for day in days:
        end = _noon(day, zone) + timedelta(hours=12)
        before = [
            e.payload.get("phase")
            for e in phases
            if e.occurred_start < end and isinstance(e.payload.get("phase"), (int, float))
        ]
        phase[day] = float(before[-1]) if before else None

    numeric: dict[str, dict[date, float | None]] = {"phase": phase, "others_done": others}
    season: dict[date, str | None] = {}
    sandhi: dict[date, float | None] = {}
    away: dict[date, float | None] = {}
    for day in days:
        found = season_on(view, day)
        season[day] = found.season
        sandhi[day] = 0.0 if found.sandhi is None else 1.0
        away_now = place(view, min(_noon(day, zone), origin), tz).away
        away[day] = None if away_now is None else float(away_now)
        for medicine in medicine_state(view, min(_noon(day, zone), origin)).exposures:
            if medicine.level is not None:
                numeric.setdefault(f"medicine:{medicine.medicine_id}", {})[day] = medicine.level
    numeric["sandhi"], numeric["away"] = sandhi, away
    return {
        "days": days,
        "outcome": outcome,
        "doses": doses,
        "habit": habit,
        "numeric": numeric,
        "categorical": {"season": season, "state_at_offer": state},
        "report": past.input_report,
    }


class DistributedLag:
    """The ``dlr`` method: forecasts a sign target from the fit, in shadow (ADR-004 §3).

    The forecast day's lag-0 dose and any unknown lagged dose is taken at the item's mean known
    dose, and listed as missing; a covariate with no value for the forecast day is left out of the
    fit and listed as missing (ADR-003). With too little data the forecast is the prior.
    """

    name = "dlr"
    version = "1"
    targets = SIGN_TARGETS
    key_signals = ("measure_log", "food", "phase_rating", "medicine_dose")

    def forecast(self, view: StoreView, origin: datetime, target: Target) -> Forecast:
        """Forecast ``target`` for the window after ``origin`` from ``view`` alone."""
        zone = local_zone(view, origin, target.kind)
        start, end = window_for(target, origin, zone)
        data = _gather(view, origin, target, zone)
        report: InputReport = data["report"]
        known = [v for v in data["outcome"].values() if v is not None]
        distribution = prior(target)
        from_data = False
        extra: list[MissingInput] = []
        if len(known) >= 3:
            sd = max(statistics.stdev(known), SIGMA_FLOOR * target.span)
            kwargs = {
                "target_sd": sd,
                "directions": item_directions(target.dosha),
                "habit": data["habit"],
                "numeric": data["numeric"],
                "categorical": data["categorical"],
            }
            fit = fit_dlr(data["days"], data["outcome"], data["doses"], **kwargs)
            if fit["status"] == "ok":
                today = data["days"][-1]
                target_day = today + timedelta(days=1)
                # Covariates the forecast day does not know are left out and the fit is redone.
                absent = [
                    name
                    for name in [*data["numeric"], *data["categorical"]]
                    if name == "others_done"
                    or (data["numeric"].get(name) or data["categorical"].get(name) or {}).get(today)
                    is None
                ]
                absent += [
                    f"habit:{item}"
                    for item, levels in data["habit"].items()
                    if levels.get(today) is None
                ]
                fit = fit_dlr(
                    data["days"], data["outcome"], data["doses"], exclude=absent, **kwargs
                )
            if fit["status"] == "ok":
                values: dict[str, float] = {}
                other_dose, other_flag = (
                    _pooled_series(
                        fit["pooled"],
                        data["doses"],
                        data["days"][0] - timedelta(days=MAX_LAG),
                        target_day,
                    )
                    if fit["pooled"]
                    else ({}, {})
                )
                for column in fit["columns"][1:]:
                    kind, _, rest = column.partition(":")
                    if kind == "known":
                        _, _, lag_text = rest.rpartition(":lag")
                        values[column] = float(
                            other_flag[target_day - timedelta(days=int(lag_text))] or 0.0
                        )
                    elif kind == "dose":
                        item, _, lag_text = rest.rpartition(":lag")
                        series = other_dose if item == OTHER else data["doses"][item]
                        when = target_day - timedelta(days=int(lag_text))
                        said = series.get(when)
                        if item == OTHER and not other_flag.get(when):
                            extra.append(MissingInput(f"dose:{item}", "not_logged", 0.0))
                        if said is None:
                            has = [v for v in series.values() if v is not None]
                            said = statistics.fmean(has)
                            extra.append(MissingInput(f"dose:{item}", "not_logged", 0.0))
                        values[column] = float(said)
                    elif kind == "habit":
                        level = data["habit"][rest][today]
                        has = [v for v in data["doses"][rest].values() if v is not None]
                        values[column] = float(level * statistics.fmean(has))
                    elif kind == "cov":
                        values[column] = float(data["numeric"][rest][today])
                    else:
                        name, _, level_name = rest.partition("=")
                        now = data["categorical"][name].get(today)
                        values[column] = 1.0 if now == level_name else 0.0
                mu, sigma = predict_dlr(fit, values)
                from_data = True
                distribution = {
                    "type": "gaussian",
                    "mu": mu,
                    "sigma": max(sigma, SIGMA_FLOOR * target.span),
                }
                extra += [MissingInput(name, "no_data", 0.0) for name in fit["missing"]]
                extra += [MissingInput(name, "not_logged", 0.0) for name in absent]
        basis = "data" if from_data else "prior"
        report = replace(
            report,
            missing=[*report.missing, *extra],
            used=report.used + ([UsedInput("exposures", [], 0.0)] if data["doses"] else []),
            basis=basis,
        )
        return Forecast(
            self.name, self.version, target.id, start, end, origin, distribution, report
        )


DLR = DistributedLag()
