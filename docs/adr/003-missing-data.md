# ADR-003: Passive sources are optional, manual entry is always possible, missing data never blocks a feature

- Status: accepted
- Date: 2026-12-07
- Issue: #37
- Binds: every collector, estimator, menu builder, learning method and screen from stage 1 on

## Context

The app reads whatever the phone and Health Connect happen to have. That depends on which band or vendor app is installed (if any), what it shares, which permissions he granted, whether the phone was on, and whether he chose to log. On any real day some signals will be missing. Gaps are normal, not an error state.

ADR-001 §5 already defines the sources (`manual`, `passive`, `draft`, `import`), drafts that don't count until confirmed, and the heartbeat table. This ADR states how the rest of the engine must behave when data is absent, partial or late. It doesn't change a hard rule in `CLAUDE.md`. It applies hard rules 3 and 4, and the safety gates in rule 5.

## Decisions

### 1. Every construct has a manual path; passive sources are extras

- The app works fully with no Health Connect, no sensors and no permissions granted. Every passive permission can be refused or withdrawn without breaking any screen.
- The unit of this rule is the **construct the engine reasons about**, not the raw sensor stream. Sleep, activity, sexual activity, mood and energy, body signs, food, light and fresh air, and environment each have at least one manual entry kind in `data/kinds/entry_kinds.json`. Measurements with no sensible manual twin (heart rate, HRV, skin-temperature delta, screen sessions, app-use totals, barometer, calendar and call counts) are never the only input to a construct. They sharpen an estimate that manual entries can already make.
- Events that passive capture detects (a sleep, a workout, a sexual-activity record) already have manual kinds: `sleep`, `exercise`, `sexual_activity`. He can always log the same thing by hand, before or after the draft arrives.
- A confirmed entry has the same standing whatever its source. `source` is kept for provenance and for estimators that model each source's noise. It is never a gate.
- A new construct that later issues add must come with a manual kind, or else name the manual kinds that stand in for it.

### 2. Vendor-neutral, field-by-field reading

- The app reads Health Connect, never a vendor SDK or vendor app.
- Each Health Connect data type is read and mapped on its own. A missing type, a missing optional field (sleep stages, say) or a sparse series is accepted as it is. The collector never waits for one type to read another, and never fails a run because one type is absent or refused.
- A sleep with only start and end is a valid `sleep` draft. Stages, if present, fill `awakenings`; if absent, the field is left out, not set to 0.

### 3. Missing is not zero: coverage, not placeholder rows

- **Nothing writes "unknown" rows.** Absence is derived when it's read, so the past can still be filled in later (hard rule 4), and no placeholder ever needs retracting.
- **Coverage.** For a signal and a time range, the engine computes a list of intervals, each `known` or `unknown`. An `unknown` interval carries its length and a reason:
  - `app_not_running`: no heartbeats in the interval;
  - `source_off`: heartbeats present, but the collector reported that signal as unavailable (no permission, no sensor, source app not installed);
  - `no_data`: the collector ran and the source was on, but returned nothing;
  - `not_logged`: a manual-only construct with no entry. For something he logs, this is the normal case, and it says nothing about what happened.
- **Heartbeats name their signals.** A collector heartbeat carries `signals: {<signal>: "ok" | "no_permission" | "no_sensor" | "no_source" | "error"}`, so coverage can tell `source_off` from `no_data`. An `app_open` heartbeat needs no `signals`.
- **Aggregates over gaps are partial, never zero-filled.** A day total over a day with an 8-hour gap is reported with its covered fraction, never as if the 8 hours were 0. Per-signal rules on how to scale or not belong to the estimator, and it must state them.
- **No inference from an absent entry.** No entry for a meal never means a skipped meal. No `medicine_dose` entry never means a missed dose. No sleep entry never means no sleep. The engine must not treat a gap in manual logging as an event, and no menu may react to one as if it were. (Fasting, skipped meals and medicine changes are G3, so a wrong inference here would point at G3 territory.)

### 4. Every derived result reports its inputs and still returns

Every public estimator, classifier, menu builder and learning method returns its result together with an **input report**:

```json
{
  "used":    [{"signal": "sleep", "sources": ["manual"], "coverage": 1.0}],
  "missing": [{"signal": "hrv", "reason": "source_off", "unknown_hours": 168.0}],
  "confidence": 0.55,
  "basis": "data"
}
```

- `basis` is `data` when at least one personal input was used, or `prior` when only priors were (classical rules, population defaults or his own earlier estimates). A result with `basis: "prior"` is still a result. The screen says it rests on priors only.
- Each method declares its **key signals** and its fallbacks in its docstring. Losing a key signal lowers `confidence`. It doesn't raise an error, return `None` or hide the result.
- `confidence` is a number in [0, 1] that only compares results of the same method. Each method documents how it computes it.
- Missing inputs are never an exception path. A function that can't compute a component leaves that component out, lists it in `missing`, and returns the rest.
- Screens show results with fewer inputs. They don't hide them. The input report is one tap away.
- The input report is stored alongside anything frozen under hard rule 4 (menus, scores, randomisations), so it's always clear later what the engine knew when it offered something.

### 5. Missing data never loosens a safety gate

"Never blocks a feature" means the feature still runs. It does not mean a gate opens.

- Where a gate reads a signal, unknown counts as the cautious value. For example, the G1 7-day watch for hypomania signs: an unknown night counts as "can't rule out short sleep". The watch runs on whatever entries exist and says which days it couldn't see.
- A menu built while the watch's signals are unknown may hold back G1 items. It still offers its G0 items. A menu is never empty because of missing data. If no G0 item fits, it says so and shows the ones that rest on priors only.
- G2 and G3 aren't data-dependent and don't change.

### 6. Late and edited data take the normal path

- A passive record that arrives days late, a draft confirmed a week later, and a manual entry for the past are ordinary entries with `occurred_at` in the past and `logged_at` now. Each one marks later results for recomputation through the existing two-clocks path (hard rule 4; `Store.earliest_change_since`).
- Results that were frozen when offered are never rewritten. A recomputed result is a new result, with a new input report.

### 7. Drafts and duplicates

- Drafts count for nothing until confirmed (hard rule 3; ADR-001 §5). Coverage treats an unconfirmed draft as `unknown`, not `known`.
- If a draft overlaps a live confirmed entry of the same kind (he logged the sleep by hand, then the band's record arrived), the inbox marks it "possible duplicate". It then offers to dismiss it, or to merge it. Merging writes a new version of his entry and adds only the fields his entry lacks. His values are never overwritten. Neither source ranks above the other.

### 8. No default amounts (Gaurav, 24 December 2026)

- An amount he didn't give is unknown. No rule may put a usual or smallest amount in its place. The quality ledger had two such defaults, a quarter hour for a moment of AC and 30 minutes for fresh air; both are gone.
- A length is known from an exact range, from a from-to with approximate ends, or from a number he gave. A single moment and a part of day say when, not how long.
- The entry still counts as logged. The reading lists it in `unquantified` with the reason, adds nothing for it, and reports the kind as missing.
- Past readings follow the rule: they are worked out on demand, and the new version of `input_qualities.json` marks stored scores for re-scoring. Frozen offers stay as they were.

## Consequences

- The core gets a small standard-library module, `guna_engine.coverage`: it computes coverage, and holds the input-report type every later method returns (filed as a build issue).
- A test harness gives every public estimation and menu function a synthetic week with random signals and random time ranges removed, a manual-only week and a passive-only week. Each function must return a result whose input report lists exactly what was removed (filed as a `type:test` issue). Later issues register new functions with the harness.
- The collector issues (#26, #27) and the analysis plan (#45) carry this rule in their specs. Every later estimation, menu or learning issue must cite this ADR.
- `CLAUDE.md` gets one line next to the hard rules pointing here. It is not a new hard rule.

## Rejected

- **Writing explicit `unknown` rows.** It doubles the write path, needs retractions whenever the past is filled in, and puts the collector's guesses into the event store.
- **Zero-filling or carrying the last value forward** in aggregates. Both invent data, and a forward-filled sleep or a zero meal count would mislead the safety layer.
- **Refusing to compute below a coverage threshold.** It breaks the "still produces a result" rule. Low coverage lowers `confidence` instead.
