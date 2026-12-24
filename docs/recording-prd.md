# Guna recording PRD

**Revision 2 · 23 December 2026 · Based on `fdc6077` · Planning only**

[Start or resume in Helium](recording-handoff.md) · [Implementation packets](recording-work-packets.md) · [Reproductions and baseline](recording-evidence.md) · [Existing implementation decisions](recording-and-intake-status.md)

### How to use this specification

The three companion documents are part of this PRD. Read only the rows relevant to the current packet.

| Question | Use |
|---|---|
| Which research distinction must survive? | [Research decisions by file ID and journey](recording-research-decisions.md) |
| What appears on screen, what does a tap do, and how can it be undone? | [UX1–UX8, screen behavior and accessibility checks](recording-ux.md) |
| Which design choices can affect other readers, historical data or privacy? | [Design recommendations, consumer risks and reviews A–C](recording-design-review.md) |

**Scope rule.** Sections 3–9 describe target behavior across milestones. H01 changes only which fields accompany the current winner. Preserve the existing eligibility, nap handling and standalone rating fallback during H01. H02 and H03 carry the later policy changes after review A. A retained legacy behavior in an intermediate packet is not a final acceptance result. Do not release a partial bridge or UI that hides existing reports.

Revision 2 fills missing product and interaction decisions. Storage examples and new bridge fields remain proposals. For M, C, D, E and F, expand an individual journey into a reviewed implementation packet using the handoff template before coding it. A coverage row alone cannot establish that a feature works.

## 1. Product decision

Someone who remembers only “I ate” should be able to save it, close Guna, and find that meal later. Someone who remembers two servings and a reaction should be able to describe exactly which serving changed. Neither person should need to supply a portion, a clock time they cannot remember, or a cause. Adding detail later should open the original record.

Start with a narrower problem that already affects the diary. A night rated 4/5 followed by a nap rated 1/5 currently yields eight hours beside 1/5 in Pulse. Even “around 13:00” can turn into 30 minutes asleep. Fix these readings before broadening what people can save.

**What can start now.** The first packet is a small, test-first correction to how Pulse associates a session with its rating and awakenings. No further research batch, phone, account, network service, new permission or migration is needed for it. The other tasks below have their own dependencies. This PRD proposes product behavior. It grants no new permission to migrate personal data, change safety policy, transmit data, or publish a build.

**Scope and precedence.** This follows the local recording research synthesis and delivery plan, including their revised definition of an intentional save. H01 is self-contained in a clean checkout with the handoff files. Reopen the relevant original evidence for disputed claims before making a new attribution. Keep [CLAUDE.md](../CLAUDE.md), accepted ADRs and recorded owner decisions in force. Record a conflict for review before changing any of them. Preserve the scheduled issue workflow in [queue.md](queue.md). The H and M codes in this document are local work identifiers.

| Milestone | User-visible result | Exit evidence |
|---|---|---|
| H · Correct existing readings | A sleep report can stand on its own. Elapsed time, wakes and rating shown together belong together. | Cases S1–S12, temporal boundary tests, engine and Android checks, explicit list of any deferred cases. |
| M · Minimal meal through retrieval | Save “I ate”, find it, add two servings and link an optional later observation. | The full journey in §5, stopping after each save. Repeat with a pre-existing detailed meal and with a restored synthetic backup. |
| C · Day and recall | Recognize the day, cross midnight, search ordinary language, correct the right entry. | §6 on a small phone, with privacy filters, large text and a keyboard. |
| D · Reconcile a night | Tell the owner's account from a device's account, link them by choice and correct either independently. | §7 with missing, duplicate, revised and deleted sources. |
| E and F · Broader coverage | Apply the same rules to other experiences, trusted shortcuts and optional intake. | One short path, one detailed path and a recovery test per domain. Privacy review precedes public surfaces. |

## 2. Invariants for every change

1. **One deliberate save, one occurrence.** Opening a form, typing without saving or revealing an estimate supplies no fact. A saved marker means “I marked this moment”. Only a named action establishes a kind. Tapping “I ate now” supplies both eating and time. A save of a remembered meal uses only the time information actually supplied.
2. **Independence of fields.** An unanswered question stays unanswered. Retain an explicit zero, negative, uncertain memory or cleared value in its own meaning. Clearing leaves earlier versions accessible. Never require the user to classify why an optional answer is missing. An untouched midpoint, a usual portion, a preset routine and a previous dose supply no answers.
3. **Three distinct states.** A confirmed manual report appears immediately in history. Unsaved work is private scratch with Resume and Discard. A detection, an intake proposal or an unauthenticated action needs review and contributes nothing before confirmation. No conversion between these states to work around validation. No reminders, completion debt, streaks or required inbox clearance.
4. **One source of truth.** Python owns the versioned SQLite store and exposes JSON through the bridge. Compose screens use ViewModels. Preserve entry ID, original source, external reference where present, time zone, original logging history and all versions. Use the existing expected-version guards. Corrections and retractions are new versions. Preserve frozen offers, comparisons and past predictions. Recompute affected mutable results under the existing invalidation rules.
5. **Eligibility follows the question.** A meal can establish eating with no quantity. A rating can establish restedness with no measured hours. Report used and missing inputs, including coverage and provenance, according to [ADR-003](adr/003-missing-data.md). Exclude unavailable components from denominators. Retain a manual path when all passive permissions are denied.
6. **Private by default.** On-device processing only. No new network, sync, telemetry, prompts, credentials, backup paths or watch permissions. Keep platform backup disabled. Respect the existing user-initiated export and encrypted local backup rules. Keep personal details, device records, reports, keys and raw logs out of code, screenshots, prompts and commits. Use synthetic fixtures only.
7. **Preserve safety and attribution.** No changes to G0–G3 gates, medicine guidance, inference, clinical thresholds, textual attributions or analysis methods as incidental work. A source, the owner's account, a classical prior and an app interpretation must remain distinguishable. Keep external intake disabled. Coding with Helium adds no runtime AI to Guna.

## 3. H · What the record says about sleep

### 3.1 Time contract

Read [When.kt](../app/src/main/kotlin/app/guna/tracker/entry/When.kt), [EntryVersion.kt](../app/src/main/kotlin/app/guna/tracker/entry/EntryVersion.kt) and [store.py](../engine/src/guna_engine/store/store.py) together. Version 13 stores bounds and precision. It lacks an independent field for how a time was described. A manual approximate point expands to ±15 minutes. The current manual from–to form rejects approximate intervals of 30 minutes or less. The store can also receive tuples from other writers. Width alone cannot prove intent across all writers.

| Existing representation | Safe diary use in H | Eligible for precise sleep boundaries |
|---|---|---|
| `exact` with equal ends | Point, any reported fields | No |
| `exact` with positive elapsed time | Interval, including a short interval of exactly 30 minutes | Yes, subject to confirmation and each reader's own rules |
| `within_30min` up to and including 30 minutes | Around the midpoint. An ambiguous old tuple remains uncertain. | No |
| `within_30min` over 30 minutes | Preserve approximate endpoints under the existing interval convention. Show “about 8 h” for a supported 23:00–07:00 from–to. Where the writer's meaning is unresolved, show approximate bounds only. | No |
| `part_of_day` | A report within the named part, e.g. “Night · rested 2/5”. The display must avoid suggesting continuous sleep throughout the part. | No |
| `day_span` where supported | Existing whole-day stretch or summary rules under [ADR-008](adr/008-spans-stretches-and-summaries.md) | No |
| Unknown future shape, unresolved legacy meaning | Preserve original data, show what is understood, refuse lossy edits | No |

**Conservative proposal for H.** Use only positive exact intervals for the unqualified hours series, sleep grid, HR coverage and phone comparisons. Display a supported approximate interval as an estimate in diary detail, outside precise calculations. This can reduce baseline counts for people with approximate intervals. Document that change and test the estimate display before release. Preserve the distinction between an exact report and a sensor measurement. No migration, global rewriting of old times, or blanket exclusion of approximate reports from the diary.

Calculate elapsed time between UTC instants. Preserve the original local description and zone. Use the selected zone and configured rollover where a view groups by logical day. Pulse associates the main sleep with its end day. Calendar counts the occurrence on its start day and later gains continuation links. Regularity currently uses civil-day epochs. Do not silently change its statistical window to the diary rollover. Keep boundaries half-open for interval overlap. An instant at the boundary belongs to the new day. A logging timestamp never supplies a missing onset.

### 3.2 Identity and display

- In Pulse select the longest eligible main interval **once** per end day. For equal lengths retain the first in existing store order, by occurred start then ID. Logging order and later edits do not decide the tie. Exclude explicit `nap=true` from main-night summaries. An absent nap flag stays absent. Do not invent a clock-based nap classifier.
- Read hours, quality and awakenings from that same version. Unknown values remain null. An explicit awakening count wins, including zero. Otherwise count the same entry's supplied wake bouts, including an explicitly empty list. If neither exists show unknown. Follow [ADR-009](adr/009-wake-bouts-and-sleep-sources.md).
- A day with only an impression retains it. A nap or separate impression on a day with a main sleep stays independently findable. Show “Rested 4/5” with the selected night, “Restedness unreported” for an unrated interval and “Separate report · 1/5” for the later impression. Provide the reported time and a route to the existing entry. Do not collapse multiple impressions into a day score. Preserve mood, energy, exclusions, rolling windows and raw records.
- No interval means no precise phone wake search, overlapping device match, HR coverage or agreement calculation for that entry. Explain “Sleep times unknown. Your report is saved.” Retain reported awakenings and editable details. No estimated zero awakenings. Valid intervals retain the existing comparison, confirmation and disagreement behavior.
- A genuine nap can still establish a sleep epoch and a tag for an enclosed HR bucket. A phone unlock may establish awake independently. A proposed phone bout never counts as a confirmed wake. Preserve the exact-only forecast sum and two-lows longest-night distinction in S7. These are separate questions.
- Drafts remain inspectable and excluded from counted results. Select on the supplied store view, including historical cutoffs. Do not fetch live versions behind a historical view.

See [the evidence table](recording-evidence.md#sleep) for field-level results. H initially addresses reading records. Morning's choice of which record to **write** needs a separate task, since a wrongly attached rating already stored on a session cannot be detached reliably by a reader.

## 4. Compatibility review before sparse writes

Build an inventory with one row per writer and consumer. Include kind, missing field, file and function, old assumption, proposed behavior, test ID, historical behavior and remaining decision. Search both the engine and Kotlin, including generated metadata, Recap, repeat, import, edit, export and restore. A missing mandatory value in a new representation must never leak into an old strict reader.

| Starting points | Current risk | Required behavior before enabling the affected path |
|---|---|---|
| `quality_ledger.py` · `_amount`, `_hours_awake_after` | A point becomes 0.25 h of fan exposure, an evening becomes 5 h, missing fresh-air minutes become 30. A window start can be treated as bedtime. | Distinguish continuous use, intermittent use, remembered window and supplied minutes. An explicit zero survives. No invented duration. A missing amount must not be reported as an unreadable time zone. Review rule effects separately. |
| `quality_ledger.py` · both food loops, `food.py`, `food_variations.py`, `agni.py`, `similar.py`, `analysis/targets.py` | Usual portion fallback, equal shares, incomplete repeats, ungrounded comparisons | Use the occurrence for retrieval. Require actual inputs for quantity-dependent work. No implied ingredients, identity, serving shares or dose. Keep the complete-meal repeat contract. |
| `medicine.py` · `_relative_amount` and its callers | Missing or incompatible amount becomes 1.0 | Distinguish “unsure”, reported use without quantity, explicit negative and known compatible quantity. Exclude unquantifiable amounts from numerical input. Preserve gates. No new medicine write path in M. |
| `patterns/PatternsViewModel.kt` · `buildTernaryDays` | A missing family becomes 0.0 | Retain known signs. Withhold a composite requiring both families. True reported zero remains usable. |
| `incompatibility.py` · `_eating_rules` | Outside plus company yields conflict | Prepare a separate reviewed change retiring this proxy. Preserve context. Without supporting evidence give neither a conduct warning nor a reassuring verdict. Check attribution, dependent tests and frozen results. |
| Templates, settings, history, `intake.py`, `intake_commit.py` | Changing a definition rewrites past meaning, or locally added fields enter extraction | Keep original occurrence values and product versions. Explicitly review every repeat field and extraction permission. Keep receipts scoped to the existing intake design. |

The first meal gate requires the food, reference, retrieval and recovery rows to be resolved. Unrelated medicine, environmental and analysis changes can proceed on their own review paths. Record impacts for the separate analysis project without choosing a new estimator.

## 5. M · One meal, from quick save to recovery

### 5.1 Storage decision before implementation

Write a proposed ADR against the then-current schema before any sparse write. Compare extending existing versioned kinds with a versioned observation that projects into typed readers only when sufficient. Prefer one existing entry identity if the inventory proves it safe. The alternative must also preserve one visible, editable occurrence throughout enrichment. Document the choice, rejected option and migration consequences. Do not put a second journal in preferences, abuse incomplete exercise drafts, use a fake portion, or loosen all validators.

The ADR must specify the wire examples for create, edit, conflict, retry, link, unlink and retract, alongside old-reader behavior. Define how an intentional action survives process death, how retries return the same result and how submitting changed content with the same action ID fails safely. Establish validation of target kind, liveness, version and ownership of links. Keep facts independent when a link is withdrawn. Define structured time meaning separately from precision, including date-only and unknown-time cases, before supporting them. Preserve the two-clock rule. A date-only meal must never be encoded as noon, a stay or an exact event at capture time.

Check schema 13 and older supported upgrades, new backups, old backup restore, rollback on failed restore, encrypted export/import parity where supported, downgrade refusal and unknown future payloads. Preserve `G-MIG-1` through `G-MIG-3`, `G-RULE-1`, `G-INFER-1`, `G-PRIV-1` and `G-AI-1` in the [decision log](recording-and-intake-status.md). Keep the current strict `food_after.meal` reference guard. Architecture and schema changes follow repository review. Test synthetic data only.

### 5.2 Journey and acceptance

| ID | User action | Expected visible and persistent result |
|---|---|---|
| M1 | From Today choose “I ate now”. From a past day choose “Add meal” and confirm the date or more precise time. | A deliberate named action saves a meal. Show “Meal saved” after durable success with “Add details” and “Undo”. Recent and that day open one ID after restart. No portion, name, inbox task, prompt or automatic classification. Cancel before save creates no entry. |
| M2 | Save an empty generic form, leave with text, then return. | Empty generic interaction alone cannot claim an occurrence. Offer the explicit meal action. Recover unsaved text via Resume or Discard. Saving a different entry leaves it intact. |
| M3 | Open the saved meal from Calendar. Paste `A, B` then a newline and `B`. | Show a preview of three ordered items. Offer “Keep as one” for punctuation in a single name. Trim outer whitespace and ignore blank separators. Preserve Unicode, internal punctuation, case and both B servings. Cancel returns the original text. Never split a saved label during an edit. |
| M4 | Enter a single item, tap IME Done then Save, or directly Save with text pending. Repeat in Recap. | One shared parser and preview behavior. Commit pending text once. Identical intentional submissions stay separate. An ambiguous pending list gets a preview before save. A single name requires no split dialog. |
| M5 | Mark only the second B as “spicier than usual”. Reorder it, remove A, undo removal, edit the first B, save and reopen. | The variation follows the same meal-local item key, including through undo. Never key by name or position. Removing the annotated item removes only its annotation after a visible warning or recoverable undo. Explicit clearing honors `clear_variations`. Keep absolute spicy, relative more, usual and unanswered distinct. |
| M6 | Repeat tomorrow. Compare with editing yesterday. | Repeat shows the names and any explicitly selected template fields before saving. It gets a new ID and fresh item keys scoped to that meal. No accidental portion, variation, prior reaction, time or link carryover. Existing complete-meal shortcuts retain an explicit, visible portion choice. Editing yesterday appends a version under yesterday's ID. |
| M7 | Save “felt different later” without a score or a known cause. Consider two meals, then choose one. | Save the observation alone, with its own timing precision and words. A possibility leaves the legacy definite reference empty. A deliberate relation opens in both directions without asserting causality. Only one live confirmed non-span food target is eligible for a new legacy link, with valid effects. |
| M8 | Double-tap, lose a response after commit, restart, retry, then intentionally record the same thing again. | A retry yields exactly one entry for the first action. A new deliberate save creates a second entry. If the write fails, retain input and show a retryable message. If stale, offer reload and preserve unsaved work. No false “Saved”. |
| M9 | Correct the time, unlink, retract the meal, reopen the reaction and restore a synthetic backup. | Both day projections refresh. Unlink leaves both facts. A retracted target has no active backlink. History explains the earlier link privately. Restore reproduces the snapshot, with no duplicate or stale post-restore action. A failed restore leaves the prior store usable. |

**Stop test.** After M1, M4, M5 and M7, kill and reopen independently. Each checkpoint is a finished diary entry. Repeat on a fully specified pre-existing meal. A person stopping at M1 forever has succeeded.

## 6. C · Day and recall

Build the minimum day row and return-to-date route alongside M1. Expand the rest in small tasks. Existing [Calendar](../engine/src/guna_engine/calendar_view.py) groups singles by start and returns limited metadata. Avoid exposing whole payloads to create list snippets.

- Day shows a selected date, Today, Add on this day, chronological rows with time precision and distinguishing text, a clearly separate ongoing section and a visible active-filter indicator. Distinguish “No entries recorded”, “No matches for these filters”, explicit absence and hidden content without revealing private counts. A passive-only day never implies a manually confirmed event.
- A true overnight interval is discoverable on both touched logical dates using the same ID. Mark the second row “Continued from …”. Count the occurrence once. An interval ending exactly on the next boundary has no positive overlap beyond it. A point has a touch target and no invented length. Two windows alone cannot establish overlap. Preserve stays, spans, exceptions and pending layers.
- Calendar detail, Recent, local search and Recently changed open the same version history. Sort occurrence views by event time and change views by logging time. Return to the previous date, query, filter and scroll position after inspection. A corrected event moves to the right date with a way to follow it. Handle stale/deleted targets without resurrecting them.
- Search current visible local entries by owner wording, aliases, notes, serving detail and linked context. Keep guide search separate. Apply privacy filtering before snippets, suggestions, counts and indexing results. Test edits, clearing, retraction, restore and stale indexes. Start with a simple local read if adequate.
- At 360 dp and enlarged text, use six similar meals, an overnight sleep, simultaneous walk and daylight, a separate rating, a private note, two moods, a fan window and an ongoing phase. Identify the changed serving and what came before lunch without opening every entry. “Overlap unknown” is an acceptable answer about the fan and sleep. Add week and month summaries only after the list works.

## 7. D · Morning and source reconciliation

The current Morning implementation selects the latest ending draft and may confirm it when saving a rating. That behavior needs a write-path review separate from H. Preserve the subjective-first reveal gate. Save a standalone impression by default unless the owner identifies the intended session. An explicit choice should be clear before confirmation. Retain a path to correct it after Undo expires.

| Scenario | Required outcome |
|---|---|
| No source, then one late source | Save and retrieve the impression immediately. Later show a possible relationship. No silent transfer. |
| Night and later nap, or two overlapping sources | Preserve every source and ID. Allow deliberate session selection, whole-night description or leaving it separate. No selection solely by recency or overlap. |
| Source revision, deletion, dismissal, repeated sync | Version the source under its existing identity rules. Preserve owner words. Explain an unavailable or changed source. A dismissed proposal cannot become confirmed on reimport. |
| Concurrent edit, process death or stale Undo | Check the reviewed version at commit. Refuse stale writes safely. No duplicate confirmation, discarded input or partial success reported as complete. |
| Dose or substance already recorded, or linked in reverse | One use reachable from both sides. Purpose belongs to this occurrence. Distinguish two products, two uses, midnight crossing, unknown identity and unsure use. No inferred administration or advice. |

**Proposed D2.** Follow the [watch correction plan](recording-watch-corrections.md) for editable sleep boundaries, wake periods, false or missed detections, split nights and source revisions. Preserve originals and require explicit confirmation. Review estimated sleep separately from elapsed duration.

Show what was reported, retained from a source, calculated from phone activity and explicitly confirmed. A reduced awakening count cannot recreate discarded sleep stages. Verify Morning, detail, Calendar and Pulse against the same IDs. Equipment expansion stays separate.

## 8. E and F · Later journeys

These are discovery and acceptance boundaries. Each needs a small work packet and a compatibility check before implementation.

| Group and current kinds | Short path and richer acceptance example |
|---|---|
| E1 · `bowel`, `body_signs` | Gas alone, failed attempt, mixed movement and later relief. Only the actual movement counts. |
| E2 · `mood_moment`, `phase_rating`, `mind`, `low_signs` | Energy alone, a second state and an approximate ongoing phase. Preserve differing imported history without interpolation. |
| E3 · `exercise`, `measure_log` | Two walks, one linked to a practice created from Practices. Add segments, partial effort and recovery. Removing the goal leaves both walks. Distinguish skipped from unreported. |
| E4 · `ac_fan`, `fresh_air`, `daylight`, `stay`, `season_mark` | Fan and AC together, intermittent use, light through glass and a stay with unknown terrain. Perceived comfort stays independent. |
| E5 · `substance`, `effect_check` | A drink with unknown strength and a later change. One use can have several contexts. Names and units alone imply no substance identity. |
| E6 · `company`, `laughing`, `cravings`, `libido`, `sexual_activity` | Wanting company while alone, laughing outside a conversation, desire without activity and activity without a score. Protect private recall. |
| E7 · `note`, `hunch`, `hunch_outcome` | Save a suspicion, revise it and later make a formal prediction by choice. Keep past forecasts frozen. |

M covers `food` and `food_after`. H and D cover `sleep` and D also covers `medicine_dose`. Together these account for all 27 current identifiers without requiring 27 new forms.

**Notification and widget.** A synthetic, user-enabled Android feasibility trial can run independently. Verify actual locked and merely screen-off states, permission loss, stale buttons, repeated taps, dismissal, recovery, system history, listeners, watch mirroring, recents and the off switch. Keep private names, subjects, doses and notes off public surfaces. An anonymous tap cannot confirm a fact. Reuse the trusted save path after authentication. No real lock-screen writes before privacy review.

**Intake and Guide.** After M and D, exercise only the disabled-by-default local preview with synthetic examples. Try “I ate twice. The second serving felt spicier. I might have taken something before sleep. Don't log a dose.” Preserve ambiguity, allow individual rejection, never write a dose, and leave history unchanged on Reject all. Keep the extraction allowlist fixed unless separately reviewed. No provider, key, price, live transmission or retention work in this release.

## 9. Release and decision record

For each packet record tests, evidence and outstanding checks in [the handoff](recording-handoff.md). Before release run affected and full suites, map parity, backup/upgrade checks where relevant and Android verification. Keep phone-only findings separate from JVM results. Use synthetic labels to test public surfaces and diagnostics. Hold personal database upgrades pending the existing device checks. Complete the planned features, including any in-scope dashboard work, before inviting personal feedback. No trial duration is required. Track optional refinements for one consolidated review.

After feature completion, judge an optional private walkthrough by whether a single true thing can be saved without forced answers, whether a rich detail survives recovery, and whether the user can return after a gap without a backlog. Record intentional actions, forced answers, abandoned attempts and misunderstandings manually. No telemetry. The open product decisions are how to encode sparse observations, which old approximate writers carry enough evidence to label estimates, how to reconcile conflicting sources, and which shortcuts stay usable on the actual device. Resolve each where it first affects a packet.
