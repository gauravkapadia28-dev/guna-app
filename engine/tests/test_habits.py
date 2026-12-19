"""Habits CRUD, archiving, skip reserves, and 4-state rolling counts. Synthetic data only."""

from datetime import UTC, datetime, timedelta

import pytest

from guna_engine.exposures import exposures
from guna_engine.habits import (
    ACTIVE,
    ARCHIVED,
    SOFT_CAP_MAX,
    archive_habit,
    habit_measure_key,
    habit_summary,
    habits_payload,
    list_habits,
    save_habit,
)
from guna_engine.habituation import habit as habituation_score
from guna_engine.measures import load_measures
from guna_engine.residual import check as residual_check
from guna_engine.store import Store

NOW = datetime(2026, 12, 19, 20, 0, tzinfo=UTC)


def test_create_edit_archive_keeps_history(tmp_path):
    store = Store(str(tmp_path / "h.db"))
    try:
        h = save_habit(
            store,
            label="Morning walk",
            cadence="per_week",
            target_per_week=4,
            preferred_days=[1, 3, 5, 7],
            skip_reserves_per_week=2,
            cue="After tea at the door",
            first_action="Put on shoes",
            obstacle_plan="If raining, walk indoors 5 min",
            now=NOW,
        )
        assert h.status == ACTIVE and h.target_per_week == 4 and h.skip_reserves_per_week == 2
        archived = archive_habit(store, h.habit_id)
        assert archived.status == ARCHIVED
        assert len(store.profile_history("habits", h.habit_id)) == 2
        assert list_habits(store, include_archived=False) == []
        assert len(list_habits(store, include_archived=True)) == 1
    finally:
        store.close()


def test_refuses_gated_g2_or_g3_measure(tmp_path):
    gated = next((m for m in load_measures().measures if m.gate in ("G2", "G3")), None)
    if gated is None:
        return
    store = Store(str(tmp_path / "g.db"))
    try:
        with pytest.raises(ValueError, match="gated"):
            save_habit(store, label="Blocked", measure_id=gated.id, now=NOW)
    finally:
        store.close()


def test_soft_cap_reports_without_blocking(tmp_path):
    store = Store(str(tmp_path / "cap.db"))
    try:
        for i in range(SOFT_CAP_MAX + 1):
            save_habit(store, label=f"Habit {i}", now=NOW)
        payload = habits_payload(store, NOW, "UTC", 3)
        assert payload["active_count"] == SOFT_CAP_MAX + 1
        assert payload["over_soft_cap"] is True
    finally:
        store.close()


def test_four_states_and_skipped_semantics(tmp_path):
    store = Store(str(tmp_path / "states.db"))
    try:
        h = save_habit(store, label="Stretch", skip_reserves_per_week=2, now=NOW)
        key = habit_measure_key(h.habit_id)
        store.record(
            "measure_log", {"measure_id": key, "status": "done"}, NOW, "exact", "manual", "UTC"
        )
        store.record(
            "measure_log",
            {"measure_id": key, "status": "skipped"},
            NOW - timedelta(days=1),
            "exact",
            "manual",
            "UTC",
        )
        store.record(
            "measure_log",
            {"measure_id": key, "status": "not_done"},
            NOW - timedelta(days=2),
            "exact",
            "manual",
            "UTC",
        )
        s = habit_summary(store, h, NOW, "UTC", rollover_hour=3, days=7)
        assert (s.done, s.skipped, s.not_done, s.unknown) == (1, 1, 1, 4)
        assert s.reserve_skips_used_this_week == 1
        assert s.today_status == "done"

        # skipped must NOT count as dose 0.0 in exposures, nor as not_done in habituation, nor warn in residual.
        exp = exposures(store, NOW - timedelta(days=3), NOW + timedelta(days=1))
        doses = {r.day: r.dose for r in exp.rows if r.item_id == key}
        assert len(doses) == 2  # done and not_done only; skipped absent (unknown)
        assert 0.0 in doses.values() and 1.0 in doses.values()

        hab = habituation_score(store, key, NOW, window_days=7)
        assert hab.days == 1
        res = residual_check(store, NOW)
        assert not any(key in w.measure_ids for w in res.warnings)
    finally:
        store.close()
