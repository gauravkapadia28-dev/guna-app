# Guna · From the distilled reports to a working diary

[Research decisions](recording-research-synthesis.md) · [Original action list](recording-action-list.md) · [Current implementation and decisions](recording-and-intake-status.md) · [Notification proposal](lock-screen-recording-plan.md)

**Status — proposed work, no implementation in this review.** Start from the current checkout. Preserve the existing privacy and safety constraints. The first outcome to demonstrate is a truthful save followed by a useful retrieval on an ordinary phone. Avoid a bulk expansion of forms, a new food database or an external AI dependency as the first project.

## First session for the implementer

1. Read the research decisions through section 3, then the time examples below. Use synthetic entries. Leave original reports and cards alone. Reconfirm the target revision and tests because the installed build may differ.
2. Write failing behaviour tests for time uncertainty and cross-session pairing first. Use the real store for integration cases. Verify the individual readers as well. Cover legacy imports and overnight day boundaries. Do not bundle a migration or broad rework into this first change.
3. Make the conservative corrections that can be justified from existing records. Where their meaning is ambiguous, display the known facts and leave the disputed value unknown. Keep underlying records and historical versions intact. Demonstrate the before/after behaviour and any intentionally unresolved cases.
4. In a separate design decision, specify the smallest compatible representation for a deliberately sparse manual observation and its links. Prove it through the meal journey below before expanding the catalogue. Review migration and restore consequences against existing project decisions.

The first three steps form a useful release on their own. The rest of this document is an ordered plan for subsequent work.

## A. Stop creating facts from gaps

### A1. Establish the time boundary once

In [When.kt](../app/src/main/kotlin/app/guna/tracker/entry/When.kt) both an approximate point and an approximate from–to interval can become `within_30min`. [Store normalisation](../engine/src/guna_engine/store/store.py) retains bounds and precision. The standard manual interval UI disallows an approximate interval of 30 minutes or less. Other writers and old rows still need examination. Width is not a permanent definition of meaning.

Distinguish what the time describes from how accurately it is known. A point, a window containing an event, a real interval, an open start, an unknown end, an intermittent condition, a multi-day summary and a relative observation each answer a different question. No need to implement every shape in A1. First distinguish the records safe for elapsed time from those safe only for placement. Preserve explicit user-supplied duration separately. Retain local date, relevant zone, original logging time and edit history. Never fabricate an event start from a logging timestamp.

| Synthetic case | Required behaviour |
|---|---|
| Sleep around 13:00, no duration | Display around 13:00. No 30-minute sleep, covered night or invented wake boundaries. |
| Exact 13:00–13:30 sleep | A valid 30-minute interval stays valid. A correction based only on length fails this case. |
| Approximate 23:00–07:00 explicitly entered as an interval | Retain both approximate ends and show an estimate where supported. Exact-only consumers can decline it. Never silently upgrade to measured. |
| Rating saved for the night with no interval | Keep the rating. No sleep duration, phone wake search, HR coverage or precise night boundaries inferred solely from the rating window. |
| 23:00–07:00, rated 4/5, and later rest rated 1/5 | A night labelled 8 h with a rating must show its own 4/5. Both reports remain independently findable. If no rating is tied to that night, show that absence. |
| Fan on sometime in evening, fan on all evening, fan on and off | Three distinct descriptions. Only an explicitly continuous interval justifies its elapsed hours. |
| A late correction, after midnight at nonzero rollover, travel or a daylight-saving transition | History and logical day remain traceable. The same record is discoverable across the boundary without becoming two events. |

Inspect [Pulse](../engine/src/guna_engine/baselines.py), [regularity](../engine/src/guna_engine/regularity.py), [night HR](../engine/src/guna_engine/night_hr.py), [sleep sources](../engine/src/guna_engine/sleep_bouts.py), [HR tags](../engine/src/guna_engine/hr_tags.py), [two lows](../engine/src/guna_engine/two_lows.py), [forecasts](../engine/src/guna_engine/analysis/targets.py), [quality calculations](../engine/src/guna_engine/quality_ledger.py), [Calendar](../engine/src/guna_engine/calendar_view.py) and [Morning](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt). A shared rule for admissible inputs can still allow different uses. Filtering everything to exact-only and forgetting the original description would fail the diary.

Keep the early correction narrow. A duration paired with a separate day-level rating must be visibly separated unless a real link exists. Never select a nap as the intended night solely because it arrived last. If association is uncertain, keep the owner's impression independent. Later handling of imported records belongs in D.

### A2. List the other unsafe assumptions before opening up entry

For each field that becomes optional, identify direct indexing, fallbacks, filters, guesses and displays. Record whether the reader can use the reported fact, must show it separately or must skip the missing component. This is a compatibility review with the separate analysis project. It does not prescribe an analytical method.

* Food without portion must not become usual. Unknown amount, cup, serving or share must not turn into an ingredient quantity, an assumed dose or a whole mixture per ingredient.
* “Maybe took it”, known use with no amount and an explicitly missed medicine must remain distinct through [medicine](../engine/src/guna_engine/medicine.py). A unit mismatch is not evidence of one reference dose. Preserve safety gates in the face of missing information.
* Unreported signs must not contribute a zero solely because a different group has a value in [Patterns](../app/src/main/kotlin/app/guna/tracker/patterns/PatternsViewModel.kt). An untouched visual midpoint isn't a report.
* The [outside plus company rule](../engine/src/guna_engine/incompatibility.py) is an app interpretation. Remove its unsupported assertion of conflict through a reviewed rule change. No implied reassuring “clear” from lack of evidence either. Cover existing rule tests, source labels, frozen historical offers and affected derived records.
* Separate catalogue edits, normal repeats and corrected past facts. Editing the definition of a practice, dish or product must not rewrite prior observations.

## B. Prove a deliberately sparse save

**One shared user experience.** Today, a dated calendar entry, a form, a widget and eventually a notification should agree on what was saved. Keep the existing versioned store as the diary authority. Avoid putting a second permanent journal in preferences or making clinical or analytical validity a prerequisite for memory.

| Situation | What the person sees | What the implementation owes |
|---|---|---|
| Owner saves an observation | “Saved” and the recognisable item, even if most fields are blank | Stable identity, editable history, retrieval, export and restore. No completion badge. |
| Owner stops typing without saving | Resume or Discard | Preserve the existing scratch behaviour. No confirmed event. |
| Watch suggests something or unauthenticated tap was received | A distinct candidate kept private for a decision | No counted event and no modification of confirmed data. |
| Owner adds information | Same event with a fuller description | Historical version preserved. No duplication when repeated, retried or interrupted. |
| Owner records another occurrence | Two separate entries even when identical | Separate IDs and intentional repeats. Deduplicate only retries of the same action. |
| Owner links two records | Reciprocal access with clear relationship | Unlinking a relationship leaves independent facts intact. Retraction cannot leave a misleading active reference. |

**Proposed compatibility strategy.** Preserve strict existing typed contracts initially where their consumers need them. Let a durable, user-authored observation retain the minimum fact and its optional details independently of whether an existing typed reader can use it. Compare extending existing records with an explicit versioned observation representation. Choose the simpler approach that passes both the diary and reader tests. One visible event must never become a pair of parallel, separately editable truths. Do not repurpose an unconfirmed exercise draft or invent a sentinel portion to pass old validation.

Before settling storage, cover the current schema and older backups, stable IDs, source identity, reference validation, change history, typed and sparse edit round-trips, downgrade behaviour, encrypted backup and export parity, restore rollback and stale actions. Keep unknown future payloads readable where possible and reject lossy edits. Reconcile the [catalogue](../data/kinds/entry_kinds.json), [recording map](../data/kinds/recording_map.json), UI requirements, packaged copies, guide and optional intake schema. Public extraction permissions must not expand automatically with local fields.

### B1. First usable journey

1. From Today, deliberately record “I ate” without a name or portion. See a saved meal in Recent and on the correct day. Close the app and reopen it. The entry must still read as a meal and require no follow-up.
2. Find it from the day list and add several names in one go. Try a comma, a line break, a name containing punctuation, two identical servings and text left in the input when saving. Use the same behaviour in Food and Recap. Show how the list was interpreted before a destructive change. Keep a single-item fast path.
3. Describe only serving two as spicier than usual. Reorder, remove and undo another item. Verify the editor, persistent summary, saved detail and later retrieval identify the same serving. Repeating the meal tomorrow must not carry forward that difference or today's symptoms by accident.
4. Add an unlisted later reaction without grading it or naming a cause. Link it deliberately to the meal if wanted, with timing as remembered. Test an ambiguous reaction after two meals. A single confirmed meal reference stays subject to the existing live-reference guard. A vague possibility must not be passed as a definite legacy meal link.
5. Find the reaction when the date is forgotten. Open the meal from the reaction and the reaction from the meal. Correct the time, unlink, retract and restore a backup. Verify no ghost, forced refill, double count or lost detail.

**Exit check.** The same journey must work if the person stops after any one of those saves. Also run it on an existing fully detailed meal. Sparse support must not break a habit the person already likes.

## C. Put the day within reach

Start the visible change with an actual chronological day. Let the person move between Today and a chosen date, enter an earlier event and return to that date. Expose a human-readable time, the detail distinguishing each occurrence, and access to the original entry. Use existing data first. Continue with ongoing states, cross-midnight continuity, independent ratings, optional source layers, weekly overlap and monthly summaries. Keep one time identity underneath all views.

Test the sample day in [the synthesis](recording-research-synthesis.md#3-one-day-worth-opening-again) at 360 dp with larger text, keyboard open and TalkBack. Include simultaneous events, six identical kind labels, several private records, an unknown time, multiple active phases, a late correction and a day with only passive data. Verify a single overnight event can be found on either side of midnight. Confirm minimum touch areas never imply duration.

Add local recall by ordinary words, personal aliases, notes and related context. Provide recently changed independently of event order. The search index must observe version, retraction, visibility and restore rules. Keep search separate from guide search. Distinguish hidden, filtered, unreported and explicitly absent in the places where it matters. A private subject hidden from the day view must not leak through a result snippet.

**Exit check.** Can the person tell what happened before lunch, which serving changed and whether the fan was on during a nap without opening every record? “We don't know whether they overlapped” is a valid answer. A compact readable list takes precedence over chart polish.

## D. Prove the harder relationship on sleep

Treat the person's account and the source record as independent evidence. Start from what has reached Guna. The other research stream determines additional feeds.

1. Save only “unrefreshed” before seeing any device estimate. Return later with no source, one night, two overlapping imports, an updated record, and a later nap. A remembered observation must survive every case.
2. Open that night directly from the day, morning impression or related record. Distinguish what I reported, phone activity, upstream origin, what Guna retained, what was confirmed and which information is unavailable. Do not imply a stage chart exists when stage information was discarded.
3. Test linking a dose or substance originally recorded elsewhere to sleep, then do it in reverse order. The purpose belongs to this occasion. Verify one product with two uses, two distinct products, a dose after midnight, unknown identity and uncertainty about whether it happened.
4. Reconcile without overwriting owners' words. Source revisions, deletion, repeated sync after dismissal, a retracted link target and an import arriving partway through an edit all need explicit outcomes. Do not silently merge by time or copy a rating across candidate sessions.
5. Compare the same event in detail, Morning, Calendar and Pulse. Preserve the subjective-first choice to reveal estimates. Make an explicit later correction possible without relying on a fleeting snackbar.

**Exit check.** It must be possible to answer “what did I say, what came from elsewhere, and what is uncertain?” for a particular night. No queued rating should be lost merely because no sensor event arrived.

## E. Extend by experience, with a stopping point for each

Use the [detail candidates](recording-research-synthesis.md#4-what-deserves-richer-recording) as a menu for later design. Prototype one short path and one rich path per group. Add a specific optional detail only when it helps preserve or retrieve a distinction. A reusable phrase can be a better first choice than a new numeric scale.

| Order | Journey | Acceptance example |
|---|---|---|
| E1 | Bowel, body signs, feeling unwell | Record gas alone, a failed attempt, a later movement of mixed forms and subsequent relief. Search without classifying every movement. No false stool count. |
| E2 | Mood, energy, anxiety, mind, low signs and phases | Save energy alone alongside a note. Capture another state the same day. Later add a phase with an approximate onset. Three reports keep their meanings. An imported history can disagree. |
| E3 | Exercise, intentional practices and suggestions | Record two walks, one of which counts toward a practice. Add segments to one. Record partial action, actual work and recovery. Removing a goal association must not erase the outing. Creation is available from Practices itself. |
| E4 | Circumstances, place and seasons | Record AC and fan together, sunlight through a window and a stay with unknown terrain. Keep perceived comfort independent. A place change can be recorded without precise location. |
| E5 | Beverages, substances and later changes | Record one drink, unknown strength, uncertain amount and a later change. Find it under each relevant subject without counting two consumptions. Verify a one-off personal label never becomes an inferred substance identity. |
| E6 | Company, cravings, desire and private experiences | Record wanting company while alone, laughter outside a conversation, desire without activity and activity without a desire score. Add private detail without partner identity. Check public surfaces before release. |
| E7 | Reflection and review | Capture an unscored suspicion, later reconsider it and optionally make a separate formal prediction. Reach the source records from summaries. Keep charts from treating unreported signs as zero. |

For all groups preserve manual recording, existing valid records, field-level unknowns, time corrections, repeated and linked experiences and local recovery. The ordering is my judgement about dependency and breadth. It is not a clinical ranking.

## F. Notification, privacy and AI boundaries

**Change to the [notification plan](lock-screen-recording-plan.md).** Retain the synthetic S23 test early. Keep the quiet, user-enabled control separate from reminders. Reuse B for trusted writes and recovery. Do not create a queue of obligations for sparse entries. A deliberately saved, authenticated meal is finished even when the old food validator cannot use it. An anonymous locked tap remains unconfirmed. A timestamp alone does not prove a meal. A detection or an AI proposal requires explicit review. The private body route remains useful if the phone cannot keep a changing menu expanded.

Before any real lock-screen write, use synthetic private labels and notes to inspect the collapsed and expanded notification, system history, listener surfaces, watch, widget, task preview, diagnostics and recovery after restore. Verify the off switch, permission loss, repeated taps, stale buttons, price of unlocking and a genuine locked versus merely screen-off trial. Never expose a product name, a dose confirmation, an intimate event or private text through public controls. Do not lift the general prompt or network bans.

**Intake depends on truthful destinations.** After B and D, test the same examples through the disabled-by-default local preview harness. One possible test sentence is “I ate twice. The second serving felt spicier. I might have taken something before sleep. Don't log a dose.” Ambiguity about meals versus servings must survive. No medicine write, inferred identity or invented quantity. Declining every proposal must leave the diary unchanged. The guide and extraction map should agree with the manual experience. A change to local fields must not automatically change what can leave the device. No live provider work in this plan.

## G. Release checks and later decisions

Finish planned implementation first. Use synthetic scenarios during development. Reserve personal walkthroughs for an optional consolidated review once the app is feature-complete.

* **On the least willing day** measure the deliberate actions and forced answers required to save one true thing. Count abandonments and misunderstandings in a short, private walkthrough. No background usage telemetry, reminders or streaks.
* **On the detailed day** verify the distinguishing detail survives navigation, process death, a later edit, template reuse, upgrade and restore. The event is findable in the words used to record it.
* **On return after a gap** verify there is no required clearing of an inbox, no fake absence and no automatic resurfacing of sensitive material. Optional help explains what was saved, its source, why a detail is missing and what retraction retains.
* **For the codebase** run the affected engine and Android tests, then the full project checks from the existing implementation status, including catalogue parity, migrations, backups and phone-size rendering. Require a real device report for keyboard, accessibility, lock-screen and watch behaviours. Label untested cases clearly.
* **For the separate analysis project** hand over an inventory of preserved facts, their precision, missingness, source and link meanings. Do not add scoring, new inference or inferred defaults as side effects of a recording change.
* **Keep open** actual device constraints, useful shortcut order, ambiguous historical mappings, rights to any imported reference content and current external intake qualification. The research disposition in section 7 of the synthesis explains what would justify further work.

## Coverage against the current catalogue

This is a check against omission, not a promise that these 27 identifiers must remain the eventual UI structure.

| Existing kinds | First relevant work |
|---|---|
| `food`, `food_after` | A2, B1, C |
| `sleep`, `medicine_dose` | A1, A2, D |
| `substance`, `effect_check` | D, E5 |
| `bowel`, `body_signs` | E1 |
| `mood_moment`, `phase_rating`, `mind`, `low_signs` | A2, C, E2 |
| `exercise`, `measure_log` | B, E3 |
| `ac_fan`, `fresh_air`, `daylight`, `stay`, `season_mark` | A1, C, E4 |
| `company`, `laughing`, `cravings`, `libido`, `sexual_activity` | E6, F |
| `note`, `hunch`, `hunch_outcome` | B, C, E7 |
