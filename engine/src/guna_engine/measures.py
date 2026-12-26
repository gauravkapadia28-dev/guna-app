"""The measure catalogue (#110): loading, checking and gate-aware lookup.

``measures.json`` holds ADR-005 items with ``item_class: measure``, each wrapped with its
gate, the states it is offered in, its mechanism, evidence and season rules
(``data/schemas/measures.schema.json``). Gates follow CLAUDE.md hard rule 5: G0 and G1 can be
offered (G1 opens a 7-day watch); G2 and G3 entries exist only so that a self-started
instance is recognised, and are never offerable.

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

import json
import re
from collections.abc import Mapping, Sequence
from dataclasses import dataclass, field, replace
from importlib import resources
from typing import Any

from guna_engine.fade_prior import wide_default_problems

STATES = ("low_depletion", "low_obstruction", "rising", "high", "sliding")
#: The body doṣas a channel route may be keyed by (ADR-012 §6).
CHANNELS = ("vata", "pitta", "kapha")
SEASONS = ("hemanta", "shishira", "vasanta", "grishma", "varsha", "sharad")
GATES = ("G0", "G1", "G2", "G3")
OFFERABLE_GATES = ("G0", "G1")
MECHANISMS = (
    "light",
    "darkness",
    "sleep_timing",
    "food",
    "movement",
    "breath",
    "social",
    "environment",
    "sight",
    "sound",
    "smell",
    "touch",
    "daily_care",
    "natural_urges",
    "mind",
)
EVIDENCE = (
    "trial_bipolar_depression",
    "trial_other_depression",
    "trial_other_groups",
    "lab_mechanism",
    "classical_text_only",
    "living_tradition_only",
)
OPERATIONS = ("langhana", "brmhana", "ruksana", "snehana", "svedana", "stambhana", None)
MEASURE_PROPERTIES = ("guna", "dosha_action", "guna_action", "prabhava")
SOURCE_KINDS = ("classical", "other_text", "study")
#: Words that mark a supernatural route; such items are left out at curation (#110).
SUPERNATURAL = ("gem", "amulet", "talisman", "oblation", "offering", "astrolog", "mantra")
_ID = re.compile(r"^[a-z][a-z0-9_]*$")


@dataclass(frozen=True)
class Measure:
    """One catalogue entry; ``data`` holds the full record as stored."""

    id: str
    english: str
    gate: str
    offered_in: frozenset[str]
    data: Mapping[str, Any]
    #: Channel route (ADR-012 §6): body doṣa -> the states it opens. Empty when there is none.
    offered_via_channel: Mapping[str, frozenset[str]] = field(default_factory=dict)

    @property
    def item(self) -> Mapping[str, Any]:
        """The ADR-005 item record."""
        return self.data["item"]


def offerable(measure: Measure, state: str, channels: Sequence[str] | None = None) -> bool:
    """Whether a measure may appear on a menu in this state.

    The gate comes first and never changes: only G0 and G1 are ever offerable. Then the
    state must be listed in ``offered_in``, or ``channels`` (the reading's candidate body
    doṣas, ADR-012 §6) must name one whose route in ``offered_via_channel`` lists it.
    """
    if state not in STATES:
        raise ValueError(f"unknown state {state!r}")
    if measure.gate not in OFFERABLE_GATES:
        return False
    if state in measure.offered_in:
        return True
    return any(state in measure.offered_via_channel.get(c, ()) for c in channels or ())


@dataclass(frozen=True)
class Catalogue:
    """The loaded catalogue."""

    source: str
    measures: tuple[Measure, ...]

    def by_id(self, measure_id: str) -> Measure:
        """The measure with this id; ``KeyError`` if there is none."""
        for measure in self.measures:
            if measure.id == measure_id:
                return measure
        raise KeyError(measure_id)

    def offered_for(self, state: str) -> tuple[Measure, ...]:
        """Every measure that may be offered in this state, in file order."""
        return tuple(m for m in self.measures if offerable(m, state))


def resolve_channels(catalogue: Catalogue, state: str | None, channels: Sequence[str]) -> Catalogue:
    """The catalogue as one reading sees it: channel routes folded into ``offered_in``.

    Set building asks only ``offered_in``, so the channel route (ADR-012 §6, #376) is
    applied here, once, for the state read and the reading's candidate doṣas. Only G0 and
    G1 measures gain the one state; gates, sources and every other field stay as stored.
    With no state, no channels or nothing to open, the catalogue comes back unchanged
    (ADR-003: a missing route is unknown, never a widening). Nothing is written back.
    """
    if state is None or not channels:
        return catalogue
    if state not in STATES:
        raise ValueError(f"unknown state {state!r}")
    resolved: list[Measure] = []
    changed = False
    for measure in catalogue.measures:
        routed = (
            measure.gate in OFFERABLE_GATES
            and state not in measure.offered_in
            and offerable(measure, state, channels)
        )
        if not routed:
            resolved.append(measure)
            continue
        offered = measure.offered_in | {state}
        resolved.append(
            replace(
                measure,
                offered_in=offered,
                data={**measure.data, "offered_in": sorted(offered)},
            )
        )
        changed = True
    return Catalogue(catalogue.source, tuple(resolved)) if changed else catalogue


def load_measures() -> Catalogue:
    """Load the packaged catalogue after checking it."""
    text = resources.files("guna_engine.data").joinpath("measures.json").read_text("utf-8")
    data = json.loads(text)
    problems = validate_measures(data)
    if problems:
        raise ValueError("measures.json: " + "; ".join(problems))
    return Catalogue(
        source=data["source"],
        measures=tuple(
            Measure(
                id=e["item"]["id"],
                english=e["item"]["english"],
                gate=e["gate"],
                offered_in=frozenset(e["offered_in"]),
                data=e,
                offered_via_channel={
                    channel: frozenset(states)
                    for channel, states in e.get("offered_via_channel", {}).items()
                },
            )
            for e in data["measures"]
        ),
    )


# --- Checking -----------------------------------------------------------------------------


def _text(value: object) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _source_problems(where: str, source: object) -> list[str]:
    if not isinstance(source, dict):
        return [f"{where}: a source must be an object"]
    if _text(source.get("text")):
        return [] if _text(source.get("verse")) else [f"{where}: a text source needs a verse"]
    if _text(source.get("study")):
        url = source.get("url")
        if isinstance(url, str) and url.startswith("https://"):
            return []
        return [f"{where}: a study source needs an https url"]
    return [f"{where}: a source names a text and verse, or a study (hard rule 6)"]


def _item_problems(where: str, item: object) -> list[str]:
    if not isinstance(item, dict):
        return [f"{where}: item must be an object"]
    problems: list[str] = []
    if not isinstance(item.get("id"), str) or not _ID.match(item["id"]):
        problems.append(f"{where}: item id must be lower-case letters, digits and underscores")
    if not _text(item.get("english")):
        problems.append(f"{where}: english name is missing")
    if item.get("item_class") != "measure":
        problems.append(f"{where}: item_class must be measure")
    if item.get("source_kind") not in SOURCE_KINDS:
        problems.append(f"{where}: source_kind must be classical, other_text or study")
    properties = item.get("properties")
    if not isinstance(properties, dict):
        problems.append(f"{where}: properties must be an object (empty when the texts give none)")
    elif extra := sorted(set(properties) - set(MEASURE_PROPERTIES)):
        problems.append(
            f"{where}: a measure carries only guna, dosha_action, guna_action or prabhava, "
            f"not {', '.join(extra)}"
        )
    if item.get("dominant_property", "missing") is not None:
        problems.append(f"{where}: dominant_property is null for a measure")
    if item.get("operation") not in OPERATIONS:
        problems.append(f"{where}: operation must be one of the six of Ca. Sū. 22 or null")
    fade = item.get("fade")
    if not isinstance(fade, dict) or set(fade) != {"effect"}:
        problems.append(f"{where}: a measure fades by the single class effect")
    else:
        prior = fade["effect"]
        if not isinstance(prior, dict) or prior.get("basis") != "wide_default":
            problems.append(
                f"{where}: a measure under trial starts from the wide default (ADR-005 §5)"
            )
        else:
            problems += [f"{where}: {p}" for p in wide_default_problems(prior)]
    sources = item.get("sources")
    if not isinstance(sources, list) or not sources:
        problems.append(f"{where}: at least one source (hard rule 6)")
    else:
        for source in sources:
            problems += _source_problems(where, source)
    names = [item.get("english", ""), item.get("sanskrit", "")]
    for name in names:
        if isinstance(name, str) and any(word in name.lower() for word in SUPERNATURAL):
            problems.append(f"{where}: {name!r} names a supernatural route, left out at curation")
    return problems


def _channel_problems(where: str, gate: object, via: object) -> list[str]:
    """Checks on the optional channel route (ADR-012 §6); a missing route is unknown."""
    if not isinstance(via, dict) or set(via) - set(CHANNELS):
        return [f"{where}: offered_via_channel names vata, pitta or kapha"]
    problems: list[str] = []
    for channel, states in via.items():
        if not isinstance(states, list) or not set(states) <= set(STATES):
            problems.append(f"{where}: offered_via_channel[{channel}] must list known states")
        elif len(set(states)) != len(states):
            problems.append(f"{where}: offered_via_channel[{channel}] repeats a state")
    if gate in ("G2", "G3") and any(via.values()):
        problems.append(
            f"{where}: a {gate} measure is never offered, so offered_via_channel stays empty"
        )
    return problems


def _entry_problems(where: str, entry: Mapping[str, Any]) -> list[str]:
    problems: list[str] = []
    gate = entry.get("gate")
    if gate not in GATES:
        problems.append(f"{where}: gate must be G0, G1, G2 or G3")
    offered = entry.get("offered_in")
    if not isinstance(offered, list) or not set(offered) <= set(STATES):
        problems.append(f"{where}: offered_in must list known states")
        offered = []
    elif len(set(offered)) != len(offered):
        problems.append(f"{where}: offered_in repeats a state")
    if gate in OFFERABLE_GATES and not offered:
        problems.append(f"{where}: a {gate} measure is offered in at least one state")
    if gate in ("G2", "G3") and offered:
        problems.append(f"{where}: a {gate} measure is never offered, so offered_in stays empty")
    problems += _channel_problems(where, gate, entry.get("offered_via_channel", {}))
    if (gate == "G1") != (entry.get("watch_days") == 7):
        problems.append(f"{where}: G1 measures, and only they, open a 7-day watch")
    if entry.get("mechanism") not in MECHANISMS:
        problems.append(f"{where}: unknown mechanism")
    evidence = entry.get("evidence")
    if not isinstance(evidence, list) or not evidence or not set(evidence) <= set(EVIDENCE):
        problems.append(f"{where}: evidence must list known grades")
    if entry.get("sense_kind", "add") not in ("add", "cut_back", "swap"):
        problems.append(f"{where}: sense_kind must be add, cut_back or swap")
    for rule in entry.get("season_rules", []):
        if not isinstance(rule, dict) or rule.get("rule") not in ("do", "avoid"):
            problems.append(f"{where}: a season rule says do or avoid")
            continue
        seasons = rule.get("seasons")
        if not isinstance(seasons, list) or not seasons or not set(seasons) <= set(SEASONS):
            problems.append(f"{where}: a season rule names known seasons")
        problems += _source_problems(where, rule.get("source"))
    for variant in entry.get("variants", []):
        if any(word in str(variant).lower() for word in SUPERNATURAL):
            problems.append(f"{where}: variant {variant!r} names a supernatural route")
    return problems


def validate_measures(data: object) -> list[str]:
    """Plain-language problems with the catalogue; empty when it is sound."""
    if not isinstance(data, dict):
        return ["the file must hold an object"]
    problems: list[str] = []
    if extra := sorted(set(data) - {"version", "source", "measures"}):
        problems.append(f"unexpected top-level keys: {', '.join(extra)}")
    if data.get("version") != 1:
        problems.append("version must be 1")
    if not _text(data.get("source")):
        problems.append("source is missing")
    entries = data.get("measures")
    if not isinstance(entries, list) or not entries:
        return [*problems, "measures must be a non-empty list"]
    seen: set[str] = set()
    for index, entry in enumerate(entries):
        if not isinstance(entry, dict):
            problems.append(f"measure {index}: must be an object")
            continue
        item = entry.get("item")
        name = item.get("id") if isinstance(item, dict) else None
        where = f"measure {name!r}" if name else f"measure {index}"
        if name in seen:
            problems.append(f"{where}: duplicate id")
        seen.add(name)
        problems += _item_problems(where, item)
        problems += _entry_problems(where, entry)
    return problems
