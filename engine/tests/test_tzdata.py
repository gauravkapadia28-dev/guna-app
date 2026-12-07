"""zoneinfo must work without system zone files, as on Android (ADR-001 §3)."""

import zoneinfo
from datetime import UTC, datetime


def test_zoneinfo_loads_from_the_tzdata_package_alone() -> None:
    saved = zoneinfo.TZPATH
    zoneinfo.reset_tzpath(to=[])
    try:
        zone = zoneinfo.ZoneInfo.no_cache("Europe/Lisbon")
        summer = datetime(2030, 7, 1, 12, tzinfo=UTC).astimezone(zone)
        assert summer.utcoffset().total_seconds() == 3600
    finally:
        zoneinfo.reset_tzpath(to=saved)
