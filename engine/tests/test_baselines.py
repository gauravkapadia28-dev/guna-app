"""Pulse rolling baselines, hollow gaps, and artifact flags. Synthetic data only."""

from datetime import UTC, date, datetime, timedelta

import pytest

from guna_engine.baselines import baselines_series, list_biometric_flags, set_biometric_flag
from guna_engine.store import Store

NOW = datetime(2026, 12, 19, 12, 0, tzinfo=UTC)
SLEEP_DAY = datetime(2026, 3, 8, tzinfo=UTC)
SLEEP_NOW = SLEEP_DAY + timedelta(hours=18)


def _sleep_at(hour: float) -> datetime:
    return SLEEP_DAY + timedelta(hours=hour)


def _pulse_sleep_day(store: Store) -> tuple[float | None, float | None, int | None]:
    out = baselines_series(store, SLEEP_NOW, tz="UTC", rollover_hour=3, span_days=7)
    sleep_pt = out["series"]["sleep_hours"][-1]
    felt = out["felt"][-1]
    assert sleep_pt["date"] == "2026-03-08"
    assert felt["date"] == "2026-03-08"
    return sleep_pt["value"], felt["sleep_quality"], felt["awakenings"]


def test_hollow_gaps_and_artifact_exclusion(tmp_path):
    store = Store(str(tmp_path / "b.db"))
    try:
        for i in range(5):
            at = NOW - timedelta(days=i)
            store.record_passive(
                "skin_temp_delta",
                {"celsius": 0.1 * i if i > 0 else 5.0},  # day 0 is a huge artifact spike
                at,
                f"hc:skin_temp_delta:{i}",
                at,
                "UTC",
                source="passive",
            )
        set_biometric_flag(store, date(2026, 12, 19), True, "loose_strap")
        assert list_biometric_flags(store)["2026-12-19"]["reason"] == "loose_strap"

        out = baselines_series(store, NOW, tz="UTC", rollover_hour=3, window_days=14, span_days=10)
        skin = out["series"]["skin_temp_delta"]
        today_pt = skin[-1]
        assert today_pt["excluded"] is True
        assert today_pt["exclude_reason"] == "loose_strap"
        # Artifact excluded from median: baseline uses 0.1, 0.2, 0.3, 0.4 -> median 0.25
        assert today_pt["median"] == pytest.approx(0.25)
        assert today_pt["baseline_n"] == 4
        # Missing older days remain None (hollow gaps, never 0)
        assert skin[0]["value"] is None
    finally:
        store.close()


def test_invalid_flag_reason_and_window_rejected(tmp_path):
    store = Store(str(tmp_path / "b2.db"))
    try:
        with pytest.raises(ValueError, match="reason"):
            set_biometric_flag(store, date(2026, 12, 19), True, "bad")
        with pytest.raises(ValueError, match="window_days"):
            baselines_series(store, NOW, window_days=10)
    finally:
        store.close()


_MANUAL_BOUT = {
    "start": "2026-03-08T02:00:00Z",
    "end": "2026-03-08T02:05:00Z",
    "from": "manual",
}


@pytest.mark.parametrize(
    ("case_id", "rows", "expected_hours", "expected_quality", "expected_wakes"),
    [
        (
            "S5",
            [
                ((-1, 7), "exact", {"quality": 4}),
                (13, "within_30min", {"quality": 1}),
            ],
            8.0,
            4.0,
            None,
        ),
        (
            "S6",
            [
                ((-1, 7), "exact", {"quality": 4}),
                ((13, 14), "exact", {"quality": 1, "nap": True}),
            ],
            8.0,
            4.0,
            None,
        ),
        (
            "S7",
            [
                ((3, 4), "exact", {"quality": 1, "awakenings": 2}),
                ((5, 12), "exact", {}),
            ],
            7.0,
            None,
            None,
        ),
        (
            "S10",
            [
                ((-1, 7), "exact", {}),
                (13, "within_30min", {"quality": 1}),
            ],
            8.0,
            None,
            None,
        ),
        (
            "S12",
            [
                ((13, 14), "exact", {"wake_bouts": []}),
            ],
            1.0,
            None,
            0,
        ),
        (
            "derived_bout_count",
            [
                ((-1, 7), "exact", {"wake_bouts": [_MANUAL_BOUT]}),
            ],
            8.0,
            None,
            1,
        ),
        (
            "explicit_zero_over_bout",
            [
                ((-1, 7), "exact", {"wake_bouts": [_MANUAL_BOUT], "awakenings": 0}),
            ],
            8.0,
            None,
            0,
        ),
        (
            "equal_duration_tie",
            [
                ((8, 10), "exact", {"quality": 5}),
                ((4, 6), "exact", {"quality": 2}),
            ],
            2.0,
            2.0,
            None,
        ),
        (
            "S4_only",
            [
                ((-3, 5), "part_of_day", {"quality": 2}),
            ],
            None,
            None,
            None,
        ),
    ],
)
def test_sleep_pairing_keeps_selected_entry_fields(
    case_id, rows, expected_hours, expected_quality, expected_wakes
):
    store = Store(":memory:", clock=lambda: SLEEP_NOW)
    try:
        for when, precision, payload in rows:
            occurred = (
                (_sleep_at(when[0]), _sleep_at(when[1]))
                if isinstance(when, tuple)
                else _sleep_at(when)
            )
            store.record("sleep", payload, occurred, precision, "manual", "UTC")

        hours, quality, wakes = _pulse_sleep_day(store)
        assert hours == expected_hours, case_id
        assert quality == expected_quality, case_id
        if expected_wakes is None:
            assert wakes is None, case_id
        else:
            assert wakes == expected_wakes and not isinstance(wakes, bool), case_id
        assert len(store.current("sleep")) == len(rows), case_id
    finally:
        store.close()


def test_sleep_pairing_ignores_longer_draft_and_retracted_entries():
    store = Store(":memory:", clock=lambda: SLEEP_NOW)
    try:
        kept = store.record(
            "sleep",
            {"quality": 4},
            (_sleep_at(-1), _sleep_at(7)),
            "exact",
            "manual",
            "UTC",
        )
        store.record(
            "sleep",
            {"quality": 1, "awakenings": 3},
            (_sleep_at(3), _sleep_at(15)),
            "exact",
            "draft",
            "UTC",
        )
        retracted = store.record(
            "sleep",
            {"quality": 2, "awakenings": 4},
            (_sleep_at(3), _sleep_at(16)),
            "exact",
            "manual",
            "UTC",
        )
        store.retract(retracted.entry_id, expected_version=retracted.version)

        hours, quality, wakes = _pulse_sleep_day(store)
        assert hours == 8.0
        assert quality == 4.0
        assert wakes is None
        current = store.current("sleep")
        assert [e.entry_id for e in current] == [kept.entry_id]
    finally:
        store.close()


def test_sleep_pairing_drops_old_quality_after_edit_to_unrated_payload():
    store = Store(":memory:", clock=lambda: SLEEP_NOW)
    try:
        entry = store.record(
            "sleep",
            {"quality": 4},
            (_sleep_at(-1), _sleep_at(7)),
            "exact",
            "manual",
            "UTC",
        )
        assert _pulse_sleep_day(store) == (8.0, 4.0, None)

        edited = store.edit(entry.entry_id, {"payload": {}}, expected_version=entry.version)
        assert edited.entry_id == entry.entry_id
        assert _pulse_sleep_day(store) == (8.0, None, None)
        assert [e.entry_id for e in store.current("sleep")] == [entry.entry_id]
    finally:
        store.close()


def _pulse_last_day(store: Store) -> tuple[dict, dict, dict]:
    out = baselines_series(store, SLEEP_NOW, tz="UTC", rollover_hour=3, span_days=7)
    sleep_pt = out["series"]["sleep_hours"][-1]
    felt = out["felt"][-1]
    assert sleep_pt["date"] == "2026-03-08"
    assert felt["date"] == "2026-03-08"
    assert len(out["dates"]) == 7
    assert len(out["series"]["sleep_hours"]) == 7
    assert len(out["felt"]) == 7
    return sleep_pt, felt, out


def _used_by_signal(out: dict) -> dict[str, dict]:
    return {item["signal"]: item for item in out["input_report"]["used"]}


def _missing_by_key(out: dict) -> dict[tuple[str, str], float]:
    return {
        (item["signal"], item["reason"]): item["unknown_hours"]
        for item in out["input_report"]["missing"]
    }


@pytest.mark.parametrize(
    ("case_id", "when", "precision", "payload", "missing_signal", "missing_reason"),
    [
        ("S1", 13, "within_30min", {"quality": 1}, "sleep_interval", "interval_unknown"),
        ("S3", (-1, 7), "within_30min", {"quality": 4}, "sleep_interval", "interval_unknown"),
        ("S4", (-3, 5), "part_of_day", {"quality": 2}, "sleep_interval", "interval_unknown"),
        ("S8", 13, "exact", {"quality": 5}, "sleep_interval", "interval_unknown"),
        (
            "S11",
            (13, 14),
            "exact",
            {"quality": 3, "nap": True},
            "sleep_main",
            "nap_only",
        ),
    ],
)
def test_h02b_ineligible_or_nap_only_sleep_moves_to_other_reports(
    case_id, when, precision, payload, missing_signal, missing_reason
):
    store = Store(":memory:", clock=lambda: SLEEP_NOW)
    try:
        occurred = (
            (_sleep_at(when[0]), _sleep_at(when[1])) if isinstance(when, tuple) else _sleep_at(when)
        )
        entry = store.record("sleep", payload, occurred, precision, "manual", "UTC")

        sleep_pt, felt, out = _pulse_last_day(store)
        assert sleep_pt["value"] is None, case_id
        assert sleep_pt["baseline_n"] == 0, case_id
        assert felt["sleep_entry_id"] is None, case_id
        assert felt["sleep_quality"] is None, case_id
        assert felt["awakenings"] is None, case_id
        assert "sleep" not in _used_by_signal(out), case_id

        missing = _missing_by_key(out)
        assert missing[("sleep", "not_logged")] == pytest.approx(144.0), case_id
        assert missing[(missing_signal, missing_reason)] == 0.0, case_id

        reports = felt["other_sleep_reports"]
        assert len(reports) == 1, case_id
        rep = reports[0]
        assert set(rep) == {
            "entry_id",
            "start",
            "end",
            "precision",
            "tz",
            "quality",
            "awakenings",
            "nap",
        }
        assert rep["entry_id"] == entry.entry_id
        assert rep["precision"] == precision
        assert rep["tz"] == "UTC"
        assert rep["quality"] == float(payload["quality"])
        assert rep["awakenings"] is None
        assert rep["nap"] is payload.get("nap")
    finally:
        store.close()


def test_h02b_s5_and_s10_keep_winner_source_and_separate_reports():
    for case_id, night_payload in [("S5", {"quality": 4}), ("S10", {})]:
        store = Store(":memory:", clock=lambda: SLEEP_NOW)
        try:
            night = store.record(
                "sleep",
                night_payload,
                (_sleep_at(-1), _sleep_at(7)),
                "exact",
                "manual",
                "UTC",
            )
            rough = store.record(
                "sleep",
                {"quality": 1, "sleep_aid": True},
                _sleep_at(13),
                "within_30min",
                "import",
                "UTC",
            )

            sleep_pt, felt, out = _pulse_last_day(store)
            assert sleep_pt["value"] == 8.0, case_id
            assert felt["sleep_entry_id"] == night.entry_id, case_id
            assert felt["sleep_quality"] == (
                float(night_payload["quality"]) if "quality" in night_payload else None
            )
            assert felt["awakenings"] is None

            used_sleep = _used_by_signal(out)["sleep"]
            assert used_sleep["sources"] == ["manual"], case_id
            assert used_sleep["coverage"] == pytest.approx(1 / 7), case_id

            reports = felt["other_sleep_reports"]
            assert [r["entry_id"] for r in reports] == [rough.entry_id], case_id
            assert night.entry_id not in {r["entry_id"] for r in reports}
            assert reports[0]["quality"] == 1.0
            assert reports[0]["start"] == "2026-03-08T12:45:00Z"
            assert reports[0]["end"] == "2026-03-08T13:15:00Z"
            assert reports[0]["precision"] == "within_30min"
            assert reports[0]["tz"] == "UTC"
            assert reports[0]["awakenings"] is None
            assert reports[0]["nap"] is None
            assert "sleep_aid" not in reports[0]
        finally:
            store.close()


def test_h02b_longer_nap_never_replaces_main_night():
    store = Store(":memory:", clock=lambda: SLEEP_NOW)
    try:
        night = store.record(
            "sleep",
            {},
            (_sleep_at(-1), _sleep_at(5)),
            "exact",
            "manual",
            "UTC",
        )
        nap = store.record(
            "sleep",
            {"quality": 1, "nap": True},
            (_sleep_at(6), _sleep_at(15)),
            "exact",
            "import",
            "UTC",
        )

        sleep_pt, felt, out = _pulse_last_day(store)
        assert sleep_pt["value"] == 6.0
        assert felt["sleep_entry_id"] == night.entry_id
        assert felt["sleep_quality"] is None
        assert _used_by_signal(out)["sleep"]["sources"] == ["manual"]
        assert [r["entry_id"] for r in felt["other_sleep_reports"]] == [nap.entry_id]
        assert felt["other_sleep_reports"][0]["nap"] is True
        assert felt["other_sleep_reports"][0]["quality"] == 1.0
    finally:
        store.close()


def test_h02b_s6_and_s7_expose_non_winning_entries_separately():
    store = Store(":memory:", clock=lambda: SLEEP_NOW)
    try:
        one = store.record(
            "sleep",
            {"quality": 1, "awakenings": 2},
            (_sleep_at(3), _sleep_at(4)),
            "exact",
            "manual",
            "UTC",
        )
        seven = store.record(
            "sleep",
            {},
            (_sleep_at(5), _sleep_at(12)),
            "exact",
            "manual",
            "UTC",
        )
        sleep_pt, felt, _ = _pulse_last_day(store)
        assert sleep_pt["value"] == 7.0
        assert felt["sleep_entry_id"] == seven.entry_id
        assert felt["sleep_quality"] is None
        assert felt["awakenings"] is None
        assert [r["entry_id"] for r in felt["other_sleep_reports"]] == [one.entry_id]
        assert felt["other_sleep_reports"][0]["quality"] == 1.0
        assert felt["other_sleep_reports"][0]["awakenings"] == 2
    finally:
        store.close()


def test_h02b_two_independent_impressions_sorted_chronologically_with_id_tie_break():
    store = Store(":memory:", clock=lambda: SLEEP_NOW)
    try:
        a = store.record("sleep", {"quality": 2}, _sleep_at(13), "within_30min", "manual", "UTC")
        b = store.record("sleep", {"quality": 5}, _sleep_at(13), "within_30min", "manual", "UTC")
        earlier = store.record(
            "sleep", {"quality": 3}, (_sleep_at(-3), _sleep_at(5)), "part_of_day", "manual", "UTC"
        )
        _, felt, _ = _pulse_last_day(store)
        expected_ids = [earlier.entry_id, *sorted([a.entry_id, b.entry_id])]
        assert [r["entry_id"] for r in felt["other_sleep_reports"]] == expected_ids
    finally:
        store.close()


def test_h02b_edit_retraction_and_historical_as_of_replay():
    t0 = SLEEP_DAY + timedelta(hours=14)
    t1 = SLEEP_DAY + timedelta(hours=16)
    clock = [t0]
    store = Store(":memory:", clock=lambda: clock[0])
    try:
        night = store.record(
            "sleep",
            {"quality": 4},
            (_sleep_at(-1), _sleep_at(7)),
            "exact",
            "manual",
            "UTC",
        )
        rough = store.record(
            "sleep",
            {"quality": 1},
            _sleep_at(13),
            "within_30min",
            "import",
            "UTC",
        )

        clock[0] = t1
        store.edit(night.entry_id, {"payload": {}}, expected_version=night.version)
        store.retract(rough.entry_id, expected_version=rough.version)

        old_view = store.as_of(rough.logged_at)
        old_out = baselines_series(old_view, SLEEP_NOW, tz="UTC", rollover_hour=3, span_days=7)
        old_felt = old_out["felt"][-1]
        assert old_felt["sleep_entry_id"] == night.entry_id
        assert old_felt["sleep_quality"] == 4.0
        assert [r["entry_id"] for r in old_felt["other_sleep_reports"]] == [rough.entry_id]

        set_biometric_flag(store, date(2026, 3, 8), True, "travel")
        cur_pt, cur_felt, cur_out = _pulse_last_day(store)
        assert cur_pt["excluded"] is True
        assert cur_pt["exclude_reason"] == "travel"
        assert cur_pt["baseline_n"] == 0
        assert cur_felt["sleep_entry_id"] == night.entry_id
        assert cur_felt["sleep_quality"] is None
        assert cur_felt["other_sleep_reports"] == []
        assert _used_by_signal(cur_out)["sleep"]["sources"] == ["manual"]
    finally:
        store.close()


@pytest.mark.parametrize(
    ("rollover_hour", "end_hour", "end_min", "expected_date"),
    [
        (3, 2, 59, "2026-03-07"),
        (3, 3, 0, "2026-03-08"),
        (0, 2, 59, "2026-03-08"),
        (0, 3, 0, "2026-03-08"),
    ],
)
def test_h05c_rollover_boundary_grouping(rollover_hour, end_hour, end_min, expected_date):
    store = Store(":memory:", clock=lambda: SLEEP_NOW)
    try:
        entry = store.record(
            "sleep",
            {"quality": 4},
            (
                SLEEP_DAY - timedelta(hours=4),
                SLEEP_DAY + timedelta(hours=end_hour, minutes=end_min),
            ),
            "exact",
            "manual",
            "UTC",
        )
        out = baselines_series(store, SLEEP_NOW, tz="UTC", rollover_hour=rollover_hour, span_days=7)
        days = {pt["date"]: pt["value"] for pt in out["series"]["sleep_hours"]}
        felt = {f["date"]: f["sleep_entry_id"] for f in out["felt"]}
        assert days[expected_date] is not None
        assert felt[expected_date] == entry.entry_id
    finally:
        store.close()


def test_h05c_dst_elapsed_hours_and_display_zone_invariance():
    from zoneinfo import ZoneInfo

    ny = ZoneInfo("America/New_York")
    # 2026-03-08 spring-forward: 01:30 EST (06:30Z) to 03:30 EDT (07:30Z) = 1 elapsed hour.
    spring_start = datetime(2026, 3, 8, 1, 30, tzinfo=ny)
    spring_end = datetime(2026, 3, 8, 3, 30, tzinfo=ny)
    spring_now = datetime(2026, 3, 8, 12, 0, tzinfo=ny)
    store = Store(":memory:", clock=lambda: spring_now)
    try:
        spring_entry = store.record(
            "sleep",
            {"quality": 3},
            (spring_start, spring_end),
            "exact",
            "manual",
            "America/New_York",
        )
        ny_out = baselines_series(
            store, spring_now, tz="America/New_York", rollover_hour=3, span_days=7
        )
        utc_out = baselines_series(
            store, spring_now.astimezone(UTC), tz="UTC", rollover_hour=3, span_days=7
        )
        assert ny_out["series"]["sleep_hours"][-1]["value"] == pytest.approx(1.0)
        assert utc_out["series"]["sleep_hours"][-1]["value"] == pytest.approx(1.0)
        # Stored UTC instants never change across display zones.
        stored = store.current("sleep")[0]
        assert stored.entry_id == spring_entry.entry_id
        assert stored.occurred_start == spring_start.astimezone(UTC)
        assert stored.occurred_end == spring_end.astimezone(UTC)
    finally:
        store.close()

    # 2026-11-01 fall-back: 00:30 EDT (04:30Z) to 02:30 EST (07:30Z) = 3 elapsed hours.
    fall_start = datetime(2026, 11, 1, 0, 30, tzinfo=ny)
    fall_end = datetime(2026, 11, 1, 2, 30, tzinfo=ny)
    fall_now = datetime(2026, 11, 1, 12, 0, tzinfo=ny)
    store = Store(":memory:", clock=lambda: fall_now)
    try:
        store.record(
            "sleep", {"quality": 4}, (fall_start, fall_end), "exact", "manual", "America/New_York"
        )
        ny_out = baselines_series(
            store, fall_now, tz="America/New_York", rollover_hour=3, span_days=7
        )
        utc_out = baselines_series(
            store, fall_now.astimezone(UTC), tz="UTC", rollover_hour=3, span_days=7
        )
        ny_days = {pt["date"]: pt["value"] for pt in ny_out["series"]["sleep_hours"]}
        utc_days = {pt["date"]: pt["value"] for pt in utc_out["series"]["sleep_hours"]}
        # 02:30 EST is before rollover 3 in New York -> 2026-10-31; 07:30Z is past rollover 3 in UTC -> 2026-11-01.
        assert ny_days["2026-10-31"] == pytest.approx(3.0)
        assert ny_days["2026-11-01"] is None
        assert utc_days["2026-11-01"] == pytest.approx(3.0)
    finally:
        store.close()


def test_h05c_edit_exact_to_window_as_of_and_retract_preserves_clocks():
    t0 = SLEEP_DAY + timedelta(hours=10)
    t1 = SLEEP_DAY + timedelta(hours=12)
    t2 = SLEEP_DAY + timedelta(hours=14)
    clock = [t0]
    store = Store(":memory:", clock=lambda: clock[0])
    try:
        entry = store.record(
            "sleep",
            {"quality": 4},
            (_sleep_at(-1), _sleep_at(7)),
            "exact",
            "manual",
            "UTC",
        )
        clock[0] = t1
        edited = store.edit(
            entry.entry_id,
            {
                "occurred": (_sleep_at(-1), _sleep_at(7)),
                "precision": "within_30min",
                "payload": {"quality": 4},
            },
            expected_version=entry.version,
        )
        assert edited.entry_id == entry.entry_id
        assert edited.version == 2
        assert edited.logged_at > entry.logged_at

        before = baselines_series(
            store.as_of(entry.logged_at), SLEEP_NOW, tz="UTC", rollover_hour=3, span_days=7
        )
        after_edit = baselines_series(store, SLEEP_NOW, tz="UTC", rollover_hour=3, span_days=7)
        assert before["series"]["sleep_hours"][-1]["value"] == 8.0
        assert before["felt"][-1]["sleep_entry_id"] == entry.entry_id
        assert before["felt"][-1]["other_sleep_reports"] == []
        assert after_edit["series"]["sleep_hours"][-1]["value"] is None
        assert after_edit["felt"][-1]["sleep_entry_id"] is None
        assert [r["entry_id"] for r in after_edit["felt"][-1]["other_sleep_reports"]] == [
            entry.entry_id
        ]
        assert after_edit["felt"][-1]["other_sleep_reports"][0]["precision"] == "within_30min"

        clock[0] = t2
        retracted = store.retract(entry.entry_id, expected_version=edited.version)
        assert retracted.logged_at > edited.logged_at
        after_retract = baselines_series(store, SLEEP_NOW, tz="UTC", rollover_hour=3, span_days=7)
        assert after_retract["series"]["sleep_hours"][-1]["value"] is None
        assert after_retract["felt"][-1]["other_sleep_reports"] == []
        assert len(store.history(entry.entry_id)) == 3
    finally:
        store.close()
