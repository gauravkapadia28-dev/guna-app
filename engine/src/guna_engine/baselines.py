"""Personal rolling biometric baselines and artifact flags (Release 3, Pulse).

No single-night grading and zero mapping from watch signals into guṇa or doṣa
scores (hard rule 6; Gupta et al. 2025). Missing/unworn nights stay ``null`` (hollow
gaps, ADR-003). Artifact flags exclude noisy nights from baseline medians without
deleting raw passive rows (hard rule 4).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

import statistics
from datetime import UTC, date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from .coverage import InputReport, MissingInput, UsedInput
from .logical_day import DEFAULT_ROLLOVER_HOUR, logical_day
from .night_hr import night_heart_rate
from .sleep_bouts import sleep_awakenings
from .sleep_time import has_precise_sleep_interval
from .store import Store, StoreView

FLAG_SECTION = "biometric_flags"
VALID_REASONS = ("loose_strap", "illness", "travel", "other")
VALID_WINDOWS = (7, 14, 28)
SKIN_TEMP_BASELINE_DAYS = 14


def set_biometric_flag(
    store: Store,
    day: date,
    excluded: bool,
    reason: str = "other",
) -> dict[str, Any]:
    """Flag or unflag one night/day as excluded from rolling baseline calculations."""
    if reason not in VALID_REASONS:
        raise ValueError(f"reason must be one of {VALID_REASONS}")
    data = {"date": day.isoformat(), "excluded": bool(excluded), "reason": reason}
    store.put_profile_item(FLAG_SECTION, day.isoformat(), data)
    return data


def list_biometric_flags(view: StoreView) -> dict[str, dict[str, Any]]:
    """Current flag per ISO date string."""
    out: dict[str, dict[str, Any]] = {}
    for item in view.profile_items(FLAG_SECTION):
        key = item.get("date")
        if isinstance(key, str) and key:
            out[key] = {
                "date": key,
                "excluded": bool(item.get("excluded", False)),
                "reason": str(item.get("reason", "other")),
            }
    return out


def _quantiles(values: list[float]) -> tuple[float | None, float | None, float | None]:
    """(median, q25, q75) using inclusive median splits; None if empty."""
    if not values:
        return None, None, None
    s = sorted(values)
    med = statistics.median(s)
    if len(s) == 1:
        return med, med, med
    mid = len(s) // 2
    lower = s[:mid]
    upper = s[mid:] if len(s) % 2 == 0 else s[mid + 1 :]
    q25 = statistics.median(lower) if lower else med
    q75 = statistics.median(upper) if upper else med
    return med, q25, q75


def _rolling_points(
    dates: list[date],
    raw: dict[date, float],
    flags: dict[str, dict[str, Any]],
    window_days: int,
) -> list[dict[str, Any]]:
    points: list[dict[str, Any]] = []
    for d in dates:
        key = d.isoformat()
        flag = flags.get(key)
        excluded = bool(flag and flag["excluded"])
        reason = flag["reason"] if excluded and flag else None
        lo = d - timedelta(days=window_days - 1)
        baseline_vals = [
            v
            for bd, v in raw.items()
            if lo <= bd <= d and not (flags.get(bd.isoformat()) or {}).get("excluded", False)
        ]
        med, q25, q75 = _quantiles(baseline_vals)
        points.append(
            {
                "date": key,
                "value": raw.get(d),
                "excluded": excluded,
                "exclude_reason": reason,
                "median": med,
                "q25": q25,
                "q75": q75,
                "baseline_n": len(baseline_vals),
            }
        )
    return points


def _daily_passive_means(
    view: StoreView,
    kind: str,
    field: str,
    first: date,
    now: datetime,
    tz: str,
    rollover_hour: int,
) -> tuple[dict[date, float], set[str]]:
    start = datetime(first.year, first.month, first.day, tzinfo=ZoneInfo(tz)).astimezone(
        UTC
    ) - timedelta(days=1)
    buckets: dict[date, list[float]] = {}
    sources: set[str] = set()
    for e in view.current(kind, start, now):
        val = e.payload.get(field)
        if isinstance(val, bool) or not isinstance(val, (int, float)):
            continue
        d = logical_day(e.occurred_start, tz, rollover_hour)
        if d >= first:
            buckets.setdefault(d, []).append(float(val))
            sources.add(e.source)
    return {d: statistics.fmean(vals) for d, vals in buckets.items()}, sources


def _utc_iso(moment: datetime) -> str:
    return moment.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def _sleep_quality(entry: Any) -> float | None:
    q = entry.payload.get("quality")
    if isinstance(q, (int, float)) and not isinstance(q, bool):
        return float(q)
    return None


def _sleep_wakes(entry: Any) -> int | None:
    awk_raw = entry.payload.get("awakenings")
    if awk_raw is not None and (isinstance(awk_raw, bool) or not isinstance(awk_raw, int)):
        return None
    return sleep_awakenings(entry)


def _sleep_report_summary(entry: Any) -> dict[str, Any]:
    nap_raw = entry.payload.get("nap")
    return {
        "entry_id": entry.entry_id,
        "start": _utc_iso(entry.occurred_start),
        "end": _utc_iso(entry.occurred_end),
        "precision": entry.precision,
        "tz": entry.tz,
        "quality": _sleep_quality(entry),
        "awakenings": _sleep_wakes(entry),
        "nap": nap_raw if isinstance(nap_raw, bool) else None,
    }


def _sleep_durations_and_quality(
    view: StoreView,
    first: date,
    now: datetime,
    tz: str,
    rollover_hour: int,
    shown_dates: set[date] | None = None,
) -> tuple[
    dict[date, float],
    dict[date, str],
    dict[date, float],
    dict[date, int],
    dict[date, list[dict[str, Any]]],
    set[str],
    set[date],
    set[date],
]:
    start = datetime(first.year, first.month, first.day, tzinfo=ZoneInfo(tz)).astimezone(
        UTC
    ) - timedelta(days=2)
    by_day_entries: dict[date, list[Any]] = {}
    for e in view.current("sleep", start, now):
        d = logical_day(e.occurred_end, tz, rollover_hour)
        if d < first:
            continue
        by_day_entries.setdefault(d, []).append(e)

    durations: dict[date, float] = {}
    entry_ids: dict[date, str] = {}
    quality: dict[date, float] = {}
    awakenings: dict[date, int] = {}
    other_reports: dict[date, list[dict[str, Any]]] = {}
    sources: set[str] = set()
    interval_unknown_days: set[date] = set()
    nap_only_days: set[date] = set()

    for d, entries in by_day_entries.items():
        winner = None
        best_hours = -1.0
        for e in entries:
            if has_precise_sleep_interval(e) and e.payload.get("nap") is not True:
                hours = (e.occurred_end - e.occurred_start).total_seconds() / 3600.0
                if winner is None or hours > best_hours:
                    winner = e
                    best_hours = hours
        if winner is not None:
            durations[d] = best_hours
            entry_ids[d] = winner.entry_id
            q = _sleep_quality(winner)
            if q is not None:
                quality[d] = q
            awk = _sleep_wakes(winner)
            if awk is not None:
                awakenings[d] = awk
            if shown_dates is None or d in shown_dates:
                sources.add(winner.source)

        others = []
        for e in entries:
            if winner is not None and e.entry_id == winner.entry_id:
                continue
            if (
                _sleep_quality(e) is not None
                or _sleep_wakes(e) is not None
                or e.precision == "within_30min"
                or e.payload.get("nap") is True
            ):
                others.append(e)
        if others:
            others.sort(key=lambda e: (e.occurred_start.astimezone(UTC), e.entry_id))
            other_reports[d] = [_sleep_report_summary(e) for e in others]
            if winner is None:
                if any(not has_precise_sleep_interval(e) for e in others):
                    interval_unknown_days.add(d)
                else:
                    nap_only_days.add(d)

    return (
        durations,
        entry_ids,
        quality,
        awakenings,
        other_reports,
        sources,
        interval_unknown_days,
        nap_only_days,
    )


def baselines_series(
    view: StoreView,
    now: datetime,
    tz: str = "UTC",
    rollover_hour: int = DEFAULT_ROLLOVER_HOUR,
    window_days: int = 14,
    span_days: int = 28,
) -> dict[str, Any]:
    """Build Pulse series with rolling median/IQR bands and aligned felt states (no grading)."""
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    if window_days not in VALID_WINDOWS:
        raise ValueError(f"window_days must be one of {VALID_WINDOWS}")
    if not 7 <= span_days <= 90:
        raise ValueError("span_days must be from 7 to 90")

    today = logical_day(now, tz, rollover_hour)
    shown_dates = [today - timedelta(days=span_days - 1 - i) for i in range(span_days)]
    history_start = shown_dates[0] - timedelta(days=max(window_days, SKIN_TEMP_BASELINE_DAYS))
    flags = list_biometric_flags(view)

    (
        sleep_h,
        sleep_ids,
        sleep_q,
        sleep_awk,
        other_sleep_reports,
        sleep_sources,
        interval_unknown_days,
        nap_only_days,
    ) = _sleep_durations_and_quality(view, history_start, now, tz, rollover_hour, set(shown_dates))
    hr_reading = night_heart_rate(
        view,
        now,
        days=min(60, span_days + window_days),
        tz=tz,
        rollover_hour=rollover_hour,
    )
    night_hr_map: dict[date, float] = {}
    for n in hr_reading.nights:
        if n.bpm_low is not None:
            night_hr_map[date.fromisoformat(n.date)] = float(n.bpm_low)

    spo2_raw, spo2_src = _daily_passive_means(
        view, "spo2", "percent", history_start, now, tz, rollover_hour
    )
    hrv_raw, hrv_src = _daily_passive_means(
        view, "hrv", "rmssd_ms", history_start, now, tz, rollover_hour
    )
    skin_raw, skin_src = _daily_passive_means(
        view, "skin_temp_delta", "celsius", history_start, now, tz, rollover_hour
    )

    # Skin temp is ALWAYS expressed relative to the 14-day nocturnal median (never daytime absolute).
    skin_points = _rolling_points(shown_dates, skin_raw, flags, SKIN_TEMP_BASELINE_DAYS)
    for pt in skin_points:
        pt["delta_from_median"] = (
            pt["value"] - pt["median"]
            if pt["value"] is not None and pt["median"] is not None
            else None
        )

    mood_raw, mood_src = _daily_passive_means(
        view, "mood_moment", "mood", shown_dates[0], now, tz, rollover_hour
    )
    energy_raw, _ = _daily_passive_means(
        view, "mood_moment", "energy", shown_dates[0], now, tz, rollover_hour
    )

    used: list[UsedInput] = []
    missing: list[MissingInput] = []
    for name, data, src in (
        ("sleep", sleep_h, sleep_sources),
        ("heart_rate", night_hr_map, {"passive"} if night_hr_map else set()),
        ("spo2", spo2_raw, spo2_src),
        ("hrv", hrv_raw, hrv_src),
        ("skin_temp_delta", skin_raw, skin_src),
        ("mood_moment", mood_raw, mood_src),
    ):
        known_shown = sum(1 for d in shown_dates if d in data)
        if known_shown:
            used.append(UsedInput(name, sorted(src), known_shown / span_days))
        if known_shown < span_days:
            if name == "sleep":
                unk_interval = sum(1 for d in shown_dates if d in interval_unknown_days)
                nap_only = sum(1 for d in shown_dates if d in nap_only_days)
                unlogged = span_days - known_shown - unk_interval - nap_only
                if unlogged > 0:
                    missing.append(MissingInput("sleep", "not_logged", 24.0 * unlogged))
                if unk_interval > 0:
                    missing.append(MissingInput("sleep_interval", "interval_unknown", 0.0))
                if nap_only > 0:
                    missing.append(MissingInput("sleep_main", "nap_only", 0.0))
            else:
                reason = "not_logged" if name == "mood_moment" else "no_data"
                missing.append(MissingInput(name, reason, 24.0 * (span_days - known_shown)))

    total_known = sum(u.coverage for u in used) / 6.0 if used else 0.0
    report = InputReport(used, missing, min(total_known, 1.0), "data" if used else "prior")

    return {
        "window_days": window_days,
        "span_days": span_days,
        "dates": [d.isoformat() for d in shown_dates],
        "series": {
            "sleep_hours": _rolling_points(shown_dates, sleep_h, flags, window_days),
            "night_hr_low": _rolling_points(shown_dates, night_hr_map, flags, window_days),
            "spo2_percent": _rolling_points(shown_dates, spo2_raw, flags, window_days),
            "hrv_rmssd": _rolling_points(shown_dates, hrv_raw, flags, window_days),
            "skin_temp_delta": skin_points,
        },
        "felt": [
            {
                "date": d.isoformat(),
                "sleep_entry_id": sleep_ids.get(d),
                "sleep_quality": sleep_q.get(d),
                "awakenings": sleep_awk.get(d),
                "other_sleep_reports": other_sleep_reports.get(d, []),
                "mood": mood_raw.get(d),
                "energy": energy_raw.get(d),
            }
            for d in shown_dates
        ],
        "notes": {
            "skin_temp": "Shown relative to your 14-day median (delta °C).",
            "spo2": "Coarse overnight trend only — no single-night cutoffs or medical alerts.",
            "mapping": "Felt state and watch signals stay side by side; nothing maps HR/HRV to guṇas.",
        },
        "input_report": report.to_json(),
    }
