"""The falsification ledger: claims from classical rules and their states (ADR-006 §7).

The state rule below is our operationalisation of ADR-006 §7. It is not a
classical result: the texts give a direction, and the interval tests are ours.
"""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from typing import Any

STATES = ("open", "holding", "reversed", "weakening", "inconclusive")
MIN_UNITS = 20


def _chosen_evidence(
    evidence: Mapping[str, Mapping[str, Any]],
) -> tuple[str, Mapping[str, Any] | None]:
    """Pick the evidence the state rests on: prospective first, then retrospective.

    Returns ``("none", None)`` when neither has at least ``MIN_UNITS`` known units.
    """
    prospective = evidence["prospective"]
    retrospective = evidence["retrospective"]
    if prospective["n"] >= MIN_UNITS:
        return "prospective", prospective
    if retrospective["n"] >= MIN_UNITS:
        return "retrospective", retrospective
    return "none", None


def _weakened(
    previous: Sequence[Mapping[str, Any]],
    estimate: float,
    low80: float,
    high80: float,
    direction: int | None,
) -> bool:
    """True when a claim once held, its interval now includes zero, and the effect has halved.

    Compares against the most recent previous version whose state is ``holding``.
    If that version has no estimate, the weakening rule does not apply.
    """
    if not any(version["state"] == "holding" for version in previous):
        return False
    if not low80 <= 0 <= high80:
        return False
    then = next(
        version["estimate"] for version in reversed(previous) if version["state"] == "holding"
    )
    if then is None:
        return False
    if direction is None:
        return abs(estimate) <= 0.5 * abs(then)
    return direction * estimate <= 0.5 * direction * then


def decide_state(
    previous: Sequence[Mapping[str, Any]],
    evidence: Mapping[str, Mapping[str, Any]],
    direction: int | None,
) -> tuple[str, str]:
    """Return ``(state, basis)`` for a claim, given its earlier versions and its evidence.

    ``direction`` is ``+1`` or ``-1`` when the text implies the outcome goes up or
    down, and ``None`` for a claim with no direction (a learned pair). Anything
    else raises ``ValueError``. Missing or unknown estimates read as ``open``
    (ADR-003): a claim is never ``holding`` by default.
    """
    if direction not in (1, -1, None):
        raise ValueError(f"direction must be +1, -1 or None, not {direction!r}")

    basis, chosen = _chosen_evidence(evidence)
    if chosen is None:
        return "open", "none"
    estimate, low80, high80 = chosen["estimate"], chosen["low80"], chosen["high80"]
    if estimate is None or low80 is None or high80 is None:
        return "open", basis

    if direction is None:
        if low80 > 0 or high80 < 0:
            return "holding", basis
        if _weakened(previous, estimate, low80, high80, None):
            return "weakening", basis
        return "inconclusive", basis

    if direction * low80 > 0 and direction * high80 > 0:
        return "holding", basis
    if direction * low80 < 0 and direction * high80 < 0:
        return "reversed", basis
    if _weakened(previous, estimate, low80, high80, direction):
        return "weakening", basis
    return "inconclusive", basis


def describe_claim(state: str, n: int, direction: int | None) -> str:
    """Return the plain-words state line for the claims screen (hard rule 6, ADR-006 §7).

    The wording follows hard rule 6 and ADR-006 §7. The states are ours, not
    classical, so the text never says a claim is proven, established or confirmed.
    ``n`` is the number of known units the evidence rests on; ``direction`` is
    ``+1``, ``-1`` or ``None`` as in :func:`decide_state`. Too few units reads as
    ``open`` (ADR-003). Unknown states, negative ``n`` and other directions raise
    ``ValueError``.
    """
    if state not in STATES:
        raise ValueError(f"unknown claim state {state!r}")
    if n < 0:
        raise ValueError(f"n must be non-negative, not {n!r}")
    if direction not in (1, -1, None):
        raise ValueError(f"direction must be +1, -1 or None, not {direction!r}")

    if state == "open":
        return f"Not tested yet: {n} of {MIN_UNITS} observations so far."
    noun = "observation" if n == 1 else "observations"
    if state == "holding":
        if direction is None:
            return f"Holding so far: your data show an effect ({n} {noun})."
        return f"Holding so far: your data agree with the text ({n} {noun})."
    if state == "reversed":
        if direction is None:
            return f"Going the other way so far ({n} {noun})."
        return f"Going the other way so far: your data disagree with the text ({n} {noun})."
    if state == "weakening":
        return f"Weakening: it held before, but the effect has shrunk ({n} {noun})."
    return f"No clear effect either way yet ({n} {noun})."
