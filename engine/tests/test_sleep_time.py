"""Tests for the pure sleep-interval precision predicate (PRD §3.1, H02a).

Synthetic data only.
"""

from __future__ import annotations

from dataclasses import replace
from datetime import UTC, datetime, timedelta, timezone

import pytest

from guna_engine.sleep_time import has_precise_sleep_interval
from guna_engine.store.store import Entry, Store

DAY = datetime(2026, 3, 8, tzinfo=UTC)
NOW = DAY + timedelta(hours=18)


def _at(hours: float) -> datetime:
    return DAY + timedelta(hours=hours)


def _entry(
    *,
    entry_id: str = "entry-1",
    kind: str = "sleep",
    payload: dict | None = None,
    start: datetime,
    end: datetime,
    precision: str = "exact",
    tz: str = "UTC",
    logged_at: datetime = NOW,
    retracted: bool = False,
    source: str = "manual",
    confirmed: bool = True,
) -> Entry:
    return Entry(
        entry_id=entry_id,
        version=1,
        kind=kind,
        payload={} if payload is None else payload,
        occurred_start=start,
        occurred_end=end,
        precision=precision,
        tz=tz,
        logged_at=logged_at,
        supersedes=None,
        retracted=retracted,
        source=source,
        confirmed=confirmed,
        backfilled=False,
        external_ref=None,
    )


@pytest.fixture
def store():
    s = Store(":memory:", clock=lambda: NOW)
    try:
        yield s
    finally:
        s.close()


def test_prd_sleep_cases_s1_s2_s3_s4_s8_s9(store: Store) -> None:
    s1 = store.record("sleep", {"quality": 1}, _at(13), "within_30min", "manual", "UTC")
    s2 = store.record("sleep", {"quality": 3}, (_at(13), _at(13.5)), "exact", "manual", "UTC")
    s3 = store.record("sleep", {"quality": 4}, (_at(-1), _at(7)), "within_30min", "manual", "UTC")
    s4 = store.record("sleep", {"quality": 2}, (_at(-3), _at(5)), "part_of_day", "manual", "UTC")
    s8 = store.record("sleep", {"quality": 5}, _at(13), "exact", "manual", "UTC")
    s9 = store.record("sleep", {"quality": 4}, (_at(-1), _at(7)), "exact", "manual", "UTC")

    assert has_precise_sleep_interval(s1) is False
    assert (s1.occurred_end - s1.occurred_start) == timedelta(minutes=30)
    assert has_precise_sleep_interval(s2) is True
    assert (s2.occurred_end - s2.occurred_start) == timedelta(minutes=30)
    assert has_precise_sleep_interval(s3) is False
    assert has_precise_sleep_interval(s4) is False
    assert has_precise_sleep_interval(s8) is False
    assert has_precise_sleep_interval(s9) is True


def test_one_minute_exact_interval_is_eligible(store: Store) -> None:
    start = _at(13)
    entry = store.record(
        "sleep", {}, (start, start + timedelta(minutes=1)), "exact", "manual", "UTC"
    )
    assert has_precise_sleep_interval(entry) is True


@pytest.mark.parametrize("minutes", [29, 30, 31])
def test_approximate_tuples_near_30_minutes_are_ineligible(store: Store, minutes: int) -> None:
    start = _at(13)
    entry = store.record(
        "sleep",
        {},
        (start, start + timedelta(minutes=minutes)),
        "within_30min",
        "manual",
        "UTC",
    )
    assert has_precise_sleep_interval(entry) is False


@pytest.mark.parametrize("source", ["manual", "passive", "draft", "import"])
def test_source_and_confirmation_do_not_affect_predicate(store: Store, source: str) -> None:
    exact = store.record(
        "sleep",
        {"quality": 4},
        (_at(-1), _at(7)),
        "exact",
        source,
        "UTC",
        external_ref=f"ext:{source}:exact" if source in {"passive", "import"} else None,
    )
    approx = store.record(
        "sleep",
        {"quality": 4},
        (_at(-1), _at(7)),
        "within_30min",
        source,
        "UTC",
        external_ref=f"ext:{source}:approx" if source in {"passive", "import"} else None,
    )
    assert has_precise_sleep_interval(exact) is True
    assert has_precise_sleep_interval(approx) is False

    assert has_precise_sleep_interval(replace(exact, confirmed=False)) is True
    assert has_precise_sleep_interval(replace(exact, retracted=True)) is True
    assert has_precise_sleep_interval(replace(approx, confirmed=False)) is False
    assert has_precise_sleep_interval(replace(approx, retracted=True)) is False


def test_equal_and_reversed_endpoints_are_ineligible() -> None:
    point = _at(13)
    for precision in ("exact", "within_30min", "part_of_day", "day_span"):
        equal = _entry(start=point, end=point, precision=precision)
        assert has_precise_sleep_interval(equal) is False

    reversed_exact = _entry(start=_at(7), end=_at(6), precision="exact")
    assert has_precise_sleep_interval(reversed_exact) is False


@pytest.mark.parametrize("kind", ["mood_moment", "food", "ac_fan"])
def test_non_sleep_kinds_with_exact_positive_bounds_are_ineligible(kind: str) -> None:
    entry = _entry(kind=kind, start=_at(13), end=_at(14), precision="exact")
    assert has_precise_sleep_interval(entry) is False


def test_explicit_nap_and_payload_details_stay_outside_predicate(store: Store) -> None:
    nap = store.record(
        "sleep",
        {"nap": True, "quality": 1},
        (_at(13), _at(14)),
        "exact",
        "manual",
        "UTC",
    )
    not_nap = store.record(
        "sleep",
        {"nap": False, "awakenings": 0, "wake_bouts": []},
        (_at(13), _at(14)),
        "exact",
        "manual",
        "UTC",
    )
    logged_early = replace(not_nap, entry_id="other-id", logged_at=_at(-10))

    assert has_precise_sleep_interval(nap) is True
    assert has_precise_sleep_interval(not_nap) is True
    assert has_precise_sleep_interval(logged_early) is True


def test_day_span_precision_is_ineligible() -> None:
    entry = _entry(
        start=_at(0),
        end=_at(24),
        precision="day_span",
    )
    assert has_precise_sleep_interval(entry) is False


def test_stored_bounds_and_predicate_survive_payload_only_edit(store: Store) -> None:
    exact = store.record("sleep", {"quality": 4}, (_at(-1), _at(7)), "exact", "manual", "UTC")
    exact_edited = store.edit(
        exact.entry_id, {"payload": {"quality": 2}}, expected_version=exact.version
    )
    exact_cleared = store.edit(
        exact.entry_id, {"payload": {}}, expected_version=exact_edited.version
    )

    for version in (exact, exact_edited, exact_cleared):
        assert (version.occurred_start, version.occurred_end) == (_at(-1), _at(7))
        assert version.precision == "exact"
        assert has_precise_sleep_interval(version) is True

    approx = store.record(
        "sleep", {"quality": 4}, (_at(-1), _at(7)), "within_30min", "manual", "UTC"
    )
    approx_edited = store.edit(
        approx.entry_id, {"payload": {"quality": 1}}, expected_version=approx.version
    )
    approx_cleared = store.edit(
        approx.entry_id, {"payload": {}}, expected_version=approx_edited.version
    )

    for version in (approx, approx_edited, approx_cleared):
        assert (version.occurred_start, version.occurred_end) == (_at(-1), _at(7))
        assert version.precision == "within_30min"
        assert has_precise_sleep_interval(version) is False


def test_compares_instants_in_utc_across_offsets() -> None:
    # 10:00+05:30 is 04:30 UTC; 04:00-04:00 is 08:00 UTC -> positive UTC duration.
    ist = timezone(timedelta(hours=5, minutes=30))
    edt = timezone(timedelta(hours=-4))
    forward = _entry(
        start=datetime(2026, 3, 8, 10, 0, tzinfo=ist),
        end=datetime(2026, 3, 8, 4, 0, tzinfo=edt),
        precision="exact",
    )
    assert has_precise_sleep_interval(forward) is True

    # Same UTC instant written with different offsets -> zero duration.
    same_instant = _entry(
        start=datetime(2026, 3, 8, 10, 0, tzinfo=ist),
        end=datetime(2026, 3, 8, 4, 30, tzinfo=UTC),
        precision="exact",
    )
    assert has_precise_sleep_interval(same_instant) is False

    # Later wall-clock time in a further-east offset that is earlier in UTC.
    backward = _entry(
        start=datetime(2026, 3, 8, 4, 30, tzinfo=UTC),
        end=datetime(2026, 3, 8, 9, 59, tzinfo=ist),
        precision="exact",
    )
    assert has_precise_sleep_interval(backward) is False


@pytest.mark.parametrize(
    ("start", "end"),
    [
        (datetime(2026, 3, 8, 13, 0), datetime(2026, 3, 8, 14, 0, tzinfo=UTC)),
        (datetime(2026, 3, 8, 13, 0, tzinfo=UTC), datetime(2026, 3, 8, 14, 0)),
        (datetime(2026, 3, 8, 13, 0), datetime(2026, 3, 8, 14, 0)),
    ],
)
def test_naive_datetimes_on_exact_sleep_raise_value_error(start: datetime, end: datetime) -> None:
    entry = _entry(start=start, end=end, precision="exact")
    with pytest.raises(ValueError, match="timezone-aware"):
        has_precise_sleep_interval(entry)
