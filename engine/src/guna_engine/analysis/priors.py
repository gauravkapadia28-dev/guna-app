"""Prior means and SDs for the stage-5 effect models (ADR-006 §5, ADR-005 §7). The factors are ours, not classical; a study never sets a prior."""

from __future__ import annotations

import math

TEXT_PRIOR_MEAN_FACTOR = 0.25
PRIOR_SD_FACTOR = 0.5
INTERACTION_SD_FACTOR = 0.25
LOGIT_INTERACTION_PRIOR = (0.0, 0.5)


def _check_positive_sd(value: float) -> None:
    """Raise ``ValueError`` unless ``value`` is a finite number greater than zero."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise TypeError("SD must be a number")
    if not math.isfinite(value) or value <= 0:
        raise ValueError("SD must be finite and greater than zero")


def text_direction_prior(direction: int | None, target_sd: float) -> tuple[float, float]:
    """Return ``(mean, sd)`` for an effect prior from the direction a text states (ADR-006 §5).

    The mean follows the direction a text states for the item's doṣa effect: ``1`` gives a
    positive mean, ``-1`` a negative one. With no stated direction (``None``) the mean is 0.
    Any other direction raises ``ValueError``, and so does a ``target_sd`` that is not finite
    or not greater than zero.
    """
    _check_positive_sd(target_sd)
    sd = PRIOR_SD_FACTOR * target_sd
    if direction is None:
        return (0.0, sd)
    if isinstance(direction, bool) or direction not in (1, -1):
        raise ValueError("direction must be 1, -1 or None")
    return (direction * TEXT_PRIOR_MEAN_FACTOR * target_sd, sd)


def interaction_prior(outcome_sd: float) -> tuple[float, float]:
    """Return ``(mean, sd)`` for a learned pair interaction: it starts at zero (ADR-006 §4).

    Raises ``ValueError`` if ``outcome_sd`` is not finite or not greater than zero.
    """
    _check_positive_sd(outcome_sd)
    return (0.0, INTERACTION_SD_FACTOR * outcome_sd)
