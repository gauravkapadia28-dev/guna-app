# Guna · First pass

73 of 73 cards included

IDs follow the files. Page references are PDF pages. CHECK means incomplete evidence. Reserve bullets stay in Cards/ID.md. These are report claims, not verified facts.

## U01a Low-Effort Diary Optional Recording · reserve

- No reviewed Android diary documents permanent blankness for meal-without-portion, walk-without-effort and symptom-without-severity while also guaranteeing local-only storage; blank-field save behaviour (null, blocked, silent 0) is rarely specified. [p1]
- Two documented models: direct capture (AteMate photo completes the entry; Daylio two taps — mood then activity) versus draft-then-Accept/Discard (FitHelix, Anfold). [p1] [p7]
- Draft risk: the entry waits unfinished and can be abandoned, or its auto-filled ingredients and effort approved unnoticed. [p7-8]
- Documented permanently optional fields are notes, photos, tags; no symptom tracker documents saving a null severity, and Daylio never states an activity saves without a mood. [p6-7]

## U01b Private Android Diary Comparison · reserve

- No public spec or app named Guna exists; "guna" in listings is Malay/Indonesian for "use", so Guna rules here are inference from comparable tools. [p1] [p10]
- Separate occurred_at, created_at and updated_at from background draft_saved_at; Markor rejects interval autosave because it pollutes modification timestamps. [p2] [p4]
- Drafts belong to the user and must survive process death: full text locally, only draft_id and cursor in saved UI state. [p1-2] [p4]
- Detected events are a separate tentative state — dismissible, deduplicated, kept outside confirmed prose. [p5-6]
- A draft resumed after midnight stays on its original date. [p2]
- Four duplicate pathways: interrupted sync merges, manual duplicate, retried confirmation, multi-entry import. [p4-5]

## U02a Personal Tracker Logging Discovery Comparison · reserve

- Four documented homes for an unfamiliar experience: bucketed sections (Bearable), sentence routing (Guava), flat mood-plus-activity with optional note (Daylio), inline tokens (Nomie #tracker, @person, +context). [p1] [p3]
- Friction comes from overlapping categories and setup, not tap count: Bearable ships disambiguation guides, yet a blogger deleted it on first try. [p1] [p4]
- Search doubles as a logging aid: Bearable's search appears only in setup menus; universal search is a roadmap request (77 votes). [p2] [p5]
- One episode splits across nutrition and symptom modules (Bearable, Guava); Daylio and Nomie keep it in one text. [p5-6]
- Evidence is vendor docs, repositories and community posts; no independent usability study found. [p7]

## U02b Android Tracker Quick-Entry Patterns · reserve

- No single surface maximizes speed, predictability, rare actions and privacy: widgets cut taps but show labels on the unlocked screen and break when OEM battery managers sleep the app. [p1] [p7]
- Android caps launcher shortcuts near four and the launcher can read their metadata, so docs advise neutral shortcut, widget and notification wording. [p6-7]
- Dynamic recency reordering loses spatial stability: shortcuts vanish on device restore and go stale after 30 days. [p6] [p8]
- Lapsed use is ordinary: four lapse types; month-long lapses often never resume, and returning brings guilt and self-blame. [p8]
- Caveat: no empirical entry-speed or exposure comparison exists; Epstein et al. studied activity, finance and location trackers. [p9]

## U05 Low-Effort Log Data Models · reserve

- Fault line: an entry as immutable snapshot versus a live reference to a mutable definition; four documented policies for older entries, from snapshot isolation to destructive cascade. [p1] [p7]
- Destructive cases: Loop frequency edits re-evaluate all past history; FitNotes deletes history on exercise-type change or category delete; Hevy blocks type edit. [p4] [p7]
- One-day exceptions leak into defaults: Strong prompts to update the template after a skipped set (a "known issue"); Hevy Pinned notes repeat on every future workout. [p9-10]
- Short aliases collapse items: MyNetDiary's "milk" display name; the same pinned weight means 100, 50 or 25 lbs by pulley ratio. [p8-9]
- Caveat: evidence is partly Reddit replies and blogs; no Guna artifact exists. [p12-13]

## U06 Offline Help vs Contextual Guidance · reserve

- Search and contextual help are complementary: search demands a query in the app's own vocabulary; contextual cues need no navigation but break on touchscreens when ported from hover. [p1-2]
- "Saved" hides distinct states: Obsidian snapshots keep 7 days locally and never sync, Sync history 1 or 12 months, Joplin revisions 90 days; syncing is not backup. [p3]
- Material guidance pairs auto-dismissing notices with an inline state change ("Save" to "Saved") and says actionable snackbars should not auto-dismiss. [p3-4]
- Privacy notices have six timings; a delay between notice and decision cancels its effect, so just-in-time belongs at export or sync. [p4]
- Caveat: NNGroup's primary articles were inaccessible; no controlled usability benchmark exists. [p6]

## U07 Personal Diary Experience Gaps · reserve

- Structured tools favour discrete, productive or problem-focused events, so low-key positive, uneventful and ambiguous days go under-recorded. [p1]
- Twelve lost experiences include relieved refusal, averted dread, infra-ordinary anchors, quiet continuity, invisible upkeep, unuttered words, post-hoc meaning shifts. [p10-12]
- Only Group A (infra-ordinary, quiet continuity) is a core fit: low sensitivity, one word or tap; B and C terse, opt-in; blank days valid. [p13-14]
- Value erodes when a prompt demands explanation; vagueness protects rather than omits. [p13] [p15]
- Context can identify a third party after names are removed; one E2E diary leaves dates, moods, tags and coordinates in cleartext. [p9] [p15]
- Caveat: no study covers unpaid minimal Android diaries; some compliance figures are second-hand. [p15-16]

## T01a Diary Temporal Representation Conventions · reserve

- Outer containment windows (`sometime within`, CIDOC P82 / TEI `notBefore`–`notAfter`) differ from elapsed intervals (`ongoing throughout`, P81 / `from`–`to`); encoding "sometime this evening" as 18:00–21:00 fabricates duration. [p1] [p4] [p9-11]
- "I slept around 1 pm" carries coarse granularity and onset-vs-state ambiguity; padding to `13:00:00`, default spans, or ±100% hard boxes invents precision. [p1] [p9-11]
- Keep immutable `recorded_at` (RFC 9557 zoned instant) separate from optional `event_time` (`untimed`, `exact_point`, `approx_point`, `window`, `elapsed_interval`), keeping day-period tokens symbolic. [p12] [p14-16]
- No direct trial of this diary design. Stone et al. reported 90% claimed compliance overall and 92% on unopened days. Different denominators. [p7] [p14]

## T01b Longitudinal Diary Temporal Models · reserve

- Never overload `(start, end)` for ongoing states, interrupted sessions, recurrence, and summaries; separate valid time, transaction time, zone semantics, and certainty. [p1-3]
- Split `ongoing` (`start/..`) from `unknown end` (`start/`); store interrupted sessions as separate closed segments under one parent. [p2-3]
- Use four-valued absence (present, skipped, unknown, tracking suspended); paused tracking looks like paused activity in raw logs (Epstein et al.). [p11-12]
- Anchor travel spans to dual `(UTC, IANA ZoneId)` endpoints; Health Connect rejects null `endTime` and drops DST via numeric `ZoneOffset`. [p3] [p8] [p11]
- Caveat: no trial tests EDTF-style intervals in mobile diaries; Steadyline, Altss, and issue threads are non-peer-reviewed. [p11]

## T02 Diary Observation State Semantics · reserve

- Six distinct statements sit behind a blank: unanswered, unknown, not applicable, explicitly absent, zero and uncertain; standards separate them and common mobile patterns collapse them. [p1]
- Standards collide at the edges: FHIR nests not-asked and asked-declined under unknown, Loop folds unanswered into unknown (-1), and "NA" means not applicable in HL7 v3 but no answer in some archives. [p6]
- Yes-only chips leave blank unable to mean "no", yet yes/no pairs raise endorsement and take 2.5x longer; acquiescence still inflates "yes". [p6] [p8]
- Prefilled defaults shift answers strongly (d = 0.68 across 58 studies), and untouched sliders fabricate a neutral midpoint. [p7]
- Caveat: evidence is largely from surveys, with heterogeneous default effects including null results. [p11]

## T03a Multi-Category Diary Representation Models · reserve

- Occurrence containers (Day One, Nomie, Logseq, Bullet Journal) keep multi-facet events unified and separate repeats; facet grids (Bearable 6-h buckets, Loop) collide on repeats. [p1-2] [p7-8]
- Decouple planned-practice status from observed facts: Daylio forces removing an activity to untick its Goal; Bullet Journal strikethrough and Loop `Skip` retract honestly. [p3] [p6] [p9-10] [p12]
- Archive/hide categories by default: user reports show Daylio deletes history (90 records lost), Day One Android leaves Trash ghost tags, and Nomie renames bug. [p3-5] [p9]
- Caveat: deletion/rename quirks come from community forums; Abtahi et al. (n=18) found 9/18 felt negativity and 3 called trackers "a physical record of my failure." [p11-12]

## T03b Retrospective Journaling Under Uncertainty · reserve

- No surveyed paradigm combines low-tap mobile capture with clean separation of four epistemic states: sequence, explicit association, suspected explanation, and unresolved alternatives. [p1-3]
- Trigger-focused logs promote hasty conclusions and frustration (Jerónimo et al., CHI 2026, n=23; Schroeder et al., DIS 2018); keep neutral prior context separate from hunches and unranked alternatives. [p2] [p8-9]
- Granularity governs sequence (Bearable 6-h buckets blur 12:15 meal vs 13:00 discomfort); cardinality governs honesty (Signal quote-reply allows one target; Obsidian/Logseq allow multi-target links with syntax friction). [p4] [p6-8]
- Caveat: no controlled study compares multi-target linking vs chronological logs under fatigue; Migraine Buddy's 14% "no idea" teen trigger figure is vendor-blog only (not peer-reviewed). [p4-5] [p8]

## T04a Personal Health Record Display Patterns · reserve

- Five patterns for self-reports beside received records: priority arbitration, lockout or overwrite, constrained edits, coexistence with provenance, closed logs. [p1]
- Priorities run manual > phone/watch > apps; Health Connect merges overlapping writes to the higher-priority source. [p2-3]
- Edits do more than they say: Google Sleep's manuallyEdited flag re-derives efficiency and stages; Garmin shows added time as "light sleep". [p2] [p5]
- Overwrites erase evidence: WHOOP imports replace auto-detected activities, Garmin naps over 3 h overwrite the day, Samsung drops the whole night. [p4-6]
- Few apps label empty slots, so a blank conflates nothing happened, missing sync, a window limit, or a deliberate skip. [p9]
- Caveat: several friction reports are forum or store anecdotes. [p11]

## T04b Diary Event Reconciliation UX · reserve

- Keep imported payloads separate from user-authored fields (manual entry > import); invert Actual Budget's external-wins merge so upstream revisions never silently overwrite confirmed notes. [p1-3] [p7] [p11]
- Anchor late imports to event time (not import time—Everlog bug), stage them silently without badges/alerts (YNAB Pending, Apple Journal Suggestions), and correlate updates via `UID` + `SEQUENCE`/`DTSTAMP`. [p1-2] [p6] [p10-11]
- Dismissals need local tombstones keyed by source ID to prevent resurrection; back one-tap actions with persistent M3 `LENGTH_INDEFINITE` undo plus local `Unlink`/`Dismissed` recovery (4-s toasts fail slow/screen-reader users). [p1] [p6-8] [p10-11]
- Caveat: no peer-reviewed study tests diary reconciliation UX; finance/calendar precedents assume strict authority, and several overwrite/resurrection reports rely on community threads. [p12]

## T05a Mobile Calendar and Diary Views · reserve

- No reviewed view shows points, intervals, ongoing states and ratings at once without hiding entries or needing taps. [p1]
- Proportional grids collide: minimum box height gives points fake duration; Etar hid one of two simultaneous events. [p2] [p10]
- Chronological feeds serialize concurrent items; Google's Schedule view omits empty days with no way to show them. [p3] [p9]
- Tensions: midnight splits overnight sleep, minimum touch height fights proportion (60 dp per 15 min stretches a day past 5,000 dp), lanes plus ratings add load. [p9]
- Timelines do not beat text: Health Timeline gave more insights but slower first insight (13.16 s vs 7 s). [p12-13]
- Caveat: no study tests fatigued users reading these together. [p12-13]

## T05b Multi-Scale Journal Meaning Preservation · reserve

- Rigid calendar grids collapse confirmed none, planned pause, tentative recall, and no record into one blank; FDA evaluations (2019–2023) and Tang et al. (6%–47% days shifted) show zero-filling distorts daily rates. [p1] [p10]
- Filtered views can separate missing entities (diary unopened) from missing attributes (other entries logged that day) at zero extra tap cost. [p11-12]
- Match overview to sparsity (Epstein et al., 2016): sparse multi-month grids discourage intermittent trackers; keep "soft" capture separate from "hard" summary ratings (Barker-Canler et al.). [p5] [p13]
- Caveat: no controlled mobile-diary study tests open-ended phase persistence, repeated-meal rollups, or cross-scale "unconfirmed" badges; Bullet Journal studies skew toward motivated hobbyists. [p1] [p5-6] [p8] [p13]

## T06 Diary Search and History Workflows · reserve

- No reviewed app combines date-forgotten recall, low-effort disambiguation and forgiving correction locally; Diarium has no version history or Trash and Cronometer no in-diary search. [p1]
- Two failures recur: one timestamp merging when it happened, when it was saved and when it was edited, and recovery split across undo, trash, snapshots, synced revisions and backups. [p9]
- Undo is session-bound: Diarium's scrolled off-screen, Day One's resets on close, and Joplin lost years of text with history disabled. [p3-4] [p9]
- Tag renames rewrite history silently; Obsidian's local snapshots are searchable by filename only, so they fail date-forgotten recall. [p3] [p5]
- Caveat: no peer-reviewed study measures taps, recall accuracy or correction errors during fatigue. [p14]

## F01a Indian Household Food Vocabularies Survey · reserve

- No vocabulary combines Indian dishes, native/Roman scripts, ingredient-vs-dish separation, and permissive app reuse. [p1-2]
- Cleanly bundlable: Wikidata (CC0), USDA FDC (CC0), FoodOn (CC BY 4.0), UK CoFID (OGL v3.0); Open Food Facts mandates ODbL share-alike and per-screen attribution. [p6] [p14]
- IFCT 2017 bars product reproduction without NIN permission (conflicting with MIT `ifct2017`); INDB 2024 backfills 897/1,095 raw rows from IFCT. [p3-4] [p8] [p14]
- Terms like dal, poha, saag, bhaji, and sabzi cross species/state/dish; unresolved surface words must count as complete entries. [p10-12] [p15]
- Caveat: non-Hindi parity lags in CC0/CC BY data; OFF India has English ingredients on 22.0% (4,656/21,189) of records. [p8-9] [p16]

## F01b Indian Dish Databases and Diaries · reserve

- No open dataset covers both homemade and restaurant Indian dishes offline; keep three tiers separate: past name, recognised recipe, and known ingredients. [p1] [p6-8]
- Same dish names hide wide variance (Gujarati vs Punjabi mung dhal; Lucknow pakki vs Hyderabadi kachchi biryani); INDB omits cooking yield and leaves 57.38% of ingredients unmatched to USDA retention factors. [p9-10]
- Commercial APIs block offline storage (Nutritionix bans caching; FatSecret caps 24 h; Spoonacular 1 h; Edamam bans copying); live search also leaks meal queries. [p5] [p12]
- Caveat: no peer-reviewed Indian head-to-head tracker benchmark exists; IFCT 2017 bars product reproduction without NIN permission, and community mirrors carry conflicting licenses (AGPL-3.0, CC0, CC BY-SA). [p12-13]

## F02 Low-Effort Mobile Food Logging Workflows · reserve

- No reviewed app documents all five low-effort workflows (multi-add, comma-separated list, repeat a plate, duplicate a serving, reconstruct yesterday) without trade-offs. [p1]
- KidneyPal alone documents comma-separated list entry; tapped saved-food words stay in the box, so an item logs twice unless deleted. [p2]
- Silent carry-overs: Cronometer Repeat Items carry amount, serving size, timestamp and diary group; KidneyPal keeps last-logged servings and defaults plain milk to 2%. [p2-4]
- Cronometer's Retire keeps history, but Delete removes the custom meal and all its diary history. [p3]
- Undo and append-versus-overwrite behaviour are undocumented across these copy and repeat flows. [p7]
- Caveat: MyFitnessPal multi-add and Lose It! Android copy rest on Reddit posts; EatFit's one-tap claim is vendor-only. [p7]

## F03a Dietary Recall vs. Low-Effort Diaries · reserve

- Food diaries capture as eaten with dish detail but demand attention and induce reactivity; structured recall shifts burden to memory, at 19-54 minutes per ASA24 completion. [p1] [p7]
- The divide is whether repeats, leftovers, additions and mixed dishes stay separately editable or flatten. [p1]
- Oxford WebQ applies one "most frequent" milk type and cooking fat day-wide, splitting unspecified grapes or yogurt 50/50. [p4]
- ASA24 has no leftovers or second-helpings workflow, collapsing them into net "amount consumed"; Intake24 separates served, leftover and net weights. [p2] [p5]
- Shared plates stay unquantified even in research tools; households take unequal shares of specific components. [p5]
- Caveat: no self-administered tool reliably quantifies shared pots or post-serve sharing. [p7]

## F03b Documented Food Difference Descriptions · reserve

- Four documented reasons a second serving tastes spicier: cumulative oral irritation, oil and water stratification of capsaicin, matrix and saliva shifts, perceptual carryover. [p1]
- Real-food testing (Cunningham & Hayes 2025) found minimal sensitization, unlike filter-paper swabs; its abstract was unavailable. [p1] [p7]
- Relative change, absolute intensity and serving temperature are separate variables: warming changed only the release rate, and temperature barely moved spiciness in a sauce study. [p2]
- Missed entries follow momentary context, not willpower: 90-92% recalled missing an eating event and at most 38% of compliance variance was trait-like. [p4]
- Caveat: separation evidence rests on culinary blogs and forums; no study tests a low-effort sensory-difference diary. [p7]

## F04 Beverage Logging Across Diary Types · reserve

- Hydration, food and substance schemas each capture one unit, so one 16 oz coffee reads as 473 mL fluid, ~378 mL credit, a breakfast item, 2.0-2.7 sleep-diary drinks, or 95 mg. [p1] [p5-7]
- Measured caffeine defeats fixed defaults: 16 oz specialty coffees averaged 188 mg (SD 36) and one outlet gave 259-564 mg across six days. [p6-7]
- Uncertainty is real: FNDDS code 90000 marks quantity not specified, which must not be read as typical, and high caffeine users under-reported diaries by 30.1%. [p7]
- Thirst does not predict drinking, and 59% of observed volume came between meals rather than at them. [p9]
- Caveat: hydration multipliers trace to a commercial blog and a competitor's comparison page. [p10]

## F05 Food, Appetite, GI Diary Comparison · reserve

- No diary covers before, during, between and after meals while staying effortless; formats trade temporal detail against effort, recall drift and privacy. [p1]
- Real-time sampling reached 62.2-71% completion on 10 daily prompts; nightly diaries hit 90% adherence at median 1 min 35 s but rate above daily averages. [p1-2] [p5]
- Rigged paper booklets showed 11% timely completion against 90% reported compliance, with 79% of entries backfilled in batches. [p7]
- Preset lists miss reported symptoms: 67.6% of genuine free-text events mapped to no preset term. [p9]
- Of 109 GI apps, 10.1% secured data transfer and none had an evidence base. [p1] [p10]
- Caveat: cohorts are mostly literate, female Western clinical samples or healthy volunteers. [p13]

## F06 Bowel Diary Recording Survey · reserve

- BSFS-only logs drop failed attempts, mixed/fragmented episodes, and aftermath (wiping, burning, bleeding, incomplete emptying, delayed leakage, pads, uneasiness, activity limits). [p1] [p13-14]
- Chumpitazi et al.: only 4/35 photos hit unanimous BSFS agreement; all 13 discordant photos straddled Types 2–3 (n=5) or 5–6 (n=8). [p16]
- Keep coping aids and bother distinct from counts; LARS flags 51.9% of non-surgical adults aged 50–80. [p8] [p17]
- BSFS, IBS-SSS, PAC-SYM, GSRS-IBS, electronic PROMIS GI, and ICIQ-B restrict commercial app reuse; OA paper licenses do not transfer. [p1] [p18-20]
- Caveat: no trial validates low-tap "bad-day mode"; fatigue rises later; Play "offline" claims often contradict Data Safety labels (unaudited). [p21-22]

## S01 Sleep Diaries and Optional Recording · reserve

- Extra fields cut valid diaries: 2025 PLOS One RCT fell 25.2% → 20.4% (−4.86%, failing non-inferiority); morning logs beat evening by 4.1 days (n=45). [p15-16]
- Separate impressions from clock times: SMH (n=222) splits sleep onset from quality; OUH warns against tracking night awakenings; CSD permits blank missed days. [p1-2] [p5] [p13]
- Hard validation erases hard days: SHUTi notes bedridden spans (5 pm–6 pm next day) are plausible; keep `blank`, `can't remember`, and `none / N/A` distinct. [p14-16] [p18]
- Caveat: CSD-E Fig 3 and parts of PSD/KSD/SMH are unexcerpted; CSD reports n=47 vs subgroups summing 46; app privacy mixes store labels and blogs. [p1-4] [p17]

## S02 Recognizing One Night Across Records · reserve

- Health Connect `SleepSessionRecord` lacks `isMainSleep`/nap flags and push delivery; default history and `Changes` tokens expire after 30 days, and `DeletionChange` gives only `id`. [p1] [p6] [p11]
- Wake-date keys, 18:00 cutoffs, duration ranking, and 1-h merge/split rules misattribute or overwrite ratings on late syncs, naps, and >1-h awakenings. [p2-4] [p6-8]
- Keep ratings and imported sessions in separate rows with nullable many-to-many links; never use `lastModifiedTime` as sleep time or cascade-delete ratings. [p5] [p8] [p13-14]
- Caveat: full Health Connect overlap docs were unavailable; Oura/Fitbit/Samsung heuristics rely on secondary blogs or forums, and APIs deprecate rapidly. [p1] [p12]

## S03a Indian Medicine References for Diaries · reserve

- No open dataset covers Indian branded generics, FDCs, OTCs, AYUSH, and FSSAI supplements; NRCeS CDCI (93,911 brands, Aug 2026) excludes combi packs, >5-API FDCs, retail AYUSH, and supplements. [p1-2] [p9-10]
- Identical brands map to unrelated drugs (`Medzol`, `Flucor`, `Linamac`); dropping suffixes (`DSR`, `Forte`, `Plus`) or salt/release forms (95 mg metoprolol succinate ≈ 100 mg tartrate) swaps drugs. [p10-13] [p17]
- Keep uncoded text first-class (4 tiers: cue → brand → substance → coded); 72% rely on pill appearance, yet 7/12 misidentifications hit plain round white tablets. [p15-18]
- Caveat: CDCI Integrated needs a SNOMED license (India-only); Flat Files rely on unopened `License.txt`; 1mg/CIMS/MIMS terms weren't directly retrieved. [p2] [p5-6] [p10]

## S03b Personal Log Substance Identification · reserve

- Curated catalogues buy comparability with blind spots; open text lowers effort but collapses alias, label and ingredient into one string. [p1]
- Four layers: alias, claimed label, registry ID and verified composition; a database match is not proof the bottle matches. [p7-8]
- In 214,790 US supplement labels, single vitamins are 1.0% and combinations 35.6%. [p5]
- Temporal drift: UNIIs held steady while versions advanced 2-11 edits in seven weeks; 400 IU vitamin D read as 100% DV then 50% DV. [p6-7]
- In a UK survey of 250, two-thirds rarely or never shared their daily data and 58% reported stigma. [p5]
- Caveat: Bearable and Track & Graph schemas were unavailable; several composition figures are secondary. [p1] [p8-9]

## S04a Medication Diary Models and Sparsity · reserve

- Consumer medication diaries centre on taken or skipped, leaving silence, uncertainty and correction history unevenly modelled. [p1]
- Blank days and unanswered reminders are unknown, not missed; MedTimer refuses to auto-skip and ha-medication-reminder separates defer from given or skipped. [p5] [p8]
- Five concepts get flattened into one row: what you keep, the plan, actual dose, purpose and your own explanation. [p6-7]
- Corrections split two ways: overwrite or clear (HealthKit notLogged, ha rollback) versus keep the record flagged entered-in-error. [p5-6]
- Reminders can vanish: force-stopping an app dropped scheduled alarms from 10 to 3 on a Xiaomi test device. [p8]
- Caveat: no peer-reviewed study covers uncertain-dose logging in low-effort Android diaries. [p9]

## S04b Sleep and Medication Diary Linking · reserve

- Sleep diaries and med trackers live in silos—Health Connect isolates `SleepSessionRecord` from FHIR records; keep them independent with optional, deferrable links. [p1-4] [p11-12]
- Melatonin assays break mg precision: 25 US gummies hit 74%–347% of label (3/25 within ±10%; one had 31.3 mg CBD only); 31 Canadian products ran −83% to +478%. [p4-5] [p10]
- Never silently auto-merge close sleep-aid entries: zolpidem spans IR/ER (5–12.5 mg) vs post-midnight MOTN SL (1.75–3.5 mg) with amnesia risk; offer Link vs Keep separate. [p5] [p8] [p12]
- Caveat: no trial tests bidirectional sleep–med linking or deduplication; assays cover US/Canada only, and several app comparisons use vendor blogs. [p1] [p11]

## S05a Low-Burden Consumption Diary Comparison · reserve

- Diaries rely on categorical cups, cigarettes or sessions and standard drinks, yet everyday use breaks those units and strength varies within a label. [p1]
- Standard drinks run from 8 g (UK) to 23.5 g elsewhere; US home pours average 12.8 g beer and 19.6 g spirits, and 21% of Irish adults do not know the standard. [p3] [p5]
- Vaping grazers cannot recall puffs or frequency and session logs align poorly with returned devices (r = 0.25-0.65). [p2]
- Mixed dishes score 4.6/7 on ease of logging against 6.5/7 for packaged food, and incomplete totals prompt abandonment. [p3-4]
- Caveat: no reviewed data addresses low-energy or high-fatigue days specifically. [p6]

## S05b Descriptive Substance Journal Comparison · reserve

- Descriptive journals split on two axes: what you can name without guessing, and where the record lives. [p1]
- Commercial cannabis apps anchor identity to dispensary catalogues and symptom scales, fitting unlabelled, botanical or mixed substances poorly. [p1]
- Open-source and community forms allow custom substances and routes, grouping for mixes, free-text salt and batch, and explicit Unknown. [p1] [p4-5]
- Community reports pair relative offsets (T-12h to T+14h) with two-stage notes separating in-session fragments from next-morning reflection. [p6]
- Privacy is architectural: PsychonautWiki Journal was archived and made proprietary after backlash over a 3-substance cap; Releaf keeps anonymised data after deletion. [p2] [p4] [p6]
- Caveat: required-versus-optional fields were unverifiable; HIPAA claims come from vendors and blogs. [p6]

## S06 Experience Diary Follow-Up Survey · reserve

- Revisited-change diaries report far more than strength and wearing off: texture, functional impact, delayed onset, mixed valence and lasting causal uncertainty. [p1] [p8]
- Flattening a change to intensity plus duration loses experiential texture, life impact, temporal shape, and process or context. [p8]
- Ardent withholds verdicts below three exposures, and one participant saw "more good days" only by revisiting old entries. [p2] [p8]
- Tracking is double-edged: some gained control while others hit an "illusion of control" that turned flares into self-blame. [p9]
- The worst days are the days tracking fails; the CHI '26 sample averaged four fragmented tools and structured forms compress experience. [p9]
- Caveat: several templates are commercial; tapering diaries were inaccessible. [p9-10]

## M01 Mood Diaries, Instruments, and Vocabulary · reserve

- No tradition does all three: mood diaries lead on privacy and taps but centre on one scale; momentary instruments split axes at more input cost. [p1]
- A single signed scale erases orthogonal states, cancels opposite feelings toward the middle and flattens intra-day shifts. [p1]
- Valence and calmness were distinguishable within persons but merged between them; a single emoji scale tracked calmness weakest (r = 0.46). [p9]
- 2D valence-arousal grids put anxiety and anger together, fusing low energy with calm; a control axis separates forceful anger from powerless anxiety. [p9]
- Item load, not prompt frequency, raised momentary burden (2.17 vs 1.71). [p12]
- Caveat: no completion-time benchmark exists; key samples are students. [p12]

## M02a Longitudinal Mood Diaries and States · reserve

- Momentary feelings, day ratings, and ongoing phases are distinct mechanisms: EOD negative affect averages +3.05 points above momentary ratings (Neubauer et al., 2020; p<.001), while positive affect shows no gap (p=.285). [p2-3]
- Opposite-valence feelings genuinely co-occur (10% → 44% post-film; Larsen et al.); flat averages hide churn (48% of 490 teachers shifted burnout levels while prevalence moved 14% → 15%). [p5]
- Prolonged shifts have fuzzy, hindsight-recognized onset (Ekstedt & Fagerberg, 2005); separate momentary marks, day impressions, and open-ended background phases with approximate edges. [p4] [p11]
- Caveat: no trial tests zero-gamification multi-timescale diaries; paid EMA (70%–85% compliance) doesn't transfer to voluntary use, and Ratcliffe's grief survey skews 240F/25M. [p8] [p10]

## M02b Retrospective Period Reconstruction Methods · reserve

- Five documented practices: uncertain bounds without invented precision, unrecorded periods kept distinct from neutral, imports tagged with source and date basis, later reinterpretation separated, disagreement preserved. [p1]
- Recall shifts boundaries both ways: about 31.6% forward- and 31.8% backward-shifted smoking onset, mean discrepancy near 2.7 years each way. [p7]
- Blank space reads as neutral or failure: a life-chart baseline marks "balanced", and empty Year in Pixels boxes produced "a physical record of my failure". [p3] [p8]
- Retrospective summaries and daily notes diverge legitimately: two-week scores tracked peak-end mood closer than mean mood (r = -0.458). [p9]
- Caveat: EDTF uncertainty syntax is rare even in archives, at 2.6% Level 1 and 0.3% Level 2. [p11]

## M03 Self-Report Diary Vocabulary Comparison · reserve

- Formal instruments need 1-47 items or pairwise weightings; informal terms trade validation for resonance. [p1]
- Semantic collapse recurs: "hyperfocus", "sluggish", "tired" and "didn't do it" merge states differing in pleasure, control, activation and assumed cause. [p1]
- Flow and hyperfocus may be one state or two; autistic adults called immersion joyful alongside missed meals and hard stopping. [p8-9]
- PROMIS Fatigue builds causation into items ("because I am tired"), and "100 = fully well" assumes an illness-onset baseline. [p5] [p14]
- Loaded labels: "sluggish" implies an unproven deficit and reads as stigmatizing; functioning labels are called divisive. [p13]
- Caveat: tools span 1-47 items; none was validated as an ultra-low-tap prompt and samples skew educated or pediatric. [p15-16]

## M04 Symptom Diaries and Domain Catalogues · reserve

- Open-source offline Android diaries (`Vibecheck`, `Tryst`, `Mooneva`, `Life Notes`, `Poop Log`) stay private but thin; specialist PROs and ontologies (`HPO`, `ICD-11`, `SNOMED CT`, `MedDRA`) add multi-minute burden, fixed recall, fees, or no-edit locks. [p1-8] [p11-12]
- Catalogues span five clusters beyond dryness/heaviness/appetite: localised sensations, whole-body/cognitive/episodic states, functional/practical impact, neutral/positive shifts, and opt-in hiding. [p9-10]
- `MYMOP`/`MYCaW` mandate anonymised share-back (7-yr retention); `Bearable` site encryption conflicts with Play/Apple sharing/tracking labels; GPLv3 triggers code copyleft. [p2-4] [p11]
- Gaps: incomplete items/schemas (`Life Notes`, `WHO-5`, `DSQ-SF`), source mismatches (`SBQ-LC`, `PRO-CTCAE`, `PROMIS`), Hindi `IPOS` floor effects (12 items ≥15%). [p11-12]

## M05 Recording Desire Beyond Opposite Labels · reserve

- Surface actions hide wanting (pacing = joy, focus, anxiety, or overload; staying home = autonomy, retreat, or isolation), so opposite labels distort entries. [p1-6]
- Bipolar midpoints conflate indifference with ambivalence; dropping them pushes answers toward status quo; `Move`/`Rest` correlated `r = −.66`, not `−1.00`. [p3] [p6-8]
- Hofmann et al. (2012): 53.2% of desires lacked conflict and 52% went unenacted (≥10% unresisted)—fading, superseded, postponed, blocked, or absent desire. [p7] [p9]
- Limits: no `"Guna"` diary verified; quotes skew clinical/vulnerable; `"craving"` lacks lexicalization in most surveyed languages; hard-day unipolar logging remains untested inference. [p1] [p7] [p13]

## M06 Low-Friction Social Diary Methods · reserve

- Time-use diaries miss quality/brief chats; RIR/ICR drop `<10-min` contacts and solitude; `μEMA` cut taps (5.4 s, watch `n=17`). [p1-5]
- `Lay et al.` (`n=100`, 50–85) separates actual state from wanting solitude (30.5% others-nearby-quiet, 55.3% alone); uplift coexists with `2–3 hr` delayed fatigue. [p6-7]
- `DLR` (`n=80`, 0–89/day) tracks laughing alone, yet audible-only tallying burdens hard days; solitary laughter % stays unverified (`PMC11096579` inaccessible). [p4-5] [p9]
- Initials, shared phones (`SOUPS 2026`), and period-app PII leaks (`Flo`, `Malki 2024`) break single-user assumptions; no low-capacity social diary trial exists. [p8-10]

## M07a Sexual Well-Being Diary Review · reserve

- Desire, arousal, activity, and subjective experience decouple: subjective–genital arousal r=0.26 in women vs 0.66 in men (Chivers et al., 2010); interest–satisfaction r=0.38–0.48 (Flynn et al., 2013). Single libido sliders or `SexualActivityRecord` (instant + `protectionUsed`) erase pain, consent, solo/non-PIV, and valence. [p1-3] [p9-11] [p13]
- Never score inactivity as zero (legacy FSFI/IIEF/TM-SFI bias); keep non-distressing low desire or pain-avoidance separate from bother. [p1] [p5] [p7] [p12]
- Major PROs (`PROMIS SexFS v2.0` $750/measure, FSFI, IIEF, FSDS, CSFQ, SEP) restrict commercial app reuse; write original plain-language concepts. [p5-7] [p15-18]
- Caveat: skipping hard days creates MNAR bias (PMC9362484); retrospective surveys overreport frequency up to 4×, though 7–28 day recall may fit desire better (EDQ). [p4-5] [p18]

## M07b Private Adult Intimacy Logging Comparison · reserve

- No reviewed app (of 10) pairs assumption-free `what`/`duration`/`feeling`/`afterwards`, zero partner ID, and layered Android privacy; cycle apps center fertility, and `intilog`/`Intimacy Tracker` lack audits/repos. [p1-8] [p10]
- All 10 apps omit structured `afterwards`/aftercare; practitioner writings and `Martin (2025)` (`n=24`) flag solo parity, settling vs debriefing, ambivalence, and 24–48 h drop. [p1] [p9-10]
- `FLAG_SECURE` is per-window (~70% reliable on Android ≤11), blind to cameras/root/dictation; local-only risks lost devices/forgotten PINs (`Euki`, `Daylio`). [p9-11]
- Gaps: missing current sub-fields, vendor claims, secondary Mozilla scores, and narrow `Martin (2025)` sample; fake-PIN decoys can raise suspicion under coercion. [p10] [p14]

## E01 Activity Diary Structure Comparison · reserve

- One summary (`label + duration + avg effort`) collapses incompatible clocks, pauses, trajectories, and stop reasons: `Strava`/Garmin split elapsed/timer/moving; `Concept2` `3×8:00` shifts `2:08.0` vs `2:55.9 / 500 m` (+47.9 s) when rests enter the denominator. [p1-5] [p8-9]
- Pauses carry domain rules: rock rest vs >15 s rope hang changes climbing redpoint status; `Savasana`/EMOM rest differ from interruption; tennis splits `Walkover`, `Retirement`, `Default`, `Interrupted`. [p2-6]
- `Hevy` failure sets forbid `0` reps; `Health Connect` (.NET binding) shows `Pause`/`Rest`/`Yoga` constants without legitimacy or scaling semantics (`Android` docs empty). [p6-7] [p9] [p11]
- Gaps: uneven sources (vendor blogs, partial abstracts, 13-yr Reddit); no low-tap hard-day trial; missing `theCrag`/ATP Exhibit K text. [p9]

## E02a Strength Journal Comparison for Guna · reserve

- Template-first journals (`Hevy`, `Strong`, `Liftosaur`, `openGym`) invest UI into reconciling deviations after the fact; date-first/ad-hoc tools (`FitNotes`, `wger`, paper) keep plans optional. [p1-5] [p7]
- Same routine names hide real divergence: `Liftosaur` exports `Required` vs `Completed`, `wger` keeps `*_target` vs actual, unit history, and a qualitative `bad`/`neutral`/`good` verdict no aggregate reconstructs. [p4] [p6]
- Partial-recall friction: `Hevy` forbids `0` reps on failure sets (vs `Strong` allows `0`); `r/strongapp` reports unchecked-set modals; `FitNotes` lets predefined sets stay blank or skipped. [p1-3] [p6-7]
- Limits: no tap-count/load benchmark exists; vendor docs show intent, not hard-day use; Reddit friction is anecdotal; `JEFIT`/past-set rules incomplete. [p7]

## E02b Cross-Domain Workout Diary Comparison · reserve

- Across 9 domains (endurance, strength/team, yoga, mixed, hiking, climbing, martial arts, dance, meditation), logs split segments, effort shifts, 3 clocks, pause kinds, and non-binary endings—not one summary card. [p1-6]
- Minimal movement ≠ idle rest: `Savasana` is timed stillness, dance `marking` is active rehearsal, `HYROX` `roxzone` is effortful transition, and hiking turnarounds/martial-arts short entries aren't failure. [p3-6]
- `Foster` sRPE rates 30 min post-session, flattening peaks/shifts (e.g., youth basketball avg vs peak drill demands diverged); platforms apply incompatible rules to pauses and time caps (`PRzilla` vs `DietaGo`). [p2-3] [p6]
- Limits: yoga/CrossFit/hiking/climbing/dance notation leans on vendor/blog/forum sources; no peer-reviewed comparison tests low-tap hard-day schemas. [p6]

## E03a Indoor Comfort Diaries Survey · reserve

- Formal IEQ tools (`ISO 10551`, `ASHRAE 55`, `CBE`, `BUS`, `IMAC-R`, `KTH`, `Cozie`) separate equipment state (AC/fan/window on/off) from felt experience (sensation, comfort, preference, acceptability, tolerance, perceived control). [p1-6]
- Rooms operate concurrently/intermittently (AC + fan, ~1 hr carryover, 12% of `Cozie` prompts transitory); in India (`n=412`), exhaust fans (~24.3%) sat broken and residents shut windows for privacy/blocked airflow—non-use ≠ satisfaction. [p5-6]
- Scales lean negative (`CBE` probes only dissatisfied bottom-3 points), conflate constructs, and treat ordered verbal anchors as equal numeric steps. [p2] [p6-7]
- Gap: no non-clinical personal room diary exists; `Cozie`'s 1-month watch pilot (`n=15`) does not prove hard-day durability; residential studies omit exact prompts. [p1] [p4] [p7]

## E03b Low-Effort Daylight And Outdoor Diaries · reserve

- No standardized diary merges daylight, outdoors, and fresh air: `H-LEA` splits indoor vs outdoor light, `NHAPS` tracks microenvironments, and window logs separate causes (cleaning 40%, fresh air 33%, cooking 27%). [p1-5]
- Merging them conflates window light, outdoor sunlight, movement (`walk`), and 4-week habits (`LEBA`). [p2] [p4-5]
- Start/stop logs fail: missing close times (`"10:30am-?"`) get read as `"instant"`; travel diaries overestimate home time >28%; sleep guides keep `"twice, duration unknown"`. [p2-3] [p6]
- Limits: `H-LEA` nurse-only; EOD drops brief bouts, EMA biases tired moments; combined low-tap logging is untested inference. [p1] [p3-4] [p6]

## E04 Personal Records Of Place Change · reserve

- Recording traditions drop brief, nearby-away, and unwell days: India `NHTS 2025–26` excludes `<1 km` trips and `>24 h` stays `<50 km`; `ATUS` excludes strolls/dog-walking. [p1-5]
- Beginnings outlast endings: Thoreau logged exact dates for all 67 firsts and 29/31 peaks vs `3/29` lasts; India `1998–99` TUS split `6.44` normal, `0.51` weekly-variant, `0.05` abnormal days/wk. [p5-6]
- Removing coordinates ≠ anonymity: paired coarse home+work regions shrink anonymity (`PARC/Stanford`, 103.3M workers, 43.5% cross-county); semantic tags and prose allow jigsaw identification. [p7-8]
- Gaps: `ATUS` response `<60%` since 2003; full `ICATUS`/`HETUS`/`India TUS` code lists absent; no empirical test of a low-tap Android diary. [p8-9]

## P01 Personal Tracker Logging Models · reserve

- Four models link naming a practice to logging it: scheduled day-slot grids (Loop, Habo), single-node repeaters (`org-habit`), decoupled event streams (TimeJot, Track & Graph), and entry-first mood diaries (Daylio). [p1-2]
- Pair TimeJot's append-only stream (multiple same-day entries; empty variable ≠ `0`) with Loop's `Entry.kt` states (`UNKNOWN=-1`, `NO=0`, `YES_AUTO=1`, `YES_MANUAL=2`, `SKIP=3`); avoid `UNIQUE(practice_id, day)`. [p1-2] [p6-11]
- Same-day repeats (`Reading` 08:30 and 21:15) collapse in Loop's single day constant and `UNIQUE` midnight SQLite keys (`CONFLICT_IGNORE` drops the second row). [p6-8]
- Caveat: Table Habit wiki and Nomie subpages were blocked; full SQLite DDLs were unavailable for Loop, Habo, and Track & Graph; no doc verifies a configurable late-night cutoff hour. [p1-5] [p9]

## P02a Diary Activity Record Distinctions · reserve

- Habits (recurring rule), catalogue actions (reusable term), and standalone episodes differ in identity, rename impact, silence encoding, and provenance—yet one low-effort tap can blur them. [p1-5]
- Shared names/codes cause silent drift: `Loop` exports bare ints (`3,2,1,0,-1`), `Health Connect` upserts by `clientRecordId`, and older Reddit threads flag non-merging `Daylio` names and destructive `Bearable` med deletes. [p2-6]
- `Cordeiro et al. (2015)` (`n=257`): 94/141 quit (median 2–3 mo) and `"negative nudges"` skipped hard-to-log acts; `OmniTrack` saw mandatory-field uninstalls. [p7]
- Limits: no `"Guna"` app; old forum/SO citations; Open mHealth superseded by `IEEE 1752.1`; no low-tap 3-model trial. [p1] [p9-10]

## P02b Participant Diary Action State Comparison · reserve

- No consumer diary covers all seven non-judgmental action states; decouple `origin` (`independent`, `suggested`, `comparison_option`) from `execution` (`unrecorded`, `declined`, `did part/stopped`, `adapted`, `did`) with no adherence or endorsement flags. [p1-2] [p6-7] [p9-10]
- Standards separate origin and silence cleanly: FHIR splits `proposal`/`option` and optional `basedOn`; CDISC splits `--OCCUR=N` (did not happen) from `--STAT=NOT DONE` (unanswered) and `--PRESP=Y` (solicited) from spontaneous. [p3] [p6-8]
- Avoid bundling execution with helpfulness (DBT 0–7 merges outcome into 4–7), targets (Zwyka % bars), or "missed" labels (MedTrack). [p3-6] [p10]
- Caveat: neutral labels don't erase perceived authority (Self-E, Trialist); TummyTrials/StudyU/Apple Health declined/partial schemas were inaccessible, and Zwyka is alpha. [p4-6] [p9-10]

## R01 Health Journal Review Screen Traceability · reserve

- None of 7 journals (`Bearable`, `Daylio`, `Loop`, `Track & Graph`, `eMoods`, `mySymptoms`, `Cronometer`) documents end-to-end drill-down from summary back to unchanged source rows. [p1-5]
- Four breaks: midnight cutoffs (`Bearable` blocks post-midnight; `SHUTi` rule-fixes), caps (`eMoods` 9–12 cols, `CareClinic` 90-day PDF), lossy exports (`Daylio` CSV drops media, `Loop` bare ints), and cascading edits/deletes (`Cronometer` no undo, `mySymptoms` recipe wipe). [p1-9]
- Offline/Android still sees widget/decimal/crash/PDF-OOM bugs, and reviews carry `"bad patient"`/`"lazy"` weight (`JMIR 2015`). [p3] [p9-10]
- Limits: doc-only (no live audit); commercial competitor blogs; version/date drift; `Daylio` CSV tier & `Track & Graph` blank-day CSV unconfirmed. [p10]

## R02 Reflective vs Prediction Diary Practices · reserve

- Reflective journals tolerate ambiguity yet risk hindsight smoothing; prediction diaries seal claims yet impose dates, probabilities, and closure—neither fits hard-day suspicion logging unmodified. [p1-4] [p6-7]
- `Roese & Vohs (2012)` (>800 papers) split hindsight into memory, inevitability, and foreseeability; `Thompson et al. (1988)` found exact date recall for `~10%` of diary events. [p5]
- `CHI 2026` Reminiscence Review favors deliberate `"digital vaults"` over uninvited resurfacing; `146/149` (97.9%) reported ≥1 goal disruption in 2 days. [p8-9]
- Limits: no `"Guna"` app; no unscored suspicion-diary study; `PredictionBook` skewed 34% to 1 user; `N=1` memory studies & secondary `Echo` don't generalize. [p1] [p8-9]

## R03a Provenance Patterns in Health Interfaces · reserve

- Consumer apps rarely separate five epistemic layers: first-person observations, source records, traditional claims, editorial mappings, and personal evidence. [p1-4]
- Priority-merging (Apple Health, Health Connect lifestyle data) conceals conflicts, while Health Connect disables priority reordering for medical records—favor parallel provenance (Mukurtu, Wikidata ranks, TEI, ICD-11 dual coding). [p1] [p5-10]
- Ontology mapping is lossy: 57% (209) of PatientsLikeMe terms failed to match UMLS (mostly phrases and multi-concept terms, not typos/slang); keep mappings as removable overlays. [p10-11] [p14]
- Caveat: incomplete provenance cues can reduce belief in honest content (n=595); eye-tracking shows a 16× fixation-time spread, and no study tests tag-origin comprehension in consumer diaries. [p11-13]

## R03b Health App Uncertainty Communication · reserve

- Defaults, alert timing, and blank-day labels drive pressure more than disclaimers: `Oura` turns strain alerts on with confounders in help text; `Bearable` distinguishes `"Day Complete"` yet ignores it in insights. [p1-5]
- `PNAS 2020` (`n=5,780`): ranges/`+/-` raised perceived uncertainty (`d=0.50`) without hurting trust, while long disclaimers lowered trust (`d=0.42`); `PNAS Nexus` found uncertainty helped trust when contradicting priors. [p8-9]
- `MyChart` (`290,349` patients): alerts raised result-refresh odds (`OR 1.11`/`1.54`), yet `88.3%` still chose immediate view (`4.6%` more anxious). [p13]
- Limits: no wording trials, forum skew, minor doc conflicts (`Visible` 4 vs 5 d, `Dexcom` 1 vs 3 h), and regulated tools differ from private diaries. [p14]

## C01a Charaka Samhita Source Attribution Guide · reserve

- Anchor citations to Trikamji's 1941 Nirnaya Sagar vulgate (not a stemmatic critical edition) plus Cakrapāṇidatta's 11th-c. `Āyurvedadīpikā`, checked via SARIT XML and Internet Archive. [p1] [p3] [p9]
- Separate three layers: primary Sanskrit (`mūla`), dated commentary (Cakrapāṇidatta 11th c., Gaṅgādhara 19th c., Yogīndranātha 1920–30), and modern glosses/translations. [p4-5] [p12] [p16-17]
- No full critical edition covers 120 chapters: Vienna Project spans `Vi. 1–8` and `Śā. 1–7`; `Caraka` never appears in body text, and Dṛḍhabala's 17 `Cikitsā` chapters stay debated. [p1-2] [p4-5] [p7]
- Caveat: Wisdom Library splits prose (`Vi. 4.4` → `4-(1)`, `4-(2)`, `4.`) without Sanskrit; CSNE omits verbatim Cakrapāṇidatta and inserts `"experiments"` into `Vi. 4.4`; NIIMH/legacy GRETIL HTML were unreachable. [p5] [p7-8] [p13] [p15-16]

## C01b Charaka Samhita Philological Term Tracing · reserve

- Never map English diary words 1:1 to Sanskrit; unpack into plain features, search stems across encodings (`IAST`, `HK`, `ITRANS`, `SLP1`, Devanāgarī) and sandhi, read full `mūla`, separate commentary and modern glosses. [p1] [p6-9]
- Credible anchors: `cintyānāṃ cāticintanāt` (`Ca.Vi. 5.13`), `bibheti`/`dhyāyati`/`vyathitendriyaḥ`/`durmanāḥ` (`Ca.Sū. 17.73`), `lobha-śoka-bhaya-krodha-māna-vegān` (`Ca.Sū. 7.27`), `anavasthitacittatva` (`Ca.Sū. 20.11`). [p1] [p13-14] [p16-18]
- Severe translation collisions require keeping Sanskrit: `tṛpti` (`"Contentment"` vs `"anorexia nervosa"`), `staimitya` (`"Rigidity"` vs `"timidness"`, `Sū. 20.17`), `durmanāḥ` (`"neurasthenia"` vs `"cheerless"`), `ālasya` (`"lassitude"` vs `"laziness"`). [p10-12] [p14] [p18]
- Caveat: `klama`, `glāni`, and `karmāsāmarthyam` lacked verified Caraka locators in examined sources; CSNE states `"some 2,000"` missing verses (arithmetic: 3,581 from 12,000); `niimh.res.in` replaces `.nic.in`. [p1-2] [p6] [p9-11] [p18]

## C02a Classical Sanskrit Ordinary Experience Survey · reserve

- Across 54 surveyed chapters (`Sū.`, `Ni.`, `Vim.`, `Śā.`), 26 yield primary ordinary-experience concepts (`Vimāna` densest: 7/8), 6 contextual, 22 excluded. [p1] [p3-7]
- Normal physiology reads as positive states (`Sū. 12`: `utsāha`, `prasāda`, `kṣamā`, `alobha`); `Sū. 7` pairs releasing 13 bodily urges with restraining mental-verbal impulses. [p8-10] [p12]
- Verified highlights: `viṣāda` as task-paralysis (`Sū. 25.40`, Cakrapāṇidatta/Dalhaṇa), `Vim. 4.8` behavioral traces, `Ni. 6.5` nitpicking faultless things, and `Vim. 7` felt distress can mislead. [p11] [p14-16]
- Caveat: `Sū. 5/6/8/11/12/26`, `Vim. 2/7`, and `Śā. 1` lines are chapter-level only; Cakrapāṇidatta glosses were mostly absent from browsed excerpts. [p1] [p4] [p10-12] [p15-16]

## C02b Lived Experience in Ayurvedic Sthanas · reserve

- Of 66 chapters (`In.`, `Ci.`, `Ka.`, `Si.`), 41 (62.1%) belong to Dṛḍhabala; 19 (28.8%) yielded verified experiential passages beyond excluded procedures. [p2-4] [p6-7]
- Separate observation from fatal prognosis and clinical wards: `In. 4.4` calls another's sensory world private (`atīndriyam`), and `In. 1.5/1.10` judge `glāni`/`harṣa` against personal baseline (`pratyātmaniyatā`). [p1-2] [p8] [p11]
- Highlights: 5/7 dream types reflect ordinary residue (`In. 5.43`), shifting warmth/breeze preference precedes fever (`Ci. 3.28–29`), and 3-stage `mada` tracks `ojas` without moralizing (`Ci. 24.37–40`). [p11-12] [p14-15]
- Caveat: Cakrapāṇidatta glosses mostly unretrieved; `Bhela`/`Kāśyapa` unverified; `Ci. 3.28a` prints `kramaḥ` (not `klamaḥ`), and `Ci. 22`, `Ka. 1.6–9`, `Si. 9` lack full Sanskrit. [p3] [p12] [p14] [p16-18]

## C03a Charaka Samhita Food Identification · reserve

- `Ca.Sū. 27` (352 vv. Trikamji/SARIT vs 341 Wisdom Library) uses 10 raw + 2 prepared/adjunct `vargas` grouped functionally, not Linnaean (`tila` in pulses, raw `harita` ≠ cooked `śāka`, rice split into `śāli`/`ṣaṣṭika`/`vrīhi`). [p1-2] [p4-7] [p9-10]
- `PMC7772482` estimates ~30% of classical Ayurvedic plant names are contested and ~35% lost; 55/64 Caraka commentaries (113/140 total) are lost. [p1] [p11-12]
- Do not map classical names blindly to modern staples: `rājamāṣa` ≠ market `rajma` (`Phaseolus vulgaris`), maize/oats don't fit `śūkadhānya`, and classical dishes lacked chili/tomato/potato. [p1] [p4-5] [p12-13] [p15-16]
- Caveat: keep `mūla`, commentary (Jejjaṭa 9th c., Cakrapāṇidatta 11th c.), and modern binomials separate; leave contested names untranslated (Meulenbeld). [p1] [p12] [p18]

## C03b Food Distinctions in Charaka Samhita · reserve

- `Ca.Vi. 1.21–22` splits every serving into 8 interacting factors—including total (`sarvagraha`) vs per-ingredient (`parigraha`) quantity—plus 10 conditions (`Vi. 1.24–25`), noting hurried/distracted eating makes perception unreliable (`na niyatā`). [p1] [p4-6]
- `Sū. 26.66, 26.72` fences direct taste (`rasa`) from inferred properties (`vipāka`, `vīrya`, `prabhāva`), ranking `rasa` lowest; `Sū. 26.48–50` gives counterexamples blocking taste→potency shortcuts. [p1] [p9] [p12-14]
- Cakrapāṇidatta (11th c.) ties personal suitability (`ātmasātmya`) to habit (`okasātmya`), known per person—not scripture; English `"spicy"` conflates flavoring, `kaṭu` pungency (no New World chili), and `uṣṇa` heat/potency. [p1] [p6-7] [p11] [p14]
- Caveat: `Sū. 26.50–54/76–79` were truncated in Wisdom Library, GRETIL was inaccessible, and numbering shifts (`Vi. 1.21–22` vs `1.21/1–8` vs `1.27`). [p3] [p10]

## C04a Eating in the Charaka Samhita · reserve

- Modern tags cut across `Carakasaṃhitā`: `"eating out"` ≠ `iṣṭe deśe` (mental ease, `Vi. 1.25.6`), `"with company"` ≠ `ajalpan/ahasan/tanmanā` (speech and distraction, not people, `Vi. 1.25.9`), `"mindful"` collides with `nātivilambitam`, and `"fixed schedule"` ≠ `jīrṇe`. [p1] [p6-7] [p15]
- Keep 3 registers distinct: observation (`Ci. 15.6–11` `avasthāpāka`), instrumental rule (`Vi. 1.24–25`, separate from the 8 factors in `Vi. 1.21`), and `sadvṛtta` etiquette (`Sū. 8.20`). [p1] [p3] [p6] [p11-12]
- Block cross-treatise leaks: `visṛṣṭe viṇmūtre` belongs to `Suśruta`; 3–6 h `yāma` rules to `Yogaratnākara`/Cakrapāṇi-on-`Suśruta`; `hīnamātra` couplet to `Aṣṭāṅgahṛdaya`. [p5-6] [p11]
- Caveat: `CSNE` truncates `Vi. 1.25(1–6)`, `Sū. 5.9–13`, `Vi. 2.3–12`, and `Ci. 15.42–50`; key Cakrapāṇidatta glosses were unretrieved verbatim. [p5] [p11] [p14]

## C04b Charaka Samhita Urges and Elimination · reserve

- `Carakasaṃhitā` tracks elimination before (`jāta vega`, orifice tone, deferral), during (`Vi. 5.8`: effort, scanty/frequent, sound, pain, watery/hard), and afterwards (non-local relief vs stasis/upward wind). [p1] [p12-15]
- Negation error: EasyAyurveda drops `a-` in `vātavarco'pravartanam` (`Sū. 7.8`), turning `"non-passage"` (retention) into `"involuntary defecation"` (leakage); verify Sanskrit before trusting web English. [p3] [p5]
- Holding lower urges registers non-locally: feces (`Sū. 7.8`) notes headache and calf cramps (`piṇḍikodveṣṭana`), flatus (`7.12`) blocks all three lower exits + `klama`, and `retas` (`7.10`) notes `hṛdi vyathā`. [p5] [p7]
- Caveat: Vāgbhaṭa adds cough (`kāsa`, 14th urge) and `Suśruta UT 55` adds `parikartana`/`āṭopa`/upward stool—not Caraka `Sū. 7.8`; `Sū. 7.42–43` and `Ci. 15.56–64` lacked Devanāgarī here. [p6] [p8] [p10]

## C05a Laughter in the Charaka Samhita · reserve

- `Carakasaṃhitā` has no observation or sign called `"laughed in conversation"`; that exact phrase is modern English idiom. [p1-2] [p6]
- Eleven candidate passages frame laughter as unmotivated affect (`ahāsyahāsī`, `In. 11.20`; `asthānahāsasmita`, `Ci. 9.10`), parallel distraction/exertion (`ajalpan ahasan`, `Vi. 1.25.9`), or etiquette (`noccair haset`, `Sū. 8.19`). [p1] [p4-8] [p11]
- Only hostile debate (`vigṛhya saṃbhāṣā`, `Vi. 8.21` section) makes verbal dialogue essential—as a mockery tactic, not a patient observation. [p1] [p4] [p9]
- Caveat: no full electronic root concordance was checked; only 3 passages had full verbatim Sanskrit (`Vi. 1.24/25.9`, `In. 11.20–21`, `Ci. 9.10`), and Cakrapāṇidatta glosses remain unretrieved verbatim. [p1] [p4-5] [p7-9]

## C05b Charaka Samhita Mental State Mapping · reserve

- `Carakasaṃhitā` braids inner states with humoral causation and ancient norms; separate observation from explanation and norms (`Sū. 21.3` marks 8 body types `nindita`; `Ni. 7.[19]` pivots to personal misdeeds/blame). [p1] [p16-19]
- Low energy splits into weighted (`ālasya`/`tandrā`/`gurugātratā`), hollow (`viṣāda`/`hṛdayaṃ ca śūnyam`), and non-starting (`ayoga`, `Sū. 11.39`; `ayathopacayotsāhaḥ`, `Sū. 21.9`). [p19-21]
- Pleasure/flatness resist slogans: `harṣa` (joy) can also destabilize (`Ni. 8.4`, `Ci. 9.4`, `Sū. 21`), and numbness (`na sukhaṃ na duḥkham`, `Ci. 9.7`) differs from calm (`praśama`, `Sū. 8.18`). [p15] [p20-22]
- Caveat: `Sū. 7`, `Śā. 1`, `Ci. 10` `atattvābhiniveśa`, 7 of 16 `Śā. 4` subtypes, and most Cakrapāṇidatta glosses lacked verified Sanskrit; `Kalpa` count was unprinted in extracts. [p2-6] [p13] [p23]

## C06a Charaka Samhita Sleep and Wakefulness · reserve

- A single 1–10 sleep score collapses opposite states: `Ca.Sū. 21.50` splits drying night vigil (`rūkṣa`), moistening daytime sleep (`snigdha`), and neutral seated dozing (`āsīna-pracalāyitam`: `arūkṣam anabhiṣyandi`). [p1] [p7] [p16-17]
- `Sū. 21.58–59` separates sleep by 6 (or 7) origins (only night-born `rātrisvabhāvaprabhavā` is `bhūtadhātrī`); `Sū. 21.55–57` notes the same factors both break oversleep and cause `nidrānāśa`. [p5-6] [p15]
- Modern parallel: Buysse's 6 dimensions split sleep health, and self-reported "trouble sleeping" correlated below `r=0.065` with actigraphy (n=1,017 parents, 87% mothers). [p1] [p16-17]
- Caveat: `Sū. 21.39–40`, `21.44–49`, and verbatim Cakrapāṇidatta Sanskrit were unverified online; the next-morning half-duration catch-up rule is `Aṣṭāṅgahṛdaya Sū. 7.65`, not Caraka. [p1] [p6] [p10]

## C06b Charaka Samhita Routine and Exertion · reserve

- `Carakasaṃhitā` uses three vantage points: direct observation (`Sū. 21.35`, `7.34*`), prescribed conduct (`syāt`/`na dhārayet`/`samācaret`), and third-person assessment (`Vi. 8.121` inferring `bala` from `karmaśakti`; `In. 1.19`). [p1] [p3] [p10-11]
- Popular `"Caraka"` morning rules (`brāhma muhūrta`) belong to Vāgbhaṭa (`AS Sū. 3.2`, `AH Sū. 2`), not `Ca.Sū. 5`; `śatapadī` and fixed bedtimes are modern additions. [p1] [p5]
- `Sū. 7.31–33` contrasts 6 `vyāyāma` benefits with 9 `ativyāyāma` sequelae, separating `śrama` and `klama`; Cakrapāṇidatta reads `na ca glāni` (`Ci. 3`) as muscle loss, not fatigue. [p7-8] [p12-14]
- Caveat: `Sū. 7.34` is parenthesized (suspected interpolation); `Sū. 8.18–26+` lacked Sanskrit, `Sū. 21.37–54` and Cakrapāṇidatta XML were unretrieved, and `śramaśvāsa` sequelae rely on `AH Sū. 4.14`. [p1] [p5] [p8] [p16-19]

## C07a Charaka Samhita Land and Habituation · reserve

- `"Away (land type)"` collapses 4 axes in `Carakasaṃhitā`: biographical relation (`jātaḥ`/`saṃvṛddhaḥ`/`vyādhito vā`, `Vi. 8`), adaptation duration (`okasātmya`, `Vi. 8.118`; `Sū. 7.36–38`), outdoor biome vs indoor ease (`Ka. 1.8` vs `iṣṭe deśe`), and diet/routine continuity. [p1] [p5] [p9-12]
- Classical `jāṅgala` means dry open woodland—reversing modern `"jungle"` (closer to `ānūpa`); unannotated `"Home"` also hides local anomalies (`Vi. 3` air/water/season shifts). [p5-6] [p10-12]
- No `mūla` verse fixes when a visitor becomes adapted (`deśasātmya`); Cakrapāṇidatta (7–15 days) and Gaṅgādhara (10 days) specify `pādāṃśika krama` intervals (p11). [p10-11]
- Caveat: `Ka. 1.8` is Dṛḍhabala's later layer; Obeyesekere (1991) contests Zimmermann's rigid `jāṅgala`–`ānūpa` binary; `Vi. 8 ~8.92–93` numbering and `Sū. 15.5` gloss need NIIMH checks. [p1-4] [p6-7] [p13]

## C07b Charaka Samhita Seasons and Climate · reserve

- Four standard reckonings scatter `Hemanta` 2026 onset across 47 days (Oct 23–Dec 9); `Ca.Sū. 11.42` defines seasons by observed climatic marks (`svalakṣaṇa`), not calendar dates. [p1-2] [p4-5]
- Cross-treatise leaks: the 14-day `ṛtusandhi` junction is absent from `Ca.Sū. 6`—it belongs to `Aṣṭāṅgahṛdaya Sū. 3.58`—and 6-stage `kriyakāla` belongs to `Suśruta Sū. 21.36`. [p1] [p4]
- Moving air (`pravāta`) is contextual: avoided in early winter (`Sū. 6.18.2`), sought on summer nights (`Sū. 6.30.2`); HVAC cools *dry* and decouples light/humidity from outdoor seasons. [p1] [p6-7] [p10-13]
- Caveat: `Sū. 6.40–48.1` truncated in VMLT; `Sū. 12.8`, `15.6`, `Ka. 1.7–9`, and Cakrapāṇidatta's `Vi. 8.125`/`Sū. 6` glosses lacked verbatim Sanskrit here. [p4] [p9] [p13-14]

## C08 Charaka Samhita Practices Textual Analysis · original prompt C09a · reserve

- Across 8 curated loci, `Carakasaṃhitā` rarely reports performed actions (3/8, narrative/ethnographic pockets); optative advice (7/8), restrictions (6/8), and assessments (7/8) dominate. [p1] [p4-6]
- On `Sū. 7.31` (Sanskrit Wikibooks), Cakrapāṇidatta parses `yā ceṣṭā` as `yā ca iṣṭā` ("desired"): `vyāyāma` excludes brooding (`manovyāyāma`) and forced toil (`bhāraharaṇa`), yet includes gentle walking (`caṅkramaṇa`). [p10] [p15-16]
- Graded prohibitions separate absolute (`na jātu khādet`, `naivopayojayet`), non-habitual (`nābhyaset`, `na śīlayet`), and excess (`atimātrayā`) rules; English tags flatten `dhūmapāna`, `abhyaṅga`, `sadvṛtta`, `laṅghana`, and `grāmyadharma`. [p4] [p6-7] [p16-18]
- Caveat: Wikibooks `Āyurvedadīpikā` awaits print check; `Sū. 7.33/35` bracket unnumbered extra verses; Maas notes post-Dṛḍhabala revision and `sadāturāḥ` tension (`Vi. 8.95–100`). [p1-2] [p10]

## C09a Charaka Samhita Substance Boundaries · original prompt C09b · reserve

- `Carakasaṃhitā` shares one `pāñcabhautika` grammar across food, medicine, `madya`, and poison—purpose and `yoga`/`yukti`, not permanent labels, draw the boundary (`Sū. 1.126`: poison ↔ medicine). [p1] [p5] [p10]
- Cakrapāṇidatta (11th c.) tightens `Sū. 26.12`: a substance acts as medicine only when its quality is needed by the body; `"mahābheṣaja"` belongs to Kaśyapa, not Caraka. [p5-6] [p13]
- Internal tension: `Sū. 8.25` bans wine, whereas `Ci. 24` frames `madya` as `amṛta` or poison in courtly settings (`yathārtuka`, mistranslated `"air-conditioned"` online). [p10-12]
- Caveat: `Ci. 24` relies on secondary English (EasyAyurveda/Scribd share typos); `Sū. 26.12` cuts off at `tāṃ`; `ahiphena` (opium), `bhaṅgā`, and `dhattūra` lacked verified Caraka loci. [p1] [p5] [p10] [p13]

## C09b Charaka Samhita_ Desire and Intimacy · original prompt C08 · reserve

- Separate four layers: earlier Caraka core (`Sū.`, `Ni.`, `Śā.`, `Ci. 1-2`) vs Dṛḍhabala (`Ci. 30`), commentaries (Cakrapāṇidatta, Gaṅgādhara), parallel treatises (`Suśruta`/`Vāgbhaṭa`), and modern translations. [p1-2] [p7-9] [p24-25]
- `Ci. 2.1.8-15` anchors desire in individual fit (`nānābhāvā`), `visrambha`, and `harṣa`, while CSNE's English summary erases vv. 9-14. [p17-19]
- Distinguish `brahmacarya` (`Sū. 11.35`, `11.27`), arisen `śukravega` (`Sū. 7.10`), and `atimātra` (`Sū. 7.34`); `abrahmacarya` and female `śukra` emission belong to Vāgbhaṭa. [p9-10] [p29]
- Modern portals skew meaning: `Sū. 6.17` `"excessive"`, `harṣa` `"erection"`, `dhvajabhaṅga` `"ED"`, `nṛdveṣiṇī` `"without desire"`, and `vārtā`/`ṣaṇḍha` genetics/identity; unprinted Sanskrit awaits Trikamjī 1941 checks. [p14] [p21-29]
