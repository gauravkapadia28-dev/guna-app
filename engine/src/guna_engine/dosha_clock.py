"""Vāgbhaṭa's doṣa clock (Aṣṭāṅga Hṛdaya, Sūtrasthāna 1.8).

The verse gives each doṣa a dominant part of the day, the night and digestion:
Kapha at the beginning, Pitta in the middle and Vāta at the end. The order is
classical. Splitting each period into three equal parts is our mapping: the
verse says beginning, middle and end, not equal thirds.

Times are minutes since local midnight. Unknown sunrise or sunset gives None,
never a guessed default (ADR-003).
"""

import math

ORDER: tuple[str, str, str] = ("kapha", "pitta", "vata")
MINUTES_PER_DAY = 1440.0


def _check_finite_in_day(name: str, value: float) -> None:
    """Raise ValueError unless value is finite and within [0, 1440)."""
    if not math.isfinite(value) or not 0 <= value < MINUTES_PER_DAY:
        raise ValueError(f"{name} must be finite and in [0, 1440), got {value!r}")


def _third(offset: float, span: float) -> str:
    """Return the doṣa of the third that offset falls in; boundaries go to the later third."""
    index = min(2, math.floor(3 * offset / span))
    return ORDER[index]


def dosha_of_time(minute: float, sunrise: float | None, sunset: float | None) -> str | None:
    """Return the doṣa dominant at minute of the day, or None when sunrise or sunset is unknown.

    The day is [sunrise, sunset) and the night is [sunset, sunrise + 1440), each split into
    three equal half-open thirds mapped to ORDER. A minute below sunrise counts as past
    midnight, so it falls in the night.

    Raises:
        ValueError: if a given value is outside [0, 1440) or not finite, or sunrise >= sunset.
    """
    _check_finite_in_day("minute", minute)
    if sunrise is not None:
        _check_finite_in_day("sunrise", sunrise)
    if sunset is not None:
        _check_finite_in_day("sunset", sunset)
    if sunrise is None or sunset is None:
        return None
    if sunrise >= sunset:
        raise ValueError(f"sunrise must be before sunset, got {sunrise!r} >= {sunset!r}")
    if sunrise <= minute < sunset:
        return _third(minute - sunrise, sunset - sunrise)
    shifted = minute + MINUTES_PER_DAY if minute < sunrise else minute
    return _third(shifted - sunset, sunrise + MINUTES_PER_DAY - sunset)


def dosha_of_digestion(elapsed: float, total: float) -> str | None:
    """Return the doṣa dominant elapsed minutes into digestion of total minutes.

    The span [0, total) is split into three equal thirds mapped to ORDER. Returns None once
    elapsed reaches total, because digestion is then complete.

    Raises:
        ValueError: if elapsed is negative or not finite, or total is not positive and finite.
    """
    if not math.isfinite(elapsed) or elapsed < 0:
        raise ValueError(f"elapsed must be finite and >= 0, got {elapsed!r}")
    if not math.isfinite(total) or total <= 0:
        raise ValueError(f"total must be finite and > 0, got {total!r}")
    if elapsed >= total:
        return None
    return _third(elapsed, total)
