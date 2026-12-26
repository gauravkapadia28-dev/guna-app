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


# -- H03c: exact positive intervals, explicit nap exclusion, A6 bridge alignment --

H03C_NOW = datetime(2026, 3, 8, 18, 0, tzinfo=UTC)


@pytest.mark.parametrize(
    ("case_id", "occurred", "precision", "payload"),
    [
        (
            "S1",
            (
                datetime(2026, 3, 8, 12, 45, tzinfo=UTC),
                datetime(2026, 3, 8, 13, 15, tzinfo=UTC),
            ),
            "within_30min",
            {"quality": 1},
        ),
        (
            "S3",
            (
                datetime(2026, 3, 7, 23, 0, tzinfo=UTC),
                datetime(2026, 3, 8, 7, 0, tzinfo=UTC),
            ),
            "within_30min",
            {"quality": 4},
        ),
        (
            "S4",
            (
                datetime(2026, 3, 7, 21, 0, tzinfo=UTC),
                datetime(2026, 3, 8, 5, 0, tzinfo=UTC),
            ),
            "part_of_day",
            {"quality": 2},
        ),
        (
            "S8",
            datetime(2026, 3, 8, 13, 0, tzinfo=UTC),
            "exact",
            {"quality": 5},
        ),
        (
            "S11",
            (
                datetime(2026, 3, 8, 13, 0, tzinfo=UTC),
                datetime(2026, 3, 8, 14, 0, tzinfo=UTC),
            ),
            "exact",
            {"quality": 3, "nap": True},
        ),
    ],
)
def test_ineligible_or_explicit_nap_yields_no_candidates(
    store, case_id, occurred, precision, payload
):
    store.record("sleep", payload, occurred, precision, "manual", "UTC")
    start = occurred[0] if isinstance(occurred, tuple) else occurred
    hr(store, start, [60] * 4, ref=f"hc:{case_id}")
    reading = night_heart_rate(store, H03C_NOW, tz="UTC", rollover_hour=3)
    assert reading.nights == [], f"{case_id} should yield no nights"
    assert reading.nights_known == 0
    assert "sleep" not in {u.signal for u in reading.input_report.used}


def test_eligible_short_exact_sleep_s2_yields_candidate_without_hr(store):
    store.record(
        "sleep",
        {"quality": 3},
        (
            datetime(2026, 3, 8, 13, 0, tzinfo=UTC),
            datetime(2026, 3, 8, 13, 30, tzinfo=UTC),
        ),
        "exact",
        "manual",
        "UTC",
    )
    reading = night_heart_rate(store, H03C_NOW, tz="UTC", rollover_hour=3)
    assert len(reading.nights) == 1
    night = reading.nights[0]
    assert night.date == "2026-03-08"
    assert night.bpm_low is None and night.bpm_mean is None
    assert night.mean_basis is None
    assert night.covered == 0.0
    assert reading.nights_known == 0
    assert "sleep" in {u.signal for u in reading.input_report.used}


@pytest.mark.parametrize(
    ("label", "distractor_start", "distractor_end", "distractor_precision", "distractor_payload"),
    [
        (
            "longer_broad_window",
            datetime(2026, 3, 7, 22, 0, tzinfo=UTC),
            datetime(2026, 3, 8, 8, 0, tzinfo=UTC),
            "within_30min",
            {"quality": 4},
        ),
        (
            "longer_explicit_nap",
            datetime(2026, 3, 7, 22, 0, tzinfo=UTC),
            datetime(2026, 3, 8, 7, 0, tzinfo=UTC),
            "exact",
            {"quality": 2, "nap": True},
        ),
    ],
)
def test_longer_broad_or_explicit_nap_does_not_suppress_real_exact_night(
    store, label, distractor_start, distractor_end, distractor_precision, distractor_payload
):
    night_start = datetime(2026, 3, 7, 23, 0, tzinfo=UTC)
    night_end = datetime(2026, 3, 8, 5, 0, tzinfo=UTC)  # 6h = 24 buckets
    store.record(
        "sleep",
        distractor_payload,
        (distractor_start, distractor_end),
        distractor_precision,
        "manual",
        "UTC",
    )
    store.record("sleep", {}, (night_start, night_end), "exact", "manual", "UTC")
    # Put 24 buckets inside the real 6h night at 58 bpm, plus 4 earlier buckets at 42 bpm
    # that fall inside the distractor only.
    hr(store, distractor_start, [42] * 4, ref=f"hc:{label}:d")
    hr(store, night_start, [58] * 24, ref=f"hc:{label}:n")
    reading = night_heart_rate(store, H03C_NOW, tz="UTC", rollover_hour=3)
    assert len(reading.nights) == 1
    night = reading.nights[0]
    assert night.date == "2026-03-08"
    assert night.bpm_low == 58
    assert night.bpm_mean == pytest.approx(58.0)
    assert night.covered == 1.0


@pytest.mark.parametrize(
    ("rollover_hour", "end_iso", "expected_date"),
    [
        (3, "2026-03-08T02:59:00Z", "2026-03-07"),
        (3, "2026-03-08T03:00:00Z", "2026-03-08"),
        (0, "2026-03-08T02:59:00Z", "2026-03-08"),
    ],
)
def test_bridge_state_night_hr_matches_baselines_rollover(
    tmp_path, rollover_hour, end_iso, expected_date
):
    def call(op, args):
        return json.loads(handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))

    previous = bridge._engine.store, bridge._engine.path
    bridge._engine.store, bridge._engine.path = None, None
    try:
        assert call("engine.open", {"path": str(tmp_path / "a6.db")})["ok"]
        assert call("settings.set", {"rollover_hour": rollover_hour})["ok"]
        rec = call(
            "store.record",
            {
                "kind": "sleep",
                "payload": {},
                "occurred": {
                    "start": "2026-03-07T20:00:00Z",
                    "end": end_iso,
                    "precision": "exact",
                    "tz": "UTC",
                },
                "source": "manual",
            },
        )
        assert rec["ok"], rec
        now = "2026-03-08T18:00:00Z"
        nhr = call("state.night_hr", {"now": now, "tz": "UTC"})
        assert nhr["ok"], nhr
        assert [n["date"] for n in nhr["result"]["nights"]] == [expected_date]

        base = call("baselines.series", {"now": now, "tz": "UTC", "span_days": 7})
        assert base["ok"], base
        pulse_dates = [
            p["date"] for p in base["result"]["series"]["sleep_hours"] if p["value"] is not None
        ]
        assert pulse_dates == [expected_date]

        bad_tz = call("state.night_hr", {"now": now, "tz": "Mars/Olympus"})
        assert not bad_tz["ok"]
        assert bad_tz["error"]["code"] == "invalid_args"
        assert bad_tz["error"]["detail"]["field"] == "tz"
    finally:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store, bridge._engine.path = previous
