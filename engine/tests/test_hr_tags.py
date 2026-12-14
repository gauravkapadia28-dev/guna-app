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


def sleep(store, start, end, bouts=None):
    payload = {}
    if bouts is not None:
        payload["wake_bouts"] = [{"start": z(a), "end": z(b), "from": "manual"} for a, b in bouts]
    return store.record("sleep", payload, (start, end), "exact", "manual", "UTC")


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
