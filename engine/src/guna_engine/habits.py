"""Active and archived habits in append-only ``profile_items`` (hard rule 4).

No SQLite DDL changes are needed: habits live in ``profile_items`` under section
``habits``. Archiving writes a new version with ``status="archived"`` and never
deletes history. Missing days are always ``unknown``, never zero or failure (ADR-003).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

import uuid
from dataclasses import asdict, dataclass
from datetime import UTC, date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from .coverage import InputReport, MissingInput, UsedInput
from .logical_day import DEFAULT_ROLLOVER_HOUR, logical_day
from .measures import load_measures
from .store import Store, StoreView

SECTION = "habits"
ACTIVE = "active"
ARCHIVED = "archived"
VALID_STATUSES = (ACTIVE, ARCHIVED)
VALID_CADENCES = ("daily", "per_week")
SOFT_CAP_MAX = 12
DEFAULT_SUMMARY_DAYS = 28
MAX_RESERVES_PER_WEEK = 2
MEASURE_LOG_KIND = "measure_log"


def habit_measure_key(habit_id: str) -> str:
    """The ``measure_log.measure_id`` used when a habit is not linked to a catalogue measure."""
    return f"habit:{habit_id}"


@dataclass(frozen=True)
class HabitRecord:
    """One habit's current definition."""

    habit_id: str
    label: str
    measure_id: str | None
    status: str
    cadence: str
    target_per_week: int | None
    preferred_days: list[int]
    skip_reserves_per_week: int
    cue: str | None
    first_action: str | None
    obstacle_plan: str | None
    created_at: str

    def log_key(self) -> str:
        return self.measure_id or habit_measure_key(self.habit_id)

    def to_json(self) -> dict[str, Any]:
        return asdict(self)


@dataclass(frozen=True)
class HabitSummary:
    """Calm 4-state rolling counts over a window ending today (no reset-to-zero streaks)."""

    habit_id: str
    days: int
    done: int
    not_done: int
    skipped: int
    unknown: int
    week_done: int
    week_target: int
    reserve_skips_used_this_week: int
    reserve_skips_total: int
    today_status: str
    daily_states: list[dict[str, str]]
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        return {
            **asdict(self),
            "input_report": self.input_report.to_json(),
        }


def _clean_optional_text(value: Any, field: str, max_len: int = 240) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise ValueError(f"{field} must be a string")  # noqa: TRY004
    text = value.strip()
    if not text:
        return None
    if len(text) > max_len:
        raise ValueError(f"{field} must be at most {max_len} characters")
    return text


def _clean_int(value: Any, field: str, low: int, high: int) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or not low <= value <= high:
        raise ValueError(f"{field} must be a whole number from {low} to {high}")
    return value


def _check_measure_id(measure_id: str | None) -> str | None:
    if measure_id is None:
        return None
    if not isinstance(measure_id, str) or not measure_id.strip():
        raise ValueError("measure_id must be a non-empty string or null")
    mid = measure_id.strip()
    catalogue = {m.id: m for m in load_measures().measures}
    if mid not in catalogue:
        raise ValueError(f"unknown measure_id {mid!r}")
    if catalogue[mid].gate in ("G2", "G3"):
        # Hard rule 5: G2/G3 are never offered or tracked as daily habits.
        raise ValueError(f"measure {mid!r} is gated ({catalogue[mid].gate}) and cannot be a habit")
    return mid


def _from_data(habit_id: str, data: dict[str, Any]) -> HabitRecord:
    return HabitRecord(
        habit_id=habit_id,
        label=str(data.get("label", "")),
        measure_id=data.get("measure_id"),
        status=str(data.get("status", ACTIVE)),
        cadence=str(data.get("cadence", "daily")),
        target_per_week=data.get("target_per_week"),
        preferred_days=list(data.get("preferred_days", [])),
        skip_reserves_per_week=int(data.get("skip_reserves_per_week", 0)),
        cue=data.get("cue"),
        first_action=data.get("first_action"),
        obstacle_plan=data.get("obstacle_plan"),
        created_at=str(data.get("created_at", "")),
    )


def save_habit(
    store: Store,
    *,
    label: str,
    habit_id: str | None = None,
    measure_id: str | None = None,
    status: str = ACTIVE,
    cadence: str = "daily",
    target_per_week: int | None = None,
    preferred_days: list[int] | None = None,
    skip_reserves_per_week: int = 0,
    cue: str | None = None,
    first_action: str | None = None,
    obstacle_plan: str | None = None,
    now: datetime | None = None,
) -> HabitRecord:
    """Create or version a habit in ``profile_items``. Never deletes history."""
    if not isinstance(label, str) or not label.strip():
        raise ValueError("label is required")
    clean_label = label.strip()
    if len(clean_label) > 80:
        raise ValueError("label must be at most 80 characters")
    if status not in VALID_STATUSES:
        raise ValueError(f"status must be one of {VALID_STATUSES}")
    if cadence not in VALID_CADENCES:
        raise ValueError(f"cadence must be one of {VALID_CADENCES}")
    clean_measure = _check_measure_id(measure_id)
    if cadence == "per_week":
        target = _clean_int(
            3 if target_per_week is None else target_per_week, "target_per_week", 1, 7
        )
    else:
        target = (
            None
            if target_per_week is None
            else _clean_int(target_per_week, "target_per_week", 1, 7)
        )
    raw_days = preferred_days or []
    if not isinstance(raw_days, list):
        raise ValueError("preferred_days must be a list of weekdays 1..7")  # noqa: TRY004
    clean_days = sorted({_clean_int(d, "preferred_days", 1, 7) for d in raw_days})
    reserves = _clean_int(
        skip_reserves_per_week, "skip_reserves_per_week", 0, MAX_RESERVES_PER_WEEK
    )
    clean_cue = _clean_optional_text(cue, "cue")
    clean_action = _clean_optional_text(first_action, "first_action")
    clean_obstacle = _clean_optional_text(obstacle_plan, "obstacle_plan")

    hid = habit_id.strip() if isinstance(habit_id, str) and habit_id.strip() else uuid.uuid4().hex
    history = store.profile_history(SECTION, hid)
    created_at = (
        str(history[0].get("created_at"))
        if history and history[0].get("created_at")
        else (now or datetime.now(UTC)).astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")
    )
    record = HabitRecord(
        habit_id=hid,
        label=clean_label,
        measure_id=clean_measure,
        status=status,
        cadence=cadence,
        target_per_week=target,
        preferred_days=clean_days,
        skip_reserves_per_week=reserves,
        cue=clean_cue,
        first_action=clean_action,
        obstacle_plan=clean_obstacle,
        created_at=created_at,
    )
    store.put_profile_item(SECTION, hid, record.to_json())
    return record


def archive_habit(store: Store, habit_id: str) -> HabitRecord:
    """Archive a habit by appending a new version with ``status='archived'``."""
    history = store.profile_history(SECTION, habit_id)
    if not history:
        raise ValueError(f"unknown habit_id {habit_id!r}")
    current = _from_data(habit_id, history[-1])
    updated = {**current.to_json(), "status": ARCHIVED}
    store.put_profile_item(SECTION, habit_id, updated)
    return _from_data(habit_id, updated)


def list_habits(view: StoreView, include_archived: bool = False) -> list[HabitRecord]:
    """Current habits, active first, then by creation time."""
    items = view.profile_items(SECTION)
    records = []
    for item in items:
        hid = item.get("habit_id") or item.get("id")
        if not isinstance(hid, str) or not hid:
            continue
        rec = _from_data(hid, item)
        if include_archived or rec.status == ACTIVE:
            records.append(rec)
    records.sort(key=lambda r: (r.status != ACTIVE, r.created_at, r.label.lower()))
    return records


def habit_summary(
    view: StoreView,
    habit: HabitRecord,
    now: datetime,
    tz: str = "UTC",
    rollover_hour: int = DEFAULT_ROLLOVER_HOUR,
    days: int = DEFAULT_SUMMARY_DAYS,
) -> HabitSummary:
    """Compute calm 4-state rolling counts over ``days`` ending on today's logical day."""
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    if not 1 <= days <= 366:
        raise ValueError("days must be from 1 to 366")
    today = logical_day(now, tz, rollover_hour)
    first = today - timedelta(days=days - 1)
    week_start = today - timedelta(days=6)
    query_start = datetime(first.year, first.month, first.day, tzinfo=ZoneInfo(tz)).astimezone(
        UTC
    ) - timedelta(days=1)
    logs = [
        e
        for e in view.current(MEASURE_LOG_KIND, query_start, now + timedelta(days=1))
        if e.payload.get("measure_id") == habit.log_key() and e.precision != "day_span"
    ]
    by_day: dict[date, str] = {}
    sources: set[str] = set()
    for entry in sorted(logs, key=lambda e: (e.occurred_start, e.logged_at, e.entry_id)):
        d = logical_day(entry.occurred_start, tz, rollover_hour)
        if first <= d <= today:
            status = str(entry.payload.get("status", ""))
            if status in ("done", "not_done", "skipped"):
                by_day[d] = status
                sources.add(entry.source)

    daily_states = []
    counts = {"done": 0, "not_done": 0, "skipped": 0, "unknown": 0}
    week_done = 0
    week_skips = 0
    for offset in range(days):
        d = first + timedelta(days=offset)
        state = by_day.get(d, "unknown")
        counts[state] += 1
        if d >= week_start:
            if state == "done":
                week_done += 1
            elif state == "skipped":
                week_skips += 1
        daily_states.append({"date": d.isoformat(), "status": state})

    known = counts["done"] + counts["not_done"] + counts["skipped"]
    used = [UsedInput(MEASURE_LOG_KIND, sorted(sources), known / days)] if known else []
    missing = (
        [MissingInput(habit.log_key(), "not_logged", 24.0 * counts["unknown"])]
        if counts["unknown"]
        else []
    )
    report = InputReport(used, missing, known / days, "data" if known else "prior")
    target = habit.target_per_week if habit.cadence == "per_week" and habit.target_per_week else 7
    return HabitSummary(
        habit_id=habit.habit_id,
        days=days,
        done=counts["done"],
        not_done=counts["not_done"],
        skipped=counts["skipped"],
        unknown=counts["unknown"],
        week_done=week_done,
        week_target=target,
        reserve_skips_used_this_week=min(week_skips, habit.skip_reserves_per_week),
        reserve_skips_total=habit.skip_reserves_per_week,
        today_status=by_day.get(today, "unknown"),
        daily_states=daily_states,
        input_report=report,
    )


def habits_payload(
    view: StoreView,
    now: datetime,
    tz: str = "UTC",
    rollover_hour: int = DEFAULT_ROLLOVER_HOUR,
    include_archived: bool = False,
    days: int = DEFAULT_SUMMARY_DAYS,
) -> dict[str, Any]:
    """Bridge payload for ``habits.list``."""
    all_records = list_habits(view, include_archived=True)
    active_count = sum(1 for r in all_records if r.status == ACTIVE)
    shown = all_records if include_archived else [r for r in all_records if r.status == ACTIVE]
    return {
        "habits": [
            {
                **r.to_json(),
                "summary": habit_summary(view, r, now, tz, rollover_hour, days).to_json(),
            }
            for r in shown
        ],
        "active_count": active_count,
        "soft_cap": SOFT_CAP_MAX,
        "over_soft_cap": active_count > SOFT_CAP_MAX,
    }
