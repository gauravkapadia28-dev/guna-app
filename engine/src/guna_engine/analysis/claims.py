"""The falsification ledger: claims from classical rules and their states (ADR-006 §7).

The state rule below is our operationalisation of ADR-006 §7. It is not a
classical result: the texts give a direction, and the interval tests are ours.
"""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from datetime import datetime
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


CLAIM_KINDS = ("property", "measure", "pair", "kind", "season")
PROPERTIES = ("rasa", "vipaka", "virya")
DOSHAS = ("vata", "pitta", "kapha")
SEASON_ADVICE = ("do", "avoid")


def _check_part(part: object) -> str:
    """Return ``part`` if it is a usable id part, else raise ``ValueError``.

    A usable part is a non-empty string with no ``:`` and no ``+``, since those
    characters separate the kind, the parts and the two items of a pair (ADR-006 §7).
    """
    if not isinstance(part, str) or part == "":
        raise ValueError(f"claim id part must be a non-empty string, not {part!r}")
    if ":" in part or "+" in part:
        raise ValueError(f"claim id part must not contain ':' or '+': {part!r}")
    return part


def claim_id(kind: str, *parts: str) -> str:
    """Build the id of a claim from its kind and parts (ADR-006 §7).

    The id format is ours, not classical. Forms: ``property:<rasa|vipaka|virya>``,
    ``measure:<id>:<vata|pitta|kapha>``, ``pair:<rule id>`` or ``pair:<a>+<b>``
    with the two item ids sorted, ``kind:<id>``, and
    ``season:<id>:<do|avoid>``. An unknown kind, a wrong number of parts, a
    value outside its list, or two equal pair items raises ``ValueError``.
    """
    if kind not in CLAIM_KINDS:
        raise ValueError(f"unknown claim kind {kind!r}")
    checked = tuple(_check_part(part) for part in parts)

    if kind == "property":
        if len(checked) != 1 or checked[0] not in PROPERTIES:
            raise ValueError(f"property claim needs one of {PROPERTIES}, not {parts!r}")
        return f"property:{checked[0]}"
    if kind == "measure":
        if len(checked) != 2 or checked[1] not in DOSHAS:
            raise ValueError(f"measure claim needs a measure id and a dosha, not {parts!r}")
        return f"measure:{checked[0]}:{checked[1]}"
    if kind == "pair":
        if len(checked) == 1:
            return f"pair:{checked[0]}"
        if len(checked) == 2:
            first, second = sorted(checked)
            if first == second:
                raise ValueError(f"pair claim needs two different items, not {parts!r}")
            return f"pair:{first}+{second}"
        raise ValueError(f"pair claim needs one rule id or two item ids, not {parts!r}")
    if kind == "kind":
        if len(checked) != 1:
            raise ValueError(f"kind claim needs one incompatibility kind id, not {parts!r}")
        return f"kind:{checked[0]}"
    # kind == "season"
    if len(checked) != 2 or checked[1] not in SEASON_ADVICE:
        raise ValueError(f"season claim needs a measure id and advice, not {parts!r}")
    return f"season:{checked[0]}:{checked[1]}"


def parse_claim_id(claim_id_text: str) -> tuple[str, tuple[str, ...]]:
    """Read a claim id back into ``(kind, parts)``, the inverse of :func:`claim_id`.

    ``pair:a+b`` gives ``("pair", ("a", "b"))``. Anything that does not rebuild
    to the same string (for example an unsorted pair, or an empty part) raises
    ``ValueError``.
    """
    try:
        if not isinstance(claim_id_text, str) or ":" not in claim_id_text:
            raise ValueError(f"not a claim id: {claim_id_text!r}")
        kind, rest = claim_id_text.split(":", 1)
        separator = "+" if kind == "pair" else ":"
        parts = tuple(rest.split(separator))
        rebuilt = claim_id(kind, *parts)
    except ValueError as error:
        raise ValueError(f"cannot parse claim id {claim_id_text!r}") from error
    if rebuilt != claim_id_text:
        raise ValueError(f"claim id {claim_id_text!r} is not in canonical form")
    return kind, parts


def split_by_registration(
    units: Sequence[tuple[datetime, float | None]],
    registered_at: datetime,
) -> dict[str, dict[str, Any]]:
    """Split evidence units into prospective and retrospective parts (ADR-006 §7).

    A unit at or after ``registered_at`` is prospective; one before it is
    retrospective. The split is ours: the texts give no registration rule. A
    ``None`` value is unknown (ADR-003): it is left out of ``values`` and counted
    in ``unknown``. ``values`` keep the input order and ``n`` is ``len(values)``.
    Naive datetimes (no ``tzinfo``) raise ``ValueError``, since comparing them
    with aware ones would fail.
    """
    if registered_at.tzinfo is None:
        raise ValueError("registered_at must be timezone-aware")
    for at, _ in units:
        if at.tzinfo is None:
            raise ValueError(f"unit time must be timezone-aware, not {at!r}")

    parts: dict[str, dict[str, Any]] = {
        "prospective": {"values": [], "n": 0, "unknown": 0},
        "retrospective": {"values": [], "n": 0, "unknown": 0},
    }
    for at, value in units:
        part = parts["prospective" if at >= registered_at else "retrospective"]
        if value is None:
            part["unknown"] += 1
        else:
            part["values"].append(value)
    for part in parts.values():
        part["n"] = len(part["values"])
    return parts
