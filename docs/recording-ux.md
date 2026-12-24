# Recording PRD companion · Screen behavior and acceptance

[PRD](recording-prd.md) · [Decision by report](recording-research-decisions.md) · [Design review](recording-design-review.md) · [Checkpoint](recording-handoff.md)

Proposed experience for the Android app at `fdc6077`. These are binding examples for **planning** a packet. They do not enable new writes or change a safety gate. Until a destination can save and retrieve a fact safely, retain the existing valid route. Never ship a control that advertises unsupported behavior. Keep H01 entirely in the engine and its focused tests.

## UX1 · Enter and find

Keep the four destinations in [AppScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt). **Today** starts an entry or opens a day. **Pulse** shows measurements beside reports. **Patterns** explores recorded histories. **More** leads to review, experiments, sources and settings. Keep back navigation and existing widget entry points.

Proposed narrow-phone hierarchy, top to bottom

```text
Today                       Calendar
[Existing safety notice when applicable]
[Record something]            [+ Note]
[Food]       [Sleep]        [All entries]
Morning                          Reveal
[Restedness choices, initially unset]
Check in                         Expand
Today so far                  Open day
  Around 13:00   Meal · B twice
  Morning        Energy · low
Practices                   Add practice
Readings and forecast             Reveal
Today        Pulse        Patterns        More
```

This is reading order, not a fixed-height screen. Let content scroll. Do not reduce text to fit. Keep one visible path to Drafts and Suggestions via More and retain the existing direct access when space allows. Never hide a protective notice behind Reveal. Keep the existing compact return after a gap with Earlier and Recap, no red counters or missed-day summaries. Make Today usable with zero practices and no sensor permission.

- **Record something** opens a scrollable picker. Reuse it for **All entries** and **Add for this day**. Keep the chosen date in the title and in the navigation arguments. Opening or dismissing it writes nothing. Filter local route names and aliases first. “I ate” leads to Food, “walked” to Activity, “gas” to Bowel, “rested” to Morning or Sleep, “felt different” to an observation. Offer “Keep my words” as a note with the original input, by choice. No opaque automatic classifier or remote lookup.
- Group routes under Eating and drinking, Sleep and rest, Feelings and body, Movement and surroundings, Practices, and Notes and reflections. Follow-ups such as After a meal and Hunch outcome explain how to select the parent. If none exists, allow a separate note. No fabricated parent. Keep private subjects behind an explicit private route that can itself be found without showing their names.
- Preserve configured tile order, pins and hidden choices. Keep the existing maximum of six shortcuts, with wrapping. Do not let frequency promote a private subject. An explicitly pinned private shortcut in the unlocked app needs a visibility preview. A hidden shortcut is a layout choice, independent of privacy.
- **Today so far** shows up to five visible occurrences with distinguishing details. For an earlier save show “Saved for [date] · Open day” so the entry remains reachable even outside the limited Recent list. Keep Recently changed separate. On detail return restore the original day and scroll.
- Start in [HomeScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/HomeScreen.kt), [TodayScreen.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt) and [MoreScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/MoreScreen.kt). The current dated picker uses a FlowRow in a plain Column. Exercise its last action at large font and provide scrolling if inaccessible.

## UX2 · Report only what was meant

| State | Display and actions | What persists |
|---|---|---|
| Open, untouched | “Not set” with no selected value. Allow Back. A named occurrence action must say what it saves. | Nothing |
| A value chosen | Show the value and construct-specific anchors, e.g. “Energy · low”. A deliberate midpoint is a value. Clear removes just that answer. | Scratch until Save except explicit immediate actions |
| Blank versus negative | Use “Yes”, “No” and Clear where denials matter. An unselected yes-only chip means unanswered. Offer “Unsure” only for meaningful uncertainty. | Preserve chosen negative, zero and absence distinctly |
| Partial check-in | Save reported fields once the destination supports them. Retain an incomplete unsupported group privately and explicitly say what remains unsaved. Never fill the other half of a pair. | Identify each saved component and allow retry of failed components only |
| Saving | Disable duplicate submit. Keep text and focus. Make progress perceivable without animation. | No success before durable acknowledgement |
| Saved | Persistent inline row with “Open”, “Edit” and accessible Undo. “Add details” is optional. Never say “Complete later”. | Current ID, version and chosen occurrence date |
| Failed or uncertain commit | “Couldn't confirm the save. Try again.” Reconcile the action ID before retrying. Preserve text. | No blind second insert |
| Concurrent change | “This entry changed. Review both versions.” Offer reload with the user's unsaved work recoverable. | No silent overwrite, merge or implicit confirmation |
| Interrupted | On return show “Resume writing” and “Discard” with original date in private context. Keep receipt-based recovery independent of source drafts. | No new occurrence from autosave or navigation |
| Retract | “Remove from current diary? Earlier versions and separate backups can remain.” Provide history and existing supported repair. | Versioned retraction. No claim of permanent erasure |

Keep the visible Save for the **active** form within reach above the keyboard, including an expanded note. Do not move a check-in Save into a different form's action bar. Do not promote a cancelled zero preset to a report. For an explicit bulk preset preview every affected field and preserve existing answers unless chosen. If a deliberate check-in creates several entries, show the count and per-entry results together. Use an explicit group identifier only after design review. Simultaneous timestamps alone prove no grouping.

## UX3 · Food, variation and follow-up

1. **Food** opens the existing fast editor. Offer **I ate now** only in the present context with no conflicting time or entered details. It performs the named save. On a selected past date use “Save meal for [date]” with the known time precision shown. Never replace text or selected time by using the shortcut. Keep normal entry and Recap.
2. Offer one line for a name or list. For a single ordinary name, IME Done accepts it once. Save consumes pending text exactly once. For commas or newlines show the proposed split before mutating the list. For `A, B` followed by another line `B`, offer “Add 3 items”, “Keep as one” and “Edit text”. Keep duplicates. Trim edge whitespace without altering script, internal spaces or punctuation. Whitespace alone adds nothing. A selected existing label containing a comma is one label. No automatic replacement or silent truncation at limits.
3. Display “B · serving 1” and “B · serving 2” with accessible actions Edit, Duplicate, Move and Remove. Use stable keys, recomputing display ordinals only. Duplicating copies the name by default. Editing “This serving” cannot change “Whole meal”. “Spicier than usual”, “Spicy”, “Hot temperature” and Clear record different answers. Show the chosen scope before deleting or changing an annotated item. Undo restores key, order and annotation.
4. Retrieval example — “Meal · A, B twice · second B spicier than usual”. Keep portion unknown. Where a row wraps, preserve the differentiating detail in accessible text and detail. Suggestions label the basis, such as “Used before” or “Saved recipe”. A spelling match never silently substitutes a template. Repeat previews copied fields and creates a separate occurrence.
5. From saved detail offer “How did it sit?” and “Add observation”. The first starts a supported typed follow-up. The second keeps arbitrary wording with its own time. A list of possible meals shows occurrence time and distinguishing detail. Offer “Keep separate”. A possible link stays explicitly tentative. Removing it preserves the words and time. A private reaction never appears on a public meal card.

See PRD M1–M9 for process death, retries and stale edits. Start with [Food.kt](../app/src/main/kotlin/app/guna/tracker/entry/Food.kt) and [DetailViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/DetailViewModel.kt). Reuse the key and annotation controls already present.

## UX4 · One day and one night

**Day list.** Show date, Today, Add, active filters and access to private entries. Use labeled sections for ongoing as last reported, timed entries, approximate parts, relative observations and time unknown. Keep time bounds visible. Avoid inventing order when windows intersect. A known relative child can sit below its parent with “After lunch · time unknown”. Unlinking must not assign a clock time. A dated event whose start is unknown stays distinct from a marker with a known capture time.

**Test day.** With rollover 03:00, record sleep 23:00–07:00, an independent morning impression, “Energy low”, six meals including two identically named servings, a concurrent walk and daylight, a fan at some point in the evening and a private note. A 02:59 entry stays on the previous logical day. A 03:00 point opens the next. Calendar counts the sleep once and opens its ID from both days. A 03:00 end produces no continuation on the new day. “Around 13:00” is a point with a tap target. “Fan sometime in evening” does not color a five-hour band. Show “Overlap unknown” where justified.

**Month and week.** A day may read “Meals ×6” even when only one kind fits. Show continuation separately from counts. A blank square cannot imply symptom-free, skipped or neutral. The week can compare only known intervals at scale. Both route to the same list. Keep private indicators, counts and snippets out of filtered output.

**Search.** Separate “Find in diary” from “Search Guide” and the action picker. Use the current visible version, owner wording and deliberate aliases. Search results show event time, distinguishing text and why matched. Recently changed sorts by version logging time. Use “No matching entries in this range” with an explicit filter-reset action. Unsupported filters say “Unavailable for these records”. Never silently turn Travel into every stay or Illness into every symptom. Back restores query, range, filters and scroll only within the same allowed visibility context.

**Morning.** Before reveal show the person's rating control and a neutral Reveal action. The default proposed D1 save is a standalone report even with one pending source. Revealing alone neither confirms a source nor saves anything. After save, offer “Link to sleep” and “Leave separate”. Compare candidates with source, original date, local range and confirmation state. A pending candidate is explicitly reviewed before it counts. Whole-night impressions across split sessions remain one report. One selection must not copy a rating into all sessions. Allow changing the link after restart.

**Sleep detail.** Order “What I reported”, “Received records”, “Phone activity” and “How these compare”. Show the retained information only. Distinguish no access, source unavailable, no records, uncertain times and no observed phone events. Keep unknown awakenings distinct from reported zero. Proposed phone bouts have no effect before explicit use. In Pulse separate the main interval from nap and independent reports, each opening its own ID. Never reveal a paused chart through a new row or a detail link.

**Proposed review screen.** After Reveal, offer “Review last night’s sleep”. Compare watch and corrected times, show conflicts with existing wake periods and preview the change before saving. Keep unsaved edits on conflict and offer Undo after success. See the [watch correction plan](recording-watch-corrections.md).

## UX5 · Practices, activity and other experiences

Keep **Practices** as the everyday label on Today and in More. Preserve the Habits route and recognize “habit” in search. Make **Add practice** visible with zero or many practices. A person can log one action without first creating a goal. Offer an optional schedule, cue, first step and fallback only in setup. Display friendly action names. Keep raw measure identifiers in implementation details. Never widen the eligible catalogue.

- Separate the day decision Done, Not done, Skipped and Clear from the stream of actual sessions. Provide “Log another” for a repeat and “Count this toward…” for an existing action. Show which practice receives the association. A second practice linked to the same catalogue measure stays independent. Declining an offer, changing a goal or unlinking cannot erase the walk. Preserve assignment and response history.
- A partial walk may include a rest, a hill and a later observation. Segment type, duration and effort are optional independently. A template never supplies completed work. Accept an explicit failed attempt with zero repetitions, a timed hold, and unknown remaining work without conflating them.
- For every E journey keep a short path and a richer path. Start with a simple named action or owner wording. Offer optional detail in context after the first save. Preserve historical labels in search even if the new label changes.

| Journey | Short path | Expand only on request | Negative test |
|---|---|---|---|
| E1 | “Gas”, “Tried”, “Felt better” | Location, urge, deferral, passage, mixed forms, relief, impact and later change | An attempt alone adds no movement or stool type |
| E2 | “Low energy” or one feeling | Coexisting feelings, effort, focus, functioning, day impression, approximate phase and subsequent change | No inferred mood, steady day or reconstructed daily phase |
| E3 | “Walked” or named action | Sessions, plan versus work, distance, segments, sets, rests, changed effort and recovery | One linked walk stays one outing |
| E4 | “Fan on”, “Away” or daylight | Concurrent AC, intermittence, sensation, preference, ventilation, familiarity, optional terrain and lived season | No implied all-evening exposure, GPS or adaptation |
| E5 | Private name or “Felt different” | Mixture, approximate amount, actual unit, strength, route, intended purpose and later changes | Never infer a dose or identity from a serving or alias |
| E6 | “Wanted quiet”, laughter or private activity | Actual company, desired contact, changing wish, comfort, welcome or unwanted feeling, experience and afterwards | No partner identity, required score, implied desire or default public shortcut |
| E7 | One sentence or “Maybe related” | Dated reflection, possible links, later revision, deliberate separate formal prediction | No forced probability, auto-judgment or unsolicited resurfacing |

## UX6 · Review without losing the record

| Surface | Required drill-down and failure case |
|---|---|
| Pulse | Date opens raw value, band, units, baseline sample count, exclusions and source entries. An excluded reading remains inspectable. Explain when pausing display leaves collection active. |
| Patterns | Keep available signs readable when either required family is absent. Withhold an unsupported triangle. A real zero remains a report. Provide an equivalent labeled list for chart points. |
| Last time I… | Explain date range and source filter. Remove or explicitly disable unsupported Travel and Illness queries until there is a defensible mapping. Do not label a failed query “Never”. |
| Weekly review | User-initiated. Include recognizable entries, days and changes, optional coverage and an optional note. No score, mandatory backlog or unexplained resurfacing. |
| Earlier times like this and Similar meals & spice | Explain the matching field, denominator and missing follow-ups. Open actual examples. “Followed by” does not establish cause. |
| Hunches, Hypothesis Lab and Comparisons | Keep a private informal thought distinct from a frozen forecast, an assigned action, a report of execution and its outcome. Preserve sample requirements and unjudgeable results. |
| Suggestions, forecasts, warnings and claims | “Why am I seeing this?” opens source, app interpretation, known and missing inputs, relevant date and evidence count where available. Distinguish historical frozen state from a corrected record. Keep protective warnings visible. |

## UX7 · Privacy, sources and explanation

- Distinguish “My report”, “Received from …”, “Textual source”, “Guna interpretation” and “My recorded evidence”. A classical claim needs work, edition, section, passage, translation or commentary layer, scope and unresolved caveat. Use owner wording alone if verification is absent. Never imply that an observation requires textual support.
- Use separate controls for hiding a tile, restricting an entry and pausing measurement display. Hide private content before building snippets, counts, suggestions, accessibility descriptions, linked previews and recents. Access private records deliberately through a neutral private route. Preserve the stricter visibility where a relationship crosses a boundary. Leaving private mode clears sensitive results and navigation previews. Do not invent an authentication guarantee the app does not provide.
- Health Connect and phone signals show permission, freshness, actual coverage and source separately. “No permission” is distinct from “No records in this range”. Keep access management and recovery reachable. No inferred supportive conversation from a call or sleep from silence.
- Explain before export, restore or retraction what happens to current entries, earlier versions, separate backups and unfinished work. Current scratch is outside database backup and export. A personal pack supplies reference information. A backup can replace stored data. An export is a separate file. Make unsuccessful restore and continued access to the original explicit.
- Guide search uses terms visible in the app and common alternate phrasing. Contextual help returns to the same editor without losing input. Describe each action's actual save threshold, omitted information, source, correction route and privacy consequences. Update Guide, map and generated parity together.

## UX8 · Evidence required for UI completion

During implementation use automated checks and synthetic fixtures. Simulate two weeks away with a fixed clock. Defer personal walkthroughs and feedback to one optional review after feature completion. Keep outstanding hardware checks on the release checklist without blocking unrelated implementation.

Retain [Theme.kt](../app/src/main/kotlin/app/guna/tracker/ui/Theme.kt) Material typography and earth-tone light, dark and pure-black themes. Prefer a single scrolling content area, 16 dp page insets, 8 dp spacing between related controls and at least 48 dp action targets. Let long labels wrap or stack. Never ellipsize a critical distinction. Avoid relying on color, gesture, sound or time-limited text alone. Respect reduced motion and haptics settings.

1. Render 360 dp light and dark, a narrower 320 dp stress case, enlarged text up to 2× and a long mixed-script label. Verify wrapping, the final picker option, no overlap with navigation or keyboard, and action reachability. Check existing `RecordingUiBaselineTest` and targeted ViewModel tests. A render alone cannot certify a physical keyboard or TalkBack.
2. On a phone, use one hand, TalkBack and a real keyboard. Check traversal, selected and unset announcements, descriptive serving actions, error focus, accessible Undo and persistent recovery after restart. Record deliberate taps and forced answers separately. Target one named save after opening Food and zero forced detail answers. Compare existing shortcut timings against the [habit spec](habit-tracking-spec.md). Never cut review steps for sensitive actions to meet a tap target.
3. Use a unique synthetic private phrase. Check Today, All, Recent, Calendar, search, cross-links, widget, notification history, watch, task preview, copied diagnostics and backup recovery. Test stale controls after changing visibility, revoking permission and restoring a backup. Record only pass/fail and the surface. A leak blocks that surface.
4. At the optional final review, run three walkthroughs — smallest possible save, rich correction after restart, return after two weeks away. Record confusion, abandoned steps and the route back to the entry. No background telemetry. Repeat the minimum journey with all optional sources disabled. Mark untested hardware cases pending.
