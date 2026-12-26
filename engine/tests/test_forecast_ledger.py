"""Targets, baselines and the forecast ledger (#77, ADR-004 §3). Synthetic data only."""

from __future__ import annotations

import math
import statistics
import subprocess
import sys
from datetime import UTC, date, datetime, timedelta
from zoneinfo import ZoneInfo

import pytest

from guna_engine.analysis import ledger, rotation
from guna_engine.analysis.methods import (
    CLIMATOLOGY,
    PERSISTENCE,
    Forecast,
    get_method,
    methods,
    register_method,
)
from guna_engine.analysis.methods.baselines import prior
from guna_engine.analysis.targets import (
    PHASE_LABELS,
    TARGETS,
    history,
    observe,
    origin_day,
    target,
    value_in,
    window_for,
)
from guna_engine.store import Store

D0 = datetime(2030, 3, 1, tzinfo=UTC)  # day 0, 00:00 UTC
DAY = timedelta(days=1)
H = timedelta(hours=1)
MOOD = target("mood.next_day")
PHASE = target("phase.next_day")
SLEEP_Q = target("sleep_quality.night")
SLEEP_H = target("sleep_hours.night")


class Clock:
    """A store clock the test sets by hand."""

    def __init__(self, now: datetime) -> None:
        self.now = now

    def __call__(self) -> datetime:
        return self.now


@pytest.fixture
def clock() -> Clock:
    return Clock(D0)


@pytest.fixture
def store(tmp_path, clock):
    s = Store(str(tmp_path / "s.db"), clock=clock)
    yield s
    s.close()


def mood(store: Store, day: int, value: int, hour: int = 10, tz: str = "UTC") -> str:
    at = D0 + day * DAY + hour * H
    entry = store.record("mood_moment", {"mood": value, "energy": 0}, at, "exact", "manual", tz)
    return entry.entry_id


def origin(day: int) -> datetime:
    return D0 + day * DAY + 4 * H


def scores_of(store: Store, forecast_id: str) -> list[tuple]:
    return store.connection.execute(
        "SELECT observed, log_score FROM forecast_scores WHERE forecast_id = ? ORDER BY row_id",
        (forecast_id,),
    ).fetchall()


# -- targets ---------------------------------------------------------------------------


def test_initial_targets():
    assert [t.id for t in TARGETS] == [
        "mood.next_day",
        "energy.next_day",
        "phase.next_day",
        "sleep_quality.night",
        "sleep_hours.night",
        "signs.vata.next_day",
        "signs.pitta.next_day",
        "signs.kapha.next_day",
        "meal_after.heavy.next_day",
        "bowel.next_day",
    ]
    assert PHASE.labels == PHASE_LABELS and len(PHASE_LABELS) == 9


def test_windows_follow_local_time():
    zone = ZoneInfo("Europe/Berlin")  # UTC+1 in March before the change
    at = datetime(2030, 3, 5, 4, 0, tzinfo=zone)
    start, end = window_for(MOOD, at, zone)
    assert start == datetime(2030, 3, 6, 4, 0, tzinfo=zone)
    assert end == datetime(2030, 3, 7, 4, 0, tzinfo=zone)
    start, end = window_for(SLEEP_Q, at, zone)
    assert start == datetime(2030, 3, 5, 18, 0, tzinfo=zone)
    assert end == datetime(2030, 3, 6, 12, 0, tzinfo=zone)
    # Before 04:00 still belongs to the previous forecasting day.
    assert origin_day(datetime(2030, 3, 5, 3, 0, tzinfo=zone), zone) == date(2030, 3, 4)


def test_observe_means_known_values_and_none_when_nothing(store):
    mood(store, 1, 2, hour=10)
    mood(store, 1, -1, hour=20)
    mood(store, 2, 3, hour=2)  # before 04:00: still day 1's window
    window = (D0 + DAY + 4 * H, D0 + 2 * DAY + 4 * H)
    value, report = observe(store, MOOD, window)
    assert value == pytest.approx(4 / 3)
    assert report.basis == "data"
    value, report = observe(store, MOOD, (D0 + 5 * DAY, D0 + 6 * DAY))
    assert value is None
    assert report.basis == "prior"
    assert report.missing[0].signal == "mood_moment"


def detected_sleep(store, start, end, payload=None, confirm=True):
    """A sleep a band recorded: a draft, confirmed unless told otherwise."""
    ref = f"synthetic:sleep:{start.isoformat()}"
    span = (start, end)
    _, draft = store.record_passive("sleep", payload or {}, span, ref, end, "UTC", source="draft")
    return store.confirm_draft(draft.entry_id) if confirm else draft


def sleep_hours(store):
    return observe(store, SLEEP_H, window_for(SLEEP_H, origin(0), UTC))[0]


def test_sleep_hours_sum_night_segments_and_skip_naps(store):
    night = D0 + 22 * H
    detected_sleep(store, night, night + 5 * H)
    detected_sleep(store, night + 6 * H, night + 8 * H)
    nap = D0 + DAY + 9 * H
    detected_sleep(store, nap, nap + H, {"nap": True})
    assert sleep_hours(store) == pytest.approx(7.0)


@pytest.mark.parametrize(("precision", "length"), [("within_30min", H / 2), ("part_of_day", 8 * H)])
def test_a_manual_precision_window_is_not_a_sleep_duration(store, precision, length):
    night = D0 + 22 * H
    store.record("sleep", {}, (night, night + length), precision, "manual", "UTC")
    assert sleep_hours(store) is None


def test_an_unconfirmed_sleep_draft_observes_nothing(store):
    detected_sleep(store, D0 + 22 * H, D0 + 29 * H, confirm=False)
    assert sleep_hours(store) is None


def test_a_confirmed_draft_edited_to_a_window_loses_its_duration(store):
    night = D0 + 22 * H
    entry = detected_sleep(store, night, night + 7 * H)
    store.edit(entry.entry_id, {"occurred": (night, night + 8 * H), "precision": "part_of_day"})
    assert sleep_hours(store) is None


def test_modal_label_breaks_ties_by_latest(store):
    entries = []
    for hour, phase in ((5, 1), (9, -1), (13, 1), (17, -1)):
        at = D0 + hour * H
        entries.append(store.record("phase_rating", {"phase": phase}, at, "exact", "manual", "UTC"))
    assert value_in(PHASE, entries, D0, D0 + DAY) == "-1"


# -- baselines -------------------------------------------------------------------------


def test_baselines_from_known_days(store):
    values = [1, -2, 3, 0, 2]
    for day, value in enumerate(values, start=1):
        mood(store, day, value)
    at = origin(7)
    clim = CLIMATOLOGY.forecast(store, at, MOOD)
    assert clim.distribution["mu"] == pytest.approx(statistics.fmean(values))
    assert clim.distribution["sigma"] == pytest.approx(statistics.stdev(values))
    assert clim.input_report.basis == "data"
    pers = PERSISTENCE.forecast(store, at, MOOD)
    assert pers.distribution["mu"] == 2
    assert pers.distribution["sigma"] == pytest.approx(statistics.stdev(values))
    assert (pers.window_start, pers.window_end) == (origin(8), origin(9))


def test_days_older_than_28_are_ignored(store):
    mood(store, 0, -3)
    for day in (30, 31, 32):
        mood(store, day, 1)
    assert CLIMATOLOGY.forecast(store, origin(34), MOOD).distribution["mu"] == 1


def test_fewer_than_three_days_gives_the_prior(store):
    mood(store, 1, 3)
    mood(store, 2, 3)
    for method in (CLIMATOLOGY, PERSISTENCE):
        result = method.forecast(store, origin(5), MOOD)
        assert result.input_report.basis == "prior"
        assert result.distribution == {"type": "gaussian", "mu": 0.0, "sigma": 1.5}
    assert prior(SLEEP_H)["sigma"] == 3.5


def test_sigma_never_below_one_percent_of_range(store):
    for day in (1, 2, 3, 4):
        mood(store, day, 2)
    assert CLIMATOLOGY.forecast(store, origin(6), MOOD).distribution["sigma"] == pytest.approx(0.06)


def test_categorical_baselines_sum_to_one(store):
    for day, phase in ((1, 0), (2, 1), (3, 1), (4, 2)):
        at = D0 + day * DAY + 12 * H
        store.record("phase_rating", {"phase": phase}, at, "exact", "manual", "UTC")
    clim = CLIMATOLOGY.forecast(store, origin(6), PHASE).distribution["probs"]
    pers = PERSISTENCE.forecast(store, origin(6), PHASE).distribution["probs"]
    for probs in (clim, pers):
        assert set(probs) == set(PHASE_LABELS)
        assert sum(probs.values()) == pytest.approx(1.0)
    assert clim["1"] == pytest.approx(3 / 13)
    assert clim["-4"] == pytest.approx(1 / 13)
    assert pers["2"] == pytest.approx(0.6)
    assert pers["0"] == pytest.approx(0.05)
    empty = PERSISTENCE.forecast(store, origin(1), PHASE)
    assert empty.input_report.basis == "prior"
    assert all(v == pytest.approx(1 / 9) for v in empty.distribution["probs"].values())


def test_history_only_counts_windows_ended_by_the_origin(store):
    for day in (1, 2, 3):
        mood(store, day, 1)
    mood(store, 4, 3, hour=10)  # day 4's window ends at day 5 04:00
    past = history(store, MOOD, origin(4) + 8 * H)
    assert [d for d, _ in past.days] == [date(2030, 3, 2), date(2030, 3, 3), date(2030, 3, 4)]


# -- registry --------------------------------------------------------------------------


def test_registry_holds_the_baselines():
    names = [m.name for m in methods()]
    assert names[:2] == ["climatology", "persistence"]
    assert get_method("persistence") is PERSISTENCE


def test_registry_refuses_a_second_method_with_the_same_name():
    class Impostor:
        name, version, targets, key_signals = "climatology", "9", (), ()

        def forecast(self, view, origin, target) -> Forecast:
            raise NotImplementedError

    with pytest.raises(ValueError):
        register_method(Impostor())
    with pytest.raises(TypeError):
        register_method(object())


# -- the ledger ------------------------------------------------------------------------


def climatology_mood(store: Store, at: datetime, mode: str = "prospective"):
    found = [
        f
        for f in store.forecasts(target="mood.next_day", method="climatology", mode=mode)
        if f.origin == at
    ]
    assert len(found) == 1
    return found[0]


def test_forecasts_ignore_entries_logged_after_the_origin(store, clock):
    for day, value in ((1, 1), (2, 1), (3, 1)):
        clock.now = D0 + day * DAY + 12 * H
        mood(store, day, value)
    at = origin(5)
    clock.now = at + 2 * H
    mood(store, 4, -3)  # logged after the origin, about a day before it
    ledger.make_forecasts(store, at)
    made = climatology_mood(store, at)
    assert made.distribution["mu"] == pytest.approx(1.0)
    assert made.input_report["basis"] == "data"


def test_make_forecasts_is_idempotent_and_covers_every_target(store, clock):
    clock.now = origin(3) + H
    first = ledger.make_forecasts(store, origin(3))
    daily = {t.id for t in TARGETS}  # effect-check targets are forecast per check, not daily
    expected = sum(len(daily & set(m.targets)) for m in methods()) + len(TARGETS)  # + ensemble
    assert len(first) == expected
    assert ledger.make_forecasts(store, origin(3)) == []


def test_prospective_forecasts_are_not_made_once_the_window_opened(store, clock):
    clock.now = origin(3) + 15 * H  # after 18:00: the coming night has started
    made = ledger.make_forecasts(store, origin(3))
    targets = {f.target for f in store.forecasts() if f.forecast_id in made}
    assert "sleep_quality.night" not in targets
    assert "mood.next_day" in targets
    with pytest.raises(ValueError):
        ledger.make_forecasts(store, clock.now + H)


def test_every_forecast_stores_an_adr003_input_report(store, clock):
    mood(store, 1, 1)
    clock.now = origin(3) + H
    ledger.make_forecasts(store, origin(3))
    for f in store.forecasts():
        report = f.input_report
        assert set(report) == {"used", "missing", "confidence", "basis"}
        assert report["basis"] in ("data", "prior")
        assert 0 <= report["confidence"] <= 1
        for missing in report["missing"]:
            assert set(missing) == {"signal", "reason", "unknown_hours"}


def test_scoring_and_rescoring_after_an_edit(store, clock):
    for day in (1, 2, 3):
        clock.now = D0 + day * DAY + 12 * H
        mood(store, day, 0)
    at = origin(4)
    clock.now = at + H
    ledger.make_forecasts(store, at)
    made = climatology_mood(store, at)

    clock.now = origin(5) + 8 * H
    outcome = mood(store, 5, 2)
    assert ledger.score_due(store, clock.now) == 0  # the window hasn't ended

    clock.now = origin(6) + H
    written = ledger.score_due(store, clock.now)
    assert written >= 1
    first = scores_of(store, made.forecast_id)
    assert [o for o, _ in first] == ["2.0"]
    sigma = made.distribution["sigma"]
    expected = -0.5 * math.log(2 * math.pi * sigma**2) - 4 / (2 * sigma**2)
    assert first[0][1] == pytest.approx(expected)
    assert ledger.score_due(store, clock.now) == 0  # nothing changed

    clock.now += H
    store.edit(outcome, {"payload": {"mood": -1, "energy": 0}})
    assert ledger.score_due(store, clock.now) >= 1
    both = scores_of(store, made.forecast_id)
    assert [o for o, _ in both] == ["2.0", "-1.0"]
    latest = store.latest_score(made.forecast_id)
    assert latest.observed == -1.0
    assert latest.crps is not None and latest.pit is not None


def test_a_retracted_outcome_withdraws_the_score(store, clock):
    at = origin(2)
    clock.now = at + H
    ledger.make_forecasts(store, at)
    made = climatology_mood(store, at)
    clock.now = origin(3) + 8 * H
    outcome = mood(store, 3, 2)
    clock.now = origin(4) + H
    ledger.score_due(store, clock.now)
    key = (made.method, made.method_version)
    assert (at, "prospective") in rotation.scored_series(store, "mood.next_day")[key]

    clock.now += H
    store.retract(outcome)
    assert ledger.score_due(store, clock.now) >= 1
    assert key not in rotation.scored_series(store, "mood.next_day")
    assert made.forecast_id not in store.latest_scores()
    assert store.latest_score(made.forecast_id).withdrawn
    assert [o for o, _ in scores_of(store, made.forecast_id)] == ["2.0", "null"]
    assert ledger.score_due(store, clock.now) == 0  # withdrawn once

    clock.now += H
    mood(store, 3, 1)  # an outcome is known again
    assert ledger.score_due(store, clock.now) >= 1
    assert store.latest_scores()[made.forecast_id].observed == 1.0


def test_categorical_forecasts_get_a_log_score_only(store, clock):
    at = origin(2)
    clock.now = at + H
    ledger.make_forecasts(store, at)
    clock.now = origin(3) + 8 * H
    store.record("phase_rating", {"phase": 1}, clock.now, "exact", "manual", "UTC")
    clock.now = origin(4) + H
    ledger.score_due(store, clock.now)
    phase = [f for f in store.forecasts(target="phase.next_day") if f.origin == at]
    for f in phase:
        score = store.latest_score(f.forecast_id)
        assert score.log_score == pytest.approx(math.log(1 / 9))
        assert score.crps is None and score.pit is None


def test_an_unobserved_window_stays_unscored(store, clock):
    at = origin(2)
    clock.now = at + H
    made = ledger.make_forecasts(store, at)
    clock.now = origin(10)
    assert ledger.score_due(store, clock.now) == 0
    assert all(store.latest_score(fid) is None for fid in made)


def test_backtest_replays_daily_origins_honestly(store, clock):
    for day in range(1, 8):
        clock.now = D0 + day * DAY + 12 * H
        mood(store, day, day % 3)
    clock.now = D0 + 20 * DAY
    made = ledger.backtest(store, "climatology", origin(4), origin(6))
    assert len(made) == 3 * len(CLIMATOLOGY.targets)
    replay = climatology_mood(store, origin(4), mode="backtest")
    # Only days 1-3 had been logged by day 4's origin.
    assert replay.distribution["mu"] == pytest.approx(statistics.fmean([1, 2, 0]))
    assert store.forecasts(mode="prospective") == []
    assert ledger.backtest(store, CLIMATOLOGY, origin(4), origin(6)) == []


def test_naive_times_are_refused(store):
    with pytest.raises(ValueError):
        ledger.make_forecasts(store, datetime(2030, 3, 1, 4, tzinfo=UTC).replace(tzinfo=None))
    with pytest.raises(ValueError):
        ledger.score_due(store, datetime(2030, 3, 1, 4, tzinfo=UTC).replace(tzinfo=None))


def test_analysis_modules_do_not_import_numpy():
    code = (
        "import sys, guna_engine.analysis.ledger, guna_engine.analysis.methods; "
        "print('numpy' in sys.modules)"
    )
    out = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, check=True)
    assert out.stdout.strip() == "False"


# -- H03d characterization: docs/recording-evidence.md sleep cases (S1-S12) ------------

_EVIDENCE_DAY = datetime(2026, 3, 8, tzinfo=UTC)
_EVIDENCE_NOW = _EVIDENCE_DAY + 18 * H
_AROUND = (13, "within_30min", {"quality": 1})
_EXACT = ((-1, 7), "exact", {"quality": 4})


def _evidence_at(hour: float) -> datetime:
    return _EVIDENCE_DAY + timedelta(hours=hour)


def _record_evidence_case(store: Store, rows: list[tuple]) -> list:
    for when, precision, payload in rows:
        bounds = tuple(map(_evidence_at, when)) if isinstance(when, tuple) else _evidence_at(when)
        store.record("sleep", payload, bounds, precision, "manual", "UTC")
    return store.current("sleep")


_SLEEP_EVIDENCE_CASES = [
    ("S1", [_AROUND], None, 1.0),
    ("S2", [((13, 13.5), "exact", {"quality": 3})], 0.5, 3.0),
    ("S3", [((-1, 7), "within_30min", {"quality": 4})], None, 4.0),
    ("S4", [((-3, 5), "part_of_day", {"quality": 2})], None, 2.0),
    ("S5", [_EXACT, _AROUND], 8.0, 2.5),
    ("S6", [_EXACT, ((13, 14), "exact", {"quality": 1, "nap": True})], 8.0, 4.0),
    # S7: sums 1.0 h + 7.0 h (diverges from two_lows._night, which picks longest 7.0 h).
    ("S7", [((3, 4), "exact", {"quality": 1, "awakenings": 2}), ((5, 12), "exact", {})], 8.0, 1.0),
    ("S8", [(13, "exact", {"quality": 5})], None, 5.0),
    ("S9", [_EXACT], 8.0, 4.0),
    ("S10", [((-1, 7), "exact", {}), _AROUND], 8.0, 1.0),
    ("S11", [((13, 14), "exact", {"quality": 3, "nap": True})], None, None),
    ("S12", [((13, 14), "exact", {"wake_bouts": []})], 1.0, None),
]


@pytest.mark.parametrize(
    ("case_id", "rows", "expected_hours", "expected_quality"),
    _SLEEP_EVIDENCE_CASES,
    ids=[case[0] for case in _SLEEP_EVIDENCE_CASES],
)
def test_sleep_targets_characterize_evidence_cases(
    case_id: str,
    rows: list[tuple],
    expected_hours: float | None,
    expected_quality: float | None,
) -> None:
    """Characterizes ``forecastHours`` and rating-only ``sleep_quality.night`` on S1-S12."""
    s = Store(":memory:", clock=lambda: _EVIDENCE_NOW)
    try:
        sleeps = _record_evidence_case(s, rows)
        hours = value_in(SLEEP_H, sleeps, _evidence_at(-4), _EVIDENCE_NOW)
        quality = value_in(SLEEP_Q, sleeps, _evidence_at(-4), _EVIDENCE_NOW)
        if expected_hours is None:
            assert hours is None, case_id
        else:
            assert hours == expected_hours, case_id
        if expected_quality is None:
            assert quality is None, case_id
        else:
            assert quality == expected_quality, case_id
    finally:
        s.close()
