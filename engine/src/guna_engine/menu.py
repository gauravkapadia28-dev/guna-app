"""Today's menu: two or three option sets, built when he opens it and then frozen.

The design's "When you open suggestions", steps 2-5. Nothing is built in the background and
nothing notifies (hard rule 3). Gates come from the catalogue (hard rule 5): only G0 and G1
measures can be drawn or added as compensators. What was offered, with the seed and the
probability of each draw, is frozen and never rewritten (hard rule 4, ADR-004 §4).

Until the uptake model and the bandit exist (ADR-004 §3) every candidate counts as a
near-tie, so the policy is ``uniform_v1``. It is ours, not classical. See ``docs/menu.md``.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import random
import secrets
import uuid
from collections.abc import Mapping, Sequence
from datetime import date, datetime
from typing import Any

from .analysis.targets import local_zone, origin_day
from .coverage import InputReport, MissingInput, UsedInput
from .kshaya import kshaya_reading
from .measures import Catalogue, Measure, load_measures, resolve_channels
from .option_sets import OptionSet, build_set, candidates_for, measure_member, offer
from .rules import load_rules
from .seasons import season_on
from .settings import apply_source_preference, source_preference
from .state_now import state_now
from .store import OfferedSet, Store, StoreView

POLICY = "uniform_v1"
#: The most sets on one menu, each with an anchor of a different mechanism.
MAX_SETS = 3
_PURITY_TEXT: Mapping[str, str] = {
    "pure": "Nothing in this set is known to push a doṣa up.",
    "compensated": "One part pushes a doṣa up; another part answers it.",
    "unknown": "Not every part has a known direction, so the balance is unknown.",
}


def purity_text(verdict: str, reasons: Sequence[str]) -> str:
    """The purity verdict of a set, worded for the menu."""
    if verdict == "weakened":
        return f"Weaker: {'; '.join(reasons)}."
    return _PURITY_TEXT[verdict]


def _held_out(view: StoreView) -> set[str]:
    """Arms of running comparisons, which menus leave alone (ADR-004 §2)."""
    return {arm for c in view.comparisons("active") for arm in c.spec["arms"]}


def _unconditional(measure: Measure) -> bool:
    """False for a G1 measure with an extra condition (``when``) the engine can't check.

    The menu would offer it on the engine's own account, without knowing the condition
    holds (for example a large sleep shift that is only for after a self-chosen short
    night), so it is left out, as it is as a compensator. G0 measures with ``when`` stay:
    the answer passes ``when`` on for the app to show.
    """
    return not (measure.gate == "G1" and measure.data.get("when"))


def _frozen(view: StoreView, day: date) -> list[OfferedSet]:
    """The sets of the menu already built for ``day``, by slot; empty if there is none."""
    found = [
        s for s in view.offered_sets() if s.record.get("menu", {}).get("day") == day.isoformat()
    ]
    if not found:
        return []
    first = found[0].record["menu"]["menu_id"]
    return sorted(
        (s for s in found if s.record["menu"]["menu_id"] == first),
        key=lambda s: s.record["menu"]["slot"],
    )


def _merge(reports: Sequence[Mapping[str, Any]]) -> InputReport:
    """One report from several: each signal once, and the least confidence of any."""
    used: dict[str, UsedInput] = {}
    missing: dict[tuple[str, str], MissingInput] = {}
    for report in reports:
        for item in report["used"]:
            used.setdefault(item["signal"], UsedInput(**item))
        for item in report["missing"]:
            key = (item["signal"], item["reason"])
            if key not in missing or item["unknown_hours"] > missing[key].unknown_hours:
                missing[key] = MissingInput(**item)
    confidence = min(r["confidence"] for r in reports)
    return InputReport(
        list(used.values()), list(missing.values()), confidence, "data" if used else "prior"
    )


def _member_json(member: Mapping[str, Any], measures: Mapping[str, Measure]) -> dict[str, Any]:
    measure = measures.get(member["id"])
    keys = ("id", "english", "role", "gate", "step", "step_text", "when", "watch_days")
    return {
        **{key: member[key] for key in keys},
        "note": None if measure is None else measure.data.get("note"),
        "sources": [] if measure is None else list(measure.item["sources"]),
    }


def _answer(frozen: Sequence[OfferedSet], catalogue: Catalogue) -> dict[str, Any]:
    """The answer for a frozen menu; ``note``, ``sources`` and mechanism come from the catalogue."""
    measures = {m.id: m for m in catalogue.measures}
    sets = []
    for offered in frozen:
        record, menu = offered.record, offered.record["menu"]
        anchor = next(m for m in record["members"] if m["role"] == "anchor")
        found = measures.get(anchor["id"])
        purity = record["purity"]
        sets.append(
            {
                "set_id": offered.set_id,
                "slot": menu["slot"],
                "mechanism": None if found is None else found.data["mechanism"],
                "offer_probability": menu["offer_probability"],
                "purity": {"verdict": purity["verdict"], "reasons": purity["reasons"]},
                "purity_text": purity_text(purity["verdict"], purity["reasons"]),
                "members": [_member_json(m, measures) for m in record["members"]],
                "dependencies": record["dependencies"],
            }
        )
    menu = frozen[0].record["menu"]
    reports = [menu["state"]["input_report"], *(s.input_report for s in frozen)]
    return {
        "menu_id": menu["menu_id"],
        "day": menu["day"],
        "state": menu["state"],
        "sets": sets,
        "held_back": menu.get("held_back", []),
        "input_report": _merge(reports).to_json(),
    }


def held_back(measures: Sequence[Measure], low: Sequence[str], rules: Any) -> list[dict[str, str]]:
    """Measures that lower a doṣa read as low (kṣaya), one row per measure and doṣa (ADR-013 §5).

    While a doṣa reads low, menus offer nothing that lowers it further, as anchor or
    compensator. Gates never change; this only holds measures back.
    """
    rows: list[dict[str, str]] = []
    for measure in measures:
        lowers = measure_member(measure, "support", rules).lowers()
        rows += [
            {"measure_id": measure.id, "dosha": d, "reason": "kshaya"} for d in low if d in lowers
        ]
    return rows


def menu_today(
    store: Store, now: datetime, *, seed: int | None = None, catalogue: Catalogue | None = None
) -> dict[str, Any]:
    """Today's menu: the frozen one if there is one, else a new one, frozen and returned.

    The menu day starts at 04:00 local. ``seed`` is for tests; by default it is drawn from
    ``secrets``. Every candidate is tried before the draw, so a set's probability
    ``(k / M) * (1 / n_m)`` counts only candidates that could really be offered. A menu
    with no sets freezes nothing, so a later call that day tries again.

    Key signals: the state's (``state_now``), the season's and each set's.
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise ValueError("now must be timezone-aware")
    day = origin_day(now, local_zone(store, now))
    catalogue = catalogue or load_measures()
    if frozen := _frozen(store, day):
        return _answer(frozen, catalogue)

    reading = state_now(store, now)
    state = reading.state
    # The channel route (ADR-012 §6, #376): a high the reading rests on vāta can be met by
    # the Vāta regimen. Folded into offered_in for this reading only, so eligibility is the
    # same for anchors and compensators; gates never change and nothing is written back.
    catalogue = resolve_channels(catalogue, state, reading.candidate_doshas)
    preference = source_preference(store)
    held_out = _held_out(store)
    season_day = season_on(store, day)
    rules = load_rules("rules_dosha_mapping")

    eligible = candidates_for(catalogue, state)
    held = held_back(eligible, kshaya_reading(store, now).low, rules)
    blocked = held_out | {row["measure_id"] for row in held}
    preferred = apply_source_preference(eligible, preference)
    candidates = [m for m in preferred if m.id not in blocked and _unconditional(m)]

    built: dict[str, dict[str, OptionSet]] = {}
    dropped: list[dict[str, str]] = []
    for measure in candidates:
        try:
            option_set = build_set(
                measure.id,
                state=state,
                season_day=season_day,
                held_out=blocked,
                preference=preference,
                catalogue=catalogue,
                rules=rules,
            )
        except ValueError as error:
            dropped.append({"measure_id": measure.id, "reason": str(error)})
            continue
        built.setdefault(measure.data["mechanism"], {})[measure.id] = option_set

    if not built:
        if not preferred:
            why = "source_preference"
        else:
            why = "held_out" if not candidates else "dropped"
        missing = MissingInput(f"menu_candidates:{why}", "no_data", 0.0)
        report = reading.input_report.to_json()
        report["missing"].append(
            {"signal": missing.signal, "reason": missing.reason, "unknown_hours": 0.0}
        )
        return {
            "menu_id": uuid.uuid4().hex,
            "day": day.isoformat(),
            "state": reading.to_json(),
            "sets": [],
            "held_back": held,
            "input_report": report,
        }

    seed = secrets.randbits(64) if seed is None else seed
    rng = random.Random(seed)
    mechanisms = list(built)
    k = min(MAX_SETS, len(mechanisms))
    menu_id = uuid.uuid4().hex
    for slot, mechanism in enumerate(rng.sample(mechanisms, k)):
        choices = built[mechanism]
        anchor = rng.choice(list(choices))
        offer(
            store,
            choices[anchor],
            menu={
                "menu_id": menu_id,
                "day": day.isoformat(),
                "slot": slot,
                "policy": POLICY,
                "seed": str(seed),
                "offer_probability": (k / len(mechanisms)) * (1 / len(choices)),
                "approximate": bool(dropped),
                "candidates_n": len(choices),
                "mechanisms_n": len(mechanisms),
                "dropped": dropped,
                "held_back": held,
                "state": reading.to_json(),
            },
        )
    return _answer(_frozen(store, day), catalogue)
