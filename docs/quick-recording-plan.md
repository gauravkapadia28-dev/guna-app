# Quick recording across Guna

Pre-release plan 3. Follow [How Guna should learn from a day](intelligence-and-day-review.md) for the product direction and evidence rules. Extends [grouped recording](lock-screen-grouped-actions.md) and [draft retention](draft-retention.md). Proposed defaults below are for usability testing. No feature requires sending usage data off the phone.

## 1. Retrospective recording

Treat reconstruction as the normal phone workflow. Replace the gap-dependent Earlier entry point with an always-reachable day review. In HomeScreen.kt route Open day to Screen.CalendarDay(date) for the selected day. Reuse Calendar and Recap components to avoid making people visit a month grid or move between unrelated editors. Keep recording now a single tap away. Make the current interpretation accessible independently via Reveal. Keep the person's report free of model predictions while entering it.

**Example.** At 21:00 you remember lunch sometime around midday, a walk after lunch and coffee at about 16:00. You remember neither how long you walked nor how much coffee you drank. Open Today → Add earlier, select today and add the three observations. Choose Midday for the meal, keep “after lunch” as a note on the walk, and choose Around 16:00 for the coffee. If the walk requires a time and you cannot supply one, keep it as a draft. Never turn list order into clock times or an uncertain relationship into a confirmed link.

### Reconstruct a day

1. Enter from Home, Today, a Calendar day, an existing draft or the time control of any compatible form. Offer Today, Yesterday and Choose date. Always show the actual date. A known day is required to confirm an event. Preserve an unresolved time in the draft. Resume the previous scroll position after each save and keep Add another above the keyboard.
2. Show a chronological strip of confirmed events for orientation, with unconfirmed watch suggestions and personal drafts visibly separate. Show uncertain ranges as ranges. Put date-only items in their own section. Do not infer that empty time was free or that anything was missed.
3. Tap a gap or Add earlier to open a short entry form. The chosen day carries forward. A gap is only a visual cue. Do not assign its midpoint or assume duration. Allow several unfinished rows. Reordering the working list changes no event time.
4. Offer a nearby confirmed event as a memory aid. “I remember it followed lunch” stays an annotation unless the user supplies a supported time. A specified offset from an exact anchor can preview a proposed clock time for explicit confirmation. No moving links, guessed offsets or exact results from approximate anchors. Uncertain meal associations have a separate future plan.
5. Before Save, show the event date, precision, missing details and any possible duplicate. Compare compatible kinds with overlapping times or the same date for date-only records. Offer View existing, Edit existing or Save separately. Never merge by proximity. Dismissing the warning leaves the draft. Save rows independently with per-row receipts. A failed row stays editable while successful ones become timeline entries.
6. Show “Recorded now for [date]” with Open day. Keep occurred time distinct from engine log time. Respect the configured logical-day rollover and earlier-day backfill override in FormViewModel. Do not silently classify every late same-day entry as backfilled. Preserve existing analysis eligibility, as-of queries and frozen forecasts.

### Time controls

| Need | Interaction | Stored meaning |
|---|---|---|
| Happening now | Tap Now | Capture the selected instant and zone immediately. Show the resolved time on resume. |
| A little earlier | 5, 15, 30 or 60 minutes ago, or custom | Calculate from one displayed reference instant. Preview date and time. Default to Around where supported, with an explicit Exact option. |
| Known clock time | Tap clock, enter digits or use picker | Exact local date, time and zone after validation |
| Rough time | Around or Morning, Midday, Evening, Night | Preserve existing ±15-minute window or part-of-day bounds. Never convert to elapsed duration. |
| Only the date | Date only where the kind allows it | Existing date-only meal path. For unsupported kinds retain a draft or offer a dated note. |
| Event took time | Start and end, or start plus explicit duration | Preview both dates and actual elapsed time. Derive an endpoint only for compatible kinds and with confirmation. |

- Show a short row first and a full editor on tap. Relative actions use the actual current instant, never an arbitrary selected historical day. On a past day prefer day parts and clock entry. If an offset crosses midnight, show the resulting date before accepting.
- Preserve the chosen instant, zone, offset, original precision and time anchor across drafts. An explicit Now differs from an untouched form default. The existing Now resolves at save. For new quick routes materialize the choice on tap. For untouched drafts show a time choice on resume instead of silently assigning the reopening time.
- Handle overnight intervals via the existing end-date convention in When.kt. Require explicit disambiguation for repeated local times. Reject nonexistent times with an editable explanation. Preserve supported interval precision rules. If an approximate interval is too short for today's validator, offer a note or a draft without forcing false precision.
- **Acceptance:** selecting 15 minutes ago at 00:05 shows the preceding date at 23:50. Reopening the next morning preserves it. Test a nonzero rollover, travel, daylight-saving changes, repeated taps, partial intervals, future input and an entry that crosses a day boundary.

## 2. Faster quantity selection

Use the existing field definition for each kind. A quantity control never changes the meaning of a field just to share a widget.

| Field family | Fast path | Guard |
|---|---|---|
| Counts | Whole-number steps, keypad and explicit presets | A blank stays blank. Validate whether zero is meaningful. |
| Measured amounts | Unit-specific chips, decimal keypad and small plus/minus steps | Unit remains visible. Preserve exact typed decimals. Never assume a container size. |
| Household measures | Half, one, one and a half, two where supported | A cup stays a cup unless an explicit conversion is defined. No inferred caffeine or nutrient amount. |
| Food portions | Existing relative portion words and optional text | “Usual” requires a selection. Never invent grams. |
| Time spent | Minutes, hours and minutes, or interval | Show the resolved duration. Do not count a day part as activity time. |
| Strength and concentration | Numerator plus unit and denominator | Keep separate from amount consumed. No learned or default medicine dose. |

**Interaction.** Open blank with the last compatible unit offered visibly. Show up to three relevant chips plus Custom. Selecting a chip replaces the amount, never increments it. Only explicit plus/minus actions accumulate. Allow a selected estimate to be cleared without deleting the record. Persist unfinished text such as “1.” as draft text. Show validation inline. Treat unknown, explicit zero and approximate descriptions separately.

**Phone design to prototype.** Keep the day and event in view while editing a single inline amount row. Tapping the amount opens a thumb-reachable sheet. Put the number beside a labelled unit control, with a plain-language preview above the fixed save action. Show the most useful choices without opening a keyboard. Custom opens a decimal keypad. Preserve field focus when switching units and restore the previous scroll position after closing. Use at least 48 dp touch targets, labels with values and units spoken together, and wrapping instead of shrinking text. No swipe-only affordance. Back returns to the same draft.

**Example.** At 21:00 reconstructing a 16:00 coffee, choose “½ cup” in one tap or leave the amount unknown. The preview reads “Around 16:00 · Coffee · ½ cup”. A prior 250 mL entry does not define this cup. Changing to mL asks for a measured amount or a known container conversion. If a user saves a named container size, show its equivalent before use, keep that size with the saved occurrence and never change old records when editing the preset. Keep “I don't know” as accessible as the common choices. If the kind requires an amount, preserve a draft instead of requiring a guess.

**Unit changes.** For an exact supported conversion, show the preview and let the person choose Convert or Re-enter. For example, 250 mL → 0.25 L. For cups → mL, keep the original until a verified container size or a new amount is supplied. Never silently reinterpret the number. Retain the original entry if the user cancels. Use decimal arithmetic and validate the resulting engine payload before saving.

**Acceptance.** Test fractions, locale decimal separators, large text, zero, negative and excessive amounts, unit switching, partial input, repeated presses and unknown values. Reuse the regression cases in [repeat and vary](recording-repeat-vary-expansion.md). No automatic strength, effort, portion or duration from history.

## 3. Context-aware shortcuts

The aim is to shorten the path to an editor. Suggestions never claim something occurred. Keep these separate from Guna's health recommendations.

**Settings.** Choose Fixed, Learned or Mixed separately for in-app and lock-screen shortcuts. Preview Home and each group. Pin, hide, reset learned rankings or switch learning off. Fixed ignores history. Learned fills eligible slots. Mixed preserves manual positions and learns only the remainder. Always offer the full group through the card tap.

**Separate three decisions.**

1. **Resume work.** A known unfinished draft or pending watch correction has an explicit route in the private review. Show it regardless of shortcut popularity. Neither is a confirmed fact.
2. **Choose an editor.** Rank eligible shortcuts by actual navigation needs in this context. Keep live card use, unlocked live entry and reconstruction separate. Within reconstruction use the selected event period, if known. A meal entered at night for midday is evidence about the midday editor during review. It is not a preference for a nighttime meal shortcut. Repeated watch samples never vote for an editor.
3. **Understand the person.** The engine evaluates confirmed observations, measured coverage and personal outcomes. No shortcut impression, tap or abandoned form is evidence of a person's state or the effect of an action. Never feed a predicted answer back as a confirmed observation.

**Candidate policy to evaluate.** Replace the previous hand-weighted frequency score with a comparison against the fixed layout. Begin with fixed choices and explicit pins. On-device only, count distinct completed sessions where someone sought an eligible editor via the full picker even though a shorter path could have helped. Compare expected steps saved for the proposed candidate and the displaced shortcut, including detours, reversals and accidental choices. Group all paths by canonical action ID. Do not reward a button just because it was displayed. With little evidence or a tie keep the stable order. Let the user see an explanation such as “You often open this from the full list while reviewing afternoons”. Keep only bounded local aggregates and a reset boundary. Never log typed content. Check feasibility and privacy before adding persistence.

**Evaluation.** Replay later sessions using only prior usage. Check time to the intended form, wrong selections and how often the full picker is still needed. A replay can estimate path length but cannot establish what a different layout would have caused. Test actual use against the fixed layout before adopting an adaptive default. Keep the full Body group available, including Exercise, however the shortlist ranks.

**Stability and privacy.** Recompute locally when opening a new recording session. Freeze a visible card and its action meanings until the session ends. No background timer. Reorder at most once per logical day unless settings change. Never learn sensitive shortcuts or reveal private activity, medicine information or personal labels. Exclude a route from the lock screen unless explicitly allowed there. Do not change the meaning of an opaque letter. Explain rankings only in the unlocked app. Reset clears learned state and sets a fresh learning start date so old history cannot instantly repopulate it.

**Acceptance.** Compare against fixed shortcuts with synthetic morning/evening, sparse, alternating and changing routines. Verify no surprise changes mid-flow. Test an empty profile, all slots pinned, deleted history, a reset, hidden kinds, a changed zone and a repeated session. Evaluate taps to the target and accidental selections during the phone trial before choosing defaults.

## 4. Drafts are the shared foundation

Implement [draft retention](draft-retention.md) before expanding entry points. Every path uses one draft ID per intended occurrence. Maintain separate IDs for a repeated event, two simultaneous meals or a template copy. A lock-screen handoff, reopening from Calendar and continuing the same activity all reuse the existing ID.

- Persist type, original event time and precision, selected units, raw input, nested rows, route and revision. The selected event day stays fixed while the person changes screens. Changing it explicitly updates the duplicate preview and backfill calculation.
- Allow several related drafts in a reconstruction session. A group ID only organises work. It never establishes causality or a confirmed diary link. Never delete sibling drafts when one finishes. An intentional group deletion must identify every affected draft and require confirmation.
- On interruption, restore at the last edited field. Keep an unfinished interval open without inventing its end. Resume and ask for the actual end time. Never use time spent away from Guna as activity duration.
- All saves use the ordinary validator and idempotent receipt. Drafts stay out of analysis, learning, suggestions and export. No cleanup timer. Only durable completion or authenticated deliberate deletion retires a draft.

## 5. Smaller accelerators

| Feature | Behaviour | Regression check |
|---|---|---|
| Favourites | Pin an editor or named template. Allow manual order and separate lock-screen eligibility. | Changing pins never alters existing drafts. |
| Repeat | Extend the current recent-meal action with a per-kind allowlist of reusable fields. Preview copied values. | Fresh identity and time. Never repeat taken/skipped status, linked IDs, symptoms, ratings or completed sets automatically. |
| Repeat with changes | Open the copy as a draft with editable fields and highlight changed details. | Original and template stay untouched. |
| Templates | Explicitly save a meal composition or workout structure. Version edits. | A planned workout is not a completed set. Deleting a template preserves its drafts. |
| Related events | Add another row from the same session. Offer the prior time for explicit reuse. | Independent times, validation, storage and retry. No implicit meal association. |
| Continue | Surface unfinished activities and check-ins privately by time and kind. | Resume restores the original draft. Start new keeps the old one. |

## 6. Build packets

1. Audit draft coverage and implement durable multi-draft persistence and receipts. Test killed processes and conflicts across all editors.
2. Extend When.kt, WhenControl.kt, LogicalDay.kt and FormViewModel.kt with anchored quick times. Build the day reconstruction flow through Calendar and Today. Verify engine time semantics before adding shortcuts.
3. Build shared quantity controls with per-kind adapters. Test engine round trips before applying across forms.
4. Add manual pins, safe repeat, template copies, related rows and continuation. Reuse existing recent-meal and draft paths.
5. Add a pure local ranking function and settings preview. Integrate in-app first, then the notification after the real phone trial. Verify that disabling learning reproduces the fixed order.
6. Run one end-to-end trial reconstructing an interrupted day across the phone card, app and Calendar, including an uncertain time, a duplicate, a unit change and an intentional deletion. Record each discrepancy before release.
