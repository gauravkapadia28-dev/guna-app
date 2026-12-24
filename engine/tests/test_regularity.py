"""state.regularity: SRI and timing spread. Synthetic data only."""

import json
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.bridge import handle
from guna_engine.regularity import regularity
from guna_engine.store import Store

#: Midday, so the night that ended this morning is inside the window.
NOW = datetime(2020, 3, 20, 12, 0, tzinfo=UTC)
DAY0 = datetime(2020, 3, 20, tzinfo=UTC)


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:")) as s:
        yield s


def sleep(store, night, bed, wake, source="manual"):
    """A night that starts on day ``night`` (days from DAY0, may be negative) at ``bed`` hours."""
    start = DAY0 + timedelta(days=night, hours=bed)
    end = DAY0 + timedelta(days=night, hours=wake)
    if end <= start:
        end += timedelta(days=1)
    return store.record("sleep", {}, (start, end), "exact", source, "UTC")


def nights(store, schedule, first=-14, last=-1, skip=()):
    for n in range(first, last + 1):
        if n not in skip:
            sleep(store, n, *schedule(n))


def test_identical_nights_are_fully_regular(store):
    nights(store, lambda n: (23, 7))
    r = regularity(store, NOW)
    assert r.sri == pytest.approx(100.0)
    assert (r.wake_sd_min, r.bed_sd_min, r.mid_sd_min) == (0, 0, 0)
    assert r.days_known == 14 and r.input_report.basis == "data"
    assert (
        r.text
        == "Over 14 days, sleep regularity 100 (out of 100), wake time varies by about 0 minutes."
    )


def test_alternating_nights_are_irregular(store):
    # Wake days alternate between a 23:00 to 07:00 night and a 03:00 to 11:00 one.
    for day in range(-13, 1):
        if day % 2:
            sleep(store, day - 1, 23, 7)
        else:
            sleep(store, day, 3, 11)
    r = regularity(store, NOW)
    assert r.sri is not None and r.sri < 50
    assert r.wake_sd_min == pytest.approx(120, abs=5)


def test_gap_leaves_days_unknown_not_awake(store):
    nights(store, lambda n: (23, 7))
    full = regularity(store, NOW)
    nights_gap = Store(":memory:")
    with closing(nights_gap):
        nights(nights_gap, lambda n: (23, 7), skip=(-9, -8, -7))
        gap = regularity(nights_gap, NOW)
    assert gap.days_known < full.days_known
    assert gap.pairs_n < full.pairs_n
    # The waking hours beside the gap are not bracketed by two sleeps, so they stay
    # unknown and the score of an otherwise identical schedule does not move.
    assert gap.sri == pytest.approx(full.sri)
    assert any(m.signal == "sleep" for m in gap.input_report.missing)


def test_too_few_pairs_gives_null_with_reason(store):
    for n in (-3, -2, -1):
        sleep(store, n, 23, 7)
    r = regularity(store, NOW)
    assert r.sri is None and r.wake_sd_min is None
    assert "unknown" in r.text and "5" in r.text


def test_no_sleep_is_prior(store):
    r = regularity(store, NOW)
    assert r.sri is None and r.input_report.basis == "prior" and r.days_known == 0
    assert "No sleep logged" in r.text


def test_bedtimes_around_midnight_average_near_midnight(store):
    nights(store, lambda n: (23 + 50 / 60, 7) if n % 2 else (24 + 10 / 60, 7))
    r = regularity(store, NOW)
    assert r.bed_sd_min == pytest.approx(10, abs=0.5)


def test_part_of_day_sleep_is_not_placed(store):
    start, end = DAY0 - timedelta(hours=8), DAY0 + timedelta(hours=8)
    store.record("sleep", {}, (start, end), "part_of_day", "manual", "UTC")
    assert regularity(store, NOW).days_known == 0


def test_bad_arguments_and_naive_time(store):
    with pytest.raises(ValueError):
        regularity(store, NOW, days=3)
    with pytest.raises(ValueError):
        regularity(store, NOW.replace(tzinfo=None))


def test_bridge_op(tmp_path):
    def call(op, args):
        return json.loads(handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))

    previous = bridge._engine.store, bridge._engine.path
    bridge._engine.store, bridge._engine.path = None, None
    try:
        assert call("engine.open", {"path": str(tmp_path / "s.db")})["ok"]
        now = "2020-03-20T12:00:00Z"
        response = call("state.regularity", {"now": now})
        assert response["ok"], response
        assert response["result"]["days"] == 14 and response["result"]["sri"] is None
        assert response["result"]["input_report"]["basis"] == "prior"
        assert call("state.regularity", {"now": now, "days": 30})["result"]["days"] == 30
        for bad in (3, 61, "7", True):
            error = call("state.regularity", {"now": now, "days": bad})["error"]
            assert error["code"] == "invalid_args" and error["detail"]["field"] == "days"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous


def test_unlogged_night_is_unknown_not_awake(store):
    # One night is missing in an otherwise regular schedule: its hours must not count as
    # awake and lower the score.
    nights(store, lambda n: (23, 7), skip=(-5,))
    r = regularity(store, NOW)
    assert r.sri == pytest.approx(100.0)


def test_real_wake_between_close_sleeps_counts(store):
    # A late night (03:00 instead of 23:00) is bracketed by sleeps under 24 h apart, so
    # its extra waking hours count as awake and the score drops below 100.
    nights(store, lambda n: (27, 7) if n == -5 else (23, 7))
    r = regularity(store, NOW)
    assert r.sri is not None and 80 < r.sri < 100


# --- H03a regression tests (evidence day 2026-03-08, now 18:00 UTC) ---

EVIDENCE_DAY0 = datetime(2026, 3, 8, tzinfo=UTC)
EVIDENCE_NOW = datetime(2026, 3, 8, 18, 0, tzinfo=UTC)


@pytest.mark.parametrize(
    ("case_id", "start_h", "end_h", "precision", "payload"),
    [
        ("S1", 12.75, 13.25, "within_30min", {"quality": 1}),
        ("S3", -1.0, 7.0, "within_30min", {"quality": 4}),
        ("S4", -3.0, 5.0, "part_of_day", {"quality": 2}),
        ("S8", 13.0, 13.0, "exact", {"quality": 5}),
    ],
)
def test_ineligible_sleep_alone_gives_no_known_days_or_coverage(
    store, case_id, start_h, end_h, precision, payload
):
    start = EVIDENCE_DAY0 + timedelta(hours=start_h)
    end = EVIDENCE_DAY0 + timedelta(hours=end_h)
    store.record("sleep", payload, (start, end), precision, "manual", "UTC")
    r = regularity(store, EVIDENCE_NOW)
    assert r.days_known == 0, case_id
    assert r.pairs_n == 0, case_id
    assert r.sri is None, case_id
    assert not any(u.signal == "sleep" for u in r.input_report.used), case_id


def test_s2_exact_30min_remains_valid(store):
    start = EVIDENCE_DAY0 + timedelta(hours=13)
    end = EVIDENCE_DAY0 + timedelta(hours=13, minutes=30)
    store.record("sleep", {"quality": 3}, (start, end), "exact", "manual", "UTC")
    r = regularity(store, EVIDENCE_NOW)
    assert r.days_known == 1
    assert any(u.signal == "sleep" for u in r.input_report.used)


def test_repeated_s1_over_seven_days_gives_no_score(store):
    for d in range(7):
        day = EVIDENCE_DAY0 - timedelta(days=d)
        store.record(
            "sleep",
            {"quality": 1},
            (day + timedelta(hours=12, minutes=45), day + timedelta(hours=13, minutes=15)),
            "within_30min",
            "manual",
            "UTC",
        )
    r = regularity(store, EVIDENCE_NOW)
    assert r.days_known == 0
    assert r.pairs_n == 0
    assert r.sri is None
    assert (r.wake_sd_min, r.bed_sd_min, r.mid_sd_min) == (None, None, None)
    assert not any(u.signal == "sleep" for u in r.input_report.used)


def test_s11_nap_only_keeps_grid_day_and_excludes_spreads(store):
    start = EVIDENCE_DAY0 + timedelta(hours=13)
    end = EVIDENCE_DAY0 + timedelta(hours=14)
    store.record("sleep", {"quality": 3, "nap": True}, (start, end), "exact", "manual", "UTC")
    r = regularity(store, EVIDENCE_NOW)
    assert r.days_known == 1
    assert (r.wake_sd_min, r.bed_sd_min, r.mid_sd_min) == (None, None, None)
    assert any(u.signal == "sleep" for u in r.input_report.used)


def test_seven_nap_only_days_keep_sri_and_exclude_main_spreads(store):
    for d in range(7):
        day = EVIDENCE_DAY0 - timedelta(days=d)
        store.record(
            "sleep",
            {"quality": 3, "nap": True},
            (day + timedelta(hours=13), day + timedelta(hours=14)),
            "exact",
            "manual",
            "UTC",
        )
    r = regularity(store, EVIDENCE_NOW)
    assert r.days_known == 7
    assert r.pairs_n == 6
    assert r.sri is not None
    assert (r.wake_sd_min, r.bed_sd_min, r.mid_sd_min) == (None, None, None)


def test_longer_explicit_nap_does_not_replace_main_sleep_in_spreads(store):
    for d in range(7):
        day = EVIDENCE_DAY0 - timedelta(days=d)
        # Constant 6h main sleep (no nap flag).
        store.record(
            "sleep",
            {},
            (day - timedelta(hours=1), day + timedelta(hours=5)),
            "exact",
            "manual",
            "UTC",
        )
        # Longer 9h explicit nap with varying start/end.
        shift = 0 if d % 2 == 0 else 2
        store.record(
            "sleep",
            {"nap": True},
            (day + timedelta(hours=7 + shift), day + timedelta(hours=16 + shift)),
            "exact",
            "manual",
            "UTC",
        )
    r = regularity(store, EVIDENCE_NOW)
    assert r.wake_sd_min == pytest.approx(0.0)
    assert r.bed_sd_min == pytest.approx(0.0)
    assert r.mid_sd_min == pytest.approx(0.0)


def test_sleep_ending_at_midnight_counts_one_day_and_zero_pairs(store):
    start = EVIDENCE_DAY0 - timedelta(hours=1)
    end = EVIDENCE_DAY0
    store.record("sleep", {}, (start, end), "exact", "manual", "UTC")
    r = regularity(store, EVIDENCE_NOW)
    assert r.days_known == 1
    assert r.pairs_n == 0


def test_sleep_ending_at_window_start_midnight_is_not_used(store):
    # days=14 ending 2026-03-08 has window 2026-02-24..2026-03-08.
    window_start = EVIDENCE_DAY0 - timedelta(days=13)
    store.record(
        "sleep",
        {},
        (window_start - timedelta(hours=1), window_start),
        "exact",
        "manual",
        "UTC",
    )
    r = regularity(store, EVIDENCE_NOW)
    assert r.days_known == 0
    assert r.pairs_n == 0
    assert not any(u.signal == "sleep" for u in r.input_report.used)
    assert r.input_report.basis == "prior"
