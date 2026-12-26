# Guna through the eyes of the person recording

**Current-state analysis · Android and local engine · `c32621b`**

Guna is good at keeping a private record of answers to specific questions. It is much less good at preserving an experience in the form in which a person remembers it. That difference shows up both when there is very little to say and when there is a lot to say.

[Recording](#1-the-experience-of-recording) · [Time and calendar](#2-time-ongoing-things-and-the-calendar) · [Food and bowel](#3-food-and-digestion) · [Sleep, medicines and substances](#4-sleep-medicines-substances-and-what-followed) · [Mind, body, intimacy and company](#5-how-i-felt-what-i-wanted-and-what-i-did) · [Exercise and surroundings](#6-physical-activity-and-surroundings) · [Practices and measures](#7-practices-measures-suggestions-and-experiments) · [Notes, hunches and analysis](#8-notes-predictions-and-looking-back) · [Watch, phone and privacy](#9-the-watch-phone-and-privacy-controls) · [AI intake](#10-ai-intake) · [Overall finding](#11-what-the-examples-have-in-common)

## What I think you want from Guna

My reading of the intent is that **a small true observation is already a successful entry**. Analysis is one possible later use. Remembering what happened, describing a change, recognising a personal pattern and making a future decision are valuable independently.

Consider three entirely ordinary things someone might remember about a meal.

* “I ate.” This is useful evidence about timing even if portion, hunger and contents are forgotten.
* “Same food as usual, but the second serving was much hotter.” The object, the serving and the departure from a personal norm all matter. Hot to the touch and pungent are different observations.
* “I felt uncomfortable afterwards. It might have been the food, or something I took earlier.” The experience, the temporal relationship and the person's explanation have different degrees of certainty.

Guna has an unusually good way to express one part of the second account. It struggles with the first and fragments the third. The same pattern recurs across the app.

I see six tests of fit in the request.

1. **Effort can vary.** On an exhausted day the fact alone counts. On an observant day the interesting part may be a very specific exception. Neither implies willingness to fill in an unrelated answer.
2. **A person's vocabulary has continuity.** A dish, preparation, medicine, practice or type of exercise can become familiar. Its name, its usual characteristics and what happened on one occasion are different things.
3. **Time carries meaning.** A moment, a change, a continuing state, a repeated action, a stretch of days and uncertainty about the clock are different. A day may contain several different moods, meals, rests and doses.
4. **One experience can belong to several parts of life.** A walk can be exercise, daylight, social time and a practice. One dose can be a medicine taken for sleep with a later felt effect. Proximity in time alone doesn't establish those relationships.
5. **Personal observations have standing.** A classical source, an app author's interpretation, a sensor estimate, a self-report and a personal suspicion each answer different questions. An observation can be worth keeping before a theory exists for it.
6. **The appeal is recognition and trust.** Finding a familiar experience, seeing what was different and understanding what followed are reasons to return. Privacy includes what is visible on a screen, the ability to leave things unknown and confidence about what the app inferred.

The repository describes a private, self-correcting guṇa–doṣa tracker. It records inputs, estimates state, offers bounded choices of measures and evaluates selected predictions against subsequent reports. That purpose helps explain why some tiny observations have dedicated buttons while large areas of life have almost no internal detail. The app's categories often mirror questions the engine was built to ask. Your intended record is broader than those questions.

### How to read this review

I checked the 27 entry definitions, the Android routes and controls, the local readers of those records, bundled content, selected history and existing phone-size renders. I used synthetic data for the matching, validation and timing checks. I did not inspect a personal pack, private records, the installed phone build or a live Watch sync. A device capability, a signal available through Health Connect, a record imported here and an observation visible to you are four separate claims.

**Missing** below means missing from the relevant structured record or user-facing workflow. Almost any sentence can go into a standalone Note. That does preserve the words. It rarely preserves their relationship to the thing being described. Where I identify a reader I am describing existing behaviour, without judging the medical or classical validity of its assumptions.

## 1. The experience of recording

| Surface | What works now | Where it falls short |
|---|---|---|
| Today and shortcuts | Today combines morning restedness, check-in, practices, quick entry, readings and recent history. Up to six shortcuts adapt to use or can be pinned, reordered and hidden. Note has its own route. | It takes familiarity to tell whether to use a scale, a shortcut, a practice or an earlier entry. Frequency can make a rarely needed observation harder to find. The supplied 360 dp example puts Sexual activity and Libido on the initial screen alongside everyday entries. Hiding a tile leaves it under All. |
| All and More | All contains 24 general entry routes and Hunch. Two further kinds are reached from their parent records. Today, Pulse, Patterns and More are the four main destinations. More groups review, experiments and setup. | All looks exhaustive while two follow-ups live elsewhere. More mixes actions, questions, technical diagnostics and settings. Some links recur farther down Today. Knowing the app's terminology often comes before being able to describe what happened. |
| Check-in | Phase, mood and energy can start unset. There are named endpoints, explicit zero, Clear, compact and large controls, expandable signs and an optional note. | Low and High mean different things on adjacent scales. Mood and energy must be answered together. A partial pair can hold up an otherwise useful check-in. Prefill 0 (calm) reports three actual zeroes. That says more than “nothing else comes to mind”. |
| One Save | Several sign groups can be recorded together. There is feedback, editing and undo. | The result is several records at the current part of day, including a separate note. The reason those answers were given together is hard to recover. Morning has its own save, practice taps take effect immediately and ordinary forms have their own time and save controls. |
| Interrupted entry | Today and new-entry forms retain unfinished work with Resume and Discard. Edits to saved entries don't replace new-entry drafts. | A remembered draft still awaits completion. It doesn't count as a saved observation. The separate Drafts inbox deals with detections, so “I left something unfinished” and “the watch thinks something happened” have different homes. |
| Corrections and recent history | Recent shows five entries and expands to a bounded list of up to 20, with time and short summaries. Detail distinguishes occurrence from logging, shows history and allows supported edits, retraction and some relinking. | Recent is ordered by occurrence. A correction or entry about last week can be hard to find just after saving. Two summary fields often omit the detail that distinguishes repeated events. Retraction stops counting an entry but preserves its history. |
| Home-screen widget | Quick access to Today, Food and Note, and up to three habits. Discreet display is available. | The habit cycle covers done, skipped and unset. It lacks the full distinction between skipped and explicitly not done. The widget offers little help with an ongoing event or a description spanning categories. |

**How the screens feel.** In the 360 dp renders, generous targets, muted colours and a clearly visible Save make many individual actions approachable. The dark, enlarged-text example still shows all six shortcuts, but only phase and mood fit above the bottom navigation. Both sliders look centred when unset, so the words “Not set” carry an important distinction. With Note expanded, the keyboard-focused example puts text and the relevant Save at opposite ends of a long card. I assessed the layout from existing renders. I haven't verified keyboard behaviour or TalkBack on a device. The screen offers many ways to supply information before it shows much of the day already lived.

**What a low-effort entry actually costs.** I checked the local validation rules with a supplied time. Food names alone failed without portion. A walk failed without intensity. Gas failed without a stool type. Mood failed without energy. One body sign succeeded. Sleep, Sexual activity, Daylight, Company and Laughed in conversation can have empty detail payloads. Some screens still require a time choice or other interaction. The threshold for being worth recording changes from one tile to the next. In the other direction, the blank Sleep and Exercise interval controls can make both endpoints seem compulsory even when another time choice is available.

Many yes/no-looking chips in the general forms store a positive flag or leave it out. An untouched chip often cannot distinguish “definitely no” from “I didn't answer”. The opposite problem occurs when a required rating encourages a guess. Both affect the meaning of the record before any analysis begins.

## 2. Time, ongoing things and the calendar

**More → Calendar** is real. It answers “which days have something recorded?” much better than “what was going on at that time?”

* The month shows up to three distinct kind labels in alphabetical order, overflow, draft indicators and bars for certain stretches and stays. Several meals can look like a single Food label. A high and a low phase look alike.
* Opening a day gives kinds and sources, draft information, stays, stretches and backfilling. The engine supplies time bounds and precision for individual entries. The Android list omits their times and values. Opening each detail separately is how the person reconstructs the day. Passive readings are counted separately and omitted from the list of individual events.
* A mood is a sample. A phase rating is a sample for a day. An imported phase history can cover a range. Sleep can cross midnight. None of these appears alongside meals, doses, practices and signals on a shared clock. There is no single view of overlaps, gaps, changing intensity or what was still in progress.
* The phone's Calendar signal is a separate aggregate of busyness and event counts. It doesn't supply this missing personal chronology. Guide search searches instructions. There is no corresponding general search through the diary.

**The meaning of “when” varies.** Manual forms support Now, recent offsets, exact or approximate time and broad day parts. Approximation can be stored as a 30-minute window. Yesterday can start at evening, while point entries added from Calendar can start at morning. These defaults have meaning if left untouched. The logical day can roll over from midnight through 5 am, with 3 am the default. The day of recording, start day and wake day may all differ.

Sleep and Exercise have a from–to path including overnight entry. Away has arrival and departure. A separate stretch mechanism supports typical food, exercise, substance, fresh air and measures, plus continuing AC/fan or Note records. It can represent exceptions, confidence and ranges where applicable. A specific entry can supersede a summary for that day. These are valuable for reconstructing a forgotten week. They cannot identify individual sessions within the summary, and they do little for something that started this afternoon and is still happening. There is no general open-ended episode with an evolving account.

**Precision can change the conclusion.** In a local synthetic check, a sleep recorded only as “around 1 pm” contributed **0.5 hours** to Pulse. The 30 minutes expressed uncertainty about the clock. No duration had been reported. A similar distinction affects AC/fan below. These are cases where a sparse record can acquire extra meaning in the engine.

## 3. Food and digestion

### Food · `food`

**There are three different senses in which Guna “knows” a food.**

| What you see or expect | What it actually knows |
|---|---|
| “I can enter it” | An item can be any text. Recording a new name doesn't establish its ingredients, quantity, preparation or conventional properties. |
| “It suggested it, so it recognises it” | Suggestions draw on frequently entered names (up to 50) and imported personal dishes. The field filters by substring, omits names already picked and shows up to eight suggestions. Recent meals copy items and portion. A previously typed name can be very easy to re-enter and entirely unresolved by the food matcher. |
| “The engine understands what I ate” | The quality calculation looks up specific food IDs and names, including English and Sanskrit forms, with case and diacritic handling. An imported dish can resolve to ingredients and shares. There is no general recipe interpretation of arbitrary text and no visible breakdown of recognition beside each item as it is entered. |

The built-in food table used for that lookup has **17 foods**. They are Śāli rice, Ṣaṣṭika rice, wheat, barley, green gram, black gram, lentil, chickpea, cow's milk, curd, ghee, honey, dry ginger, asafoetida, black pepper, rock salt and banana. The longer ingredient-tag selector in the form serves a different purpose.

In the local matcher with no personal dishes, `Lentil`, `sali rice`, `shali_rice`, `curd` and `Black pepper` resolved. `lentils`, `dal`, `rice`, `rice, dal`, `milk`, `mung`, `paneer`, `hing` and `yogurt` did not. An unrecognised item still has a name in history and other reported features of the meal can still count. This test says nothing about the contents of a private pack.

**Why several foods at once feel impossible.** The regular form takes one string per Add or keyboard action. It also includes the last pending item on save. Entering “rice, dal” once makes one item. Multiple items, duplicate servings, removal and undo are supported. The separate **More → Recap meals** route and the recap link from Food split comma-separated names and can save several meal rows together, with a duplicate check. Each row still expects a portion and timing. Identical text means different things depending on the route, and the route that understands a list sounds like a retrospective task.

**What a meal can say.** The remembered Minimal, Standard and Full levels expose a substantial range. Items and one overall portion are compulsory. There is room for total amount, hunger, whether the last meal felt digested, time since eating, serving temperature, preparation, selected ingredients, accompaniments, place, company and liking. A single plate can contain different preparations, temperatures, amounts, levels of enjoyment and leftovers. Most of those distinctions disappear into one answer for the whole meal. “Usual” has no visible reference quantity for each dish.

**What's unusual about this serving.** Spiciness is unusually expressive. It distinguishes less than usual, usual, more than usual and an absolute “spicy”, at meal or item level. Two identical names can have distinct serving identities. In the example render the form says “Dal #2” while the persistent summary says only “Dal · spicier than usual”. With options expanded, even Minimal puts the next item field down by the Save bar. No equivalent record of other departures from the usual dish exists for texture, oiliness, freshness, sweetness, sourness or a recipe change. A repeated name by itself cannot establish that two versions are comparable.

**Which part of dinner matters depends on where you look.**

* The quality calculation divides the overall portion weight equally among item slots before applying known ingredient shares. A small side and a large main can receive equal weight. An unresolved name still occupies a slot.
* Exposure calculations can group names and ingredients by day. Earlier times like this can match a single shared item. One effect-check calculation groups food by the first item. Reordering the same plate can therefore change which food represents it there.
* Similar meals & spice describes linked reports and exposes exclusions such as a whole-meal label on a mixed plate or conflicting labels on repeated servings. A meal without a follow-up gives no account of how it felt. The spice report doesn't establish a general sensitivity or change all the engine's food interpretations.
* Some rules use proxies. For example, a rule combines eating outside and with people as evidence about eating conduct. Those answers do not describe what the person actually did while eating. This is an app interpretation.

### After a meal · `food_after`

Reached from a specific meal via **How did it sit?** A live confirmed meal and one or more of light, fine, heavy, bloated, sleepy and wired are required. Old broken links can be inspected and corrected. This is one of the few places where an experience explicitly belongs to an earlier event.

The target is still the meal. The record doesn't identify a suspected part of it, severity, onset versus time of reporting, progression or recovery. An entirely different reaction cannot stand alone here. Hunger, prior digestion, heaviness, bloating, appetite and bowel observations feed parts of the digestion reading, but that doesn't create a continuous account of the period between meals.

### Bowel · `bowel`

One Bristol type from 1 to 7 is mandatory. Strain, gas and having held the urge are optional flags. The existing digestion logic reads selected features such as hardness, looseness, strain and gas. Bristol type is also a forecast target.

A form classification dominates the record. An unsuccessful attempt, urgency, delaying versus being unable to go, an incomplete feeling, mixed types in one movement, amount, colour, discomfort, duration, relief and symptoms between movements have no comparable expression. A person who remembers only painful straining or gas cannot save that as this kind. Several records may show frequency, but a series of attempts and a series of completed movements have different meanings.

## 4. Sleep, medicines, substances and what followed

### Sleep and morning restedness · `sleep`

**Where last night goes** depends on the source and the stage of review.

| Place | What can be seen or done | Why the night still feels missing |
|---|---|---|
| Health Connect and Health Connect check | Guna reads what a provider such as Samsung Health has published and permitted. Access and diagnostic information live separately. | The Watch, the upstream app and Health Connect can each have different information. “Watch” in this UI is a source category. It doesn't prove which physical device measured the interval. |
| More → Drafts | Detected sleep awaits confirmation. Timing and details can be changed, a likely duplicate merged, or a detection dismissed. | Until confirmation the session isn't an ordinary counted sleep. A late record can arrive after the person has already reported their night. |
| Today → Morning restedness | Rate gives a subjective report. Reveal last night can expose the available draft. Initial concealment protects the independence of the rating. | The card can collapse after infrequent use. The matching logic takes the latest-ending eligible unconfirmed sleep ending in the current logical day. A later short sleep can take that place. With no matching draft, a night-part rating can exist without a measured interval. |
| Open a Sleep entry → Sleep sources | You, Phone and Watch can appear side by side with gaps or disagreement. Phone-derived wake intervals can be adjusted, dropped or adopted. | The person first has to find the right entry. A phone interaction is evidence about activity and silence is ambiguous. The generic form doesn't offer a full editor for a remembered sequence of wakes. |
| Pulse | Duration, other overnight readings and felt state can be viewed against rolling history. | A daily summary can combine different sessions. The rough-estimates disclosure isn't a sleep-stage timeline. |

The manual record supports times, awakenings (0–20), quality (1–5), sleep aid, nap and specially handled wake intervals. The sleep-stage summarising helper exists in Android code, but I found no production call carrying that summary into the visible night record. The import path retains interval and waking information. I cannot tell which stages the device actually supplied.

**One night can become two different stories.** In a synthetic example I recorded 11 pm to 7 am with quality 4/5, and a later approximate 1 pm sleep with quality 1/5. Calendar put the overnight entry on its start day. Pulse showed **8 hours and 1/5** on the wake day. The duration came from the longest timed sleep and the daily quality came from a different record. Both answers were present, but the apparent pairing was never reported.

Restedness, perceived quality, time in bed, trying to sleep, estimated sleep onset, actual sleep, reasons for waking, trouble returning to sleep, dreams and how waking felt are different parts of the experience. The current record blurs some and omits others. Sleep aid only indicates use. It cannot identify a product, connect an existing dose, explain its purpose or distinguish the intended effect from the person's later impression.

### Medicine taken · `medicine_dose`

The identity comes from the private medicine profile imported in **More → Settings → Personal pack**. A dose can be prefilled, amount and unit recorded, and a dose marked not taken with a reason such as forgotten, unavailable, side effects or a planned break. Logged doses inform time-dependent exposure estimates. A profile alone doesn't establish that a dose happened.

The dependency on a pre-existing identity is substantial when recording something new. A reason for a missed dose is easier to express here than the reason for taking a dose. A medicine recorded earlier doesn't surface as the aid for a particular sleep, and checking Sleep aid doesn't establish a medicine entry. Substance, dose, sleep and effect records can each preserve a fragment without telling whether they refer to one administration. Taking the same product for different purposes is also hard to distinguish.

### Substance · `substance`

The mandatory category is caffeine, alcohol, nicotine, cannabis or other. Amount, unit and stomach state are available. Alcohol has volume and strength. Cannabis has a small set of forms and a share. Some analysis derives quantities such as alcohol grams or estimates stomach context from a preceding meal window.

“Other” has no dedicated identity. Multiple products can collapse to one category. A named source, composition, strength when unknown or variable, route, dilution, repeated servings, sharing, pacing, purpose and subjective response are unevenly represented. An amount in an arbitrary unit need not identify the active amount. Having a preceding meal on record and remembering how full one felt are different evidence. There is no general continuity with the medicine list or sleep report.

### How strongly now? · `effect_check`

A check belongs to a particular food, substance, dose, exercise or completed measure. Entry detail and the recent-exposure picker provide routes. The picker looks back 24 hours. A mind or body strength score from 0 to 3 is needed, and wearing off can be indicated. Multiple checks and elapsed time give this feature more continuity than most tiles.

“Strong in the body” doesn't identify the sensation, whether welcome, or whether two checks concern the same sensation. Overlapping exposures can make one required parent misleading. The specific medicine can be hard to identify in a terse choice. The feature captures an attributed intensity well before it can capture an uncertain account of what changed.

## 5. How I felt, what I wanted and what I did

| Entry | What is actually represented | What gets lost |
|---|---|---|
| Mood now · `mood_moment` | Mood and energy each range from −3 to +3. Anxiety is optional in the separate form. | Feeling sad, irritable, content or emotionally flat can collapse to the same number. A change in energy alone is blocked. Anxiety is surprisingly hard to report by itself. Duration, circumstance and impact are separate memories. |
| Phase today · `phase_rating` | A −4 to +4 rating. The engine uses selected daily values and direction of change, with separate handling of backfilled information. Personal history can also be imported. | A rating doesn't describe the start, persistence, uncertainty or end of a phase. The person can know a transition happened without being able to grade it. Several check-ins are hard to interpret against an ongoing phase. |
| Body signs · `body_signs` | Any one of dryness, stiffness, heaviness, warmth/coolness, appetite, thirst and bloating is sufficient. | A good example of sparse entry. The same rating can concern a localised or whole-body sensation. Location, course, impact, triggers and relief are absent. Bloating here and bloating after a meal can describe one experience twice. |
| Low signs · `low_signs` | Fear, weakness, brooding, dejection, tired-but-wired, fog and slow start. One answer suffices. | Emotional, physical and functional observations coexist. “Slow start” could refer to waking, movement or initiating work. There is little account of what the person could do, how long this lasted or what changed. |
| Mind · `mind` | Immersed hours, overthinking without output, crying/release, racing and its object, wanting, irritation and inertia. Today exposes a subset. | Time absorbed in enjoyable work and time unable to disengage can look alike. Crying and relief are bundled. Several experiences already contain the app's interpretation. Changes within the same day and their context are hard to reconstruct. |
| Cravings · `cravings` | One or more paired preferences from −2 to +2 covering warmth, weight, oiliness, movement and company. Some are read as signs by the engine. | These are directional preferences. They don't identify a specific thing wanted, how persistent the desire was, whether it was acted on or what followed. Someone can want solitude and contact at different moments. |
| Libido · `libido` | A single required level from 0 to 4. | Desire, arousal, change from usual, duration, whether welcome or intrusive, and whether anything happened are different questions. This record only addresses intensity. |
| Sexual activity · `sexual_activity` | An occurrence with **zero detail fields**. Health Connect can also supply a draft. | The separation from desire makes sense because either can occur independently. The empty event cannot express the activity, length, experience, satisfaction, discomfort, associated desire or after-effects. A detected interval doesn't supply that account either. The two records have no explicit relationship. |
| Company · `company` | Optional social categories including alone, family, partner, friends, housemates, colleagues, strangers and other, plus minutes. | Being near people and meaningful interaction look similar. Chosen solitude, loneliness, enjoyment, conflict and feeling drained are largely invisible. Company at a meal or on a stay has a separate representation. |
| Laughed in conversation · `laughing` | An event with optional conversation, watching/reading, alone/thinking or other context. The label describes only one of its own choices. | A spontaneous response, a sustained enjoyable interaction and a brief social laugh look very similar. The standalone prominence suggests a level of importance the app doesn't explain. |

**On the Charaka question.** In the repository I could trace Laughed in conversation to an existing standalone entry and a later change adding context (commits `be9829f` and `9b1d25a`). I found no verse attached to this entry or dedicated interpretation of it in the analytical code I checked. This does not establish whether the text discusses laughter. It establishes that the app doesn't substantiate why this particular event gets its own button. Some other features, especially measure suggestions, have much more visible sourcing. A useful personal observation and a documented classical claim have different grounds for inclusion.

## 6. Physical activity and surroundings

### Exercise · `exercise`

Walk, run, cycle, yoga, strength, sport or other plus light, moderate or vigorous are required. Minutes are optional, an interval can be supplied, and typical activity can be summarised across days. A detected session can wait for the person's effort rating. An intensity-based calculation applies per entry, while some comparisons use minutes. Elapsed time, active minutes and perceived effort aren't interchangeable.

This can describe a simple continuous walk reasonably well once effort is known. It cannot distinguish the work in two strength sessions, changing pace or terrain, repeated intervals, rest, skills or poses, a session cut short, pain, fatigue or recovery. “Other” doesn't identify the activity. Even within one session a difficult segment and a comfortable remainder can disappear into one rating. Steps, heart rate, exercise, outdoor time, a practice and a subsequent effect check all have separate lives. The person can't readily see which belong to the same outing.

### Surroundings

| Entry | What it means in Guna | Why it can be unsatisfying |
|---|---|---|
| AC or fan · `ac_fan` | Device is required. There is an optional setting in °C, bounded to 16–30. A continuing stretch is possible. The quality rule uses device and elapsed hours. | A thermostat setting says little about actual room conditions, direction, speed, proximity, intermittent exposure, simultaneous devices or felt comfort. There is no ordinary start–stop session here. The setting doesn't enter that hours rule. |
| Fresh air · `fresh_air` | Requires window, walk or ride. Minutes are optional. The quality calculation assumes 30 minutes if omitted. | The source labels mix ventilation with activities. An open window, time in a sheltered outdoor place and an active outing don't establish comparable exposure. An unspecified duration becomes a specific one in this calculation. |
| Daylight · `daylight` | Outdoor minutes, light within two hours of waking, and room daylight of none, dim or bright. | Time outside, brightness and actual exposure can differ. Multiple periods, shade, the relationship to a particular wake time and the person's perception are largely missing. There is no continuous personal light trace in the current collection path. |
| Season started · `season_mark` | Records a local boundary among six named seasons, alongside the calendar-based model. | A person may notice a gradual environmental change without knowing the category or transition date. An unusually hot or wet week within a season has no equivalent description here. |
| Away (land type) · `stay` | A dated stay away from home in dry (jāṅgala), marshy (ānūpa) or mixed (sādhāraṇa) terrain, with optional company. Home land is set separately. The engine uses the distinction as context for place and habituation. | It isn't a general trip record. A person may know they were away and have no idea which land type applies. Travel time, changed routine, accommodation, noise, climate as experienced and a stay in a similar environment are poorly distinguished. |

**Why AC/fan is more consequential than it looks.** The quality calculation gives an entry a minimum of a quarter of an hour and otherwise uses the width of its recorded interval. In a synthetic check, Now produced **0.25 hours** and a five-hour day part produced **5 hours**. “I remember it was sometime in the evening” and “it was on all evening” can therefore be treated alike. This is an app-defined mapping. The user's keenness to add detail and the need to make fewer assumptions are closely related here.

## 7. Practices, measures, suggestions and experiments

### What is a practice, and where is Add?

**Today → Practices → Manage → Add** opens the habit editor. When empty, **+ Track a practice or habit** also leads there. **More → Habits → Add** is the other route. Today is the place to mark the day. Habits is where the definition lives. The name changes on the way, and “Manage” gives little indication that this is where something new starts.

| Concept | Existing feature | The ambiguity for the person |
|---|---|---|
| Habit or practice | Name, daily or X per week, skip reserves, optional cue, first step and obstacle plan, edit, archive and restore. Can link to an eligible catalogue measure or have its own identity. | A personal intention, its recurring schedule and what happened today are separate. The count says little about partial effort, repetitions, quality or why it varied. Skip reserves add a small sense of allowance even in an otherwise unscored UI. |
| Measure done or skipped · `measure_log` | The general form asks for a measure ID and a status of done, not done or skipped. Amount and unit are optional. | It exposes an internal identifier with no matching catalogue picker here. A synthetic arbitrary phrase passed basic validation. A valid string needn't mean the same thing to the engine as a known measure. The form presumes knowledge the user hasn't been given. |
| Today's practice status | Immediate Done, Skipped and Not done, with unlogged distinct. The daily summary uses the latest status by identity. Linked habits can share the same measure history. | Unattempted, declined, impossible, partially done and attempted without finishing are hard to distinguish. Two repetitions and one completion can look the same. Shared identities can make separate intentions appear to have the same outcome. |
| Suggestions | A menu groups a main measure with support and balancing actions, conditions, sources, watch periods and withheld options. Did it and Didn't create responses. | A suggestion, a decision to try, actually doing it and its effect are different events. The response is simpler than the surrounding explanation. A person can also do the same thing independently, through a habit or an ordinary activity entry. |
| Comparison assignment | The experiment can assign an eligible action to a day or block and record adherence. | Assignment doesn't establish completion. A departure from the assigned action can be important to the person's record even if analytically awkward. |

The bundled catalogue contains **68 measures** across four eligibility groups (54, 3, 5 and 6). The groups govern what can be freely offered, offered with monitoring, reserved for discussion or withheld. The habit link is limited to the first two groups. The distinction between logging what happened and deciding what the app may suggest is important. The raw form, named habit, suggested action and experiment do not communicate that distinction consistently.

The analytical consequences extend beyond naming. In some readers, Done becomes a unit of exposure or a share of a planned amount, Not done becomes zero and Skipped remains unknown. An ordinary walk, a completed walking practice and a suggested walk can describe exactly one action. A shared day or similar label is too little information to decide whether they were one or three.

## 8. Notes, predictions and looking back

### Notes and hunches

* **Note · `note`.** Free text is the most flexible way to keep an incomplete thought. It is reachable directly, inside check-in, from the widget, from Weekly review and from intake. A note can cover a stretch. Its origin and proximity to other entries do little to identify the particular meal, dose, symptom or transition it explains. There is no general journal search or linked thread of observations. Recording rich detail as prose can leave it effectively invisible later.
* **Hunch · `hunch`.** A dated prediction about a phase turning up, turning down or another sign. Confidence runs from 0 to 100% in steps of five, with a check date 1–60 days ahead and optional wording. This accommodates a concrete prediction. “This combination seems different lately” is hard to express without inventing a probability and a deadline.
* **How a hunch turned out · `hunch_outcome`.** Other signs get a linked yes/no answer when due. Phase turns have a defined automatic judgement. Your hunches shows individual results, calibration and probability scores for the last ten and all scored predictions alongside reference results. Unjudgeable cases can remain unscored. Partial, ambiguous, later-than-expected or correct-for-a-different-reason outcomes don't fit that binary judgement. This score evaluates forecasting, although it can still feel evaluative in a personal diary.

### What the review screens actually answer

| View | Question it can answer | Boundary |
|---|---|---|
| Pulse | How do sleep duration, nightly heart-rate low, HRV, skin temperature change and oxygen compare with my recent median and middle range? Includes 7, 14 and 28 day windows, felt mood, energy and restedness, and reversible baseline exclusions. | These are selected daily summaries. No direct account of which dose, meal, exercise, wake or surrounding condition belongs to a particular measurement. Pausing views for 7 or 14 days leaves collection running. |
| Patterns | How do selected manual mind and low signs balance across 90 days? A triangle has absolute and centred views, a trail or habit overlay, and daily habit strips. | Mood alone doesn't produce a plotted point. Driven and heavy are computed from selected signs. Steady is derived by subtracting the larger load from three. When one group is entirely missing on an otherwise plotted day, that side contributes zero. Sparse reporting can look like a measured balance. |
| Last time I… | When was a substance, stay, medicine dose or crying/release last recorded within this window? | It searches a bounded set of manual entries. Travel and Illness are also offered, but neither is an entry kind in the catalogue. A travel note or an Away entry does not satisfy the Travel filter. Multiple distinct substances also share one label. |
| Weekly review | What was recorded in the last seven days, how many recent days have entries and what's outstanding? Includes links to other views, habit management and a one-line note. | It mainly summarises coverage and hands interpretation over to other screens. A week with an important shift and few entries can look uneventful. The note becomes another standalone entry. |
| Earlier times like this | What followed earlier instances of a food, substance, measure or type of exercise? Compares amounts where available and shows context including phase, medicine and signs over the following 48 hours. | “Similar” varies by category. Some shared food, a general exercise type or a substance category can hide the difference of interest. The subsequent signs can also belong to other events. A medicine can be context without being a selectable starting point here. |
| Similar meals & spice | What was reported after similarly named dishes with spice observations? | This is the clearest example of a specific variation carried into review. It depends on identifying a comparable dish and an explicit follow-up. A richly described note about the same dinner won't fill that gap. |
| Hypothesis Lab | How do recorded done versus not-done days for a habit or measure compare on the same or following day? Requires 15 paired days. The six outcome choices are mood, energy, phase, sleep quality, fog and slow start. | Its name suggests a broader scope. “Does this version of a dish feel different?” and “What follows this particular aid?” are outside the selector. Unlogged days cannot establish absence of an action. |
| Comparisons | How do selected freely eligible measures compare under a drawn schedule? Day or block assignments, washout, adherence, raw points, stop and extend are supported. One primary and up to three secondary outcomes come from mood, energy, sleep quality and three doṣa sign groups. | This is a deliberate experiment with limited choices. Much ordinary self-observation is incidental, already happened, changed midway or involves a different outcome. |
| What the data says | Which defined claims appear to be holding, weakening or reversing, with source, evidence tier and counts where available? | This is a review of claims the engine already knows about. It doesn't enumerate everything the person noticed, track every exception or explain how every field affected a result. |

### Readings, forecasts, warnings and learning

Today conceals some readings until a relevant check-in or explicit Reveal. That supports an independent first impression. Digestion signs, mind signs, possible doṣa interpretations and running-low signs can disclose used and missing inputs. Separate warnings remain visible. This is a useful distinction between what was observed and what the app thinks it means. It is less clear how a specific entry, missing detail or assumed duration influenced the wording.

The local engine has several perspectives on the same day. It uses phase direction, signs, digestion, qualities of exposures over time, seasonal and place context, habitual exposure, medicine profiles and models of different kinds of low states. Some distinctions exist primarily in calculations. A person cannot browse all of them as histories of their own observations. Even the 90-day Patterns triangle and today's mind reading answer different questions.

The regular forecast surface has ten targets. They cover next-day mood, energy and phase, tonight's hours and quality, next-day vāta, pitta and kapha signs, the share of heavy post-meal reports, and Bristol type. There is local background work to score forecasts, refit selected estimates, revisit claims and recompute affected results after corrections. Previously issued forecasts and offers retain their historical identity. Defaults can precede personal evidence.

The scope of this learning matters. A field can be **saved**, **recognised**, **used in one calculation**, **visible in a comparison** or **part of a forecast**. These are independent properties. A highly predictive observation in the person's experience may currently reach only the first. A good forecast on an existing target wouldn't demonstrate that the missing observation was immaterial.

## 9. The watch, phone and privacy controls

| Surface | Current scope | Gap from the user's perspective |
|---|---|---|
| Health Connect | Optional read access. Sleep, exercise and sexual activity can become drafts. Steps, heart rate, HRV, skin temperature change and oxygen are passive measurements. Includes sync control, Read now, background access and source priority for selected overlaps. | Permission, actual upstream availability, freshness, origin, confirmation and visibility inside Guna can differ. There is no direct Watch 8 companion path in this checkout. An upstream exercise summary can become a very sparse session here. |
| Health Connect check | A separate diagnostic can read the last seven days and inspect counts and access. | Useful when diagnosing a feed. Counts don't say which part of last night was missing, why a stage isn't shown or whether an existing manual record and a later import are the same event. |
| Measurement resolution | Heart rate becomes minimum, average and maximum with counts over 15-minute intervals. Skin temperature changes are aggregated. HRV and oxygen have their own reading paths. | A short episode and its precise relationship to felt symptoms or exertion may no longer be recoverable. Steps and other collected signals have less everyday visibility than the selected Pulse series. No conclusion about the maximum available from the Watch follows from this inventory. |
| Phone signals | Screen sessions, unlocks, broad app-use minutes, media minutes, air pressure, calendar load and call totals. Access varies. Calendar titles, call identities and a diary of app names aren't the user-facing signal. | Totals cannot explain an experience. A call needn't mean supportive company, an active screen needn't identify the user, and no activity doesn't establish sleep. Wake estimates are an interpretation with adjustable merge gap and margin. |
| Settings and personal pack | Import of personal reference material such as medicines, dishes and phase history. Separate home terrain, suggestion-source preference, wake settings, theme, haptics, subtle animation, widget discretion and day rollover. | Personalisation is split between a private file, settings and individual entries. The ordinary recording experience reveals little about what is already known, what is only a typed name, and what will carry into a later event. The source choices rank both by personal data, prefer classical texts or research, or limit suggestions to classical texts. These choices don't establish the provenance of every tile. |
| Backup, restore and export | Passphrase-protected export and separate encrypted backups in a selected folder, with manual or automatic operation, retained copies, restore preview and replacement. Data is backed up before replacement. | An export, a restorable backup, a private input pack, detected drafts and unfinished form text have different roles. Unfinished form drafts are outside database backups and export. “Everything” can mean more to the person than the stored database. Retraction, deletion and removing an independent older copy are different outcomes. |
| Engine details | Local version information, analysis status, work backlog, triggers, latest entries and a local crash record with copy and clear controls. | Shows whether machinery ran. It rarely answers “why isn't my observation reflected?” It is also another place where information may be visible on the screen or deliberately copied. |
| Guide | Bundled offline search and contextual links describe paths, minimum answers, what stays unknown, retention, correction and privacy with synthetic examples. | Eleven pages help with known tasks. It doesn't interpret a private dish, explain every traditional term in context, recover an earlier observation or make the app's categories equivalent to a person's account. |

Guna's local processing, lack of input reminders, ungraded gaps, optional sources and ability to see disagreement are valuable. The privacy experience also includes sensitive shortcut labels, recent summaries, the widget, drafts, historical versions and what can appear during review. An offline app can still feel exposed when opened in company. The theme and large scales influence comfort. The stronger emotional distinction is between seeing one's own day reflected back and being greeted by another set of items to classify.

## 10. AI intake

**There is no API-key setting. There is also no connected model behind the switch in this build.** More → AI intake and the expanded Today links lead to an opt-in screen. The default production path I inspected uses `NoIntakeTransport`. The app has no Internet permission. Turning the feature on doesn't provide live extraction. Local Save as note and manual entry remain available. No provider selection, rotation or provider retention claim is active here.

There is substantial preparation behind that screen. The app has a machine-readable recording map, a public subset, sensitive-text hints, exact outgoing-payload preview, local validation, evidence and uncertainty display, review of selected proposals and explicit saving. Medicine proposals require manual handling. Note, Libido and Sexual activity are excluded from the default public list of 24 kinds. A schema exclusion alone does not remove sensitive words from a person's original sentence. The distinction matters even though this build has no live sending path.

Your interest in AI reads as a wish to **describe something once while it is fresh**. The cost today includes locating intake, classifying events, repeating shared context and explaining later which entries belong together. A description can contain a meal, activity, sensation, uncertainty and a suspected relationship in one breath. Even perfect extraction into the current forms would encounter the same compulsory portion, unnamed Other, empty activity record and unlinked aid. The preview is built from entered text and the fixed public schema. It has no automatic access to the person's complete recording history, private dish pack or guide pages. The app's local analysis is separate from this intake path. The expressed preference for AI is confined to entry, with manual use and privacy intact.

## 11. What the examples have in common

Three situations bring the gaps together.

* **Little energy.** “I ate, felt sick and went back to sleep.” The person already knows three useful things. A food form asks for more, the available meal follow-up may not describe the feeling, and a sleep time with uncertain bounds can acquire a duration. A Note keeps the whole sentence, but the meal and sleep views may never show it.
* **A detailed day.** “I walked with someone, got some morning light, completed my practice and felt better halfway through.” Guna can record most of the nouns. It has little way to preserve that there was one outing, when the change happened and whether the person considers the company, movement or something else relevant.
* **Looking back.** “Was this like the last time?” The relevant facts might be in a dose, a sleep draft, a note, a meal follow-up, a correction and a passive reading. Each view can be locally correct while the combined story is absent or misleading.

The common gap is **continuity of meaning**. The app can lose a small fact at entry, lose the point of a rich description when it is split across forms, or give separated facts a stronger relationship than the person asserted. This explains why a longer list of buttons alone would still leave the app feeling both demanding and shallow. The value of an observation can be clear to the person long before there is enough information to analyse it.

## Evidence in this checkout

These links point to local definitions and behaviour at the reviewed revision. The examples in the review are synthetic.

| Area | Code or data |
|---|---|
| Coverage | [Entry catalogue](../data/kinds/entry_kinds.json) · [Recording map](../data/kinds/recording_map.json) · [Navigation](../app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt) · [Validation](../engine/src/guna_engine/kinds.py) |
| Input and time | [Today](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt) · [Forms](../app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt) · [Time choices](../app/src/main/kotlin/app/guna/tracker/entry/When.kt) · [Calendar data](../engine/src/guna_engine/calendar_view.py) · [Day display](../app/src/main/kotlin/app/guna/tracker/calendar/CalendarScreen.kt) |
| Food and exposure | [Food entry](../app/src/main/kotlin/app/guna/tracker/entry/Food.kt) · [Recap](../app/src/main/kotlin/app/guna/tracker/entry/RecapViewModel.kt) · [Food list](../engine/src/guna_engine/data/foods_ca_su_27.json) · [Matching and weighting](../engine/src/guna_engine/quality_ledger.py) · [Input rules](../engine/src/guna_engine/data/input_qualities.json) · [Spice reports](../engine/src/guna_engine/food_variations.py) |
| Sleep and collection | [Health imports](../app/src/main/kotlin/app/guna/tracker/health/HealthModels.kt) · [Night detail](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNightSection.kt) · [Phone signals](../app/src/main/kotlin/app/guna/tracker/phone/PhoneModels.kt) · [Pulse calculations](../engine/src/guna_engine/baselines.py) |
| Relationships | [Exposure grouping](../engine/src/guna_engine/exposures.py) · [Medicine](../engine/src/guna_engine/medicine.py) · [Effect checks](../engine/src/guna_engine/effect_checks.py) · [Similarity](../engine/src/guna_engine/similar.py) · [Place](../engine/src/guna_engine/habituation.py) |
| Practice and review | [Measures](../data/measures.json) · [Habits](../engine/src/guna_engine/habits.py) · [Patterns](../app/src/main/kotlin/app/guna/tracker/patterns/PatternsViewModel.kt) · [Hunches](../engine/src/guna_engine/hunches.py) · [Hypothesis Lab](../app/src/main/kotlin/app/guna/tracker/hypothesis/HypothesisViewModel.kt) · [Comparisons](../app/src/main/kotlin/app/guna/tracker/comparison/ComparisonSetupViewModel.kt) · [Background analysis](../engine/src/guna_engine/analysis/runner.py) |
| Privacy and intake | [Manifest](../app/src/main/AndroidManifest.xml) · [Backup](../app/src/main/kotlin/app/guna/tracker/backup/BackupSection.kt) · [Guide](../data/guide/guide.json) · [Public schema](../data/generated/recording/public_extraction_schema.json) · [Payload and transport](../app/src/main/kotlin/app/guna/tracker/intake/IntakeModels.kt) · [Production default](../app/src/main/kotlin/app/guna/tracker/intake/IntakeViewModel.kt) |
