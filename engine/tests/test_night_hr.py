"""state.night_hr: night heart rate from buckets inside confirmed sleep. Synthetic data."""

import json
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.bridge import handle
from guna_engine.night_hr import night_heart_rate
from guna_engine.store import Store

#: Midday, so the night that ended this morning is inside the window.
NOW = datetime(2020, 3, 20, 12, 0, tzinfo=UTC)
#: One night, 23:00 to 07:00, exactly 32 fifteen-minute buckets long.
NIGHT_START = datetime(2020, 3, 19, 23, 0, tzinfo=UTC)
NIGHT_END = datetime(2020, 3, 20, 7, 0, tzinfo=UTC)
BUCKET = timedelta(minutes=15)


def _z(moment: datetime) -> str:
    return moment.strftime("%Y-%m-%dT%H:%M:%SZ")


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:")) as s:
        yield s


def sleep(store: Store, start: datetime, end: datetime, bouts=None):
    payload: dict = {}
    if bouts is not None:
        payload["wake_bouts"] = [{"start": _z(a), "end": _z(b), "from": "manual"} for a, b in bouts]
    return store.record("sleep", payload, (start, end), "exact", "manual", "UTC")


def hr(store: Store, start: datetime, bpms: list[int], ref: str = "hc:hr") -> None:
    """One passive 15-minute heart-rate bucket per bpm, from ``start``."""
    for n, bpm in enumerate(bpms):
        at = start + n * BUCKET
        store.record_passive(
            "heart_rate",
            {"bpm_min": bpm - 5, "bpm_avg": bpm, "bpm_max": bpm + 20},
            (at, at + BUCKET),
            f"{ref}:{n}",
            at + BUCKET,
            "UTC",
        )


def test_full_coverage_gives_low_and_mean(store):
    sleep(store, NIGHT_START, NIGHT_END)
    bpms = [60] * 32
    bpms[7] = 52
    hr(store, NIGHT_START, bpms)
    reading = night_heart_rate(store, NOW)
    assert reading.days == 14 and reading.nights_known == 1
    night = reading.nights[0]
    assert night.date == "2020-03-20"
    assert night.bpm_low == 52
    assert night.bpm_mean == pytest.approx((31 * 60 + 52) / 32)
    assert night.mean_basis == "equal_buckets"
    assert night.covered == 1.0
    assert reading.text == (
        "Night heart rate known for 1 of 14 nights; lowest about 52 bpm last night."
    )
    assert reading.input_report.basis == "data"


def test_mixed_sample_counts_fall_back_to_equal_buckets(store):
    # Owner decision E3-2: two equal windows at 60 (count=100) and 90 (missing) -> 75.0 bpm.
    # Sleep spans 4 buckets (60 min) so 2 buckets reach MIN_COVERED = 0.5.
    short_end = NIGHT_START + 4 * BUCKET
    sleep(store, NIGHT_START, short_end)
    store.record_passive(
        "heart_rate",
        {"bpm_min": 58, "bpm_avg": 60, "bpm_max": 62, "samples": 100},
        (NIGHT_START, NIGHT_START + BUCKET),
        "hc:hr:mix0",
        short_end,
        "UTC",
    )
    store.record_passive(
        "heart_rate",
        {"bpm_min": 88, "bpm_avg": 90, "bpm_max": 92},
        (NIGHT_START + BUCKET, NIGHT_START + 2 * BUCKET),
        "hc:hr:mix1",
        short_end,
        "UTC",
    )
    night = night_heart_rate(store, NOW).nights[0]
    assert night.bpm_low == 60
    assert night.bpm_mean == pytest.approx(75.0)
    assert night.mean_basis == "equal_buckets"
    assert night.covered == pytest.approx(0.5)


def test_a_wake_bout_drops_the_buckets_it_overlaps(store):
    # A bout 03:10-03:18 overlaps the buckets 03:00-03:15 and 03:15-03:30.
    bout = (datetime(2020, 3, 20, 3, 10, tzinfo=UTC), datetime(2020, 3, 20, 3, 18, tzinfo=UTC))
    sleep(store, NIGHT_START, NIGHT_END, bouts=[bout])
    bpms = [60] * 32
    bpms[16] = 40  # 03:00-03:15: overlaps the bout, so awake in sleep
    bpms[17] = 40  # 03:15-03:30: overlaps the bout, so awake in sleep
    hr(store, NIGHT_START, bpms)
    night = night_heart_rate(store, NOW).nights[0]
    assert night.bpm_low == 60
    assert night.bpm_mean == 60
    assert night.covered == pytest.approx(30 * 15 / (480 - 8))


def test_sample_counts_weight_the_mean_and_duplicate_windows_are_deduped(store):
    sleep(store, NIGHT_START, NIGHT_END)
    for n, bpm in enumerate([60] * 32):
        at = NIGHT_START + n * BUCKET
        store.record_passive(
            "heart_rate",
            {"bpm_min": bpm - 5, "bpm_avg": bpm, "bpm_max": bpm + 10, "samples": 4},
            (at, at + BUCKET),
            f"hc:preferred:{n}",
            at + BUCKET,
            "UTC",
            origin="com.example.watch",
        )
        # A second source overlaps the same windows with a lighter sample count.
        store.record_passive(
            "heart_rate",
            {"bpm_min": 30, "bpm_avg": 40, "bpm_max": 70, "samples": 1},
            (at, at + BUCKET),
            f"hc:other:{n}",
            at + BUCKET,
            "UTC",
            origin="com.example.phone",
        )
    night = night_heart_rate(store, NOW).nights[0]
    assert night.bpm_low == 60 and night.bpm_mean == pytest.approx(60)
    assert night.covered == 1.0

    # Weighted mean across buckets: a high-sample bucket pulls the average toward it.
    other = Store(":memory:")
    try:
        sleep(other, NIGHT_START, NIGHT_END)
        for n in range(32):
            at = NIGHT_START + n * BUCKET
            bpm = 100 if n == 0 else 60
            other.record_passive(
                "heart_rate",
                {
                    "bpm_min": bpm - 5,
                    "bpm_avg": bpm,
                    "bpm_max": bpm + 10,
                    "samples": 9 if n == 0 else 1,
                },
                (at, at + BUCKET),
                f"hc:h:{n}",
                at + BUCKET,
                "UTC",
            )
        weighted = night_heart_rate(other, NOW).nights[0]
        assert weighted.bpm_mean == pytest.approx((100 * 9 + 60 * 31) / 40)
        assert weighted.mean_basis == "sample_weighted"
    finally:
        other.close()


def test_thin_coverage_gives_null_values(store):
    sleep(store, NIGHT_START, NIGHT_END)
    hr(store, NIGHT_START, [60] * 10)
    reading = night_heart_rate(store, NOW)
    assert reading.nights_known == 0
    night = reading.nights[0]
    assert night.bpm_low is None and night.bpm_mean is None
    assert night.mean_basis is None
    assert night.covered == pytest.approx(10 * 15 / 480)
    assert "unknown" in reading.text


def test_a_bucket_straddling_the_sleep_start_is_ignored(store):
    sleep(store, NIGHT_START, NIGHT_END)
    early = NIGHT_START - timedelta(minutes=5)
    store.record_passive(
        "heart_rate",
        {"bpm_min": 40, "bpm_avg": 45, "bpm_max": 90},
        (early, early + BUCKET),
        "hc:hr:early",
        early + BUCKET,
        "UTC",
    )
    hr(store, NIGHT_START, [60] * 32)
    night = night_heart_rate(store, NOW).nights[0]
    assert night.bpm_low == 60
    assert night.covered == 1.0


def test_a_nap_the_same_day_is_ignored(store):
    sleep(store, NIGHT_START, NIGHT_END)
    nap_start = datetime(2020, 3, 20, 14, 0, tzinfo=UTC)
    sleep(store, nap_start, nap_start + timedelta(hours=1))
    hr(store, NIGHT_START, [60] * 32)
    hr(store, nap_start, [45] * 4, ref="hc:nap")
    reading = night_heart_rate(store, NOW)
    assert len(reading.nights) == 1
    night = reading.nights[0]
    assert night.bpm_low == 60 and night.covered == 1.0


def test_a_retracted_sleep_is_ignored(store):
    entry = sleep(store, NIGHT_START, NIGHT_END)
    hr(store, NIGHT_START, [60] * 32)
    store.retract(entry.entry_id)
    reading = night_heart_rate(store, NOW)
    assert reading.nights == [] and reading.nights_known == 0
    assert reading.input_report.basis == "prior"


def test_no_sleep_or_heart_rate_is_prior(store):
    reading = night_heart_rate(store, NOW)
    assert reading.nights == [] and reading.input_report.basis == "prior"
    assert "No sleep logged" in reading.text


def test_bad_arguments_and_naive_time(store):
    with pytest.raises(ValueError):
        night_heart_rate(store, NOW, days=2)
    with pytest.raises(ValueError):
        night_heart_rate(store, NOW.replace(tzinfo=None))


def test_bridge_op(tmp_path):
    def call(op, args):
        return json.loads(handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))

    previous = bridge._engine.store, bridge._engine.path
    bridge._engine.store, bridge._engine.path = None, None
    try:
        assert call("engine.open", {"path": str(tmp_path / "s.db")})["ok"]
        now = "2020-03-20T12:00:00Z"
        response = call("state.night_hr", {"now": now})
        assert response["ok"], response
        assert response["result"]["days"] == 14
        assert response["result"]["nights"] == []
        assert response["result"]["input_report"]["basis"] == "prior"
        assert call("state.night_hr", {"now": now, "days": 30})["result"]["days"] == 30
        for bad in (2, 61, "7", True):
            error = call("state.night_hr", {"now": now, "days": bad})["error"]
            assert error["code"] == "invalid_args" and error["detail"]["field"] == "days"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous
