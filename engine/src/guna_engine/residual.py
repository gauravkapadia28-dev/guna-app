"""What is left of an offered set once things are logged (#113).

The check reads ``measure_log`` entries of the last 24 hours, done or not done, whether or
not they came from an offered set. Nothing is stored: it is recomputed from the entries as
they now stand, so an edit to the past changes the answer (hard rule 4).

A doṣa is **up** when something done raises it and nothing done lowers it. For a measure
taken from a set, the warning waits while the set's compensator is simply not logged: an
absent entry is not a skip (ADR-003). Logged as not done, it is. A self-started measure
has no planned partner, so it warns at once, saying only that nothing *logged* lowers it.

The same check runs on food (#113, #139): an incompatible pair in a sitting of the last
24 hours, or a kind read from the entry itself (disliked food, eating before the last
meal was digested, eating out with people), is a warning. Pairs the texts give only as
cautions say so. Taste clashes and ``unknown`` verdicts never warn.

The windows are ours. Doṣa directions come from ``option_sets``: priors to test (hard rule
6). Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Collection, Sequence
from dataclasses import asdict, dataclass
from datetime import datetime, timedelta
from typing import Any

from .coverage import InputReport, MissingInput, UsedInput
from .incompatibility import SITTING_WINDOW, _names, check_sittings
from .items import fade_of, item_from_record
from .kshaya import KshayaReading, kshaya_reading
from .measures import STATES, Catalogue, Measure, load_measures
from .option_sets import Member, find_compensator, measure_member
from .rules import RuleSet, load_rules
from .settings import apply_source_preference, source_preference
from .store import Entry, OfferedSet, StoreView
from .store.common import fmt

#: How long a logged measure and an offered set are looked back on (ours).
WINDOW = timedelta(hours=24)
#: The watch a gated measure opens (hard rule 5).
WATCH = timedelta(days=7)
WATCHED_GATES = ("G1", "G2", "G3")


@dataclass(frozen=True)
class SetWarning:
    """One thing now pushing the wrong way, with the smallest fix or why there is none."""

    #: "compensator_skipped", "uncompensated" or "dependency_skipped" for measures;
    #: "food_pair", "food_caution" or "food_kind" for food (#139); "food_learned" for a pair
    #: the monthly claim check learned from his entries (#173).
    kind: str
    text: str
    measure_ids: tuple[str, ...]
    dosha: str | None
    set_id: str | None
    fix_id: str | None


@dataclass(frozen=True)
class Watch:
    """The 7-day watch a gated measure opened by being done."""

    measure_id: str
    english: str
    gate: str
    since: datetime
    until: datetime


@dataclass(frozen=True)
class Skip:
    """A measure logged as not done, with the state of the set it was skipped from.

    Skips are data for learning but not random, so the state travels with them. ``state``
    is None when no offered set held the measure: unknown, never guessed.
    """

    measure_id: str
    occurred_start: datetime
    set_id: str | None
    state: str | None


@dataclass(frozen=True)
class Residual:
    """The warnings and open watches at one moment."""

    warnings: tuple[SetWarning, ...]
    watches: tuple[Watch, ...]
    input_report: InputReport

    def to_json(self) -> dict[str, Any]:
        """A JSON-ready copy."""
        return {
            "warnings": [asdict(w) for w in self.warnings],
            "watches": [
                {**asdict(w), "since": w.since.isoformat(), "until": w.until.isoformat()}
                for w in self.watches
            ],
            "input_report": self.input_report.to_json(),
        }


def _latest(entries: Sequence[Entry]) -> dict[str, Entry]:
    """The newest log of each measure: a later "done" outranks an earlier "not done"."""
    ordered = sorted(entries, key=lambda e: (e.occurred_start, e.logged_at))
    return {e.payload["measure_id"]: e for e in ordered}


def _since(entries: Sequence[Entry], offered: OfferedSet) -> dict[str, Entry]:
    return _latest([e for e in entries if e.occurred_end >= offered.offered_at])


def _done(log: Entry | None) -> bool:
    return log is not None and log.payload["status"] == "done"


def _skipped(log: Entry | None) -> bool:
    return log is not None and log.payload["status"] == "not_done"


def _faded(measure: Measure, log: Entry, now: datetime) -> bool:
    """More than one fade time has passed: under 37% of the effect is left."""
    hours, _ = fade_of(item_from_record(measure.item), "effect")
    return now - log.occurred_end > timedelta(hours=hours)


def _fix_text(fix: Member | None, faded: bool) -> str:
    if faded:
        return "Not worth fixing today: most of it has worn off."
    if fix is None:
        return "No fix fits today."
    return f"Smallest fix: {fix.english}."


def _held_out(view: StoreView) -> set[str]:
    """Arms of running comparisons, which menus leave alone (ADR-004 §2)."""
    return {arm for c in view.comparisons("active") for arm in c.spec["arms"]}


def _candidates(catalogue: Catalogue, state: str | None) -> Sequence[Measure]:
    if state is not None:
        return catalogue.offered_for(state)
    # State unknown: only what may be offered in every state.
    return [m for m in catalogue.measures if m.offered_in >= set(STATES)]


def _dosha_warnings(
    now: datetime,
    done: dict[str, Entry],
    logs: Sequence[Entry],
    sets: Sequence[OfferedSet],
    catalogue: Catalogue,
    rules: RuleSet,
    held_out: Collection[str],
    preference: str,
) -> tuple[list[SetWarning], list[str]]:
    """``(warnings, compensators still to come)``."""
    measures = {m.id: m for m in catalogue.measures}
    members = [measure_member(measures[i], "support", rules) for i in done if i in measures]
    latest = _latest(logs)
    warnings: list[SetWarning] = []
    pending: list[str] = []
    for dosha in ("vata", "pitta", "kapha"):
        raisers = [m for m in members if dosha in m.raises()]
        if not raisers or any(dosha in m.lowers() and m not in raisers for m in members):
            continue
        ids = {m.id for m in raisers}
        planned: list[str] = []
        skipped: list[str] = []
        source: OfferedSet | None = None
        for offered in sets:
            parts = offered.record["members"]
            logged = _since(logs, offered)
            if not any(p["id"] in ids and _done(logged.get(p["id"])) for p in parts):
                continue
            source = offered
            for part in parts:
                lowers = any(
                    e["dosha"] == dosha and e["direction"] == "lowers" for e in part["effects"]
                )
                if part["role"] != "compensator" or not lowers:
                    continue
                if _skipped(logged.get(part["id"])):
                    skipped.append(part["id"])
                elif part["id"] not in logged:
                    planned.append(part["id"])
        if planned:
            pending += planned
            continue
        state = source.record["state"] if source else None
        season = source.record["season"] if source else None
        faded = all(_faded(measures[m.id], done[m.id], now) for m in raisers)
        fix = None
        if not faded:
            fix = find_compensator(
                dosha,
                members,
                apply_source_preference(_candidates(catalogue, state), preference),
                rules,
                season,
                held_out={*held_out, *latest},
            )
        what = ", ".join(m.english for m in raisers)
        if skipped:
            missed = ", ".join(measures[i].english for i in dict.fromkeys(skipped))
            kind, lead = "compensator_skipped", f"{what}: done. {missed}: skipped."
        else:
            kind, lead = "uncompensated", f"{what}: done, and nothing logged lowers {dosha}."
        text = f"{lead} {dosha.capitalize()} load up. {_fix_text(fix, faded)}"
        warnings.append(
            SetWarning(
                kind,
                text,
                tuple(m.id for m in raisers),
                dosha,
                source.set_id if source else None,
                fix.id if fix else None,
            )
        )
    return warnings, list(dict.fromkeys(pending))


def _low_warnings(
    done: dict[str, Entry],
    logs: Sequence[Entry],
    sets: Sequence[OfferedSet],
    catalogue: Catalogue,
    rules: RuleSet,
    reading: KshayaReading,
) -> list[SetWarning]:
    """A done measure that lowers a doṣa read as low (kṣaya, ADR-013 §4): one per pair."""
    measures = {m.id: m for m in catalogue.measures}
    warnings: list[SetWarning] = []
    for measure_id in done:
        if measure_id not in measures:
            continue
        measure = measures[measure_id]
        lowers = measure_member(measure, "support", rules).lowers()
        source = next(
            (
                s
                for s in reversed(sets)
                if any(p["id"] == measure_id for p in s.record["members"])
                and _done(_since(logs, s).get(measure_id))
            ),
            None,
        )
        for dosha in reading.low:
            if dosha not in lowers:
                continue
            basis = reading.doshas[dosha].basis
            where = "from your baseline" if basis == "baseline" else "from your signs"
            text = (
                f"{measure.english}: done. It lowers {dosha}, which reads as low (kṣaya, {where})."
            )
            warnings.append(
                SetWarning(
                    "lowers_low",
                    text,
                    (measure_id,),
                    dosha,
                    source.set_id if source else None,
                    None,
                )
            )
    return warnings


def _dependency_warnings(
    now: datetime, logs: Sequence[Entry], sets: Sequence[OfferedSet], catalogue: Catalogue
) -> list[SetWarning]:
    measures = {m.id: m for m in catalogue.measures}
    found: dict[tuple[str, str], SetWarning] = {}
    for offered in sets:
        logged = _since(logs, offered)
        for dependency in offered.record["dependencies"]:
            of, needs = dependency["of"], dependency["needs"]
            if not _done(logged.get(of)) or not _skipped(logged.get(needs)):
                continue
            faded = _faded(measures[of], logged[of], now)
            fix = None if faded else needs
            tail = (
                "Not worth fixing today: most of it has worn off."
                if faded
                else f"Smallest fix: {dependency['note']}."
            )
            text = (
                f"{measures[of].english}: done, but what goes with it was skipped "
                f"({dependency['note']}), so it may not hold. {tail}"
            )
            found[(of, needs)] = SetWarning(
                "dependency_skipped", text, (of,), None, offered.set_id, fix
            )
    return list(found.values())


#: Food kinds read from the entry itself, as shown (the wording is ours).
_FOOD_KIND_TEXT = {
    "viruddha_palatability": "A meal you didn't like. The texts count unwelcome food as "
    "incompatible",
    "viruddha_order": "Eaten before hungry or before the last meal was digested. The texts "
    "count this as incompatible",
    "viruddha_rules": "Eaten out with people. Our reading of the texts' rules of eating "
    "counts this as incompatible",
}


def _words(tags: Sequence[str]) -> str:
    return " or ".join(t.replace("_", " ") for t in tags)


#: The label a learned warning carries (ADR-006 §7).
LEARNED_LABEL = "learned from your entries"


def _learned_pairs(view: StoreView) -> list[tuple[str, str]]:
    """Food pairs whose newest claim version the monthly check marked as a learned warning."""
    found = []
    for claim in view.claims():  # type: ignore[attr-defined]
        if claim.claim_id.startswith("pair:") and claim.evidence.get("learned_warning"):
            a, _, b = claim.claim_id.removeprefix("pair:").partition("+")
            if a and b:
                found.append((a, b))
    return found


def _foods_eaten(entries: Sequence[Entry], dishes: Sequence[Any]) -> set[str]:
    from .quality_ledger import _eaten

    return {food for e in entries for name in _names(e) for _, _, food in _eaten(name, dishes)}


def _food_warnings(view: StoreView, now: datetime) -> tuple[list[SetWarning], list[Entry]]:
    """Warnings from the sittings that ended in the last ``WINDOW``, and the entries read.

    Classical pairs and kinds warn from the sitting checks; a pair the monthly claim check
    learned (``analysis.monthly``) warns, labelled as learned, when both foods were in one
    recent sitting.
    """
    start = now - WINDOW - SITTING_WINDOW
    found = check_sittings(view, start=start, end=now)
    learned = _learned_pairs(view)
    meals = {e.entry_id: e for e in view.current("food", start, now)} if learned else {}
    dishes = view.profile_items("dishes") if learned else []
    by_id = {r.id: r for r in load_rules("rules_incompatibility").rules}
    warnings: list[SetWarning] = []
    entry_ids: list[str] = []
    for _key, result, _report in found:
        if result["end"] < fmt(now - WINDOW):
            continue
        entry_ids += result["entry_ids"]
        for pair in result["pairs"]:
            if pair["verdict"] != "conflict":
                continue
            rule = by_id[pair["rule_id"]]
            first, second = (result["items"][i]["tags"] or [] for i in pair["matched"])
            a = _words([t for t in first if t in rule.data["tags_a"]][:1])
            b = _words([t for t in second if t in rule.data["tags_b"]][:1])
            verse = rule.data["source"]["verse"]
            if pair["caution_only"]:
                kind = "food_caution"
                what = f"{b} {a}" if rule.data["pair_kind"] == "processing" else f"{a}, {b}"
                text = f"Caution: {what}. The texts advise care with this ({verse})."
            else:
                kind = "food_pair"
                link = "then" if rule.data["relation"] == "after" else "with"
                text = f"{a.capitalize()} {link} {b} in one sitting. The texts list this as "
                text += f"an incompatible pair ({verse})."
            warnings.append(SetWarning(kind, text, (), None, None, None))
        for row in result["kinds"]:
            if row["verdict"] == "conflict" and row["rule_id"] in _FOOD_KIND_TEXT:
                verse = by_id[row["rule_id"]].data["source"]["verse"]
                text = f"{_FOOD_KIND_TEXT[row['rule_id']]} ({verse})."
                warnings.append(SetWarning("food_kind", text, (), None, None, None))
        if learned:
            eaten = _foods_eaten([meals[i] for i in result["entry_ids"] if i in meals], dishes)
            for a, b in learned:
                if a in eaten and b in eaten:
                    what = f"{_words([a])} with {_words([b])}".capitalize()
                    text = f"{what} in one sitting. Meals with this pair have gone worse for you "
                    text += f"at two monthly checks in a row ({LEARNED_LABEL})."
                    warnings.append(SetWarning("food_learned", text, (), None, None, None))
    read = [e for e in view.current("food", start, now) if e.entry_id in entry_ids]
    return list(dict.fromkeys(warnings)), read


def _watches(logs: Sequence[Entry], catalogue: Catalogue) -> tuple[Watch, ...]:
    measures = {m.id: m for m in catalogue.measures}
    newest: dict[str, Entry] = {}
    for log in sorted(logs, key=lambda e: e.occurred_start):
        measure = measures.get(log.payload["measure_id"])
        if measure and measure.gate in WATCHED_GATES and _done(log):
            newest[measure.id] = log
    return tuple(
        Watch(i, measures[i].english, measures[i].gate, e.occurred_start, e.occurred_end + WATCH)
        for i, e in newest.items()
    )


def check(
    view: StoreView,
    now: datetime,
    catalogue: Catalogue | None = None,
    rules: RuleSet | None = None,
) -> Residual:
    """Warnings and watches at ``now``. A balanced day gives no warnings.

    Key signals: ``measure_log`` and ``food``. With no measures logged the report says so,
    though food can still warn; ``confidence`` is the share of done measures whose
    direction is known.
    """
    catalogue = catalogue or load_measures()
    rules = rules or load_rules("rules_dosha_mapping")
    week = [e for e in view.current("measure_log", now - WATCH, now) if e.occurred_start <= now]
    logs = [e for e in week if e.occurred_end > now - WINDOW]
    sets = [s for s in view.offered_sets() if now - WINDOW <= s.offered_at <= now]
    done = {i: e for i, e in _latest(logs).items() if _done(e)}
    warnings, pending = _dosha_warnings(
        now, done, logs, sets, catalogue, rules, _held_out(view), source_preference(view)
    )
    low = kshaya_reading(view, now)
    warnings += _low_warnings(done, logs, sets, catalogue, rules, low)
    warnings += _dependency_warnings(now, logs, sets, catalogue)
    food_warnings, meals = _food_warnings(view, now)
    warnings += food_warnings

    measures = {m.id: m for m in catalogue.measures}
    unknown = [
        i
        for i in done
        if i not in measures or not measure_member(measures[i], "support", rules).known
    ]
    missing = [MissingInput(f"profile:{i}", "no_data", 0.0) for i in unknown]
    missing += [MissingInput(f"measure_log:{i}", "not_logged", 0.0) for i in pending]
    used = []
    if logs:
        used.append(UsedInput("measure_log", sorted({e.source for e in logs}), 0.0))
    else:
        missing.append(MissingInput("measure_log", "not_logged", WINDOW / timedelta(hours=1)))
    if meals:
        used.append(UsedInput("food", sorted({e.source for e in meals}), 0.0))
    if low.low:
        # A doṣa reads low, so the kṣaya inputs bear on this check and join its report;
        # confidence and basis stay the check's.
        used += [u for u in low.input_report.used if u.signal not in {x.signal for x in used}]
        gaps = {x.signal for x in missing}
        missing += [g for g in low.input_report.missing if g.signal not in gaps]
    confidence = 1 - len(unknown) / len(done) if done else 0.0
    report = InputReport(used, missing, confidence, "data" if logs or meals else "prior")
    return Residual(tuple(warnings), _watches(week, catalogue), report)


def skip_records(view: StoreView, start: datetime, end: datetime) -> list[Skip]:
    """Every "not done" between the two moments, with the state it was skipped in."""
    sets = view.offered_sets()
    found: list[Skip] = []
    for log in view.current("measure_log", start, end):
        if not _skipped(log):
            continue
        measure_id = log.payload["measure_id"]
        held = [
            s
            for s in sets
            if s.offered_at <= log.occurred_end < s.offered_at + WINDOW
            and (
                any(p["id"] == measure_id for p in s.record["members"])
                or any(d["needs"] == measure_id for d in s.record["dependencies"])
            )
        ]
        offered = held[-1] if held else None
        found.append(
            Skip(
                measure_id,
                log.occurred_start,
                offered.set_id if offered else None,
                offered.record["state"] if offered else None,
            )
        )
    return found
