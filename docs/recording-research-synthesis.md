# Guna after the 73 reports

[Delivery plan and acceptance cases](recording-next-steps.md) · [Feature review](recording-intent-and-feature-gaps.md) · [Reading pack](Reports/Distill/Astra.md) · [Individual cards](Reports/Distill/Cards/) · [Research map](recording-research-map.md)

## The most important decision

**When I tell Guna “I ate”, I have finished recording.** I might add what I ate this evening. I might never remember the portion. The calendar should already show my meal, without an overdue task, a guessed portion or a second meal when I add the details.

This changes the earlier design. The notification plan proposed keeping an incomplete meal for review. That makes sense for a suggestion a device made, or for a button an unidentified person could press on a locked phone. Applied to an intentional statement by the owner, it would recreate the original problem in an inbox.

The distinction matters just as much when there is a lot to say. “I walked with a friend. The walk felt easy until the hill. I felt better afterwards, then exhausted later.” One outing, several aspects, two later observations, no asserted cause. The value comes from being able to recognise the outing again without doing the filing four times.

**My recommendation is to build the first complete experience around saving and finding a meal, alongside a correction to how Guna handles time.** The meal tests the smallest possible entry, multiple items, a familiar name, a changed serving, a later reaction, recall and edits. The time correction protects all of those journeys. Then prove the same approach against sleep, where different sources can disagree.

## How much confidence to put in this

I reviewed the Core of all 73 supplied cards, selected reserves, the prior audit, the current code at `fdc6077` and synthetic examples. The application logic and engine are unchanged from the audit revision. This is a synthesis of the supplied work. I have not independently reproduced every literature search, app comparison, licence statement or Sanskrit attribution. Several reports searched for a public Guna app. Only the repository establishes what this Guna does.

* **Observed** below means a current code path or reproduced behaviour. **Reported** means the cards identify a pattern or issue. **Proposed** means a product judgement grounded in that material and your stated preferences. A pattern repeated across papers that cite the same tool is one precedent.
* The strongest basis for optional detail is your description of abandoning entries. Product documentation and diary studies help identify failure modes. They do not prove a particular button layout will work for you. Vendor claims, anecdotes, clinical instruments and manuscript translations have different limits.
* I resolved the single CHECK in T01a. The [page 7 chart](Reports/Distill/Visuals/T01a-7.png) and prose referred to different denominators. The paper reports 90% claimed compliance overall and 92% on days with no binder opening. [Stone et al., BMJ](https://pmc.ncbi.nlm.nih.gov/articles/PMC111114/). Neither number predicts Guna usage.
* IDs throughout are **file IDs**. C08 covers practices, C09a substances and C09b intimacy. They correspond to original prompts C09a, C09b and C08 respectively. Page references in the cards lead back to the reports.

## 1. Decide what the user actually said

The recurring failure is that the app borrows the answer to one question to fill another. A portion is borrowed from a previous meal, the meaning of a time window from a clock, the identity of a medicine from a name, or the meaning of a skipped practice from a daily target. The details differ. The correction is to preserve the statement before interpreting it.

| What happened | What belongs in the diary | What remains open |
|---|---|---|
| I intentionally saved “ate” | One meal, as sparse as that. Searchable, editable and visible at the time precision supplied. | Contents, quantities and how it felt. Nothing is due. |
| I pressed Mark | My marker at capture time, if authenticated. It can stand alone forever. | Even the kind of event. Never translate the tap into onset or duration. |
| I typed “ate” and left without saving | Recoverable writing, separate from history. | Whether I meant to save it. |
| My watch or an extraction tool proposed a meal or sleep | Evidence awaiting a decision, with its source preserved. | Whether I accept it, or whether it is the same event as mine. |
| I said “I'm unsure whether I took it” | A saved memory of uncertainty. It can be found in the relevant context. | Neither a confirmed administration nor a missed dose. |
| I recorded “no pain” | An explicit negative with its own time and context. | Other symptoms, earlier pain and the rest of the day. |
| I cleared the pain field | No current answer, with the previous version retained under the existing history policy. | Clearing must not turn into a claim of no pain. |

A saved observation can be sufficient for **one** purpose and insufficient for several others. “Ate” can answer when I last recorded eating. It cannot supply a quantity. “Walked” can establish an outing. It cannot establish minutes, effort, completion of a target or measured steps. Keep eligibility specific to each use. Leave missing values alone by default. Offer explicit absence, uncertainty, inapplicability or zero only when the distinction carries meaning. Never make the person pick a type of missingness to finish.

There is one useful limit. Simply opening a tile doesn't establish an occurrence. A deliberate action such as “I ate” contains meaning. An untouched generic rating form does not. A marker remains available when a person can't even classify the moment.

Evidence · [U01a](Reports/Distill/Cards/U01a.md) · [U01b](Reports/Distill/Cards/U01b.md) · [U05](Reports/Distill/Cards/U05.md) · [T02](Reports/Distill/Cards/T02.md) · [T03a](Reports/Distill/Cards/T03a.md) · [T03b](Reports/Distill/Cards/T03b.md) · [S04a](Reports/Distill/Cards/S04a.md) · [P02a](Reports/Distill/Cards/P02a.md) · [P02b](Reports/Distill/Cards/P02b.md) · [R03a](Reports/Distill/Cards/R03a.md)

## 2. What to fix before more detail can be trusted

I exercised the current Python readers with synthetic records in UTC, using a 03:00 day boundary. These are findings about the information the code consumes. They do not assess the quality of statistical methods.

| Input | Observed behaviour | Product consequence |
|---|---|---|
| Approximate 13:00 point, represented by 12:45–13:15 | Pulse returned 0.5 h. Regularity placed it on its grid. The night HR selector accepted it. The sleep-hours target and the sleep reader in two_lows returned no duration. | The same report acquires and loses duration across screens. |
| An actual approximate 23:00–07:00 interval | Pulse returned 8 h. The exact-only readers declined it. Both this and the point above can carry `within_30min`. | A blanket ban on approximate times would discard a real distinction. Record the shape of the time separately from its precision. |
| A night-part rating with no interval supplied | Pulse returned no hours. The night HR selector nevertheless accepted the broad part of day as a candidate sleep window. | Selecting a window already makes an assumption, even if there are no HR samples to show. |
| 23:00–07:00 at 4/5, followed by another sleep around 13:00 at 1/5 | Pulse showed 8 h beside 1/5. Morning separately selects the latest-ending eligible draft. | A day and a session are different identities. The longest session and latest report can both be real and give a false impression together. |
| AC or fan now versus sometime in a five-hour evening | The earlier test produced 0.25 h versus 5 h of weighting. Fresh air can use a default 30 minutes. | These are internal assumptions. Keep them out of reported durations and prevent unknown exposure from entering as known. |
| A medicine profile with a first dose, plus known product but missing amount | The relative-amount helper returned 1.0. It also has a fallback for incompatible units. Food weighting similarly falls back to a usual portion. | Simply relaxing form validation could turn unknown quantities into full reference amounts. Keep uncertain use and unquantified records out of incompatible readers. |
| Outside and with people | The eating-rules helper returned conflict. Its own comment identifies this shortcut as an app mapping. | Neither answer says the meal was hurried, distracting or uncomfortable. Preserve the two facts. Withdraw that proxy from claims about conduct. |

The last two examples are particularly important before changing the forms. A nullable field at the top of the app does not preserve uncertainty if a later reader fills it back in.

Code trail · [time input](../app/src/main/kotlin/app/guna/tracker/entry/When.kt) · [store](../engine/src/guna_engine/store/store.py) · [Pulse](../engine/src/guna_engine/baselines.py) · [Regularity](../engine/src/guna_engine/regularity.py) · [night HR](../engine/src/guna_engine/night_hr.py) · [sleep detail](../engine/src/guna_engine/sleep_bouts.py) · [target](../engine/src/guna_engine/analysis/targets.py) · [two lows](../engine/src/guna_engine/two_lows.py) · [quality weights](../engine/src/guna_engine/quality_ledger.py) · [medicine](../engine/src/guna_engine/medicine.py) · [meal context](../engine/src/guna_engine/incompatibility.py)

Evidence · [T01a](Reports/Distill/Cards/T01a.md) · [T01b](Reports/Distill/Cards/T01b.md) · [S01](Reports/Distill/Cards/S01.md) · [S02](Reports/Distill/Cards/S02.md) · [E03a](Reports/Distill/Cards/E03a.md) · [E03b](Reports/Distill/Cards/E03b.md) · [F01b](Reports/Distill/Cards/F01b.md) · [S03b](Reports/Distill/Cards/S03b.md) · [S04b](Reports/Distill/Cards/S04b.md) · [C04a](Reports/Distill/Cards/C04a.md)

## 3. One day worth opening again

The calendar request is the other half of recording. A person who comes back to “Food · manual” six times cannot tell whether yesterday's effort bought them anything. My proposed test is whether this day can be understood before opening the first detail.

| When | What I can recognise | What stays clear |
|---|---|---|
| Since about Tuesday | A phase I described as “hard to get started” | Still ongoing as last reported. No invented daily scores. |
| 23:10–07:05 | One night crossing the date boundary | Watch interval, my rating and a disputed wake remain distinguishable. |
| On waking | Rested 4/5 | The relevant night, if linked. Otherwise a morning impression. |
| Morning | Mood low, later felt excited and still tired | Two observations, no continuous mood implied between them. |
| Around 13:00 | Lunch · dal twice · second serving much spicier | Approximate point. Portion unknown. |
| After lunch | Uncomfortable, unsure why | Relative order survives even with no exact time. |
| 16:20–17:00 | One walk · company · daylight · part of my practice | One duration. Several ways to find it. |
| Evening | AC and fan on and off · still felt too warm | A condition remembered within a window. No five-hour bar. |
| Time forgotten | A quiet moment worth remembering | Appears on the known date. If even that is unknown, searchable by the writing and capture date. |

**One destination, different readings.** Make the day list the primary account with plain times, short distinguishing details, concurrent groups and a small ongoing section. A proportional view can show overlap where intervals are actually known. Points need touch targets without invented lengths. A rating is a sample. An open phase is not a line interpolated between samples.

A week should let me compare rhythms and overlaps. A month should help me find the right day, including counts of repeated meals and spanning stays. Both return to the same occurrences. A crossing-midnight sleep is reachable from both days and still counted once. Reveal only requested layers of received data, pending suggestions and private subjects. A blank date makes no claim about how the day went. A filter that hides results must be visible.

**Two ways back.** “What happened last Thursday?” starts in Calendar. “When was that extra-spicy second serving?” starts in search. Both must reach the same record and its history. Recently saved or edited is separate from recently occurred. Repair remains possible after a transient Undo has gone. If an old summary or forecast is frozen, show what was known then alongside the amended account, without rewriting the original.

Evidence · [T05a](Reports/Distill/Cards/T05a.md) · [T05b](Reports/Distill/Cards/T05b.md) · [T06](Reports/Distill/Cards/T06.md) · [M02a](Reports/Distill/Cards/M02a.md) · [M02b](Reports/Distill/Cards/M02b.md) · [R01](Reports/Distill/Cards/R01.md) · [R02](Reports/Distill/Cards/R02.md) · [R03b](Reports/Distill/Cards/R03b.md)

## 4. What deserves richer recording

Read the following as **possibilities for an interested moment**. Each row starts with a finished observation. Further details are independent. A phrase, a personally useful repeated choice or a linked later observation can be enough. The options are neither a universal form nor a list of new Home buttons.

### Food, drink and digestion

| I can finish with | Details that would make the record recognisable later | Distinction to protect |
|---|---|---|
| I ate | Meal, multiple names pasted or tapped together, repeats, shared plate, leftovers, additions, second helpings, home or restaurant version | Normal entry and Recap interpret the same list alike. Preview ambiguous splits, preserve repetitions, never silently add a pending item twice. |
| Dal | My familiar name in my own script or spelling, a personal recipe if known, ingredients I actually know about this time | A name in my history, a possible match, a reference recipe and confirmed ingredients are different. “Dal” remains a complete description even if the matcher can't resolve it. |
| Second helping was unusually spicy | Compared with usual, absolute intensity, serving temperature, oiliness, texture, freshness, sweet/sour/salty impression, preparation or a change in recipe | Preserve the particular serving. “Tasted stronger” does not prove the cook changed the recipe. “Hot” can remain ambiguous. |
| A small amount | Overall amount, amount of a particular food, how much was served, eaten or left, uncertain share | Never split a plate equally and present those shares as reported. Carry item names forward separately from yesterday's portion or reactions. |
| Had coffee | Name, mixture, amount with unit, shared or sipped over time, known strength, meal association, independent thirst | One drink can appear under food, fluids and substances. A cup is not automatically a known caffeine dose. |
| Couldn't enjoy lunch | Before, during and after. Hunger, desire, appetite, previous digestion, pace, distraction, comfort, fullness, liking and unlisted sensations | Liking differs from wanting. Eating out and company are context. A later symptom can link to a meal, a serving, several possibilities or none. |
| Tried, nothing passed | Urge, urgency, delay, attempt, whether anything passed, mixed forms, quantity, colour, effort, gas, pain, incomplete feeling, relief, later discomfort, urgency returning, practical disruption | Attempts, visits and movements differ. No urge, no passage and no entry differ. A stool type is meaningful only when applicable. Preserve private wording for details the person chooses to disclose. |

There is no need to settle the licensing or coverage of a comprehensive food database to make personal food entry useful. Start from the person's repeated names and explicit associations. Never silently equate an Indian household term with a species, commercial recipe or historical food. Reuse rights and provenance become separate decisions if a catalogue is later bundled.

Evidence · [F01a](Reports/Distill/Cards/F01a.md) · [F01b](Reports/Distill/Cards/F01b.md) · [F02](Reports/Distill/Cards/F02.md) · [F03a](Reports/Distill/Cards/F03a.md) · [F03b](Reports/Distill/Cards/F03b.md) · [F04](Reports/Distill/Cards/F04.md) · [F05](Reports/Distill/Cards/F05.md) · [F06](Reports/Distill/Cards/F06.md) · [C03a](Reports/Distill/Cards/C03a.md) · [C03b](Reports/Distill/Cards/C03b.md) · [C04a](Reports/Distill/Cards/C04a.md) · [C04b](Reports/Distill/Cards/C04b.md)

### Sleep, medicines, substances and changes afterwards

| I can finish with | Details that matter on a richer day | Distinction to protect |
|---|---|---|
| Slept poorly | Resting, trying to sleep, remembered onset, wakes, time awake, reasons, return to sleep, dreams, dozing, nap, final awakening, getting up, how soundly I slept, ease of waking, how restored I feel | A complaint without a clock is meaningful. Time in bed, a detected interval, my estimate and next-morning restedness answer different questions. |
| Used something to sleep | My name for it, known product, formulation and amount if remembered, intended purpose, time, other uses, link to a particular sleep | A generic aid flag can stay generic. A named dose can be selected from sleep, or a dose can be linked to sleep later. Both views point to one use. |
| I remember the name only | Local alias, exact label including suffixes, form, claimed ingredients, known formulation or a changed product | Retain the original wording. A name, a package label, a verified formulation and a dose actually taken require different evidence. Don't resolve by resemblance. |
| Not sure I took it | What was planned, known action, explicitly didn't take it, reason, uncertainty, later correction | Never turn uncertainty into an administration, missed dose or instruction. Keep high-stakes confirmation private and manual. |
| Had a substance | Own product name even under Other, category, mixture, route, amount or share as remembered, strength if known, context, purpose, repeated use or intermittent period | An unnamed quantity does not establish active content. A preceding meal isn't the same as remembering how full I felt. |
| I felt different | What changed, when first noticed, welcome or distressing, body location, impact on function, change over time, mixed effects, return to normal or still ongoing | Preserve the effect without forcing a cause. Link one or more candidates later. Record a second impression without replacing the first. |

**Worked night.** From Sleep I should see the existing, privately logged aid I selected, and from that dose I should see the associated night. An unlinked but temporally nearby item is only a candidate. If I used two different aids, proximity cannot combine them. If I enter a morning rating before sync, it remains mine when a night and a nap arrive. I can select the relevant session, describe the whole night across several sessions or leave the impression unlinked. Revised imports change their own account. They cannot erase my rating or resurrect a dismissed item without showing why it returned.

Evidence · [S01](Reports/Distill/Cards/S01.md) · [S02](Reports/Distill/Cards/S02.md) · [S03a](Reports/Distill/Cards/S03a.md) · [S03b](Reports/Distill/Cards/S03b.md) · [S04a](Reports/Distill/Cards/S04a.md) · [S04b](Reports/Distill/Cards/S04b.md) · [S05a](Reports/Distill/Cards/S05a.md) · [S05b](Reports/Distill/Cards/S05b.md) · [S06](Reports/Distill/Cards/S06.md) · [T04a](Reports/Distill/Cards/T04a.md) · [T04b](Reports/Distill/Cards/T04b.md) · [C06a](Reports/Distill/Cards/C06a.md) · [C09a](Reports/Distill/Cards/C09a.md)

### Mental, physical and intimate experience

| I can finish with | Details worth preserving | Distinction to protect |
|---|---|---|
| Low energy | Mood, anxiety, activation, calm, agitation, mixed feelings, what changed or stayed the same | Energy alone is valid. A good mood can coexist with exhaustion. Opposite feelings needn't cancel into neutral. |
| I think this started last week | Approximate start, still ongoing, interruptions, change in character, remembered ending, earlier accounts and a later reinterpretation | A moment, a day impression and a phase are different. A missing day supplies no rating. A retrospective phase can disagree with the diary. |
| Couldn't start | Wanting to act, being physically weak, foggy, hollow, heavy, fearful or unable to disengage from something else. What I could still do | Describe felt state, function and explanation separately. Pleasant immersion can make stopping difficult. Crying need not bring relief. |
| Felt physically better | Location, sensation, trajectory, comfort, symptoms during an illness, interference, coping and relief | One-off signs and an extended illness can be related. A positive change deserves the same expressive room as discomfort. |
| Wanted quiet | Specific object or preference, intensity, simultaneous competing wishes, whether it faded, was acted on, deferred or blocked | Wanting rest and movement together differs from indifference. A behaviour doesn't establish desire. |
| Enjoyed a conversation | Company or solitude, wanted versus actual contact, quality, laughter, quiet companionship, social effort and delayed fatigue | Let laughter stand alone when meaningful, including alone. Don't require names or turn proximity into interaction. |
| Desire changed | Interest, arousal, how usual it felt, welcome or intrusive, whether it mattered to me | Desire can exist without an activity and vice versa. Neither record requires the other. |
| Sexual activity | Optional private description of what happened, solo or shared if relevant, approximate length, experience, comfort or pain, satisfaction, mixed feelings and afterwards | No compulsory partner identity, implicit desire score, assumptions about the experience or automatic public resurfacing. Control visibility before collecting richer details. |

**Experience the current catalogue misses.** Relief after declining something, looking forward to an ordinary routine, a quiet day that felt good, effortless breathing, a task that suddenly became easy, a thought left unsaid, a changed wish or a moment of connection can be the only interesting thing about a day. Give these a home in the same recording flow through a few words and optional context. Let repeated personal words become easy to reuse. Resist turning each into a new tracker. An intentionally vague description is sometimes the most accurate or private one.

Evidence · [M01](Reports/Distill/Cards/M01.md) · [M02a](Reports/Distill/Cards/M02a.md) · [M02b](Reports/Distill/Cards/M02b.md) · [M03](Reports/Distill/Cards/M03.md) · [M04](Reports/Distill/Cards/M04.md) · [M05](Reports/Distill/Cards/M05.md) · [M06](Reports/Distill/Cards/M06.md) · [M07a](Reports/Distill/Cards/M07a.md) · [M07b](Reports/Distill/Cards/M07b.md) · [U07](Reports/Distill/Cards/U07.md) · [C02a](Reports/Distill/Cards/C02a.md) · [C02b](Reports/Distill/Cards/C02b.md) · [C05a](Reports/Distill/Cards/C05a.md) · [C05b](Reports/Distill/Cards/C05b.md) · [C09b](Reports/Distill/Cards/C09b.md)

### Movement, conditions, place and deliberate practices

| I can finish with | Details worth preserving | Distinction to protect |
|---|---|---|
| Walked | Personal activity name, purpose, terrain, company, effort as it changed, discomfort, ending and recovery | Movement, exercise and completing a practice can be three views of one outing. A workout label doesn't establish effort. |
| Did part of a workout | Planned versus performed exercises, sets, repetitions, load and unit, failed attempt, intervals, distance, pace, rests, holds, skill work, reasons for stopping | Total elapsed, actively moving and timed work differ. A hold or intentional rest can belong to the activity. Stopping early can be the intended decision. |
| Fan was on | AC and fan together, setting, speed, direction, proximity, windows, intermittent use, actual thermal sensation, comfort, preference and ability to change it | A room setting is different from the person's experience. Lack of use can reflect access. Never assume a whole evening of exposure. |
| Got some light | Indoors by a window, outdoors in shade, brightness as felt, relative to waking, multiple periods, fresh air and ventilation | Daylight, outdoors, fresh air and exercise may overlap. No inferred walk from an open window or invented minutes for either. |
| Was away | Familiarity, sleep environment, routine change, travel, arrival and departure as remembered, perceived climate, local change of season | A short nearby stay may matter. No location, terrain class, official season or end date should be necessary. Home can feel different too. |
| Did my practice | Personal name, individual sessions, partial or adapted action, actual amount and unit, deliberately skipped, declined an offer, or explicitly didn't do it | A goal, an offer, a comparison assignment, an action and a later judgement of helpfulness are independent. No automatic failure on silence. |

**The Practices problem is partly a problem of identity.** Allow creation at the point of recording, with the same everyday wording in Today and Habits. A named action can happen once before a routine exists. A routine can refer to it later. A shared catalogue link cannot decide that two personal intentions are the same. A second session doesn't overwrite the first. Undoing the statement “this counted for my practice” leaves the underlying walk intact.

Move the raw measure identifier out of ordinary entry. A person can report something independently without receiving a recommendation. A declined suggestion does not mean the action never happened. Existing recommendation gates and medicine safeguards stay in place. Planning, comparison participation and source choices remain available to people who seek them out.

Evidence · [E01](Reports/Distill/Cards/E01.md) · [E02a](Reports/Distill/Cards/E02a.md) · [E02b](Reports/Distill/Cards/E02b.md) · [E03a](Reports/Distill/Cards/E03a.md) · [E03b](Reports/Distill/Cards/E03b.md) · [E04](Reports/Distill/Cards/E04.md) · [P01](Reports/Distill/Cards/P01.md) · [P02a](Reports/Distill/Cards/P02a.md) · [P02b](Reports/Distill/Cards/P02b.md) · [C06b](Reports/Distill/Cards/C06b.md) · [C07a](Reports/Distill/Cards/C07a.md) · [C07b](Reports/Distill/Cards/C07b.md) · [C08](Reports/Distill/Cards/C08.md)

## 5. What the Charaka work changes

These are decisions about Guna informed by the supplied textual reports. They are not independent Sanskrit findings. A contemporary observation needs no verse to justify saving it. Attributing a particular interpretation to a text requires a much higher standard.

| Question | Decision for Guna | Evidence boundary |
|---|---|---|
| Does “Laughed in conversation” merit its own privileged button? | No basis emerged for giving that exact label special status. Keep historical entries accessible. Offer laughter in ordinary personal or social recording, independently pinnable. | C05a examined different functions of laughter, including eating, conduct and debate. Its incomplete textual coverage cannot prove universal absence. C05b warns against collapsing context. |
| Do eating outside and being with people establish a failure of eating conduct? | Remove that implication. If relevant, allow actual ease, pace or distraction to be reported. | C04a distinguishes circumstances and conduct. The code itself calls this mapping its own. The recommendation stands even without resolving a translation. |
| Does “spicier” determine a traditional property? | Keep the perception, what it was compared with and its scope. Keep a traditional interpretation separate and optional. | C03a and C03b report disputes in naming and distinctions between taste, processing, quantity and inferred properties. |
| Is Away a terrain judgement? | Use everyday travel or stay wording. Offer land type as an optional specialist detail. Keep actual weather, indoor conditions and familiar routine independent. | C07a and C07b distinguish place, adaptation and lived season. No visit length here establishes adaptation. |
| What useful concepts were missing? | Investigate spontaneous ease, enthusiasm, patience, feeling restored, an urge and its aftermath, dozing versus rest, dreams, changing preferences and difficulty initiating an action. Start with everyday wording and relationships. | C02a, C02b, C04b, C05b and C06a/b provide leads. Some passages concern illness or practitioner assessment. Do not import prognoses, diagnoses or moral judgements. |
| What about practices, substances and intimacy? | Keep purpose, voluntary action and experienced result separate from any instruction, norm or historical interpretation. | C08, C09a and C09b discuss mixed contexts and translation choices. No expansion of treatment guidance follows. |

**Attribution gate.** Before a particular claim is shown as classical, retain the named work, edition or translation, section and passage, what it actually supports, any commentary, the app's additional mapping and unresolved uncertainty. Mark unverified cases as such or leave the attribution out. A source preference affects suggestions. It should never relabel the person's words. For isolated uncertainties use a passage check, starting with the references in C01a and C01b. Do not fund another full-text survey.

Evidence · [C01a](Reports/Distill/Cards/C01a.md) · [C01b](Reports/Distill/Cards/C01b.md) · [C02a](Reports/Distill/Cards/C02a.md) · [C02b](Reports/Distill/Cards/C02b.md) · [C03a](Reports/Distill/Cards/C03a.md) · [C03b](Reports/Distill/Cards/C03b.md) · [C04a](Reports/Distill/Cards/C04a.md) · [C04b](Reports/Distill/Cards/C04b.md) · [C05a](Reports/Distill/Cards/C05a.md) · [C05b](Reports/Distill/Cards/C05b.md) · [C06a](Reports/Distill/Cards/C06a.md) · [C06b](Reports/Distill/Cards/C06b.md) · [C07a](Reports/Distill/Cards/C07a.md) · [C07b](Reports/Distill/Cards/C07b.md) · [C08](Reports/Distill/Cards/C08.md) · [C09a](Reports/Distill/Cards/C09a.md) · [C09b](Reports/Distill/Cards/C09b.md)

## 6. What makes the app worth opening

The reports offer competing precedents. Here is the judgement I would try first for Guna.

| Tension | Proposed choice | How it could be wrong |
|---|---|---|
| One easy way in versus familiar shortcuts | Keep Today useful to someone who knows the category and someone who doesn't. Try one plain-language entry point with local search, a few stable pins and a short view of today. Preserve a direct check-in. | If a familiar action becomes harder, the general entry point has taken too much space. |
| Speed versus privacy | Quiet, owner-chosen shortcuts. Keep private subjects out of default surfaces, previews, search snippets and unsolicited memories. Let the owner opt into a private shortcut deliberately. | Hiding content without a discoverable private route can make it seem lost. Test recovery as well as concealment. |
| Detail versus visual burden | Let a saved record itself offer the next useful action. “How did it sit?” belongs beside a recognisable meal. Adding detail never gates the first save. | If people assume the first save is provisional, the wording or state model has failed. |
| Familiarity versus accidental carryover | Reuse names, routines and explicitly selected templates. Show exactly what a repeat will bring forward. Past reports retain their own versions. | Excessive confirmations defeat reuse. Reserve scrutiny for changed facts and consequential actions. |
| Recall versus unsolicited resurfacing | Encourage return through a day the person recognises. Review stays user-initiated. Replace guilt-inducing coverage emphasis with the experiences they chose to save. | A person looking specifically for coverage should still be able to inspect it. |
| A personal suspicion versus a prediction | Allow “maybe the late meal mattered” to remain a dated thought with several possible links. Formal hunches, probabilities, comparisons and later outcome judgements remain separate, deliberate choices. | Converting a thought into a prediction without consent makes informal observation costly. |

**Readings, review and trust.** From Pulse, Patterns, Weekly review, Earlier times like this, Similar meals & spice and “Last time I…” a reader should be able to inspect the actual records, their dates and any omissions. Never show Illness or Travel as empty simply because the filter cannot recognise a record. If the balance chart has only one family of signs, the other family remains unreported. Pausing a view and pausing collection deserve distinct wording. Keep protective warnings visible under the existing policy.

For suggestions, forecasts, What the data says, Hypothesis Lab and Comparisons, distinguish what I reported, what a source supplied, what a text says, what Guna inferred and what my own observations support. Make “why am I seeing this?” answerable without reading Engine details. A preference for classical material is never personal evidence.

**Settings and recovery.** A personal pack is a source of familiar items, not proof of what happened. Search one's own vocabulary and the help vocabulary separately. Update the offline Guide after meanings settle. Explain retention at the moment of retraction, import, export, restore or enabling a public surface. Include the fate of historical versions, scratch drafts and independent backups. Keep sensitive text out of diagnostics. Review the phone signal summaries, Health Connect status and draft inbox as routes to inspect source coverage, separately from the other project's work on what the devices can collect.

Evidence · [U02a](Reports/Distill/Cards/U02a.md) · [U02b](Reports/Distill/Cards/U02b.md) · [U06](Reports/Distill/Cards/U06.md) · [U07](Reports/Distill/Cards/U07.md) · [T04a](Reports/Distill/Cards/T04a.md) · [T04b](Reports/Distill/Cards/T04b.md) · [T06](Reports/Distill/Cards/T06.md) · [R01](Reports/Distill/Cards/R01.md) · [R02](Reports/Distill/Cards/R02.md) · [R03a](Reports/Distill/Cards/R03a.md) · [R03b](Reports/Distill/Cards/R03b.md)

## 7. Does anything still need Deep Research?

**No additional Deep Research batch is justified before the first build and personal trial.** This does not clear every future decision. In particular, nothing in these reports establishes that any external AI route is suitable for private diary content.

| Omitted work | Disposition | What would reopen it |
|---|---|---|
| U03, appeal after a gap | Use the existing habit work plus U02b and U07. Test returning after a lapse without a backlog or a score. | Concrete repeated avoidance that the personal trial and existing evidence do not explain. |
| U04, accessibility | Test large text, one-handed use, TalkBack, keyboard and correction paths on the actual device. | A specific unresolved platform behaviour justifies a targeted documentation check. |
| C10, additional textual work | No general repeat. C05a already supports dropping the special prominence of the label without claiming the text never mentions laughter. | A contested passage that would change a live attribution or rule. Verify that passage and its edition first. |
| V01 and V02, privacy | Required product and implementation review before sensitive expansion. Use synthetic canaries in the actual app, backups, widget and notification. | A new trust boundary or concrete unresolved retention issue. A generic review cannot certify this build. |
| I01–I03, optional intake | Test a description against the same manual data model using local synthetic proposals. Include negation, several events, no times, duplicates, sensitive spans, missing fields and stopping halfway. | A repeated failure after the target meanings are clear. Commission a narrow study only for the remaining problem. |
| I04, credentials and consent | Keep live transport off. Review the chosen architecture and actual payload before adding credential entry. The guide alone cannot constrain a remote service. | A concrete provider path or helper proposal requires current primary documentation and privacy review. |
| I05 and I06, price, capability and retention | Defer until external intake is close. Keep the original capability, off-peak cost ceiling, at least ten distinct eligible model–provider pairs and per-query rotation. | Recheck the exact route, operator, exceptions and terms then. A shortfall leaves external intake unavailable. No silent relaxation. |

Other narrow checks may be needed before redistributing food vocabularies, medication reference material, questionnaire wording or a scale illustration. Flagged rights claims in these cards are leads for review, not clearance. Personal text and independently written everyday descriptions need not wait for the catalogue decisions.

## Where the original list stands

Actions 1–15 are addressed by the shared recording decisions and privacy test gates above. Actions 16–25 have a textual disposition, with passage-level issues kept open. Actions 26–55 are covered by the domain and review findings. Actions 56–61 have explicit conditions for further work. Actions 62–64 lead into the [delivery plan](recording-next-steps.md). This is coverage of the questions, not a claim that the app has implemented them.
