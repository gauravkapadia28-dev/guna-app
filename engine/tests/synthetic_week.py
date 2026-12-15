"""One synthetic week of entries, whole or with parts missing (ADR-003, "Consequences").

Every value is drawn from a seed. Rows are generated first and then written, so a week
with gaps is built without them and nothing is ever deleted from a store.
"""

from __future__ import annotations

import random
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Any

from guna_engine.kinds import PASSIVE_KINDS
from guna_engine.store import Store

START = datetime(2026, 1, 5, tzinfo=UTC)
DAYS = 7
TZ = "UTC"
BUCKET = timedelta(minutes=15)
DISHES = tuple(f"Dish {n}" for n in range(1, 6))


@dataclass(frozen=True)
class Row:
    """One entry to write. A manual range is part_of_day; an instant is exact.

    ``detected`` marks a range a band recorded and he confirmed: a confirmed draft.
    """

    kind: str
    payload: dict[str, Any]
    start: datetime
    end: datetime
    passive: bool
    detected: bool = False


@dataclass(frozen=True)
class Removed:
    """What ``drop`` left out: whole kinds, and ``[start, end)`` stretches of all kinds."""

    signals: frozenset[str]
    ranges: tuple[tuple[datetime, datetime], ...]

    def hides(self, row: Row) -> bool:
        return row.kind in self.signals or any(
            row.start < b and (row.end > a or row.start >= a) for a, b in self.ranges
        )


def _manual_rows(rng: random.Random, day: datetime, number: int) -> list[Row]:
    def at(first_hour: int, hours: int) -> datetime:
        return day + timedelta(hours=first_hour, minutes=rng.randrange(hours * 60))

    def entry(kind: str, payload: dict[str, Any], start: datetime, minutes: int = 0) -> Row:
        return Row(kind, payload, start, start + timedelta(minutes=minutes), passive=False)

    asleep = at(21, 4)
    sleep = {"quality": rng.randint(1, 5), "awakenings": rng.randint(0, 4)}
    woke = asleep + timedelta(minutes=rng.randint(300, 540))
    rows = [Row("sleep", sleep, asleep, woke, passive=False, detected=True)]
    for hour in (7, 12, 19):
        food = {
            "items": rng.sample(DISHES, rng.randint(1, 2)),
            "portion": rng.choice(("small", "usual", "large", "overfull")),
            # Fixed, not drawn, so the seeded draws of every other field stay as they were.
            "hunger_before": (number + hour) % 4,
        }
        rows.append(entry("food", food, at(hour, 3)))
    for hour in (9, 17):
        mood = {"mood": rng.randint(-3, 3), "energy": rng.randint(-3, 3)}
        rows.append(entry("mood_moment", mood, at(hour, 3)))
    signs = {name: rng.randint(0, 3) for name in ("dryness", "heaviness", "appetite")}
    signs["bloating"] = number % 4
    rows.append(entry("body_signs", signs, at(8, 2)))
    if number % 2 == 0:
        exercise = {
            "type": rng.choice(("walk", "run", "cycle", "yoga", "strength")),
            "intensity": rng.choice(("light", "moderate", "vigorous")),
        }
        rows.append(entry("exercise", exercise, at(15, 2), rng.randint(15, 60)))
    return rows


def _dose_row(seed: int, day: datetime, number: int) -> Row:
    """One dose of a synthetic medicine. Its own stream leaves the other rows unchanged."""
    rng = random.Random(f"{seed}:dose:{number}")
    at = day + timedelta(hours=8, minutes=rng.randrange(120))
    return Row("medicine_dose", {"medicine_id": "med-a"}, at, at, passive=False)


def _phase_row(seed: int, day: datetime, number: int) -> Row:
    """The day's synthetic phase rating. Its own stream, like the dose row."""
    rng = random.Random(f"{seed}:phase:{number}")
    at = day + timedelta(hours=20, minutes=rng.randrange(120))
    return Row("phase_rating", {"phase": rng.randint(-4, 4)}, at, at, passive=False)


def _passive_rows(rng: random.Random, day: datetime) -> list[Row]:
    def entry(kind: str, payload: dict[str, Any], start: datetime, length: timedelta) -> Row:
        return Row(kind, payload, start, start + length, passive=True)

    rows = []
    bucket = day + timedelta(hours=7)
    while bucket < day + timedelta(hours=23):
        low = rng.randint(50, 80)
        heart = {"bpm_min": low, "bpm_avg": low + rng.randint(2, 20), "bpm_max": low + 40}
        rows.append(entry("steps", {"count": rng.randint(0, 900)}, bucket, BUCKET))
        rows.append(entry("heart_rate", heart, bucket, BUCKET))
        bucket += BUCKET
    night = day + timedelta(hours=3, minutes=rng.randrange(60))
    rows.append(entry("hrv", {"rmssd_ms": rng.randint(15, 90)}, night, timedelta()))
    for hour in (8, 13, 18, 22):
        seconds = rng.randint(30, 1800)
        start = day + timedelta(hours=hour, minutes=rng.randrange(30))
        length = timedelta(seconds=seconds)
        rows.append(entry("screen_session", {"seconds": seconds}, start, length))
    return [row for row in rows if row.kind in PASSIVE_KINDS]


def week_rows(seed: int, *, manual: bool, passive: bool, start: datetime) -> list[Row]:
    """The week's rows. Manual and passive rows each have their own stream, so
    leaving one group out does not change the other."""
    by_hand, sensed = random.Random(f"{seed}:manual"), random.Random(f"{seed}:passive")
    rows: list[Row] = []
    for number in range(DAYS):
        day = start + timedelta(days=number)
        if manual:
            rows += _manual_rows(by_hand, day, number)
            rows.append(_dose_row(seed, day, number))
            rows.append(_phase_row(seed, day, number))
        if passive:
            rows += _passive_rows(sensed, day)
    return rows


def _write(store: Store, rows: list[Row], *, passive: bool, start: datetime) -> None:
    with store.transaction():
        for number, row in enumerate(rows):
            if row.passive:
                ref = f"synthetic:{row.kind}:{number}"
                span = (row.start, row.end)
                store.record_passive(row.kind, row.payload, span, ref, row.end, TZ)
            elif row.detected:
                ref = f"synthetic:{row.kind}:{number}"
                span = (row.start, row.end)
                _, draft = store.record_passive(
                    row.kind, row.payload, span, ref, row.end, TZ, source="draft"
                )
                store.confirm_draft(draft.entry_id)
            elif row.start == row.end:
                store.record(row.kind, row.payload, row.start, "exact", "manual", TZ)
            else:
                span = (row.start, row.end)
                store.record(row.kind, row.payload, span, "part_of_day", "manual", TZ)
        if passive:
            signals = dict.fromkeys(sorted(PASSIVE_KINDS), "ok")
            for tick in range(timedelta(days=DAYS) // BUCKET):
                store.heartbeat("collector", start + tick * BUCKET, signals)


def make_week(
    store: Store,
    seed: int,
    *,
    manual: bool = True,
    passive: bool = True,
    start: datetime = START,
) -> None:
    """Write one synthetic week. Passive weeks also get a heartbeat every 15 minutes."""
    rows = week_rows(seed, manual=manual, passive=passive, start=start)
    _write(store, rows, passive=passive, start=start)


def drop(store_path: str, seed: int, *, signals: int, ranges: int) -> tuple[Store, Removed]:
    """The week of ``seed`` with gaps, written to a new store at ``store_path``.

    Leaves out ``signals`` randomly chosen kinds and ``ranges`` stretches of 1-12 hours
    across all kinds. Heartbeats stay, so the app still counts as running.
    """
    rng = random.Random(f"{seed}:drop")
    rows = week_rows(seed, manual=True, passive=True, start=START)
    kinds = sorted({row.kind for row in rows})
    spans = []
    for _ in range(ranges):
        first = START + timedelta(minutes=rng.randrange(DAYS * 24 * 60))
        spans.append((first, first + timedelta(minutes=rng.randint(60, 12 * 60))))
    removed = Removed(frozenset(rng.sample(kinds, signals)), tuple(spans))
    store = Store(store_path)
    _write(store, [r for r in rows if not removed.hides(r)], passive=True, start=START)
    return store, removed
