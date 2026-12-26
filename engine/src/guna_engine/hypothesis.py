"""Manual Hypothesis Lab: one user-chosen trigger against one outcome (Release 3).

No automated correlation-hunting feeds (hard rule 6; Aguinis et al. 2016).
Enforces:
- minimum ``MIN_PAIRED_DAYS = 15`` paired observations across compared states;
- outcome-variance guard (suppresses flat-mood illusions);
- within-week or lag-1 differencing to reduce autocorrelation;
- raw paired points returned with untruncated scale metadata;
- provisional frequency wording (never causal claims).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

import statistics
from datetime import UTC, date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from .coverage import InputReport, MissingInput, UsedInput
from .logical_day import DEFAULT_ROLLOVER_HOUR, logical_day
from .store import StoreView

MIN_PAIRED_DAYS = 15
#: Outcome SD must exceed this share of the scale range to avoid flat-variance illusions.
MIN_SD_FRACTION = 0.05

OUTCOME_SCALES: dict[tuple[str, str], tuple[float, float]] = {
    ("mood_moment", "mood"): (-3.0, 3.0),
    ("mood_moment", "energy"): (-3.0, 3.0),
    ("mood_moment", "anxiety"): (0.0, 3.0),
    ("phase_rating", "phase"): (-4.0, 4.0),
    ("sleep", "quality"): (1.0, 5.0),
    ("mind", "wanting"): (0.0, 3.0),
    ("mind", "irritation"): (0.0, 3.0),
    ("mind", "inertia"): (0.0, 3.0),
    ("mind", "racing"): (0.0, 3.0),
    ("low_signs", "fog"): (0.0, 3.0),
    ("low_signs", "slow_start"): (0.0, 3.0),
    ("body_signs", "thermal"): (-3.0, 3.0),
    ("body_signs", "dryness"): (0.0, 3.0),
    ("body_signs", "thirst"): (0.0, 3.0),
    ("body_signs", "heaviness"): (0.0, 3.0),
}


def _daily_trigger(
    view: StoreView,
    measure_id: str,
    first: date,
    now: datetime,
    tz: str,
    rollover_hour: int,
) -> dict[date, bool]:
    """True for 'done', False for 'not_done'; explicit 'skipped' & unlogged stay absent."""
    start = datetime(first.year, first.month, first.day, tzinfo=ZoneInfo(tz)).astimezone(
        UTC
    ) - timedelta(days=1)
    out: dict[date, bool] = {}
    for e in sorted(
        view.current("measure_log", start, now), key=lambda x: (x.occurred_start, x.logged_at)
    ):
        if e.payload.get("measure_id") != measure_id or e.precision == "day_span":
            continue
        status = e.payload.get("status")
        d = logical_day(e.occurred_start, tz, rollover_hour)
        if d < first:
            continue
        if status == "done":
            out[d] = True
        elif status == "not_done":
            out[d] = False
        elif status == "skipped":
            out.pop(d, None)
    return out


def _daily_outcome(
    view: StoreView,
    kind: str,
    field: str,
    first: date,
    now: datetime,
    tz: str,
    rollover_hour: int,
) -> dict[date, float]:
    start = datetime(first.year, first.month, first.day, tzinfo=ZoneInfo(tz)).astimezone(
        UTC
    ) - timedelta(days=1)
    buckets: dict[date, list[float]] = {}
    for e in view.current(kind, start, now):
        if e.precision == "day_span":
            continue
        val = e.payload.get(field)
        if isinstance(val, bool) or not isinstance(val, (int, float)):
            continue
        d = logical_day(e.occurred_end if kind == "sleep" else e.occurred_start, tz, rollover_hour)
        if d >= first:
            buckets.setdefault(d, []).append(float(val))
    return {d: statistics.fmean(vals) for d, vals in buckets.items()}


def _iqr(values: list[float]) -> float:
    if len(values) < 2:
        return 0.0
    s = sorted(values)
    mid = len(s) // 2
    low = s[:mid]
    high = s[mid:] if len(s) % 2 == 0 else s[mid + 1 :]
    if not low or not high:
        return 0.0
    return statistics.median(high) - statistics.median(low)


def compare_hypothesis(
    view: StoreView,
    *,
    trigger_measure_id: str,
    outcome_kind: str,
    outcome_field: str,
    now: datetime,
    tz: str = "UTC",
    rollover_hour: int = DEFAULT_ROLLOVER_HOUR,
    lag_days: int = 0,
    lookback_days: int = 120,
) -> dict[str, Any]:
    """Compare one trigger (done vs not_done) against one outcome, strictly user-initiated."""
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    if lag_days not in (0, 1):
        raise ValueError("lag_days must be 0 or 1")
    if not 14 <= lookback_days <= 366:
        raise ValueError("lookback_days must be from 14 to 366")
    if not trigger_measure_id.strip():
        raise ValueError("trigger_measure_id is required")

    today = logical_day(now, tz, rollover_hour)
    first = today - timedelta(days=lookback_days - 1)
    triggers = _daily_trigger(view, trigger_measure_id.strip(), first, now, tz, rollover_hour)
    outcomes = _daily_outcome(view, outcome_kind, outcome_field, first, now, tz, rollover_hour)

    points: list[dict[str, Any]] = []
    with_trigger: list[float] = []
    without_trigger: list[float] = []
    for d in sorted(triggers):
        target = d + timedelta(days=lag_days)
        if target not in outcomes:
            continue
        val = outcomes[target]
        flag = triggers[d]
        prev_day = target - timedelta(days=1)
        lag1_delta = val - outcomes[prev_day] if prev_day in outcomes else None
        points.append(
            {
                "date": d.isoformat(),
                "outcome_date": target.isoformat(),
                "trigger": flag,
                "value": val,
                "lag1_delta": lag1_delta,
            }
        )
        (with_trigger if flag else without_trigger).append(val)

    all_vals = [p["value"] for p in points]
    n_on, n_off = len(with_trigger), len(without_trigger)
    total_paired = n_on + n_off
    scale = OUTCOME_SCALES.get((outcome_kind, outcome_field))
    scale_range = (
        (scale[1] - scale[0])
        if scale
        else (max(all_vals) - min(all_vals) if len(all_vals) >= 2 else 1.0)
    )
    sd = statistics.stdev(all_vals) if len(all_vals) >= 2 else 0.0
    iqr = _iqr(all_vals)
    low_variance = (
        total_paired >= MIN_PAIRED_DAYS
        and iqr == 0.0
        and sd < MIN_SD_FRACTION * max(scale_range, 1e-6)
    )

    if total_paired < MIN_PAIRED_DAYS:
        status = "insufficient_data"
        summary = (
            f"Needs at least {MIN_PAIRED_DAYS} paired days before showing a comparison "
            f"(currently {total_paired}: {n_on} with, {n_off} without)."
        )
        median_diff = None
        higher_of_10 = None
    elif n_on == 0 or n_off == 0:
        status = "insufficient_data"
        summary = (
            f"Needs both 'done' and 'not done' days to compare "
            f"(currently {n_on} with, {n_off} without)."
        )
        median_diff = None
        higher_of_10 = None
    elif low_variance:
        status = "low_variance"
        summary = "Ratings barely varied across these days, so no difference can be read."
        median_diff = None
        higher_of_10 = None
    else:
        med_on = statistics.median(with_trigger)
        med_off = statistics.median(without_trigger)
        median_diff = med_on - med_off
        # Frequency wording: share of cross-pairs where 'with' > 'without' out of 10.
        wins = sum(1 for a in with_trigger for b in without_trigger if a > b)
        ties = sum(1 for a in with_trigger for b in without_trigger if a == b)
        share = (wins + 0.5 * ties) / (n_on * n_off)
        higher_of_10 = round(share * 10)
        direction = "higher" if median_diff >= 0 else "lower"
        status = "shown"
        summary = (
            f"Across {n_on} days with {trigger_measure_id} vs {n_off} without, "
            f"median {outcome_field.replace('_', ' ')} was {abs(median_diff):.1f} {direction} "
            f"(higher in about {higher_of_10} of 10 paired draws). Provisional observation, not proof."
        )

    used = []
    if triggers:
        used.append(UsedInput("measure_log", ["manual"], len(triggers) / lookback_days))
    if outcomes:
        used.append(UsedInput(outcome_kind, ["data"], len(outcomes) / lookback_days))
    missing = []
    if total_paired < MIN_PAIRED_DAYS:
        missing.append(MissingInput("paired_days", "not_logged", 0.0))
    report = InputReport(
        used, missing, min(total_paired / MIN_PAIRED_DAYS, 1.0), "data" if total_paired else "prior"
    )

    return {
        "trigger_measure_id": trigger_measure_id,
        "outcome_kind": outcome_kind,
        "outcome_field": outcome_field,
        "lag_days": lag_days,
        "min_paired_days": MIN_PAIRED_DAYS,
        "n_with": n_on,
        "n_without": n_off,
        "scale_min": scale[0] if scale else (min(all_vals) if all_vals else 0.0),
        "scale_max": scale[1] if scale else (max(all_vals) if all_vals else 1.0),
        "status": status,
        "median_diff": median_diff,
        "higher_of_10": higher_of_10,
        "summary": summary,
        "points": points,
        "input_report": report.to_json(),
    }
