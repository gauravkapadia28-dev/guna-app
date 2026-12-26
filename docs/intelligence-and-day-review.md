# How Guna should learn from a day

**Proposed product direction for review.** This revises the recording plans before any further domain design. It changes neither the installed app nor accepted inference rules. Changes to evidence eligibility need an architecture decision and replay tests first.

## What should improve with use?

Guna should get better at answering four personal questions. What seems to be happening now? What has changed relative to my own comparable days? Which explanations still fit, and what evidence would distinguish them? Which earlier expectations held up, weakened or reversed? An honest “we cannot tell yet” with a specific reason is useful. More entries and more charts do not establish better answers.

The owner's rough expectation is 50% retrospective, 35% watch-assisted, 14% lock screen and 1% live in-app entry. Use that mix to choose the workflows to prototype first. The categories overlap. A watch-detected event corrected the next day from a lock-screen draft can involve three of them. Never add the shares to estimate completeness, weight observations with them or use them as adoption targets.

Keep four distinctions when building a result.

| Question | Example | Consequence |
|---|---|---|
| Where did each fact come from? | Watch interval, personal correction, self-reported quality | Preserve sources per field. Two views of one sleep do not create two nights. |
| When did it happen, and how precisely? | Midday, roughly 15:00, measured interval | Determine which comparisons the fact can support. |
| When did Guna know it? | Detected overnight, revised at noon, confirmed in the evening | Never use later knowledge in an earlier forecast. |
| How was it recorded? | On the card, during day review, through a direct form | Improve access without mistaking interface behaviour for physiology. |

Use existing data first. A precise event time need not mean an immediate report. The gap between event and save does not distinguish a sensor delay from recall. Do not manufacture a missing capture history for old records. If field provenance, recall mode or first capture time needs new durable metadata, specify migration, backup and compatibility separately.

## A day in the proposed interface

### On opening the phone

Open the selected logical day with a date switcher, **Review day**, **Resume drafts** when applicable, a compact **Record now** and a persistent **See my reading** action. Remember an unfinished review and its position without silently opening yesterday as today. Show the date on the save action when editing a past day. Keep direct access to current self-report. A person opening Guna for understanding alone owes it no entry.

The day is one timeline shared by Home, Calendar, notification handoff and later widgets. Include quiet source labels such as “You recorded”, “Watch · review”, “Your draft” and “Corrected”. Group probable overlaps for inspection. Keep the underlying rows distinct until the person decides. Collapse high-frequency measurements into coverage bands with drill-down. Never demand confirmation of every sample. A day with only sensor data still has a usable review surface. A day with none still supports manual reconstruction.

Offer initial self-report without showing a predicted mood or watch's proposed sleep score first. Reveal is always voluntary, even when the person skips self-report. Keep interpretations out of the neutral capture view. Show time anchors on request so they can help recall without leading the answer. No reminders, guilt, completion percentage or inferred missed activities.

### Worked example using fictional observations

| Moment | Phone experience | What the engine may do |
|---|---|---|
| 07:30 | The watch proposes sleep. The person can describe how rested they feel before inspecting the watch estimate. | Use eligible measured signals with coverage. Hold the proposed episode out until confirmed. Never infer restedness. |
| 13:10 | A card selection starts a Meal draft. | Preserve the timestamp for resumption. No confirmed meal or inferred quantity. |
| 21:00 | Review day shows the pending meal beside the morning sleep proposal. The person confirms a corrected wake time and completes the meal with “midday” as the actual precision. | Keep the tap time as capture context. Use the reported time range for analysis. Never count the old draft as another meal. |
| 21:02 | They add coffee remembered around 16:00 and a low-energy period sometime in the afternoon. | Show both in the reconstructed day. If their time ranges overlap, Guna cannot say which came first. |
| 21:03 | They tap See my reading. | Explain which observations qualify, what changed and what remains unresolved. Do not require another form. |
| Next morning | The watch revises that sleep. | Offer Keep mine, Accept revision or Edit estimate inside the app. Preserve the current confirmed account until a decision. A revision must not duplicate a night. |

A useful answer here is “You recalled low energy this afternoon. The timing overlaps your coffee estimate, so I can’t tell which came first.” A follow-up **only inside the review** could be “Do you remember which came first?” Offer Earlier, Later and Unsure with explicit referents. Preserve an answer about order without inventing clock times. Until a supported relation exists, keep it as an annotation. No forced question and no estimated effect from this instance.

### What appears after Reveal

1. **Current picture.** Lead with one supported observation or a useful limit. Keep the user's reported experience, measured signals and inferred state visually separate. A recent recalled state describes then. It cannot silently stand for now.
2. **What changed.** Compare the latest reconstruction against the prior calculation for the same window. Name the changed input, time range and affected finding. “Sleep duration changed after your correction” and “your condition changed” are different claims. Suppress unchanged output. Mark pending computation as pending.
3. **Why this reading.** Show relevant source records, comparable days, missing coverage and plausible alternatives. Let a person inspect a contrary example. Each displayed association needs the eligible count, exclusions, uncertainty and evidence category. Do not compress them into a global confidence percentage.
4. **What Guna learned.** Separate an isolated observation, recurring association, a prediction evaluated later and a registered comparison. Show whether a prior expectation strengthened, weakened or remained unresolved. Give equal prominence to failed expectations. Do not require daily novelty.
5. **Possible next step.** Offer a link to an existing comparison, source correction or already-gated option when relevant. A missing input is never evidence of a missed medicine or meal. No medication changes or automatic experiments. A reading, a recording shortcut and a measure suggestion have different purposes and must remain separate.

### An example of changing its mind

Illustrative copy, using invented counts. The person asks whether an afternoon dip tends to follow later lunches. They start with 20 reviewed days. Four have no energy report in the relevant window and four have only a meal date, leaving 12 days with usable order and timing. Show the 12 and the reasons for the other eight. Compare only reports on the same scale. Define the lunch boundary, outcome window and what counts as a dip before checking later days.

Suppose five of six later lunches and two of six earlier lunches were followed by a dip. A breakdown shows five of the six later lunches followed short nights, versus one of the six earlier lunches. Lead with “Later lunches and short nights occurred together. I can’t separate them yet.” Show the raw counts on expansion, not a causal headline. A tap on either group opens those dates, including counterexamples. No new data collection is required.

With enough future observations, recheck within comparable sleep and routine contexts. If the difference disappears there, say that the earlier association weakened, preserve the earlier evidence and show why. If the groups still do not overlap sufficiently, retain uncertainty. A corrected watch night may change which days are comparable. It cannot convert a past exploratory finding into a prediction. A prospective comparison needs its own eligible design. This example specifies a question for the engine to support, not an existing result.

## Evidence rules to resolve before building

### A verified boundary problem

On the current engine, an in-memory synthetic case used one exact manual phase rating of +1 at 21:00 UTC on January 5, 2026, with default 03:00 rollover. Each run used a fresh store, a simulated save clock, and the earlier-logical-day flag as the Android form would default it. No other entries. The following are actual engine results, not a phone test.

| Saved | Default backfilled | State band as known at 22:00 on Jan 5 | State band at 09:00 on Jan 6 |
|---|---|---|---|
| 21:00 | false | steady | steady |
| Next day 02:59 | false | unknown | steady |
| Next day 03:01 | true | unknown | unknown |

The two late readings correctly remain absent at 22:00. At 09:00 the last two diverge solely because of rollover. See [Android logical day](../app/src/main/kotlin/app/guna/tracker/entry/LogicalDay.kt), [state reader](../engine/src/guna_engine/state_now.py) and [state documentation](../engine/docs/state.md). The same filter exists in [guṇa](../engine/src/guna_engine/gunas.py), [agni](../engine/src/guna_engine/agni.py) and [kṣaya](../engine/src/guna_engine/kshaya.py). This does not establish that both should read steady. It establishes that the reason for accepting or excluding a rating needs to be defensible for the question being answered.

### Replace a single yes/no judgment with a decision per use

Proposal for a new ADR. Keep the existing flag for compatibility. Distinguish old imported phase history, ordinary retrospective reporting, corrections and delayed sensor delivery. The [import restriction](adr/001-engine-app-boundary.md) still applies. Keep calendar grouping separate from inference eligibility. A change of day can change an explicitly day-based target, but not the credibility of a memory by itself.

| Use | Proposed rule |
|---|---|
| Reconstructed history | Include confirmed, current versions at the supported precision. Show unfinished and detected items separately. Never count them in totals. |
| Current state | Use signal-specific freshness, event time and relevance. Preserve abstention when stale. Test inclusion of late manual reports in shadow against existing behaviour before changing live estimates. |
| Timing or sequence | If plausible times support opposite orderings, abstain from the ordering claim. A day-level comparison may still be valid. Audit [target midpoint rules](../engine/src/guna_engine/analysis/targets.py) separately for aggregation versus sequence. |
| Forecast inputs | Use only information available at forecast origin, including the profile and model version. Freeze original distribution, explanation, menu and assignments. |
| Outcome scoring | A later outcome can score an earlier forecast. Append a versioned rescore after correction. Preserve the earlier score. Separate predictions made beforehand from later reconstructions. |
| Personal effect estimates | Respect registration, exposure, chosen outcome and comparison rules. A late report cannot create a prior assignment. Evaluate sensitivity to recall timing and selective logging before promoting claims. |
| Interaction or timing evidence | Apply only verified conditions at adequate precision. Overlapping uncertainties remain unresolved. [Medicine plan](medicine-research-plan.md) applies. |

Keep eligibility rules in the engine, not copied into each screen. Return included and excluded reasons per result, including “recorded later”, “timing too broad”, “not confirmed”, “conflicting sources” and “measurement unavailable”. A saved but ineligible observation should not be explained as “you did not log it”. Reuse [coverage](../engine/docs/coverage.md) for actual gaps. Preserve historical reason codes and compatibility for older clients.

### How personal learning earns trust

- Reuse the [forecast ledger](../engine/src/guna_engine/analysis/ledger.py), [scheduled recomputation](../engine/src/guna_engine/analysis/runner.py), [similar exposures](../engine/docs/similar.md), [monthly claim checks](../engine/docs/monthly.md) and [evidence tiers](adr/004-analysis-engine.md). Start with traceable, deterministic explanations. No new model is justified just to narrate a result.
- Audit effect-check replays. The ledger can construct a forecast after the check exists using an earlier as-of view and the check's elapsed time. Verify what was actually known and issued before calling it an advance prediction. Separate replay evaluation if elapsed time or item selection was unavailable at origin. Do not assume observed outcome leakage without testing.
- Compare candidate methods on the same eligible windows against existing methods and a simple personal baseline. Report coverage and abstentions beside error and calibration. A method that answers only easy days must not win by silence. Stratify by delayed recall, sensor coverage and changes in routine. Keep uncertain or underpowered changes in shadow.
- Inspect whether findings disappear when excluding a heavily reconstructed day, a source change, an unusually dense logging period or a shared exposure. Show confounding and conflicting evidence. Do not convert an association into a cause, a classical prior into a personal fact or a guessed state into a future training label.
- Keep self-reported guṇa and doṣa separate from inferred channels. In future work an explicit personal rating can disagree with the model. Preserve disagreement and assess it independently. Never preselect a feeling from a model that will be evaluated against it.
- Refresh only affected derivations and dependent future windows, preserving the existing append-only history. A correction near midnight can affect the following day. Show when recomputation or slower refitting is still pending. No costly fit should block input.

## What to build and test first

1. **Evidence audit before more fields.** Turn the rollover example into replay fixtures. Cover same-day late, prior-day manual, delayed watch, corrected, imported, imprecise, missing and retracted cases. Make a reader-by-reader table of current and proposed behaviour. Obtain an explicit ADR decision before changing eligibility or scoring.
2. **One end-to-end day.** Prototype a shared day view using [Calendar](../engine/docs/calendar.md), the existing Today and Recap flows, [durable drafts](draft-retention.md) and [watch review](recording-decisions.md). Open the selected day directly. Keep earlier entry available even after a fully logged week. Make manual reconstruction work with zero permissions.
3. **Show the value of one correction.** Trace a corrected sleep and a late observation through the day, one eligible result and a frozen forecast. Verify that the screen distinguishes new evidence from a change in the person's state. Include a case where the right outcome is no change.
4. **Test input quality on the phone.** Compare the current flow and prototype on the same fictional day. Include uncertain time, partial quantity, interrupted entry, duplicate watch proposal, one-handed use, 360 dp, largest text and TalkBack. Require no lost work, wrong units, double counts or invented precision. Compare time, backtracking and corrections alongside whether the person can explain the result. Measure with consent locally during the trial, no telemetry.
5. **Evaluate learning before adapting defaults.** Use held-out later days, source-specific coverage and sensitivity checks. Two weeks can reveal interface problems. It cannot guarantee enough evidence for a personal conclusion. Retain manual control and the simpler method where learning does not help.

**Review checkpoint.** The original question was whether to open with interpretation, neutral reconstruction or an adaptive view. The owner suggested keeping all three available. The current proposal is three stable tabs with a choice of opening tab in Settings. Each deserves a complete design and must work without a check-in, including weeks without manual entries. The adaptive view can change its contents while the tabs stay put. See [UI01–UI04 in the tracker](../TRACKER.md#phone). These notes preserve the discussion and remain open to revision.
