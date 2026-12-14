"""hrv: RMSSD and resting heart rate from inter-beat intervals. Synthetic data only."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

import pytest

from guna_engine.hrv import clean_ibis, night_hrv, rmssd

#: The start of a synthetic night, 23:00 UTC.
START = datetime(2020, 3, 19, 23, 0, tzinfo=UTC)


def beats_from(ibis_ms: list[int], start: datetime = START) -> list[tuple[datetime, int]]:
    """One beat per interval, each at the running sum of the intervals before it."""
    beats: list[tuple[datetime, int]] = []
    at = start
    for ibi_ms in ibis_ms:
        beats.append((at, ibi_ms))
        at += timedelta(milliseconds=ibi_ms)
    return beats


def window_beats(index: int, ibis_ms: list[int]) -> list[tuple[datetime, int]]:
    """Beats starting at the top of five-minute window ``index``, stopping at the next."""
    base = START + timedelta(minutes=5 * index)
    limit = base + timedelta(minutes=5)
    beats: list[tuple[datetime, int]] = []
    at = base
    for ibi_ms in ibis_ms:
        if at >= limit:
            break
        beats.append((at, ibi_ms))
        at += timedelta(milliseconds=ibi_ms)
    return beats


# -- clean_ibis --


def test_clean_ibis_drops_out_of_range_and_jumping_beats():
    ibis_ms = [1000] * 10
    ibis_ms[3] = 3000
    ibis_ms[7] = 700
    result = clean_ibis(beats_from(ibis_ms))
    assert result.kept == 8
    assert result.dropped_out_of_range == 1
    assert result.dropped_artefact == 1
    assert result.dropped == 2
    assert [ibi_ms for _, ibi_ms in result.beats] == [1000] * 8


def test_clean_ibis_keeps_the_range_bounds():
    assert clean_ibis([(START, 300)]).kept == 1
    assert clean_ibis([(START, 2000)]).kept == 1
    assert clean_ibis([(START, 299)]).dropped_out_of_range == 1
    assert clean_ibis([(START, 2001)]).dropped_out_of_range == 1
    assert clean_ibis([]).kept == 0


def test_one_artefact_does_not_drag_the_rule_along():
    result = clean_ibis(beats_from([1000, 1300, 1000, 1000]))
    assert [ibi_ms for _, ibi_ms in result.beats] == [1000, 1000, 1000]
    assert result.dropped_artefact == 1


# -- rmssd --


def test_rmssd_is_none_under_thirty_intervals():
    assert rmssd([]) is None
    assert rmssd([1000] * 29) is None


def test_rmssd_of_constant_intervals_is_zero():
    assert rmssd([1000] * 30) == 0.0


def test_rmssd_of_alternating_intervals():
    assert rmssd([1000, 1040] * 20) == pytest.approx(40.0)


# -- night_hrv --


def test_a_steady_night_gives_zero_rmssd_and_sixty_bpm():
    reading = night_hrv(beats_from([1000] * 3600), START, START + timedelta(hours=1))
    assert reading.windows_total == 12
    assert reading.windows_used == 12
    assert reading.rmssd_ms == 0.0
    assert reading.resting_bpm == 60.0
    assert reading.dropped_share == 0.0
    assert reading.input_report.confidence == 1.0
    assert reading.input_report.basis == "data"


def test_alternating_beats_give_the_expected_rmssd():
    reading = night_hrv(beats_from([1000, 1040] * 1800), START, START + timedelta(hours=1))
    assert reading.windows_used == 12
    assert reading.rmssd_ms == pytest.approx(40.0)


def test_the_lowest_window_mean_sets_the_resting_rate():
    beats: list[tuple[datetime, int]] = []
    for index in range(12):
        beats.extend(window_beats(index, [1000] * 300 if index != 5 else [1200] * 250))
    reading = night_hrv(beats, START, START + timedelta(hours=1))
    assert reading.windows_used == 12
    assert reading.resting_bpm == 50.0
    assert reading.rmssd_ms == 0.0


def test_an_out_of_range_and_a_jumping_beat_are_dropped():
    beats: list[tuple[datetime, int]] = []
    for index in range(12):
        if index == 2:
            beats.extend(window_beats(index, [1000] * 100 + [3000] + [1000] * 199))
        elif index == 8:
            beats.extend(window_beats(index, [1000] * 100 + [700] + [1000] * 199))
        else:
            beats.extend(window_beats(index, [1000] * 300))
    reading = night_hrv(beats, START, START + timedelta(hours=1))
    assert reading.windows_used == 12
    assert reading.rmssd_ms == 0.0
    assert reading.dropped_share == pytest.approx(2 / len(beats))


def test_a_window_with_too_many_artefacts_is_skipped():
    beats: list[tuple[datetime, int]] = []
    for index in range(12):
        if index == 3:
            beats.extend(window_beats(index, [1000, 1300] * 150))
        else:
            beats.extend(window_beats(index, [1000] * 300))
    reading = night_hrv(beats, START, START + timedelta(hours=1))
    assert reading.windows_total == 12
    assert reading.windows_used == 11
    assert reading.rmssd_ms == 0.0


def test_a_gap_leaves_its_windows_out_without_filling_them():
    first = beats_from([1000] * 2700, START)
    second = beats_from([1000] * 2700, START + timedelta(minutes=75))
    reading = night_hrv(first + second, START, START + timedelta(hours=2))
    assert reading.windows_total == 24
    assert reading.windows_used == 18
    assert reading.rmssd_ms == 0.0
    assert reading.input_report.confidence == pytest.approx(18 / 24)


def test_under_six_windows_gives_none_values():
    beats = beats_from([1000] * 1200, START)
    reading = night_hrv(beats, START, START + timedelta(minutes=20))
    assert reading.windows_total == 4
    assert reading.windows_used == 4
    assert reading.rmssd_ms is None
    assert reading.resting_bpm is None
    assert reading.input_report.basis == "prior"


def test_an_empty_night_is_prior():
    reading = night_hrv([], START, START + timedelta(hours=2))
    assert reading.windows_total == 24
    assert reading.windows_used == 0
    assert reading.rmssd_ms is None
    assert reading.resting_bpm is None
    assert reading.dropped_share == 0.0
    assert reading.input_report.basis == "prior"
    assert reading.input_report.confidence == 0.0


def test_beats_outside_the_night_are_ignored():
    early = beats_from([1000] * 3600, START - timedelta(hours=2))
    reading = night_hrv(early + beats_from([1000] * 3600), START, START + timedelta(hours=1))
    assert reading.windows_used == 12
    assert reading.dropped_share == 0.0


def test_bad_arguments():
    with pytest.raises(ValueError):
        night_hrv([], START.replace(tzinfo=None), START)
    with pytest.raises(ValueError):
        night_hrv([], START, START.replace(tzinfo=None))
    with pytest.raises(ValueError):
        night_hrv([], START, START)
    with pytest.raises(ValueError):
        night_hrv([], START, START + timedelta(hours=1), window_min=0)


def test_to_json_is_plain_data():
    data = night_hrv([], START, START + timedelta(hours=2)).to_json()
    assert data["rmssd_ms"] is None
    assert data["windows_total"] == 24
    assert data["input_report"]["basis"] == "prior"
