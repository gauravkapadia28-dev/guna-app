"""Heart-rate buckets tagged by sleep (ADR-009 §5). Synthetic data only."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine.hr_tags import hr_tags
from guna_engine.store import Store

NOW = datetime(2026, 3, 10, 12, 0, tzinfo=UTC)
BUCKET = timedelta(minutes=15)


@pytest.fixture
def store():
    opened = Store(":memory:", clock=lambda: NOW)
    yield opened
    opened.close()


def at(day: int, hour: int, minute: int = 0) -> datetime:
    return datetime(2026, 3, day, hour, minute, tzinfo=UTC)


def z(moment: datetime) -> str:
    return moment.strftime("%Y-%m-%dT%H:%M:%SZ")


def sleep(store, start, end, bouts=None, *, precision="exact", payload=None, source="manual"):
    body = dict(payload or {})
    if bouts is not None:
        body["wake_bouts"] = [{"start": z(a), "end": z(b), "from": "manual"} for a, b in bouts]
    occurred = start if end is None else (start, end)
    return store.record("sleep", body, occurred, precision, source, "UTC")


def hr(store, start, bpm=60):
    store.record_passive(
        "heart_rate",
        {"bpm_min": bpm - 5, "bpm_avg": bpm, "bpm_max": bpm + 20},
        (start, start + BUCKET),
        f"hc:hr:{z(start)}",
        start + BUCKET,
        "UTC",
    )


def screen(store, start, end):
    store.record_passive(
        "screen_session", {"seconds": 1}, (start, end), f"hc:screen:{z(start)}", end, "UTC"
    )


def unlock(store, moment):
    store.record_passive("unlock", {}, moment, f"hc:unlock:{z(moment)}", moment, "UTC")


def by_start(result):
    return {tag.start: tag.tag for tag in result.tags}


def test_wake_bout_makes_buckets_awake_in_sleep(store):
    sleep(store, at(1, 23), at(2, 7), bouts=[(at(2, 3, 10), at(2, 3, 18))])
    hr(store, at(2, 2, 45))
    hr(store, at(2, 3, 0))
    hr(store, at(2, 3, 15))
    found = by_start(hr_tags(store, at(1, 22), at(2, 8)))
    assert found[z(at(2, 2, 45))] == "asleep"
    assert found[z(at(2, 3, 0))] == "awake_in_sleep"
    assert found[z(at(2, 3, 15))] == "awake_in_sleep"


def test_bucket_inside_a_sleep_without_bouts_is_asleep(store):
    sleep(store, at(1, 23), at(2, 7))
    hr(store, at(2, 2, 45))
    assert hr_tags(store, at(1, 22), at(2, 8)).tags[0].tag == "asleep"


def test_bucket_straddling_the_sleep_start_is_untagged(store):
    sleep(store, at(1, 23), at(2, 7))
    hr(store, at(1, 22, 50))
    assert hr_tags(store, at(1, 22), at(2, 8)).tags[0].tag is None


def test_bucket_straddling_the_sleep_end_is_untagged(store):
    sleep(store, at(1, 23), at(2, 7))
    hr(store, at(2, 6, 55))
    assert hr_tags(store, at(1, 22), at(2, 8)).tags[0].tag is None


def test_screen_session_makes_a_bucket_awake(store):
    hr(store, at(2, 14, 0))
    screen(store, at(2, 14, 5), at(2, 14, 10))
    assert hr_tags(store, at(2, 13), at(2, 16)).tags[0].tag == "awake"


def test_unlock_makes_a_bucket_awake(store):
    hr(store, at(2, 14, 0))
    unlock(store, at(2, 14, 5))
    assert hr_tags(store, at(2, 13), at(2, 16)).tags[0].tag == "awake"


def test_no_phone_activity_outside_sleep_is_untagged(store):
    hr(store, at(2, 15, 0))
    assert hr_tags(store, at(2, 14), at(2, 16)).tags[0].tag is None


def test_unconfirmed_sleep_draft_counts_for_nothing(store):
    store.record_passive(
        "sleep", {}, (at(1, 23), at(2, 7)), "hc:sleep:1", at(2, 7), "UTC", source="draft"
    )
    hr(store, at(2, 2, 45))
    assert hr_tags(store, at(1, 22), at(2, 8)).tags[0].tag is None


def test_buckets_under_a_sleep_draft_follow_rule_3(store):
    store.record_passive(
        "sleep", {}, (at(1, 23), at(2, 7)), "hc:sleep:1", at(2, 7), "UTC", source="draft"
    )
    hr(store, at(2, 2, 0))
    hr(store, at(2, 3, 0))
    hr(store, at(2, 4, 0))
    screen(store, at(2, 2, 5), at(2, 2, 8))
    unlock(store, at(2, 3, 10))
    tags = [t.tag for t in hr_tags(store, at(1, 22), at(2, 8)).tags]
    assert tags == ["awake", "awake", None]


def test_bpm_avg_is_carried_and_missing_reads_null(store):
    hr(store, at(2, 14, 0), bpm=57)
    store.record_passive(
        "heart_rate", {}, (at(2, 15, 0), at(2, 15, 15)), "hc:hr:blank", at(2, 15, 15), "UTC"
    )
    result = hr_tags(store, at(2, 13), at(2, 16))
    assert [tag.bpm_avg for tag in result.tags] == [57, None]


def test_no_buckets_gives_an_empty_list(store):
    assert hr_tags(store, at(2, 0), at(2, 1)).tags == []


def test_to_json(store):
    hr(store, at(2, 14, 0), bpm=57)
    out = hr_tags(store, at(2, 13), at(2, 16)).to_json()
    json.dumps(out)
    assert out["tags"] == [
        {
            "start": "2026-03-02T14:00:00Z",
            "end": "2026-03-02T14:15:00Z",
            "bpm_avg": 57,
            "tag": None,
        }
    ]
    assert "used" in out["input_report"]


def test_input_report_names_heart_rate_and_sleep(store):
    sleep(store, at(1, 23), at(2, 7))
    hr(store, at(2, 2, 45))
    report = hr_tags(store, at(1, 22), at(2, 8)).input_report
    assert report.basis == "data"
    assert report.to_json()["used"]


def _assert_sleep_missing(result, expected_hours: float) -> None:
    report = result.input_report.to_json()
    assert "sleep" not in {item["signal"] for item in report["used"]}
    sleep_missing = [item for item in report["missing"] if item["signal"] == "sleep"]
    assert len(sleep_missing) == 1
    assert sleep_missing[0]["reason"] == "not_logged"
    assert sleep_missing[0]["unknown_hours"] == pytest.approx(expected_hours)


@pytest.mark.parametrize(
    ("name", "start", "end", "precision", "payload", "q_start", "q_end", "hr_at", "unlock_at"),
    [
        (
            "S1",
            at(8, 12, 45),
            at(8, 13, 15),
            "within_30min",
            {"quality": 1},
            at(8, 12),
            at(8, 14),
            at(8, 13, 0),
            at(8, 13, 5),
        ),
        (
            "S4",
            at(7, 21),
            at(8, 5),
            "part_of_day",
            {"quality": 2},
            at(7, 20),
            at(8, 6),
            at(8, 1, 0),
            at(8, 1, 5),
        ),
        (
            "S3",
            at(7, 23),
            at(8, 7),
            "within_30min",
            {"quality": 4},
            at(7, 22),
            at(8, 8),
            at(8, 1, 0),
            at(8, 1, 5),
        ),
        (
            "S8",
            at(8, 13),
            None,
            "exact",
            {"quality": 5},
            at(8, 12),
            at(8, 14),
            at(8, 13, 0),
            at(8, 13, 5),
        ),
    ],
)
def test_ineligible_sleep_ignored_for_tags_and_report(
    store, name, start, end, precision, payload, q_start, q_end, hr_at, unlock_at
):
    sleep(store, start, end, precision=precision, payload=payload)
    hr(store, hr_at)
    hours = (q_end - q_start).total_seconds() / 3600

    hr_only = hr_tags(store, q_start, q_end)
    assert hr_only.tags[0].tag is None, f"{name} with HR only should be untagged"
    _assert_sleep_missing(hr_only, hours)

    unlock(store, unlock_at)
    with_unlock = hr_tags(store, q_start, q_end)
    assert with_unlock.tags[0].tag == "awake", f"{name} with HR + unlock should be awake"
    _assert_sleep_missing(with_unlock, hours)


@pytest.mark.parametrize(
    ("name", "start", "end", "payload", "bout"),
    [
        ("S2", at(8, 13), at(8, 13, 30), {"quality": 3}, (at(8, 13, 5), at(8, 13, 10))),
        (
            "S11",
            at(8, 13),
            at(8, 14),
            {"quality": 3, "nap": True},
            (at(8, 13, 10), at(8, 13, 20)),
        ),
    ],
)
def test_exact_sleep_and_exact_nap_allow_asleep_and_awake_in_sleep(
    store, name, start, end, payload, bout
):
    entry = sleep(store, start, end, payload=payload)
    hr(store, at(8, 13, 0))

    asleep_res = hr_tags(store, at(8, 12), at(8, 15))
    assert asleep_res.tags[0].tag == "asleep", f"{name} should allow asleep"
    used_sleep = [u for u in asleep_res.input_report.to_json()["used"] if u["signal"] == "sleep"]
    assert used_sleep == [{"signal": "sleep", "sources": ["manual"], "coverage": 1.0}]

    store.retract(entry.entry_id, expected_version=entry.version)
    sleep(store, start, end, bouts=[bout], payload=payload)
    bout_res = hr_tags(store, at(8, 12), at(8, 15))
    assert bout_res.tags[0].tag == "awake_in_sleep", (
        f"{name} overlapping bout should be awake_in_sleep"
    )
    used_sleep = [u for u in bout_res.input_report.to_json()["used"] if u["signal"] == "sleep"]
    assert used_sleep == [{"signal": "sleep", "sources": ["manual"], "coverage": 1.0}]


def test_sleep_ending_at_query_start_has_no_coverage(store):
    sleep(store, at(7, 21), at(8, 5))
    hr(store, at(8, 5, 0))
    result = hr_tags(store, at(8, 5, 0), at(8, 5, 15))
    assert result.tags[0].tag is None
    _assert_sleep_missing(result, 0.25)


def test_sleep_starting_at_query_end_has_no_coverage(store):
    sleep(store, at(8, 5, 15), at(8, 13))
    hr(store, at(8, 5, 0))
    result = hr_tags(store, at(8, 5, 0), at(8, 5, 15))
    assert result.tags[0].tag is None
    _assert_sleep_missing(result, 0.25)


def test_real_sleep_with_overlapping_broad_ratings_and_straddling_buckets(store):
    # Real exact night (manual) plus broad S4 (import) and rough S1 (import)
    sleep(store, at(7, 23), at(8, 7), source="manual")
    sleep(
        store, at(7, 21), at(8, 5), precision="part_of_day", payload={"quality": 2}, source="import"
    )
    sleep(
        store,
        at(8, 6, 45),
        at(8, 7, 15),
        precision="within_30min",
        payload={"quality": 1},
        source="import",
    )

    hr(store, at(7, 21, 30))  # inside S4 only
    hr(store, at(7, 22, 50))  # straddles real start (wholly inside S4)
    hr(store, at(8, 2, 0))  # inside real exact sleep
    hr(store, at(8, 6, 55))  # straddles real end (wholly inside S1)
    hr(store, at(8, 7, 0))  # starts at real end (inside S1 only)
    unlock(store, at(7, 21, 35))

    result = hr_tags(store, at(7, 20), at(8, 8))
    found = by_start(result)
    assert found[z(at(7, 21, 30))] == "awake"
    assert found[z(at(7, 22, 50))] is None
    assert found[z(at(8, 2, 0))] == "asleep"
    assert found[z(at(8, 6, 55))] is None
    assert found[z(at(8, 7, 0))] is None

    used_sleep = [u for u in result.input_report.to_json()["used"] if u["signal"] == "sleep"]
    assert used_sleep == [{"signal": "sleep", "sources": ["manual"], "coverage": 1.0}]


def test_retracted_sleep_is_excluded_from_tags_and_report(store):
    entry = sleep(store, at(1, 23), at(2, 7))
    store.retract(entry.entry_id, expected_version=entry.version)
    hr(store, at(2, 2, 45))
    result = hr_tags(store, at(1, 22), at(2, 8))
    assert result.tags[0].tag is None
    _assert_sleep_missing(result, 10.0)


def test_unconfirmed_draft_excluded_from_input_report(store):
    store.record_passive(
        "sleep", {}, (at(1, 23), at(2, 7)), "hc:sleep:1", at(2, 7), "UTC", source="draft"
    )
    hr(store, at(2, 2, 45))
    result = hr_tags(store, at(1, 22), at(2, 8))
    assert result.tags[0].tag is None
    _assert_sleep_missing(result, 10.0)


def test_timezone_offset_sleep_ending_at_query_start_has_no_coverage(store):
    from datetime import timezone

    est = timezone(timedelta(hours=-5))
    start_utc = datetime(2026, 3, 7, 16, 0, tzinfo=UTC)
    end_utc = datetime(2026, 3, 8, 5, 0, tzinfo=UTC)
    store.record(
        "sleep",
        {},
        (start_utc.astimezone(est), end_utc.astimezone(est)),
        "exact",
        "manual",
        "UTC",
    )
    hr(store, at(8, 5, 0))
    result = hr_tags(store, at(8, 5, 0), at(8, 5, 15))
    assert result.tags[0].tag is None
    _assert_sleep_missing(result, 0.25)
