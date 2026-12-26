# Research decisions for implementers

[PRD](recording-prd.md) · [Screen contracts](recording-ux.md) · [Review decisions](recording-design-review.md) · [Checkpoint](recording-handoff.md)

## Inventory and confidence

At revision `fdc6077` plus local research files, the folder `docs/Reports` contains **73 PDFs**. Every filename and file ID matches the local Distill inventory and has one OK card. The inventory lists 1,284 pages. Two more PDFs in `docs/` are the earlier habit UX and evidence reviews. Across both locations there are **75 distinct file hashes**. This identifies the files in this checkout. It cannot identify a separately intended set of 74 without its list.

Each row below carries one decision or test distilled for Guna. The page leads are the union of PDF page references from that card's Core, useful for reopening the source locally. They do not independently verify the cited literature, authorize reuse, or imply that every page supports the proposed design. Treat vendor descriptions, anecdotal failures and comparisons as leads. Use the product preferences and repo rules to choose behavior. Check the cited page and relevant Reserve before claiming a specific attribution, measurement or platform guarantee. Keep raw research files local. Use **file IDs**, especially C08 for practices, C09a for substances and C09b for intimacy.

Use the **Route** column when refining a task. H and M numbers with leading zeros are implementation packets. M1–M9 are meal acceptance cases. C1, C2, D1, D2 and E1–E7 are journeys in the PRD. UX numbers refer to the screen contracts. A mapping is a design obligation, never proof of implementation. For a new packet include the relevant IDs, test the distinction in the last column, and record any deliberate exception in the decision log.

## Earlier habit work

The [existing redesign spec](habit-tracking-spec.md) §1.1 resolves disagreements between the two older reports. Keep its decisions where the recording PRD adds detail. The following reflects their design sections and current repository constraints.

| Source and sections | Keep or reconcile | Reject or defer |
|---|---|---|
| Habit Tracker UX Pattern Research, pp. 22–26 | Four existing tabs, stable shortcuts, an independent morning impression, hidden estimates until requested, editable rollover and backfill, personal baseline bands, reversible exclusions, calm gaps and sensory settings. Use UX1, UX2 and UX6. | Direct percentage input, unsolicited prompts, extra public surfaces, analytics or storage replacement require decisions beyond this scope. A chart proposal does not authorize a new input kind. |
| Habit Tracking App Evidence Review, pp. 22–23 | Small optional starter set, optional cues and backup plans, weekly cadence, return without guilt, deliberate review, neutral language and uncertainty. Use UX1, UX5 and UX6. | No obligatory planning fields, catch-up queue, timing pressure, scheduled prompts, unqualified single-night scores, automatic correlations or biometric-to-doṣa mapping. |

When proposals disagree, use the existing four destinations, **0–3** practices initially visible with access to all and no mandatory practice setup. Keep existing preferences and optional reserve settings. Retain existing 7/14/28-day baseline controls where supported and the 14-day skin-temperature reference. No new scoring requirement follows. The two-week walkthrough tests usability. It cannot establish long-term health effects.

## Entry and return

| File ID | Core page leads | Route | Decision and counterexample to preserve |
|---|---|---|---|
| U01a | 1, 6-8 | M1 | A deliberately sparse save is final. Check the reopen path with both meal fields absent. |
| U01b | 1-2, 4-6, 10 | UX2 | Resume after rollover at the original date. Scratch autosave never changes the diary's edited order. |
| U02a | 1-7 | UX1 | Use ordinary words to find a route. “Felt different” offers a standalone observation even without a cause. |
| U02b | 1, 6-9 | UX1 | Pin order survives repeated use of an unrelated tile. Discreet widget reveals no last-used label. |
| U05 | 1, 4, 7-10, 12-13 | M6 | A renamed definition or edited routine leaves older occurrences intact. A one-time exception stays local to that day. |
| U06 | 1-4, 6 | UX7 | After Undo disappears, private detail still shows what was saved and how to correct it. Explain retention at the decision. |
| U07 | 1, 9-16 | E7 | “A quiet day” and “Glad I declined” can each stand alone. No compulsory explanation or new tracker. |

## Time, identity and retrieval

| File ID | Core page leads | Route | Decision and counterexample to preserve |
|---|---|---|---|
| T01a | 1, 4, 7, 9-12, 14-16 | H02a | An event within a window and a continuous interval can share bounds. Use S1 and S2 as opposite controls. |
| T01b | 1-3, 8, 11-12 | C1 | Separate still ongoing, end unknown, segments, repeats and summaries. A missing stop never runs a timer to today. |
| T02 | 1, 6-8, 11 | UX2 | Unanswered, unknown, inapplicable, explicitly absent, numeric zero and uncertain reports must survive where meaningful. Never force six chips everywhere. |
| T03a | 1-12 | E3 | One outing can appear in several contexts. Removing a practice association leaves the outing. A second walk is independent. |
| T03b | 1-9 | M7 | Keep sequence, selected relationship, possible explanations and unranked alternatives separate. Test a reaction following two meals. |
| T04a | 1-6, 9, 11 | D2 | Separate conflicting source accounts. A priority rule cannot erase the fact that accounts differ. |
| T04b | 1-3, 6-8, 10-12 | D2 | Late import uses event time. After dismissal and resync the same revision remains dismissed. Keep a durable recovery route. |
| T05a | 1-3, 9-10, 12-13 | C1 | Day list first. Two simultaneous events remain selectable. A minimum touch target gives a point no elapsed time. |
| T05b | 1, 5-6, 8, 10-13 | C2 | Week and month distinguish blank, filtered, explicitly absent and partially described. Multiple meals remain countable individually. |
| T06 | 1, 3-5, 9, 14 | C2 | Find an older correction by wording or recent change. Keep original occurrence order, history and repair after restart. |

## Food and digestion

| File ID | Core page leads | Route | Decision and counterexample to preserve |
|---|---|---|---|
| F01a | 1-4, 6, 8-12, 14-16 | M4 | Retain an unfamiliar household term in its own script. Search by an explicitly saved alias. No automatic species mapping or imported word list. |
| F01b | 1, 5-10, 12-13 | M4 | Show “Used before”, “Saved recipe” and “Ingredients reported” separately. Two preparations sharing a name remain different. |
| F02 | 1-4, 7 | M4 | Preview ambiguous separators, preserve duplicate servings and consume pending text once across main form and Recap. Copy appends by choice. |
| F03a | 1-2, 4-5, 7 | M5 | Shared plate, second helping, additions, leftovers, served and eaten amounts differ. No equal split or guessed net amount. |
| F03b | 1-2, 4, 7 | M5 | Relative pungency, absolute spicy and physical temperature differ. A changed impression cannot establish a recipe change. |
| F04 | 1, 5-7, 9-10 | E5 | One drink can be visible with meals and substances. Cup count supplies neither strength nor thirst. |
| F05 | 1-2, 5, 7, 9-10, 13 | M7 | Before, during, after and between meals all allow unlisted words. Unease can stay unlinked. No score forced. |
| F06 | 1, 8, 13-14, 16-22 | E1 | Separate urge, unsuccessful attempt, mixed passage and aftermath. No compulsory Bristol type. Do not copy a scale illustration. |

## Sleep, products and later changes

| File ID | Core page leads | Route | Decision and counterexample to preserve |
|---|---|---|---|
| S01 | 1-5, 13-18 | D1 | Restedness alone survives. Onset, rest, time in bed, waking and getting up are separate. Unusual duration alone does not erase a report. |
| S02 | 1-8, 11-14 | D2 | Neither wake date nor last sync identifies a session. A split night can have one overall impression without copying scores. |
| S03a | 1-2, 5-6, 9-13, 15-18 | D2 | Keep the exact product label, script, suffix and formulation when known. A cue or package resemblance never chooses a medicine. |
| S03b | 1, 5-9 | D2 | Alias, printed claim, catalogue identity and confirmed composition are distinct. Changing a definition leaves older uses recognizable. |
| S04a | 1, 5-9 | D2 | Possession, plan, reported use, uncertainty, explicit non-use and silence have different meanings. A correction preserves the original version. |
| S04b | 1-5, 8, 10-12 | D2 | Link or keep separate from either direction across midnight. Two similar uses never merge by proximity. Purpose belongs to the use. |
| S05a | 1-6 | E5 | Retain a sip, share, rough serving or intermittent use without a forced standard unit or quantity. |
| S05b | 1-2, 4-6 | E5 | Accept an ordinary private name, mix, route and separate later notes. No inferred formulation or public catalogue dependency. |
| S06 | 1-2, 8-10 | E5 | Record onset, shift, impact, improvement or worsening and ongoing status independently. A delayed change need not identify one cause. |

## Mind, body and private experience

| File ID | Core page leads | Route | Decision and counterexample to preserve |
|---|---|---|---|
| M01 | 1, 9, 12 | E2 | Energy, mood, anxiety, activation and calm may diverge. Two opposite feelings need not become a middle rating. |
| M02a | 2-5, 8, 10-11 | E2 | Keep moment, day impression and phase separate. Preserve multiple shifts on a day alongside a different summary. |
| M02b | 1, 3, 7-9, 11 | E2 | A retrospective phase can have uncertain bounds and later correction. Do not expand it into synthetic daily ratings. |
| M03 | 1, 5, 8-9, 13-16 | E2 | Use the owner's words for initiation, attention, pleasure, effort and ability to disengage. Completion alone cannot establish ease. |
| M04 | 1-12 | E1 | Location, sensation, function, trajectory, relief and coping can stand apart. One positive change needs no illness category. |
| M05 | 1-9, 13 | E6 | Wanting two things, indifference, changed preference and what actually happened stay distinct. Allow a wish to fade. |
| M06 | 1-10 | E6 | Distinguish company, desired contact, quiet proximity, interaction, laughter alone and delayed fatigue. No person identifier required. |
| M07a | 1-7, 9-13, 15-18 | E6 | Desire, arousal, activity, experience and distress are independent. Inactivity supplies no zero and implies no problem. |
| M07b | 1-11, 14 | E6 | Private before, during and afterwards descriptions remain optional. Test private route, reverse links, previews, keyboard and restore. |

## Activity, conditions and place

| File ID | Core page leads | Route | Decision and counterexample to preserve |
|---|---|---|---|
| E01 | 1-9, 11 | E3 | Keep elapsed, moving and working time apart. A pause, stopping early or changed effort may be the point of the record. |
| E02a | 1-7 | E3 | Planned sets and actual attempts differ. An explicitly failed attempt with zero repetitions differs from a blank set. |
| E02b | 1-6 | E3 | Timed stillness, recovery, transitions, holds and skill practice can be meaningful activity. Never infer idle time from low motion. |
| E03a | 1-7 | E4 | Fan and AC can run together or intermittently. Setting, sensation, comfort, preference and ability to change it vary independently. |
| E03b | 1-6 | E4 | Daylight through glass, outside in shade, ventilation and walking are independent. Unknown close time stays unknown. |
| E04 | 1-9 | E4 | A brief nearby stay or changed home environment matters. Avoid location requirements and inferred end dates. |

## Practices

| File ID | Core page leads | Route | Decision and counterexample to preserve |
|---|---|---|---|
| P01 | 1-11 | E3 | Allow creation in Practices and two sessions on one date. Daily status remains a separate summary. |
| P02a | 1-7, 9-10 | E3 | A personal goal, reusable action and one actual occurrence need separate identities. Two goals may name the same measure. |
| P02b | 1-10 | E3 | Separate suggestion or assignment, decision, execution, adaptation and later helpfulness. Declining is compatible with later independent action. |

## Review and explanation

| File ID | Core page leads | Route | Decision and counterexample to preserve |
|---|---|---|---|
| R01 | 1-10 | UX6 | Review must reach the original day and records despite rollover, source filters and edits. Disclose the searched window. |
| R02 | 1-9 | E7 | An informal suspicion is revisable. Formal predictions keep the original version. No automatic resurfacing of sensitive memories. |
| R03a | 1-14 | UX6 | Separate owner words, received record, text, app mapping and personal evidence. Removing a mapping cannot delete the original. |
| R03b | 1-5, 8-9, 13-14 | UX6 | Show counts, uncertainty and missingness beside a result before detailed explanation. A blank day earns no verdict. |

## Classical interpretation

| File ID | Core page leads | Route | Decision and counterexample to preserve |
|---|---|---|---|
| C01a | 1-5, 7-9, 12-13, 15-17 | UX7 | Before attribution capture edition, locator, translation and commentary layer. A digital transcription alone does not settle a variant. |
| C01b | 1-2, 6-14, 16-18 | UX7 | Preserve original wording. Check polysemy, negation, encoding and genre before mapping a term. Withhold contested source labels. |
| C02a | 1, 3-12, 14-16 | E2 | Ordinary ease, enthusiasm, patience and difficulty starting belong alongside unpleasant states. No obligatory interpretation. |
| C02b | 1-4, 6-8, 11-12, 14-18 | E7 | Dreams, changed preferences and felt shifts can be recorded privately without importing clinical or prognostic claims. |
| C03a | 1-2, 4-7, 9-13, 15-16, 18 | M4 | A historical name cannot settle a modern food identity. Keep competing identifications unresolved. |
| C03b | 1, 3-7, 9-14 | M5 | Separate sensory report, preparation, overall amount, component amount and inferred quality. No automatic classical property. |
| C04a | 1, 3, 5-7, 11-12, 14-15 | M00 | Outside with company cannot establish eating conduct. Keep pace, comfort and distraction independent. Review the existing proxy separately. |
| C04b | 1, 3, 5-8, 10, 12-15 | E1 | Deferral, non-passage, effort and later relief differ. Preserve negative wording and avoid inferred causes. |
| C05a | 1-2, 4-9, 11 | E6 | Allow laughter outside conversation and keep older records. No privileged default shortcut or claim of exhaustive textual absence. |
| C05b | 1-6, 13, 15-23 | E2 | Pleasure, drive, heaviness and difficulty initiating need ordinary wording. Avoid a direct mood-to-doṣa translation. |
| C06a | 1, 5-7, 10, 15-17 | D1 | Resting awake, dozing, vigilance, sleep and restoration can differ. One quality rating supplies no sleep interval. |
| C06b | 1, 3, 5, 7-8, 10-14, 16-19 | E3 | Exertion, later fatigue and recovery are separate observations. A routine description creates no prescribed daily action. |
| C07a | 1-7, 9-13 | E4 | Stay, terrain, familiarity and adaptation differ. Never infer adaptation from days away or translate a place name into terrain. |
| C07b | 1-2, 4-7, 9-14 | E4 | Retain lived weather and season corrections separately from a calendar estimate. Do not silently change a cited tradition. |
| C08 | 1-2, 4-7, 10, 15-18 | E3 | A description, a prescription and a personally chosen practice differ. Recording an action confers no recommendation eligibility. |
| C09a | 1, 5-6, 10-13 | E5 | One product may have multiple purposes. Intended use cannot determine identity, dose or safety status. |
| C09b | 1-2, 7-10, 14, 17-19, 21-29 | E6 | Separate private reports from historical prescriptions and translation choices. No assumed partner, norm, diagnosis or score. |

## Uncommissioned and conditional work

- **U03/U04** use the earlier habit work plus UX8 on the target phone. Reopen if a real accessibility or return failure remains unexplained. **C10** requires a disputed passage that would change a live attribution. No generic history survey.
- **V01/V02** require testing actual retention and exposure across the private diary, exports, backups, shortcuts, notification and diagnostics. Results from an unrelated app cannot certify Guna.
- **I01–I03** stay in a synthetic local preview after meaningful manual destinations exist. Test refusing every proposal, partial acceptance, negation, multiple events and interrupted review. **I04–I06** remain deferred. Preserve the original privacy, price, rotation and ten eligible model–provider pair constraints if the external project ever reopens. A shortfall leaves live intake unavailable.
- Equipment acquisition and analysis-method research stay independent. Hand those projects a list of observed fields, precision, provenance, missingness, link semantics and excluded cases. No report here approves new collection or scoring.
