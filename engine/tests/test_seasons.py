"""The season calendar and his marks (#166, ADR-007 §1). Synthetic data only."""

from datetime import UTC, date, datetime, timedelta

import pytest

from guna_engine.option_sets import build_set
from guna_engine.seasons import Sandhi, season_for, season_on
from guna_engine.store import Store

DEFAULTS = [
    (date(2031, 1, 14), "shishira", "adana"),
    (date(2031, 3, 14), "vasanta", "adana"),
    (date(2031, 5, 15), "grishma", "adana"),
    (date(2031, 7, 16), "varsha", "visarga"),
    (date(2031, 9, 17), "sharad", "visarga"),
    (date(2031, 11, 16), "hemanta", "visarga"),
]


@pytest.fixture
def store(tmp_path):
    clock = [datetime(2033, 1, 1, tzinfo=UTC)]

    def tick() -> datetime:
        clock[0] += timedelta(seconds=1)
        return clock[0]

    opened = Store(str(tmp_path / "g.db"), clock=tick)
    yield opened
    opened.close()


def mark(store: Store, season: str, day: date):
    at = datetime(day.year, day.month, day.day, 12, tzinfo=UTC)
    return store.record("season_mark", {"season": season}, at, "exact", "manual", "UTC")


@pytest.mark.parametrize("index", range(6))
def test_default_calendar_on_each_boundary_and_inside(store, index):
    start, season, half = DEFAULTS[index]
    found = season_on(store, start)
    assert (found.season, found.half, found.day_in_season) == (season, half, 1)
    assert (found.source, found.unusual, found.skipped) == ("calendar", False, ())
    assert found.input_report.basis == "prior"
    assert season_on(store, start - timedelta(days=1)).season == DEFAULTS[index - 1][1]
    inside = season_on(store, start + timedelta(days=20))
    assert (inside.season, inside.day_in_season, inside.sandhi) == (season, 21, None)


def test_early_january_is_the_previous_years_hemanta(store):
    found = season_on(store, date(2031, 1, 1))
    assert (found.season, found.day_in_season) == ("hemanta", 47)


@pytest.mark.parametrize(("offset", "day"), [(-7, 1), (-1, 7), (0, 8), (6, 14)])
def test_sandhi_days(store, offset, day):
    found = season_on(store, date(2031, 7, 16) + timedelta(days=offset))
    assert found.sandhi == Sandhi("grishma", "varsha", day)


@pytest.mark.parametrize("offset", [-8, 7])
def test_no_sandhi_outside_the_fourteen_days(store, offset):
    assert season_on(store, date(2031, 7, 16) + timedelta(days=offset)).sandhi is None


def test_a_mark_moves_a_start_and_edit_or_retraction_moves_it_back(store):
    entry = mark(store, "varsha", date(2031, 6, 10))
    found = season_on(store, date(2031, 6, 10))
    assert (found.season, found.day_in_season, found.source) == ("varsha", 1, "mark")
    assert found.input_report.basis == "data"
    assert [u.signal for u in found.input_report.used] == ["season_mark"]
    assert season_on(store, date(2031, 6, 9)).season == "grishma"
    assert season_on(store, date(2032, 6, 10)).season == "grishma"

    later = datetime(2031, 8, 1, 12, tzinfo=UTC)
    store.edit(entry.entry_id, {"occurred": later})
    assert season_on(store, date(2031, 7, 20)).season == "grishma"
    assert season_on(store, date(2031, 8, 1)).source == "mark"

    store.retract(entry.entry_id)
    back = season_on(store, date(2031, 7, 20))
    assert (back.season, back.source) == ("varsha", "calendar")


def test_the_newest_mark_of_a_season_wins(store):
    mark(store, "varsha", date(2031, 6, 10))
    mark(store, "varsha", date(2031, 6, 20))
    assert season_on(store, date(2031, 6, 15)).season == "grishma"
    assert season_on(store, date(2031, 6, 20)).season == "varsha"


@pytest.mark.parametrize(("days", "unusual"), [(45, False), (46, True)])
def test_unusual_is_more_than_45_days_off(store, days, unusual):
    marked = date(2031, 7, 16) - timedelta(days=days)
    mark(store, "varsha", marked)
    assert season_on(store, marked).unusual is unusual


def test_a_mark_before_the_previous_start_skips_that_season(store):
    mark(store, "varsha", date(2031, 5, 1))
    found = season_on(store, date(2031, 5, 20))
    assert (found.season, found.skipped) == ("varsha", ("grishma",))
    assert season_on(store, date(2031, 4, 30)).season == "vasanta"


def test_a_mark_past_the_next_default_stands(store):
    mark(store, "grishma", date(2031, 8, 1))
    assert season_on(store, date(2031, 7, 20)).season == "vasanta"
    found = season_on(store, date(2031, 8, 1))
    assert (found.season, found.skipped, found.unusual) == ("grishma", ("varsha",), True)
    assert season_on(store, date(2031, 9, 17)).season == "sharad"


def test_marks_that_cross_leave_the_earlier_season_no_days(store):
    mark(store, "grishma", date(2031, 6, 20))
    mark(store, "varsha", date(2031, 6, 1))
    found = season_on(store, date(2031, 6, 25))
    assert (found.season, found.skipped) == ("varsha", ("grishma",))


def test_a_winter_mark_belongs_to_the_season_year_it_falls_in(store):
    mark(store, "hemanta", date(2031, 11, 1))
    mark(store, "shishira", date(2032, 1, 5))
    assert season_on(store, date(2031, 11, 1)).season == "hemanta"
    assert season_on(store, date(2032, 1, 4)).season == "hemanta"
    assert season_on(store, date(2032, 1, 5)).season == "shishira"
    assert season_on(store, date(2031, 1, 14)).source == "calendar"


def test_a_late_december_shishira_mark_opens_the_next_season_year(store):
    mark(store, "shishira", date(2031, 12, 28))
    assert season_on(store, date(2031, 12, 28)).season == "shishira"
    assert season_on(store, date(2031, 1, 20)).source == "calendar"


def test_season_for_reads_the_local_day(store):
    now = datetime(2031, 7, 15, 20, tzinfo=UTC)
    assert season_for(store, now, "UTC") == "grishma"
    assert season_for(store, now, "Pacific/Auckland") == "varsha"
    with pytest.raises(ValueError, match="aware"):
        season_for(store, datetime(2031, 7, 15), "UTC")  # noqa: DTZ001


def test_abhyanga_is_offered_in_hemanta_and_not_in_sharad(store):
    hemanta = season_for(store, datetime(2031, 12, 1, tzinfo=UTC), "UTC")
    built = build_set("abhyanga", state="low_depletion", season=hemanta)
    assert built.season == "hemanta"
    sharad = season_for(store, datetime(2031, 10, 1, tzinfo=UTC), "UTC")
    with pytest.raises(ValueError, match="avoided in sharad"):
        build_set("abhyanga", state="low_depletion", season=sharad)
