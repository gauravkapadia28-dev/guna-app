"""Pulse rolling baselines, hollow gaps, and artifact flags. Synthetic data only."""

from datetime import UTC, date, datetime, timedelta

import pytest

from guna_engine.baselines import baselines_series, list_biometric_flags, set_biometric_flag
from guna_engine.store import Store

NOW = datetime(2026, 12, 19, 12, 0, tzinfo=UTC)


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
