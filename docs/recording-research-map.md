# Guna research map

[Simple action list](recording-action-list.md) · [Feature review](recording-intent-and-feature-gaps.md) · [Entry catalogue](../data/kinds/entry_kinds.json)

**What is worth investigating before the next design pass?** The unit here is one future Deep Research run. The last column identifies the unresolved distinction that makes the work worth doing. Examples describe the starting gap. They put no ceiling on what the research can uncover.

**59 topics mapped.** 54 have a defined gap and 5 depend on a later check. This is a map of the work, with no requirement to run it all before acting on a known problem.

| Gemini setting | Defined | Conditional | Total |
|---|---:|---:|---:|
| Hydrogen/Helium Low | 2 | 2 | 4 |
| Hydrogen/Helium High | 17 | 1 | 18 |
| Neon Low | 11 | 0 | 11 |
| Neon High | 24 | 2 | 26 |

[Recording](#1-recording-when-willingness-varies) · [Time and links](#2-time-links-and-finding-the-original-experience) · [Food and digestion](#3-eating-drinking-and-digestion) · [Sleep and substances](#4-sleep-medicines-substances-and-effects) · [Mind and body](#5-mood-phases-mind-body-and-personal-experience) · [Movement, practices and review](#6-movement-surroundings-habits-and-review) · [Charaka](#7-charaka-samhita-as-an-independent-source-of-observations) · [Privacy and intake](#8-privacy-and-optional-ai-intake)

## Scope

* **In scope** — what a person might want to notice, describe, remember, relate or revisit. This includes things the current categories leave out, features of existing diaries and apps, relevant distinctions in the Charaka Samhita, and the privacy and effort involved in recording. A detail can be worth keeping without any present analytical use.
* **Already being researched elsewhere** — equipment capabilities, new sensor feeds, data acquisition, algorithms, analysis methods, scoring, personalisation models, forecasts and causal claims. Source review here begins with information that has already arrived. Review screens appear only as places to find, understand or correct observations.
* **Already decided** — optional detail, a truthful partial entry, no pressure or gamification, privacy first, manual operation, an explicit AI off switch and AI confined to intake. No run has to re-establish these preferences. Public materials and synthetic examples are sufficient for scoping. Personal records, credentials and private packs stay out of research services.
* **Outside this document** — prompts, fields to implement, recommended designs, treatment advice and conclusions about what any text proves.

## Assigning the four settings

Every row names one setting. These are editorial estimates of research workload using your four choices. Google's [model selection guide](https://docs.cloud.google.com/gemini/platform/models/gemini/choosing-a-model) and [Helium guide](https://docs.cloud.google.com/gemini/platform/models/guides/gemini-helium) are background for the distinction. The assignments are provisional, with no claim that one setting has been benchmarked against another on Guna.

| Setting in the tables | Full selection | Why it fits |
|---|---|---|
| H/H Low | Gemini Hydrogen/Helium Low | Bounded survey of documented behaviour in comparable products or a single reference family. |
| H/H High | Gemini Hydrogen/Helium High | Broad comparison within one topic, many examples or important differences between products and real diaries. |
| Neon Low | Gemini Neon Low | Narrow but difficult distinction across two bodies of evidence, where a small misunderstanding changes what is recorded. |
| Neon High | Gemini Neon High | Conflicting sources, textual attribution, difficult cross-category identity, sensitive interpretation or end-to-end privacy claims. |

**How to count.** Each ID is one run even when several features share it. An asterisk marks a conditional run. The condition appears in its row. Codes in the action list refer back here. The source links under each heading are starting places located during scoping. They don't imply endorsement, completeness, permission to copy instruments or suitability for this person.

## 1. Recording when willingness varies

The [existing specification](habit-tracking-spec.md) and the two local reports on [UX patterns](Habit%20Tracker%20UX%20Pattern%20Research.pdf) and [habit evidence](Habit%20Tracking%20App%20Evidence%20Review.pdf) already cover general adherence, missed days, motivation and Android surfaces. The narrower gaps draw on examples such as [Bearable](https://bearable.app/health-tracker/), [Day One](https://dayoneapp.com/guides/tips-and-tutorials/search-in-day-one/), [Android accessibility guidance](https://developer.android.com/guide/topics/ui/accessibility/principles) and [Diátaxis](https://diataxis.fr/start-here/).

| ID | One future research topic | Setting | Why this scope belongs together |
|---|---|---|---|
| U01 | Partial entry, optional detail and returning to unfinished observations | H/H High | A walk without intensity, gas without a stool type and a mood without energy all expose the same cost. A valid fragment, an unfinished form and a detection awaiting approval mean different things. |
| U02 | Finding where to record something, first use and repeated use | H/H High | Today, All, More, tiles, check-in, shortcuts, widget and contextual follow-ups compete for the same intent. Includes discovery of infrequent or sensitive entries. |
| U03* | Appeal, emotional burden and returning without guilt | H/H Low | Only if the two prior reports leave a gap about returning to a **descriptive personal diary**. No general habit or gamification review. |
| U04* | Android accessibility under realistic recording conditions | H/H Low | Only for open questions after checking existing guidance and the on-device findings. Scales, touch, text, keyboard and accessibility belong together. Device testing itself is separate. |
| U05 | A person's vocabulary, usual routines and one-off differences | Neon Low | The same problem occurs with a familiar dish, usual workout and repeating practice. Identity, personal meaning, exceptions and changes over time deserve one comparison across categories. |
| U06 | Offline guide, everyday language and help at the point of confusion | H/H Low | Guide search, unexplained terms, first-use help and the meaning of saved records share a vocabulary problem. AI interpretation is a separate concern. |
| U07 | Blind spots in the current categories, seen through other personal diaries | H/H High | A cross-category survey of everyday records can find experiences that disappear between Guna’s existing headings. This is the modern counterpart to C02, distinct from researching specific domains below. |

## 2. Time, links and finding the original experience

Useful starting points include the [American Time Use Survey](https://www.bls.gov/tus/atususersguide.pdf), [HL7's observation terminology](https://hl7.org/fhir/observation.html), [Health Connect attribution guidance](https://developer.android.com/health-and-fitness/health-connect/ui/data) and [journal search](https://dayoneapp.com/guides/tips-and-tutorials/search-in-day-one/). These are distinct reference traditions. The comparison leaves the choice of standards open.

| ID | One future research topic | Setting | Why this scope belongs together |
|---|---|---|---|
| T01 | Remembered time, duration, recurrence and ongoing states | Neon High | Approximate clock time has become elapsed exposure. Cross-midnight sleep, logical days, phases, incomplete stretches, repetition and travel share this ambiguity. |
| T02 | Unknown, absent, explicitly negative and uncertain reports | Neon Low | Empty flags, paired ratings, calm presets, implicit defaults and changing a past answer can turn silence into a claim. This concerns the meaning of an answer at entry and review. |
| T03 | One experience across categories and later follow-ups | Neon High | A social walk can also be exercise, a practice and daylight. Identity, co-occurrence, suspected relationships and later impressions need different kinds of evidence. |
| T04 | Self-report, imports, drafts, disagreement and late corrections | Neon High | What an upstream app supplied, what a person remembers and what they confirmed can diverge. The scope begins at receipt and ends with a recognisable history of the event. |
| T05 | One calendar for moments, intervals and changing states | Neon High | The month, day, overnight and ongoing views serve one reconstruction task across **everything with time attached**, including phase, mood, meals, sleep, practices and previously received signals. |
| T06 | Personal history, notes, recall, search and repair | H/H High | Recent, detail, edit history, backfill, retraction and locating a particular occurrence belong together when the exact date is unknown. T05 owns reconstruction by time. |

## 3. Eating, drinking and digestion

The [Indian Food Composition Tables](https://nin.res.in/ebooks/IFCT2017_16122024.pdf), [Indian dish database work](https://www.sciencedirect.com/science/article/pii/S2475299124017244), [ASA24 participant guide](https://epi.grants.cancer.gov/asa24/resources/asa24-participant-help-food-record.pdf), [Cronometer's mobile entry guide](https://support.cronometer.com/hc/en-us/articles/360018955211-Mobile-Add-a-Food) and [Monash's diary materials](https://monashfodmap.com/get-app-help/) illustrate why one large food search would mix unrelated jobs.

| ID | One future research topic | Setting | Why this scope belongs together |
|---|---|---|---|
| F01 | Food and dish identity in an Indian, multilingual, personal food vocabulary | Neon High | A remembered name, an ingredient, a composite dish and a recognised catalogue item can diverge. Coverage, naming ambiguity and rights to reuse source material belong in the same investigation. |
| F02 | Fast meal entry, multiple items, repeat meals and retrospective recap | H/H Low | Existing food loggers provide a bounded interaction comparison. Guna treats the same list of names differently in its two routes. |
| F03 | Describing a meal, its constituents and departures from usual | H/H High | A whole plate, an individual item and two servings of the same item are different levels of description. Spicier than usual is the starting example. |
| F04 | Drinks, hydration and the boundary with substances | Neon Low | Ordinary drinking is easy to lose between Food, Thirst and Substance. A drink can have several meanings without being several consumption events. |
| F05 | Hunger, appetite, digestion and the experience after eating | H/H High | A single meal follow-up captures little of the experience before, between and after meals. This spans Food, After a meal and Body signs. |
| F06 | Bowel experiences and elimination | H/H High | A stool classification cannot cover the whole experience or an attempt without a movement. The diary and patient-reported vocabulary are sufficiently distinct from meal logging for their own run. |

## 4. Sleep, medicines, substances and effects

Starting places include the [Consensus Sleep Diary](https://pubmed.ncbi.nlm.nih.gov/22294820/), [National Formulary of India](https://ipc.gov.in/mandates/nfi/about-nfi.html), [RxNorm terminology](https://www.nlm.nih.gov/research/umls/rxnorm/rxnorm_guide.pdf), [Apple's medication log](https://support.apple.com/en-us/105064) and an [experience journal for substances](https://tripsit.me/reflect). A terminology source and a consumer diary serve different purposes here.

| ID | One future research topic | Setting | Why this scope belongs together |
|---|---|---|---|
| S01 | The person's account of sleep, waking, rest and naps | H/H High | One morning rating stands in for several experiences. The scope is the sleep diary across a full sleep–wake cycle, including incomplete accounts. |
| S02 | Reconstructing and recognising a particular night | Neon Low | One night's duration has appeared alongside another session's quality. This run concerns the special case of a night with several accounts, interruptions or later sleeps. T04 owns general source conflicts. |
| S03 | Medicine, supplement and aid identity in everyday use | Neon High | Private profiles, unfamiliar product names and the generic Substance category do not necessarily refer to distinct products. Local terminology and cross-category ambiguity justify a separate run. |
| S04 | Actual use, missed use, purpose and links to sleep | Neon High | The sleep-aid checkbox and a logged dose can describe one administration. This covers both directions of that relationship, including intent versus what actually happened. S03 owns product identity. |
| S05 | Substance-specific records and experiences of consumption | H/H High | Current categories have uneven detail and Other loses identity. Shared diary conventions and differences across categories belong together. Treatment and consumption advice are excluded. |
| S06 | Felt changes after an activity, dose, substance, meal or practice | Neon Low | A strength score with a single parent can overstate attribution. The shared question is what the person noticed, including when more than one explanation remains possible. |

## 5. Mood, phases, mind, body and personal experience

Scoping references include [eMoods](https://emoodtracker.com/additional-apps/classic), [PROMIS adult domains](https://healthmeasures.net/promis-basics/promis-domains/adult-domains/), the [NCI symptom item library](https://healthcaredelivery.cancer.gov/pro-ctcae/item-library.pdf), the [ATUS well-being questionnaire](https://www.bls.gov/tus/questionnaires/wbmquestionnaire.pdf) and [sexual function and satisfaction measures](https://healthmeasures.net/select-measures/measure-library/?id=875&view=measure). Their populations and purposes vary. Their presence here implies no diagnosis or need for a questionnaire.

| ID | One future research topic | Setting | Why this scope belongs together |
|---|---|---|---|
| M01 | Momentary mood, energy, anxiety and emotional experience | H/H High | Forced pairing and similar-looking scales obscure what someone is reporting at a particular moment. Includes ordinary and positive experiences. |
| M02 | Longer phases, transitions and personal history | Neon High | A daily number, a remembered period and the person's own sense of change may disagree. This needs separate treatment from momentary mood and from predicting future states. |
| M03 | Mind, low signs, attention and everyday functioning | Neon Low | Overlap between named mental signs, fatigue and what a person could actually do makes a symptom list alone inadequate. Vocabulary can import an interpretation. |
| M04 | Body signs, physical symptoms and episodes of feeling unwell | H/H High | The current small sign set and an Illness filter with no matching kind expose a wider coverage gap. This is the general physical account outside specialist diaries. |
| M05 | Cravings, preferences, urges and acting on them | Neon Low | A paired preference, a desire for something specific and an action can be mistaken for one another across food, social life and substances. |
| M06 | Company, solitude, conversation and laughter | H/H High | These share the context of a social or solitary experience. Whether laughter has a particular textual provenance is a separate question in C05. |
| M07 | Libido, sexual activity and the experience of intimacy | Neon High | The current separation leaves one rating and one empty event. Desire, behaviour and experience have to be considered together without assuming any one implies another. Includes the sensitivity of asking. |

## 6. Movement, surroundings, habits and review

Reference families include the [Compendium of Physical Activities](https://pacompendium.com/adult-compendium/), [Hevy workout logs](https://www.hevyapp.com/features/track-workouts/), [UC Berkeley's occupant survey](https://cbe.berkeley.edu/resources/occupant-survey/what-we-measure/), [time-use diaries](https://www.bls.gov/tus/atususersguide.pdf), the [measure catalogue](../data/measures.json) and the [existing habit specification](habit-tracking-spec.md).

| ID | One future research topic | Setting | Why this scope belongs together |
|---|---|---|---|
| E01 | Exercise, daily movement, effort and recovery | H/H High | The type and intensity pair leaves out much of a person's activity. The shared scope spans informal activity, named exercise and the experience of exertion. |
| E02 | Detailed workouts and sessions with distinct parts | H/H High | Strength, endurance, sport and other session diaries organise repeated work differently. This covers within-session detail that a single overall effort cannot express. |
| E03 | AC, fans, fresh air, daylight and surroundings as experienced | H/H High | A device choice or location is an incomplete description of exposure and comfort. These topics share the distinction between a condition and the person's experience of it. |
| E04 | Home, travel, time away and seasonal change | Neon Low | Travel, a change of place, an unfamiliar routine and a traditional land classification overlap only sometimes. This is the everyday account. C07 owns the textual categories. |
| P01 | Practices, habits, repeated actions and partial completion | H/H High | Creation under Habits, logging under Practices and daily status across widget and Today obscure the difference between an intention and what occurred. Existing habit research narrows this run to those gaps. |
| P02 | Measures, suggestions, assignment and independent action | Neon High | An ID, an offered action, an experimental assignment and something freely chosen can all describe the same activity. This is about recording and communicating status without implying endorsement or changing safety rules. |
| R01 | Recognising personal history in review screens | Neon Low | Pulse, Patterns, Weekly review, Earlier times like this and Similar meals & spice can hide which occurrence or missing report a person is looking at. This concerns reading back records, including apparently empty days. |
| R02 | Personal suspicions, hunches and retrospective accounts | Neon Low | Notes, scored hunches, linked outcomes, Hypothesis Lab and Comparisons have very different entry costs. This concerns recalling what one suspected and what one noticed afterwards, including uncertainty. |
| R03 | Communicating evidence, warnings and uncertainty | Neon High | Readings, forecasts, What the data says, suggestions and source settings mix several kinds of authority. The research concerns what the user understands about origin and uncertainty. No research on calculating these results. |

## 7. Charaka Samhita as an independent source of observations

The [e-Caraka reading text](https://sushrutaproject.github.io/eTexts/eCaraka/), [Charak Samhita Online](https://carakasamhitaonline.com/index.php?title=Main_Page) and [University of Vienna textual project](https://istb-staticsites.univie.ac.at/caraka/About/183.html) are starting points with different editorial purposes. The [app's classical material](../data/classical/) is the object of comparison. A repository label cannot verify its own attribution.

For every C run, the distinction between the text, commentary, translation, later tradition, the app's interpretation and a useful personal observation matters. A missing citation leaves the attribution unresolved. The scope is descriptive. It does not include selecting therapies, validating effects or translating historical claims into predictive rules.

| ID | One future research topic | Setting | Why this scope belongs together |
|---|---|---|---|
| C01 | Editions, passage attribution and terminology | Neon High | Variant names, numbering and editorial layers affect every other textual question. This run establishes the scope and reliability of the source material. |
| C02 | Independent survey of recordable human experience across the work | Neon High | A survey starting from the text can uncover categories Guna never considered. It covers the work as a whole at the level of domains, leaving close readings to the runs below. |
| C03 | Food identity, qualities, preparation and differences between servings | Neon High | The small classical food list, modern dishes and personal variation present distinct attribution problems. This is separate from identifying today's foods in F01. |
| C04 | Eating circumstances, digestion, appetite, urges and elimination | Neon High | Descriptions before and after eating, bodily signs and interpretations of eating conduct belong in context. The existing app sometimes substitutes an indirect observation for an asserted behaviour. |
| C05 | Mind, emotion, social conduct, laughter and mental qualities | Neon High | Includes the specific provenance of “Laughed in conversation” and the broader vocabulary behind Mind, Low signs and related categories. Modern personal relevance is independent of the result. |
| C06 | Sleep, wakefulness, daily routines, exertion and rest | Neon High | These overlap in accounts of daily life. Everyday observation, descriptions of condition and prescriptive material can be difficult to separate. |
| C07 | Land, climate, seasons, surroundings and habituation | Neon High | Away, home terrain and seasonal labels depend on historically specific meanings. Their relationship to modern environmental experiences is open. |
| C08 | Desire, sexual activity and descriptions of intimate experience | Neon High | The current zero-detail event is a poor boundary for a textual search. Translation, context and implied norms make this a distinct sensitive topic. |
| C09 | Ordinary practices, measures, medicines and other substances | Neon High | The app's catalogue mixes sources and purposes. The boundary here is attribution of descriptions of use or action, including unsupported modern mappings, with no search for treatment instructions. |
| C10* | Uncovered domains or unresolved textual disputes | Neon High | Reserved for a substantial gap left by C02 or the close readings. Its scope is one distinct unresolved subject. |

## 8. Privacy and optional AI intake

The local [intake plan](recording-and-intake-plan.md), [public recording vocabulary](../data/generated/recording/public_extraction_schema.json) and [offline guide](../data/guide/guide.json) establish what is already present. Scoping references include Android's [clipboard](https://developer.android.com/privacy-and-security/risks/secure-clipboard-handling) and [backup](https://developer.android.com/privacy-and-security/risks/backup-best-practices) documentation, [Google's People + AI Guidebook](https://pair.withgoogle.com/guidebook-v2/chapter/errors-failing/), [DeepSeek's price reference](https://api-docs.deepseek.com/quick_start/pricing/) and [OpenRouter's retention terminology](https://openrouter.ai/blog/insights/zero-data-retention/). A vendor page here does not qualify a provider.

| ID | One future research topic | Setting | Why this scope belongs together |
|---|---|---|---|
| V01 | Privacy while using and reopening a personal diary | Neon Low | Shortcuts, widgets, recent entries, suggestions, histories, accessibility surfaces and diagnostics can reveal sensitive information in company even when everything stays local. |
| V02 | Privacy over the lifetime of a record | Neon High | Personal imports, scratch drafts, detected drafts, corrections, retraction, export, backup, restore and local diagnostics differ in what persists. The user's understanding and actual retention boundaries belong together. |
| I01 | Accessible, optional, one-pass intake | H/H High | Describing several things at once, finding intake quickly, correcting it, leaving it off and remaining able to record manually are parts of one interaction. |
| I02 | Faithful interpretation of descriptions across categories | Neon High | The recording map, terminology in the guide, private names, approximate times, negation, ambiguity and omissions affect what can truthfully be proposed. No AI coaching or analysis. |
| I03 | Reviewing proposed entries and choosing what is saved | Neon High | Linked proposals, unassigned text, medicine handling, sensitive exclusions and duplicate prevention involve the same question of informed control over what enters the diary. |
| I04 | Optional external intake, credentials and the boundary of consent | Neon High | The missing API-key control, manual/off state, actual text leaving the device, intermediaries, cancellation and retention exposure are one privacy boundary. This research does not authorise any live transfer. |
| I05* | Capability and total price of candidate model–provider pairs | H/H High | Refresh close to an actual external-intake decision. The benchmark is at least DeepSeek V4 Flash capability at or below its off-peak pricing. This is a market survey, with no claim of privacy eligibility. |
| I06* | End-to-end zero data retention and eligibility for rotation | Neon High | Only for concrete candidates from I05. Eligibility concerns the exact route and applicable terms, including every intermediary. The target remains at least ten distinct model–provider pairs with rotation on every query. Different providers of one model count separately. A shortfall remains a shortfall. |

## Coverage of all 27 current entry types

The IDs here give the main topic for each entry and the most relevant overlaps. The shared recording, time, privacy and intake questions apply across the catalogue. This index adds no research runs.

| Current entries | Research IDs |
|---|---|
| Food (`food`), After a meal (`food_after`) | F01, F02, F03, F04, F05, C03, C04 |
| Bowel (`bowel`) | F06, C04 |
| Sleep (`sleep`) | S01, S02, S04, T01, T04, C06 |
| Medicine taken (`medicine_dose`), Substance (`substance`) | S03, S04, S05, F04, C09 |
| How strongly now (`effect_check`) | S06, T03 |
| Mood now (`mood_moment`), Phase today (`phase_rating`) | M01, M02, T05 |
| Mind (`mind`), Low signs (`low_signs`), Body signs (`body_signs`) | M03, M04, C02, C04, C05 |
| Cravings (`cravings`) | M05, C04 |
| Company (`company`), Laughed in conversation (`laughing`) | M06, C05 |
| Libido (`libido`), Sexual activity (`sexual_activity`) | M07, C08, V01 |
| Exercise (`exercise`) | E01, E02, C06 |
| AC or fan (`ac_fan`), Fresh air (`fresh_air`), Daylight (`daylight`) | E03, T01, C07 |
| Away (`stay`), Season started (`season_mark`) | E04, C07 |
| Measure done or skipped (`measure_log`) | P01, P02, C09 |
| Note (`note`), A hunch (`hunch`), How a hunch turned out (`hunch_outcome`) | T06, R02, I01 |

## Items that do not need their own Deep Research run

* **Verified discrepancies.** Approximate time becoming elapsed sleep, an AC/fan day part becoming hours of use, a duration paired with a different sleep's quality, and empty observations displayed as meaningful values are local correctness questions. T01, T02 and S02 cover the broader meanings. Reproducing a demonstrated defect does not require another literature review.
* **Local discoverability and consistency.** A missing time in the day list, incompatible meal input routes, raw measure IDs, inconsistent names, unavailable filters, inaccessible sleep details and an inactive intake transport are facts to check against the build. Their broader questions already have IDs.
* **Existing knowledge.** The prior habit reports, [repeat and variation review](recording-repeat-vary-expansion.md), [sleep source decision](adr/009-wake-bouts-and-sleep-sources.md) and [history and hunches decision](adr/010-effect-checks-past-exposures-and-hunches.md) reduce duplication. They don't close questions about experiences the current definitions cannot express.
* **Lived fit and device behaviour.** Whether a label feels right, whether the app is pleasant on a difficult day and what happened on the actual phone remain local observations. Equipment research and work on analysis methods continue separately.
