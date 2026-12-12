"""Option sets with structure, and the purity check (#112).

A set has one anchor, its supports, any compensating item and the dependencies that must
move with a member. A therapy that relieves one disorder but provokes another isn't pure
(Caraka, Nidānasthāna 8.23): every set is checked for a doṣa it raises, and each such rise
needs another member that lowers that doṣa. Sets are frozen once offered (hard rule 4).

Where a member's direction comes from:

- what its text states (``dosha_action``, ``prabhava``, or an eaten item's taste,
  post-digestive effect and potency through the rule tables; ``items.action_profile``);
- for a measure tagged with one of the six operations, the qualities Ca. Sū. 22.12-17
  gives that operation's substances, projected on the doṣa signatures (Ca. Sū. 1.44,
  1.59-61). **This reading is ours**, as is the threshold ``OPERATION_THRESHOLD``. What a
  text states about a doṣa overrides it.

A member with neither is **unknown**: the set is never called pure on its account
(ADR-003). That includes the light measures. Ca. Sū. 22.23 counts sun as lightening for
the strong only, and strength is not recorded, so no operation is assumed for them.

Across a ṛtusandhi (ADR-007 §2) a measure the incoming season newly asks for is built up
in quarter steps (Ca. Sū. 7.37) and one only the outgoing season asks for is stepped down.
Stepping down is **our** reading of "given up gradually".

Everything here is a prior to test (hard rule 6). Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Collection, Mapping, Sequence
from dataclasses import asdict, dataclass
from functools import cache
from typing import Any

from . import __version__
from .coverage import InputReport, MissingInput
from .habituation import PACE
from .items import EATEN, Item, action_profile, item_from_record
from .measures import OFFERABLE_GATES, SEASONS, STATES, Catalogue, Measure, load_measures
from .quality_ledger import project
from .rules import RuleSet, load_rules
from .seasons import Sandhi, SeasonDay
from .settings import DEFAULT_SOURCE_PREFERENCE, apply_source_preference
from .store import Store

ROLES = ("anchor", "support", "compensator")
VERDICTS = ("pure", "compensated", "weakened", "unknown")
#: Ca. Sū. 22.12-17: the qualities of the substances of each operation, as the pole names
#: of ``qualities.json``.
OPERATION_QUALITIES: Mapping[str, tuple[str, tuple[str, ...]]] = {
    "langhana": (
        "Ca. Sū. 22.12",
        ("light", "hot", "sharp", "clear", "dry", "subtle", "rough", "mobile", "hard"),
    ),
    "brmhana": (
        "Ca. Sū. 22.13",
        ("heavy", "cold", "soft", "unctuous", "dense", "gross", "slimy", "slow", "stable",
         "smooth"),
    ),
    "ruksana": (
        "Ca. Sū. 22.14",
        ("dry", "light", "rough", "sharp", "hot", "stable", "clear", "hard"),
    ),
    "snehana": (
        "Ca. Sū. 22.15",
        ("liquid", "subtle", "mobile", "unctuous", "slimy", "heavy", "cold", "slow", "soft"),
    ),
    "svedana": (
        "Ca. Sū. 22.16",
        ("hot", "sharp", "mobile", "unctuous", "dry", "subtle", "liquid", "stable", "heavy"),
    ),
    "stambhana": (
        "Ca. Sū. 22.17",
        ("cold", "slow", "soft", "smooth", "dry", "subtle", "liquid", "stable", "light"),
    ),
}  # fmt: skip
#: How far a projection must point along a doṣa signature to count as a push (ours).
OPERATION_THRESHOLD = 0.5
#: Day of the ṛtusandhi -> the share left of an outgoing season's measure; from day 7 it
#: is not offered. The reverse of ``PACE`` (ADR-007 §2; ours).
PACE_DOWN: Mapping[int, float] = {1: 0.75, 2: 0.5, 3: 0.5, 4: 0.25, 5: 0.25, 6: 0.25}
_STEP_TEXT: Mapping[float, str] = {
    0.25: "a quarter of the usual",
    0.5: "half of the usual",
    0.75: "three quarters of the usual",
}


@dataclass(frozen=True)
class Effect:
    """One direction one member pushes one doṣa, and where that reading comes from."""

    dosha: str
    direction: str  # "raises" or "lowers"
    mapping: str  # "classical" or "ours"
    source: str


@dataclass(frozen=True)
class Member:
    """One item of a set. ``known`` is false when nothing says what it does to the doṣas."""

    id: str
    english: str
    role: str
    gate: str | None
    effects: tuple[Effect, ...]
    known: bool
    when: str | None = None
    watch_days: int | None = None
    #: The share of the usual to aim for across a ṛtusandhi; None when it isn't paced.
    step: float | None = None
    #: ``step`` as the menu words it.
    step_text: str | None = None

    def raises(self) -> set[str]:
        """The doṣas this member raises."""
        return {e.dosha for e in self.effects if e.direction == "raises"}

    def lowers(self) -> set[str]:
        """The doṣas this member lowers."""
        return {e.dosha for e in self.effects if e.direction == "lowers"}


@dataclass(frozen=True)
class Dependency:
    """Something that has to move with the member ``of``, or ``of`` won't hold."""

    of: str
    needs: str
    note: str


#: Dependencies every set with that member carries (the design's example; ours).
_BEDTIME = (
    ("dinner_time", "Dinner moves earlier with the bedtime"),
    ("night_routine", "The night routine moves earlier with the bedtime"),
)
STANDING_DEPENDENCIES: Mapping[str, tuple[tuple[str, str], ...]] = {
    "bedtime_earlier_gradual": _BEDTIME,
    "bedtime_earlier_large": _BEDTIME,
}


@dataclass(frozen=True)
class Rise:
    """A doṣa the set raises: by which members, and which others lower it."""

    dosha: str
    by: tuple[str, ...]
    compensated_by: tuple[str, ...]


@dataclass(frozen=True)
class Purity:
    """The check's verdict, with its reasons in plain words."""

    verdict: str
    rises: tuple[Rise, ...]
    unknown: tuple[str, ...]
    reasons: tuple[str, ...]


@dataclass(frozen=True)
class OptionSet:
    """One structured set."""

    #: None when the state is unknown: every member then suits every state.
    state: str | None
    season: str | None
    members: tuple[Member, ...]
    dependencies: tuple[Dependency, ...]
    purity: Purity
    input_report: InputReport
    #: "calendar" or "mark" when the season came from ``seasons.season_on``.
    season_source: str | None = None
    sandhi: Sandhi | None = None

    @property
    def anchor(self) -> Member:
        """The member the set is built around."""
        return next(m for m in self.members if m.role == "anchor")

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        data = asdict(self)
        data["input_report"] = self.input_report.to_json()
        return data


@cache
def operation_effects(operation: str) -> tuple[Effect, ...]:
    """The doṣa pushes read from one of the six operations of Ca. Sū. 22 (ours)."""
    verse, qualities = OPERATION_QUALITIES[operation]
    source = f"{verse}: the qualities of {operation}, read on the doṣa signatures"
    return tuple(
        Effect(dosha, "raises" if value > 0 else "lowers", "ours", source)
        for dosha, value in project(qualities).items()
        if abs(value) >= OPERATION_THRESHOLD
    )


def item_effects(item: Item, rules: RuleSet | None) -> tuple[tuple[Effect, ...], bool]:
    """``(effects, known)`` for an item or a catalogue measure's item.

    ``known`` is false when nothing gives a direction, when a rule needed to read a
    property is absent, or when an eaten item lacks taste, post-digestive effect or
    potency: what is missing could raise a doṣa (ADR-003).
    """
    profile = action_profile(item, rules)
    totals: dict[str, float] = {}
    for push in profile.pushes:
        totals[push.dosha] = totals.get(push.dosha, 0.0) + push.push
    effects: list[Effect] = []
    for dosha, total in totals.items():
        if total == 0:
            continue
        props = [p.prop for p in profile.pushes if p.dosha == dosha]
        records = [item.properties[p] for p in dict.fromkeys(props)]
        effects.append(
            Effect(
                dosha,
                "raises" if total > 0 else "lowers",
                "ours" if len(records) > 1 else records[0]["mapping"],
                "; ".join(r["source"] for r in records),
            )
        )
    if item.operation:
        stated = set(totals)
        effects += [e for e in operation_effects(item.operation) if e.dosha not in stated]
    known = bool(profile.pushes or item.operation) and not profile.missing_rules
    if item.item_class in EATEN:
        known = known and all(item.has(p) for p in ("rasa", "vipaka", "virya"))
    return tuple(effects), known


def _avoided(measure: Measure, season: str) -> bool:
    return any(
        rule["rule"] == "avoid" and season in rule["seasons"]
        for rule in measure.data.get("season_rules", ())
    )


def _asked(measure: Measure, season: str) -> bool:
    return any(
        rule["rule"] == "do" and season in rule["seasons"]
        for rule in measure.data.get("season_rules", ())
    )


def _share(measure: Measure, sandhi: Sandhi | None) -> float:
    """The share of the usual to offer (ADR-007 §2): 1 is unchanged, 0 is not offered.

    ``avoid`` rules are not paced; ``_avoided`` applies them to the season of the day.
    """
    if sandhi is None:
        return 1.0
    incoming, outgoing = _asked(measure, sandhi.incoming), _asked(measure, sandhi.outgoing)
    if incoming and not outgoing:
        return PACE.get(sandhi.day, 1.0)
    if outgoing and not incoming:
        return PACE_DOWN.get(sandhi.day, 0.0)
    return 1.0


def measure_member(
    measure: Measure, role: str, rules: RuleSet | None, sandhi: Sandhi | None = None
) -> Member:
    """A catalogue measure as a member of a set, paced if ``sandhi`` calls for it."""
    share = _share(measure, sandhi)
    step = share if 0 < share < 1 else None
    effects, known = item_effects(item_from_record(measure.item), rules)
    return Member(
        id=measure.id,
        english=measure.english,
        role=role,
        gate=measure.gate,
        effects=effects,
        known=known,
        when=measure.data.get("when"),
        watch_days=measure.data.get("watch_days"),
        step=step,
        step_text=None if step is None else _STEP_TEXT[step],
    )


def check_purity(members: Sequence[Member]) -> Purity:
    """Whether the set raises a doṣa that no other member lowers (Ca. Ni. 8.23).

    ``weakened``: at least one rise has no compensator. ``unknown``: none is known to,
    but some member's direction is unknown. ``compensated``: every rise is answered.
    ``pure``: every member is known and nothing rises.
    """
    names = {m.id: m.english for m in members}
    rises: list[Rise] = []
    for dosha in ("vata", "pitta", "kapha"):
        by = tuple(m.id for m in members if dosha in m.raises())
        if not by:
            continue
        answer = tuple(m.id for m in members if dosha in m.lowers() and m.id not in by)
        rises.append(Rise(dosha, by, answer))
    unknown = tuple(m.id for m in members if not m.known)
    reasons = []
    for rise in rises:
        what = f"{', '.join(names[i] for i in rise.by)} raises {rise.dosha}"
        if rise.compensated_by:
            reasons.append(f"{what}; {', '.join(names[i] for i in rise.compensated_by)} lowers it")
        else:
            reasons.append(f"{what} and nothing in the set lowers it")
    reasons += [f"What {names[i]} does to the doṣas is not known" for i in unknown]
    if any(not r.compensated_by for r in rises):
        verdict = "weakened"
    elif unknown:
        verdict = "unknown"
    else:
        verdict = "compensated" if rises else "pure"
    return Purity(verdict, tuple(rises), unknown, tuple(reasons))


def find_compensator(
    dosha: str,
    members: Sequence[Member],
    candidates: Sequence[Measure],
    rules: RuleSet | None,
    season: str | None = None,
    conditions: Collection[str] = (),
    held_out: Collection[str] = (),
    sandhi: Sandhi | None = None,
) -> Member | None:
    """The first G0 candidate, in order, that lowers ``dosha`` and adds no new problem.

    A G1 measure is never added on the engine's own account, nor one whose extra
    condition isn't known to hold, nor one a season rule might forbid, nor one stepped
    down to nothing in a ṛtusandhi.
    """
    taken = {m.id for m in members}
    lowered = {d for m in members for d in m.lowers()}
    for measure in candidates:
        if measure.id in taken or measure.id in held_out or measure.gate != "G0":
            continue
        if measure.data.get("when") and measure.data["when"] not in conditions:
            continue
        rules_here = measure.data.get("season_rules", ())
        if season is None and any(r["rule"] == "avoid" for r in rules_here):
            continue
        if season is not None and _avoided(measure, season):
            continue
        if _share(measure, sandhi) == 0:
            continue
        member = measure_member(measure, "compensator", rules, sandhi)
        if dosha in member.lowers() and member.raises() <= lowered:
            return member
    return None


def candidates_for(catalogue: Catalogue, state: str | None) -> tuple[Measure, ...]:
    """The G0 and G1 measures that may be offered in ``state``, in file order.

    With the state unknown (None), only those that may be offered in every state.
    """
    if state is not None:
        return catalogue.offered_for(state)
    return tuple(
        m for m in catalogue.measures if m.gate in OFFERABLE_GATES and m.offered_in >= set(STATES)
    )


def build_set(
    anchor: str,
    supports: Sequence[str] = (),
    *,
    state: str | None,
    season: str | None = None,
    season_day: SeasonDay | None = None,
    conditions: Collection[str] = (),
    items: Sequence[Item] = (),
    dependencies: Sequence[Dependency] = (),
    held_out: Collection[str] = (),
    preference: str = DEFAULT_SOURCE_PREFERENCE,
    catalogue: Catalogue | None = None,
    rules: RuleSet | None = None,
) -> OptionSet:
    """Build a structured set, adding compensators where one fits.

    ``anchor`` and ``supports`` are catalogue measure ids, or ids of food and drink
    ``items``. A measure the gates don't allow in this state, one held out for a running
    comparison (ADR-004 §2) or one a season rule says to avoid is refused with
    ``ValueError``. With ``state`` None (unknown), a measure must be offered in every state,
    both as a named member and as a compensator.

    ``season_day`` (``seasons.season_on``) gives the season and, in a ṛtusandhi, the pace
    (ADR-007 §2): paced members carry ``step``, and one stepped down to nothing is refused.
    A bare ``season`` is never paced. The set records where the season's start came from,
    the default calendar being a prior (ADR-003). A rise with no fitting compensator leaves the set ``weakened``.
    ``preference`` is the source preference (#116): it orders the compensators tried, and
    ``classical_only`` also refuses a named member without a classical source.
    Key signals: the members' profiles; ``confidence`` is the share of members whose
    direction is known, and ``basis`` is always ``prior``.
    """
    if state is not None and state not in STATES:
        raise ValueError(f"unknown state {state!r}")
    if season_day is not None:
        if season not in (None, season_day.season):
            raise ValueError(f"season {season!r} is not that of season_day")
        season = season_day.season
    sandhi = None if season_day is None else season_day.sandhi
    if season is not None and season not in SEASONS:
        raise ValueError(f"unknown season {season!r}")
    catalogue = catalogue or load_measures()
    rules = rules or load_rules("rules_dosha_mapping")
    ids = (anchor, *supports)
    if len(set(ids)) != len(ids):
        raise ValueError("a set names each item once")
    measures = {m.id: m for m in catalogue.measures}
    extra = {i.id: i for i in items}
    members: list[Member] = []
    for index, item_id in enumerate(ids):
        role = "anchor" if index == 0 else "support"
        if item_id in held_out:
            raise ValueError(f"{item_id} is held out for a running comparison")
        if measure := measures.get(item_id):
            allowed = set(STATES) if state is None else {state}
            if measure.gate not in OFFERABLE_GATES or not allowed <= measure.offered_in:
                raise ValueError(f"{item_id} is not offered in the state {state or 'unknown'}")
            if season is not None and _avoided(measure, season):
                raise ValueError(f"{item_id} is to be avoided in {season}")
            if _share(measure, sandhi) == 0:
                raise ValueError(f"{item_id} has been stepped down for the season change")
            members.append(measure_member(measure, role, rules, sandhi))
        elif item := extra.get(item_id):
            # Only food and drink: anything else needs a gate, which only the catalogue has.
            if item.item_class not in EATEN:
                raise ValueError(f"{item_id} has no gate, so it cannot be offered")
            effects, known = item_effects(item, rules)
            members.append(Member(item.id, item.english, role, None, effects, known))
        else:
            raise ValueError(f"unknown item {item_id!r}")
        if not apply_source_preference([measures.get(item_id) or extra[item_id]], preference):
            raise ValueError(f"{item_id} has no classical source")

    for dosha in ("vata", "pitta", "kapha"):
        raised = any(dosha in m.raises() for m in members)
        answered = any(dosha in m.lowers() for m in members)
        if raised and not answered:
            candidates = apply_source_preference(candidates_for(catalogue, state), preference)
            found = find_compensator(
                dosha, members, candidates, rules, season, conditions, held_out, sandhi
            )
            if found:
                members.append(found)

    present = {m.id for m in members}
    standing = [
        Dependency(m.id, needs, note)
        for m in members
        for needs, note in STANDING_DEPENDENCIES.get(m.id, ())
    ]
    for dependency in dependencies:
        if dependency.of not in present:
            raise ValueError(f"a dependency names {dependency.of!r}, which is not in the set")

    purity = check_purity(members)
    missing = [MissingInput(f"profile:{i}", "no_data", 0.0) for i in purity.unknown]
    if season is None and any(measures[i].data.get("season_rules") for i in ids if i in measures):
        missing.append(MissingInput("season", "not_logged", 0.0))
    used = [] if season_day is None else list(season_day.input_report.used)
    report = InputReport(used, missing, 1 - len(purity.unknown) / len(members), "prior")
    return OptionSet(
        state,
        season,
        tuple(members),
        (*standing, *dependencies),
        purity,
        report,
        season_source=None if season_day is None else season_day.source,
        sandhi=sandhi,
    )


def offer(store: Store, option_set: OptionSet, menu: Mapping[str, Any] | None = None) -> str:
    """Freeze the set as offered (hard rule 4) and return its ``set_id``.

    ``menu`` says how the set came to be on a menu; it is frozen with it (``menu.py``).
    """
    record = option_set.to_json()
    if menu is not None:
        record["menu"] = dict(menu)
    report = record.pop("input_report")
    return store.freeze_offered_set(record, report, __version__)
