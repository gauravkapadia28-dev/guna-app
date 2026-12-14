"""The falsification ledger: claims from classical rules and their states (ADR-006 §7).

The state rule below is our operationalisation of ADR-006 §7. It is not a
classical result: the texts give a direction, and the interval tests are ours.
"""

from __future__ import annotations

from collections.abc import Collection, Mapping, Sequence
from datetime import datetime
from typing import Any

from .. import __version__
from ..incompatibility import _FROM_ENTRIES, _pair_rules_of
from ..measures import load_measures
from ..rules import load_rules
from ..store import Store
from .stats import benjamini_hochberg, welch_interval

STATES = ("open", "holding", "reversed", "weakening", "inconclusive")
MIN_UNITS = 20
#: The label on a claim the monthly check's BH step filtered (ADR-006 §7).
CHANCE_LABEL = "may be chance"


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


# --- The registry (ADR-006 §7) -----------------------------------------------------------

REGISTRATION_SUBJECT = "claim"
_PROPERTY_RULES = {"rasa": "taste_dosha", "vipaka": "vipaka_dosha", "virya": "virya_dosha"}
_DIRECTION_SIGN = {"raises": 1, "lowers": -1}


def _empty_part() -> dict[str, Any]:
    return {"n": 0, "estimate": None, "low80": None, "high80": None}


def empty_evidence() -> dict[str, Any]:
    """Evidence with nothing known yet: both parts empty and basis ``none`` (ADR-003)."""
    return {"basis": "none", "prospective": _empty_part(), "retrospective": _empty_part()}


def _source_label(source: Mapping[str, Any]) -> str:
    return str(source.get("verse") or source.get("study") or source.get("text") or "")


def _property_claims() -> list[tuple[str, dict[str, Any]]]:
    """One claim per property rule set, judged by the ledger variants (ADR-006 §7)."""
    rules = load_rules("rules_dosha_mapping")
    found = []
    for name, kind in _PROPERTY_RULES.items():
        verses = [_source_label(r.data["source"]) for r in rules.of_kind(kind)]
        found.append(
            (
                claim_id("property", name),
                {
                    "rule_id": kind,
                    "source": {"text": "Caraka Saṃhitā", "verse": "; ".join(verses)},
                    "outcome": "ledger_" + ("quality" if name == "rasa" else name),
                    "direction": None,
                    "tier": "C",
                    "mapping": "ours",
                },
            )
        )
    return found


def _measure_claims() -> list[tuple[str, dict[str, Any]]]:
    """One claim per catalogue measure and doṣa it acts on, by a text (ADR-005 §3)."""
    found = []
    for measure in load_measures().measures:
        action = measure.item["properties"].get("dosha_action")
        if not action:
            continue
        for push in action["actions"]:
            found.append(
                (
                    claim_id("measure", measure.id, push["dosha"]),
                    {
                        "rule_id": measure.id,
                        "source": {"text": action["source"], "kind": measure.item["source_kind"]},
                        "outcome": f"signs.{push['dosha']}.next_day",
                        "direction": _DIRECTION_SIGN[push["direction"]],
                        "tier": "C",
                        "mapping": "ours",
                    },
                )
            )
    return found


def _pair_claims() -> list[tuple[str, dict[str, Any]]]:
    """One claim per ``pair`` rule and ``taste_clash``, judged by its interaction (ADR-006 §4)."""
    rules = load_rules("rules_incompatibility")
    return [
        (
            claim_id("pair", rule.id),
            {
                "rule_id": rule.id,
                "source": dict(rule.data["source"]),
                "outcome": "meal_after.heavy",
                "direction": 1,
                "tier": "C",
                "mapping": "ours",
            },
        )
        for rule in [*rules.of_kind("pair"), *rules.of_kind("taste_clash")]
    ]


def _kind_claims() -> list[tuple[str, dict[str, Any]]]:
    """One claim per incompatibility kind the engine evaluates today (ADR-006 §7)."""
    rules = load_rules("rules_incompatibility")
    return [
        (
            claim_id("kind", rule.id),
            {
                "rule_id": rule.id,
                "source": dict(rule.data["source"]),
                "outcome": "signs.next_day",
                "direction": 1,
                "tier": "C",
                "mapping": "ours",
            },
        )
        for rule in rules.of_kind("incompatibility_kind")
        if _pair_rules_of(rule.id, rules) or rule.id in _FROM_ENTRIES
    ]


def _season_claims() -> list[tuple[str, dict[str, Any]]]:
    """One claim per measure and advice (do or avoid) in its season rules."""
    found: dict[str, dict[str, Any]] = {}
    for measure in load_measures().measures:
        for rule in measure.data.get("season_rules", []):
            cid = claim_id("season", measure.id, rule["rule"])
            spec = found.setdefault(
                cid,
                {
                    "rule_id": measure.id,
                    "source": {"text": "", "verse": ""},
                    "seasons": [],
                    "outcome": "signs.next_day",
                    "direction": 1 if rule["rule"] == "do" else -1,
                    "tier": "C",
                    "mapping": "ours",
                },
            )
            spec["seasons"] = sorted({*spec["seasons"], *rule["seasons"]})
            verses = [v for v in (spec["source"]["verse"], _source_label(rule["source"])) if v]
            spec["source"] = {
                "text": rule["source"].get("text", ""),
                "verse": "; ".join(dict.fromkeys(verses)),
            }
    return list(found.items())


def all_claims() -> list[tuple[str, dict[str, Any]]]:
    """Every testable rule as ``(claim_id, spec)``, in a fixed order (ADR-006 §7)."""
    return [
        *_property_claims(),
        *_measure_claims(),
        *_pair_claims(),
        *_kind_claims(),
        *_season_claims(),
    ]


def register_claims(store: Store, now: datetime) -> list[str]:
    """Register every testable rule once and return the claim ids added this call.

    Each new claim gets a registration (subject ``claim``) and an ``open`` first
    version with no evidence (ADR-003: never ``holding`` by default), written
    together. A claim already registered is left alone, so a second call adds
    nothing. ``now`` is kept in the registration as ``as_of``.
    """
    if now.tzinfo is None:
        raise ValueError("now must be timezone-aware")
    known = {r.subject_id for r in store.registrations(REGISTRATION_SUBJECT)}
    added = []
    for cid, spec in all_claims():
        if cid in known:
            continue
        with store.transaction():
            reg_id = store.register(REGISTRATION_SUBJECT, cid, {**spec, "as_of": now.isoformat()})
            store.put_claim(cid, {**spec, "reg_id": reg_id}, "open", empty_evidence(), __version__)
        added.append(cid)
    return added


def previous_versions(store: Store, cid: str) -> list[dict[str, Any]]:
    """A claim's versions, oldest first, as ``{"state", "estimate"}`` of the part each rested on.

    Raises ``NotFoundError`` for a claim that is not registered.
    """
    return [
        {
            "state": v.state,
            "estimate": v.evidence.get(v.evidence.get("basis", "none"), {}).get("estimate"),
        }
        for v in store.claim_history(cid)
    ]


def next_state(
    store: Store, cid: str, evidence: Mapping[str, Mapping[str, Any]]
) -> tuple[str, str]:
    """The ``(state, basis)`` the claim's next version would get from ``evidence``; writes nothing."""
    direction = store.claim_history(cid)[0].spec["direction"]
    return decide_state(previous_versions(store, cid), evidence, direction)


def record_evidence(store: Store, cid: str, evidence: Mapping[str, Mapping[str, Any]]) -> str:
    """Write a claim's next version from new evidence and return its state.

    The state and basis come from :func:`decide_state` with the claim's stored
    direction and earlier versions; the version stores the evidence with that basis.
    Keys other than the two parts (``bh_filtered``, a second outcome) are kept as given.
    Raises ``NotFoundError`` for a claim that is not registered.
    """
    history = store.claim_history(cid)
    state, basis = next_state(store, cid, evidence)
    extra = {
        k: v for k, v in evidence.items() if k not in ("basis", "prospective", "retrospective")
    }
    store.put_claim(
        cid,
        history[-1].spec,
        state,
        {
            **extra,
            "basis": basis,
            "prospective": dict(evidence["prospective"]),
            "retrospective": dict(evidence["retrospective"]),
        },
        __version__,
    )
    return state


def list_claims(store: Store, state: str | None = None) -> list[dict[str, Any]]:
    """The newest version of each claim as plain rows for the claims screen (hard rule 6).

    Rows carry ``claim_id``, ``state``, ``tier``, ``n``, ``estimate``, ``source``,
    ``mapping``, ``text`` (from :func:`describe_claim`; never "proven"), ``bh_filtered``
    (``None`` until a monthly check has run) and ``label``: "may be chance" for a claim the
    monthly check filtered, which is shown labelled, never hidden (ADR-003).
    ``state`` filters; an unknown state raises ``ValueError``.
    """
    if state is not None and state not in STATES:
        raise ValueError(f"unknown claim state {state!r}")
    rows = []
    for claim in store.claims(state):
        evidence = claim.evidence
        part = evidence.get(evidence.get("basis", "none")) or evidence["prospective"]
        n = int(part["n"])
        rows.append(
            {
                "claim_id": claim.claim_id,
                "state": claim.state,
                "tier": claim.spec["tier"],
                "n": n,
                "estimate": part["estimate"],
                "basis": evidence.get("basis", "none"),
                "source": claim.spec["source"],
                "mapping": claim.spec["mapping"],
                "text": describe_claim(claim.state, n, claim.spec["direction"]),
                "bh_filtered": evidence.get("bh_filtered"),
                "label": CHANCE_LABEL if evidence.get("bh_filtered") else None,
            }
        )
    return rows


def learned_pair_warning_due(checks: Sequence[Mapping[str, Any]]) -> bool:
    """Return True when a learned harmful pair becomes a warning (ADR-006 §7, #173).

    ``checks`` are a learned pair claim's monthly versions, oldest first, each
    with a ``"state"`` and an ``"estimate"``. The warning is due only when there
    are at least two checks and each of the last two is ``"holding"`` with a
    known, positive estimate. A positive estimate means the pair worsens the
    outcome. Unknown estimates never warn (ADR-003). The two-check rule is ours,
    not classical.

    A state outside ``STATES`` raises ``ValueError``, wherever it appears.
    """
    for check in checks:
        if check["state"] not in STATES:
            raise ValueError(f"unknown claim state {check['state']!r}")
    if len(checks) < 2:
        return False
    return all(
        check["state"] == "holding" and check["estimate"] is not None and check["estimate"] > 0
        for check in checks[-2:]
    )


def bh_filtered(
    p_values: Mapping[str, float | None],
    exempt: Collection[str] = (),
    q: float = 0.10,
) -> dict[str, bool | None]:
    """Mark which claims are filtered as possibly chance by the Benjamini–Hochberg step (ADR-006 §7).

    Keys are claim ids; values are their p-values, or ``None`` when unknown. Claims in
    ``exempt`` (tier-A primary outcomes) are never filtered: they get ``False`` and are left
    out of the BH run, so they do not count towards ``m``. Exempt ids that are not keys of
    ``p_values`` are ignored. The rest are run through ``benjamini_hochberg`` once, in key
    order, at FDR ``q``.

    Each value is ``True`` if the claim is filtered, ``False`` if it survives, and ``None``
    if its p-value is unknown and it is not exempt. Unknown is never read as chance or as
    surviving (ADR-003). The result has the keys of ``p_values``, in the same order.

    Raises ``ValueError`` if ``q`` is not in ``(0, 1]``, or from ``benjamini_hochberg`` for
    a p-value outside ``[0, 1]``. The FDR level 0.10 is ours; the procedure is Benjamini Y,
    Hochberg Y (1995), J R Stat Soc B 57:289–300, as used in ADR-004 §4.
    """
    if not 0 < q <= 1:
        raise ValueError("q must be in (0, 1]")
    exempt_set = set(exempt)
    keys = [key for key in p_values if key not in exempt_set]
    flags = benjamini_hochberg([p_values[key] for key in keys], q=q)
    filtered = dict(zip(keys, flags, strict=True))
    result: dict[str, bool | None] = {}
    for key in p_values:
        if key in exempt_set:
            result[key] = False
            continue
        flag = filtered[key]
        result[key] = None if flag is None else (not flag)
    return result


def contrast_part(
    conflict: Sequence[float | None],
    clear: Sequence[float | None],
) -> dict[str, Any]:
    """Turn the outcomes of ``conflict`` and ``clear`` sittings into one evidence part.

    ``conflict`` holds outcomes after sittings whose verdict is ``conflict``; ``clear``
    holds outcomes after sittings whose verdict is ``clear``. ``None`` is unknown and is
    never counted as zero (ADR-003). ``estimate`` is the mean of ``conflict`` minus the
    mean of ``clear``, with an 80% Welch interval and its p-value. The Welch contrast is
    ours, not classical: ADR-006 §7 sets the comparison, and Welch (1947) supplies the
    interval. Returns all four statistics as ``None`` when either side has fewer than two
    known values. Pure: no store access.
    """
    n = sum(x is not None for x in conflict) + sum(x is not None for x in clear)
    result = welch_interval(conflict, clear, level=0.80)
    if result is None:
        return {"n": n, "estimate": None, "low80": None, "high80": None, "p": None}
    return {
        "n": n,
        "estimate": result["diff"],
        "low80": result["low"],
        "high80": result["high"],
        "p": result["p"],
    }


def rank_properties(estimates: Mapping[str, float | None]) -> list[dict[str, Any]]:
    """Rank the property claims for the monthly "which property predicts best" record (ADR-006 §7).

    Keys are property claim ids and values their estimates: the mean log-score
    difference of each ledger variant against ``ledger_quality``, where higher
    predicts better. ``None`` is unknown and is never ranked (ADR-003). Known
    estimates come first, highest first, ties broken by claim id ascending;
    unknown ones follow, by claim id ascending. The ranking is ours, not classical.
    A key that is not a property claim id raises ``ValueError``.
    """
    for claim_id_text in estimates:
        kind, _ = parse_claim_id(claim_id_text)
        if kind != "property":
            raise ValueError(f"rank_properties takes property claims only, not {claim_id_text!r}")

    known = sorted(
        ((cid, value) for cid, value in estimates.items() if value is not None),
        key=lambda item: (-item[1], item[0]),
    )
    unknown = sorted(cid for cid, value in estimates.items() if value is None)

    ranked: list[dict[str, Any]] = [
        {"claim_id": cid, "estimate": value, "rank": position}
        for position, (cid, value) in enumerate(known, start=1)
    ]
    ranked.extend({"claim_id": cid, "estimate": None, "rank": None} for cid in unknown)
    return ranked
