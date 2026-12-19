"""App settings the engine keeps: the source preference (#116) and the kind of land he lives in
(``home_land``, ADR-007 §3; no place name or location is stored).

A setting is a versioned profile item in the section ``settings``: changing one appends a
version and never overwrites (hard rule 4).

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from typing import Any

from .logical_day import DEFAULT_ROLLOVER_HOUR, validate_rollover_hour
from .store import Store, StoreView

SECTION = "settings"
SOURCE_PREFERENCE = "source_preference"
HOME_LAND = "home_land"
ROLLOVER_HOUR = "rollover_hour"
HOME_TILES = "home_tiles"
DEFAULT_PINNED_KINDS: tuple[str, ...] = (
    "food",
    "sleep",
    "bowel",
    "medicine_dose",
    "exercise",
    "substance",
)
ROLLOVER_HOUR_HELP = (
    "Late-night check-ins before this hour (00:00–05:00) count for the previous day, "
    "so logging after midnight is not treated as backfilled."
)
#: Value -> label, in the order the screen shows them.
SOURCE_PREFERENCES: Mapping[str, str] = {
    "both_by_data": "Both, ranked by your data",
    "classical_first": "Classical texts first",
    "classical_only": "Classical texts only",
    "research_first": "Research first",
}
DEFAULT_SOURCE_PREFERENCE = "both_by_data"
SOURCE_PREFERENCE_HELP = (
    "Safety gates apply to every choice. “Classical texts” means Caraka, Suśruta and "
    "Vāgbhaṭa; other old texts, such as the Haṭha Yoga Pradīpikā, are left out of "
    "“Classical texts only”."
)
_LEADS = {"classical_first": "classical", "research_first": "study"}


def _source_kind(candidate: Any) -> str:
    if isinstance(candidate, Mapping):
        return candidate["source_kind"]
    if hasattr(candidate, "item"):  # a catalogue measure
        return candidate.item["source_kind"]
    return candidate.source_kind


def _check(preference: str) -> str:
    if preference not in SOURCE_PREFERENCES:
        raise ValueError(f"source_preference must be one of {', '.join(SOURCE_PREFERENCES)}")
    return preference


def apply_source_preference[T](candidates: Sequence[T], preference: str) -> list[T]:
    """The candidates reordered or filtered by where they come from.

    It only ever reorders or drops, so a measure a safety gate removed stays removed.
    Each candidate has ``source_kind`` in classical, study, other_text or own.
    """
    _check(preference)
    if preference == "classical_only":
        return [c for c in candidates if _source_kind(c) == "classical"]
    if lead := _LEADS.get(preference):
        return sorted(candidates, key=lambda c: _source_kind(c) != lead)
    return list(candidates)


def source_preference(view: StoreView) -> str:
    """The chosen value, or the default if he has not chosen."""
    history = view.profile_history(SECTION, SOURCE_PREFERENCE)
    value = history[-1].get("value") if history else None
    return value if value in SOURCE_PREFERENCES else DEFAULT_SOURCE_PREFERENCE


def set_source_preference(store: Store, preference: str) -> None:
    """Save the choice."""
    store.put_profile_item(SECTION, SOURCE_PREFERENCE, {"value": _check(preference)})


#: Value -> label, in the order the screen shows them. The keys are the ``land`` values of the
#: ``stay`` entry kind (a test checks this).
LAND_TYPES: Mapping[str, str] = {
    "dry": "Dry land (jāṅgala)",
    "marshy": "Marshy land (ānūpa)",
    "mixed": "Mixed land (sādhāraṇa)",
}
HOME_LAND_HELP = "The kind of land where you live. No place names or location are stored."


def home_land(view: StoreView) -> str | None:
    """The newest land type he set, or ``None``: unset is unknown, never assumed (ADR-003)."""
    history = view.profile_history(SECTION, HOME_LAND)
    value = history[-1].get("value") if history else None
    return value if value in LAND_TYPES else None


def set_home_land(store: Store, land: str) -> None:
    """Save the land type. Anything outside ``LAND_TYPES`` is refused."""
    if land not in LAND_TYPES:
        raise ValueError(f"home_land must be one of {', '.join(LAND_TYPES)}")
    store.put_profile_item(SECTION, HOME_LAND, {"value": land})


def rollover_hour(view: StoreView) -> int:
    """The configured day-rollover hour (0..5), defaulting to 3 AM."""
    history = view.profile_history(SECTION, ROLLOVER_HOUR)
    value = history[-1].get("value") if history else None
    if isinstance(value, int) and not isinstance(value, bool) and 0 <= value <= 5:
        return value
    return DEFAULT_ROLLOVER_HOUR


def set_rollover_hour(store: Store, hour: int) -> None:
    """Save the day-rollover hour (0..5). Append-only versioned profile item."""
    store.put_profile_item(SECTION, ROLLOVER_HOUR, {"value": validate_rollover_hour(hour)})


def _clean_kind_list(value: object, field: str) -> list[str]:
    if not isinstance(value, list) or not all(isinstance(k, str) and k.strip() for k in value):
        raise ValueError(f"{field} must be a list of non-empty strings")
    return list(dict.fromkeys(k.strip() for k in value))


def home_tiles(view: StoreView) -> dict[str, list[str]]:
    """Pinned, hidden, and optional ordered home tile kinds; unset returns defaults."""
    history = view.profile_history(SECTION, HOME_TILES)
    if not history:
        return {"pinned": list(DEFAULT_PINNED_KINDS), "hidden": []}
    latest = history[-1]
    raw_pinned = latest.get("pinned", list(DEFAULT_PINNED_KINDS))
    raw_hidden = latest.get("hidden", [])
    raw_order = latest.get("order", [])
    pinned = [k for k in raw_pinned if isinstance(k, str) and k]
    hidden = [k for k in raw_hidden if isinstance(k, str) and k]
    order = [k for k in raw_order if isinstance(k, str) and k]
    out: dict[str, list[str]] = {"pinned": pinned, "hidden": hidden}
    if order:
        out["order"] = order
    return out


def set_home_tiles(
    store: Store,
    pinned: list[str],
    hidden: list[str],
    order: list[str] | None = None,
) -> dict[str, list[str]]:
    """Save pinned, hidden, and optional ordered entry kinds. Never deletes historical entries."""
    clean_pinned = _clean_kind_list(pinned, "pinned")
    clean_hidden = [k for k in _clean_kind_list(hidden, "hidden") if k not in clean_pinned]
    existing_order = home_tiles(store).get("order", [])
    clean_order = existing_order if order is None else _clean_kind_list(order, "order")
    data: dict[str, list[str]] = {"pinned": clean_pinned, "hidden": clean_hidden}
    if clean_order:
        data["order"] = clean_order
    store.put_profile_item(SECTION, HOME_TILES, data)
    return data
