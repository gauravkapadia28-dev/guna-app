"""Manual Hypothesis Lab: n>=15 gate, variance guard, frequency wording. Synthetic data only."""

from datetime import UTC, datetime, timedelta

from guna_engine.hypothesis import MIN_PAIRED_DAYS, compare_hypothesis
from guna_engine.store import Store

NOW = datetime(2026, 12, 19, 20, 0, tzinfo=UTC)


def _seed(store, values_on, values_off):
    idx = 0
    for v in values_on:
        at = NOW - timedelta(days=idx)
        store.record(
            "measure_log", {"measure_id": "m1", "status": "done"}, at, "exact", "manual", "UTC"
        )
        store.record("mood_moment", {"mood": v, "energy": 0}, at, "exact", "manual", "UTC")
        idx += 1
    for v in values_off:
        at = NOW - timedelta(days=idx)
        store.record(
            "measure_log", {"measure_id": "m1", "status": "not_done"}, at, "exact", "manual", "UTC"
        )
        store.record("mood_moment", {"mood": v, "energy": 0}, at, "exact", "manual", "UTC")
        idx += 1


def test_below_min_paired_days_gated(tmp_path):
    store = Store(str(tmp_path / "h1.db"))
    try:
        _seed(store, [2, 2, 1], [-1, 0, -1])
        out = compare_hypothesis(
            store,
            trigger_measure_id="m1",
            outcome_kind="mood_moment",
            outcome_field="mood",
            now=NOW,
        )
        assert out["status"] == "insufficient_data"
        assert out["min_paired_days"] == MIN_PAIRED_DAYS
        assert out["median_diff"] is None
        assert len(out["points"]) == 6
    finally:
        store.close()


def test_flat_variance_suppressed(tmp_path):
    store = Store(str(tmp_path / "h2.db"))
    try:
        _seed(store, [0] * 8, [0] * 8)
        out = compare_hypothesis(
            store,
            trigger_measure_id="m1",
            outcome_kind="mood_moment",
            outcome_field="mood",
            now=NOW,
        )
        assert out["status"] == "low_variance"
        assert out["median_diff"] is None
        assert "barely varied" in out["summary"]
    finally:
        store.close()


def test_shown_with_raw_points_and_frequency_wording(tmp_path):
    store = Store(str(tmp_path / "h3.db"))
    try:
        _seed(store, [2, 2, 1, 2, 1, 2, 2, 1], [0, -1, 0, -1, 0, -1, 0, 0])
        out = compare_hypothesis(
            store,
            trigger_measure_id="m1",
            outcome_kind="mood_moment",
            outcome_field="mood",
            now=NOW,
        )
        assert out["status"] == "shown"
        assert out["median_diff"] is not None and out["median_diff"] > 0
        assert out["higher_of_10"] == 10
        assert "of 10 paired draws" in out["summary"]
        assert (out["scale_min"], out["scale_max"]) == (-3.0, 3.0)
        assert len(out["points"]) == 16
    finally:
        store.close()
