# Guna · conversation tracker

Guna should learn from experience, explain what changed and revise its conclusions. Recording is one way to supply evidence. The app must also be useful for weeks without manual entries, for periods of intensive recording, and for someone using only a notification or widget.

**Reading this file.** Each row is one conversation. The ID stays with the topic. The last column suggests who could lead it later. Nothing here assigns work, starts research or authorises a change. The existing app and the [earlier design notes](docs/intelligence-and-day-review.md) are starting points. Both can change. The owner decides product questions.

**Current position.** Phone release on hold. The intelligence and interface review is open. Domain design is paused. The first three feature plans are on the local planning branch. The phone app does not yet implement those plans. The [GitHub queue](https://github.com/gauravkapadia28-dev/guna-app/issues) tracks individual issues and predates most of these discussions.

[Direction](#direction) · [Intelligence](#intelligence) · [Phone](#phone) · [Recording](#recording) · [Notification and widgets](#notification-and-widgets) · [Watch](#watch) · [Medicines](#medicines) · [Other observations](#other-observations) · [Checks and release](#checks-and-release) · [Research](#research)

### Key

- **Open** means the question needs discussion. **Draft** means a proposal exists. **Audit** means current behaviour needs checking. **Trial** needs a person with the device. **Blocked** names the missing condition. **Later** keeps an idea visible without committing to it.
- A design and a working feature are different milestones. For approved features the eventual status can progress through **Agreed → Building → Built → Verified**. A change in one interface can reopen another row.
- **Duet** has $75 in daily credits available according to the owner. Suggested leads reflect the type of work, with no cost or throughput guarantee. **Web** means Claude Code Web. Medium and High are effort settings. Device checks belong to the owner. The research table specifies Gemini mode and effort.
- **Evidence shorthand.** Codes such as U02b name existing [research cards](docs/Reports/Distill/Cards/). The [research decisions](docs/recording-research-decisions.md) connect each code to a finding, page references and a design question. A dash means no particular card is required.

## Direction

| ID | State | One conversation | Suggested lead |
|---|---|---|---|
| D01 | Agreed | [My current state and why](docs/d01-my-reading.md), then guidance grounded in the Charaka Samhita for **now, today and tomorrow**. An optional survey can refine the analysis. Agreement covers direction and order. Survey design and implementation remain open. [Earlier notes](docs/intelligence-and-day-review.md) | Owner + Astra High |
| D02 | Open | What remains useful after days or weeks without manual entries? Compare watch coverage, patchy coverage and no new evidence. Show the last reliable finding and its age, with no invented current state. | Duet Opus High |
| D03 | Open | How should Guna handle sustained daily use, then a long gap, then a return without a catch-up burden? U01a, U07 | Astra High |
| D04 | Open | Can someone rely on one surface alone? Cover notification-only, lock widget only, home widget only, watch-assisted and phone-only days. Distinguish actions that require unlocking. | Astra High |
| D05 | Audit | Which existing decisions still serve the owner? Reconcile [operating rules](CLAUDE.md), [architecture decisions](docs/adr/), [handoff](docs/recording-handoff.md) and newer proposals. Identify restrictions that need an explicit decision before changing. | Web Opus High |
| D06 | Open | What evidence would change our priorities? The rough 50% recalled, 35% watch, 14% notification and 1% live phone mix can vary dramatically. Sources, time and surfaces overlap. These guesses carry no analytical weight. | Owner + Astra Medium |

## Intelligence

The engine already estimates state, compares days, scores forecasts and checks claims. [Engine documentation](engine/docs/) · [Missing evidence](docs/adr/003-missing-data.md) · [Analysis rules](docs/adr/004-analysis-engine.md)

| ID | State | One conversation | Suggested lead |
|---|---|---|---|
| I01 | Audit | Which recorded fields actually affect a reading, forecast or suggestion? Trace unused, duplicated and misleading inputs against [the consumer inventory](docs/recording-consumers.md). | Web Opus High |
| I02 | Audit | Why does the same 9 PM report count when entered at 2:59 AM but drop out at 3:01 AM? Check each calculation separately for recalled, imported, corrected and delayed sensor data. T01b, T03b | Duet Opus High |
| I03 | Open | How much precision does each question need? A rough afternoon can support day history while leaving the order of two events unknown. T01a, T02, T05b | Duet Opus High |
| I04 | Audit | Can a current reading distinguish stale, partial, unavailable, unconfirmed and genuinely absent evidence? Check long gaps, selective reporting and sensor outages separately. R03b | Web Opus High |
| I05 | Audit | Are measurements, detections and manual corrections combined without counting the same event twice? Preserve the source of each field and conflicting accounts. T04b, R03a | Web Opus High |
| I06 | Audit | Could anything learned later enter an earlier forecast? Separate forecasts actually issued beforehand from later simulations, especially effect checks. Preserve original menus, assignments and scores. R02 | Duet Opus High |
| I07 | Audit | What changes after correcting yesterday? Trace recalculation, later scores, slower model updates and what a person sees while waiting. [Monthly checks](engine/docs/monthly.md) | Web Opus High |
| I08 | Open | How should a finding show competing explanations, comparable days, exclusions, contrary examples and the difference between association and cause? R01, R02, R03b | Astra High |
| I09 | Audit | Can Guna show that it changed its mind? Compare predictions against a simple personal baseline on the same days, including unanswered cases and changes in routine. | Duet Opus High |
| I10 | Open | [Optional survey](docs/d01-my-reading.md#optional-survey). Which answer can change a specific finding, and how will Guna show the difference? Keep it inside a user-opened review, allow Unsure and Skip, and avoid leading the answer. S06, U06 | Astra High |
| I11 | Audit | Do the existing personal comparisons, hunches, option sets and safety restrictions work together? Keep shortcuts separate from suggested actions. [Menu behaviour](engine/docs/menu.md) | Web Opus High |
| I12 | Audit | How well does analysis run after weeks of delayed data on a phone with limited battery, storage or time? Check recovery, freshness and responsiveness. | Web Sonnet High |
| I13 | Open | Which cases must pass before changing the engine? Include no data, watch only, dense manual data, late corrections, source changes and records missing mainly on difficult days. | Duet Opus High |

## Phone

**Proposed navigation.** Three stable tabs with a configurable opening tab. All three share the selected day, drafts and evidence history. Each should work independently. The adaptive tab can reorder its own contents. It does not move the other tabs. [Earlier habit design](docs/habit-tracking-spec.md) · [Day review](docs/intelligence-and-day-review.md)

| ID | State | One conversation | Suggested lead |
|---|---|---|---|
| UI01 | Open | **Understand** (A). How should [the D01 reading](docs/d01-my-reading.md) show current state and reasons first, then guidance for now, today and tomorrow? Include no fresh evidence, disagreement and a direct path to the underlying records. R01, R03b | Owner + Astra High |
| UI02 | Draft | **Review day** (B). Rebuild today or another day around a neutral timeline, watch proposals and unfinished work. Keep interpretations behind a deliberate reveal. T04a, T05a, M02b | Owner + Astra High |
| UI03 | Open | **For now** (C, working name). What should be shown first during a quiet week, a review session or a day with new evidence? Explain why, allow override and avoid priming self-report. | Owner + Astra High |
| UI04 | Open | Tabs and Settings. Choose the opening tab, compare remembering the last tab, retain each tab’s position and let a notification or widget open its exact destination. Reconcile existing Home, Pulse, Patterns and More. | Owner + Astra High |
| UI05 | Open | How do historical search, Calendar, weekly review and longer trends connect to these three experiences without losing the selected day? T05a, T05b, T06 | Astra High |
| UI06 | Open | What makes the interface pleasant with little energy or attention? Compare visual hierarchy, typography, touch targets, feedback, reach and effort on a real phone. U01a, U02a, U06 | Owner + Astra High |
| UI07 | Trial | Can someone use each of A, B and C as their daily starting point? Compare three complete prototypes on the same synthetic week before settling the layout. | Owner + Astra High |

## Recording

[Quick recording](docs/quick-recording-plan.md) · [Draft retention](docs/draft-retention.md) · [Repeat and vary](docs/recording-repeat-vary-expansion.md)

| ID | State | One conversation | Suggested lead |
|---|---|---|---|
| Q01 | Draft | Universal drafts. Preserve edits and unfinished records across screens, interruptions and restarts until saved or deliberately deleted with a bin or cross. Keep same-type drafts separate. | Duet Opus High |
| Q02 | Audit | Where can current editors lose input? Check private storage, migration, encryption, backup boundaries, failed writes and duplicate saves. | Web Sonnet High |
| Q03 | Draft | Can “I ate” be a complete sparse entry while a half-written form remains a draft? Separate explicit Save, unfinished work and watch suggestions. P01, P02a, P02b, U05 | Astra High |
| Q04 | Draft | Reconstruct several events in one sitting without inventing missing times or losing your place. Handle overlapping suggestions and duplicates. F03a, M02b, T03b, T04b | Astra High |
| Q05 | Draft | Time entry. Compare relative, approximate, exact, day-part, date-only where supported and overnight inputs. Preserve the chosen time through interruptions and travel. T01a, T01b | Duet Sonnet High |
| Q06 | Draft | Quantity entry. Prototype fractions, presets, unit conversion, personal containers, unknown values and one-handed correction. Compare errors and effort alongside speed. F02, F04, U01a | Owner + Astra High |
| Q07 | Draft | Context-aware shortcuts. Learn which editor helps in this session without guessing facts. Evaluate fixed, learned and mixed modes against a stable layout. U02a, U02b | Duet Opus High |
| Q08 | Draft | Favourites and menus. What can be pinned, renamed, hidden or reordered separately on each surface? | Astra Medium |
| Q09 | Draft | Repeat with changes. Which fields carry forward safely and which must be answered again? F03b | Duet Sonnet Medium |
| Q10 | Draft | Reusable meal and activity templates. Preserve history when a template changes. Never infer completion. | Duet Sonnet Medium |
| Q11 | Draft | Record related events together without merging distinct observations or asserting a relationship. T03a | Duet Sonnet High |
| Q12 | Draft | Continue an interrupted activity with the actual end time, even if a different device or form is open. E01 | Duet Sonnet High |

## Notification and widgets

The [notification proposal](docs/lock-screen-grouped-actions.md) is revisable. The earlier [phone trial](docs/lock-screen-trial.md) covers the installed time-only version. Two 2×1 lock-screen slots are an owner estimate, pending a device check. No new widget study has been commissioned.

| ID | State | One conversation | Suggested lead |
|---|---|---|---|
| N01 | Trial | What does this phone actually allow? Check notification expansion, main tap area, repeated taps, authentication, widget slots and sizes, visibility when locked and watch mirroring. | Owner + Web Sonnet Medium |
| N02 | Draft | Deep notification menus. Two shortcuts plus Groups, a short list at each level and a main-area tap to open the full group or populated editor. No new anonymous time marks. U02b | Astra High |
| N03 | Draft | Which actions may save while locked? Preview visible labels, require deliberate confirmation, protect sensitive entries and handle storage failure without data loss. U01b | Duet Opus High |
| N04 | Audit | What can the current home widget already do? Compare it with notification shortcuts, drafts, launcher actions and the older habit studies. U02a, U02b | Web Sonnet High |
| N05 | Open | Lock-screen widgets. Design for one useful 2×1 slot first, then a complementary second slot if supported. What still works without the notification? | Owner + Astra High |
| N06 | Open | Home-screen widgets. Compare a compact recorder, a resumable day view and an optional private insight view. What adapts when resized? | Owner + Astra High |
| N07 | Open | Shared behaviour across notification, widgets and watch. What should match, what needs a different interaction, and what should change in N02 after widget research? | Duet Opus High |
| N08 | Trial | Use each surface alone. Test a complete entry, partial handoff, stale shortcut, accidental tap, permissions denied, reboot and two devices acting on the same draft. | Owner + Web Sonnet High |

## Watch

[Watch trial](docs/watch-test.md) · [Sensor decision](docs/adr/018-watch-overnight-sensors.md) · [Sleep corrections](docs/recording-decisions.md) · [Health Connect check](docs/health-connect-check.md)

| ID | State | One conversation | Suggested lead |
|---|---|---|---|
| W01 | Trial | The Samsung service developer switch fixed initial access. Did beat intervals and wrist temperature each arrive with the screen off overnight? Record the four summary values from [#294](https://github.com/gauravkapadia28-dev/guna-app/issues/294), separately for each signal. | Owner + Web Sonnet Medium |
| W02 | Open | Improve setup and diagnostics. Distinguish absent sensors, denied permission, Samsung policy errors, lost connection and interrupted recording. Check long-term availability outside test mode. | Web Sonnet High |
| W03 | Open | Design the watch app in its own conversation. Which short interactions or useful readings belong on the wrist? Explore glanceability, touch, buttons, battery and offline use. Existing one-way transfer limits still apply. | Owner + Astra High |
| W04 | Blocked | Direct-only transfer needs a documented guarantee. A nearby-device check alone is insufficient. If unavailable, the owner decides on another route before any personal transfer. [#291](https://github.com/gauravkapadia28-dev/guna-app/issues/291) | Duet Opus High |
| W05 | Blocked | Live sync after W01 and W04. How should selected signals queue, retry, deduplicate and disappear from the watch after durable acknowledgement? [#295](https://github.com/gauravkapadia28-dev/guna-app/issues/295) | Web Opus High |
| W06 | Blocked | Beat intervals after a successful interval trial. Validate timing, artefacts, sleep boundaries, missing windows and the existing heart-rate variability calculation. | Duet Opus High |
| W07 | Blocked | Wrist temperature after its own successful trial. Keep absolute measurements separate from Health Connect changes from baseline. Check the retained Samsung branch for reusable work. | Duet Sonnet High |
| W08 | Draft | Later watch revisions. In-app alert with Keep mine, Accept revision or Edit my estimate. Preserve manual corrections, history, splits and joins. S01, S02 | Duet Opus High |
| W09 | Trial | Existing Health Connect route. Test real sleep import, correction, split, join, re-sync, source overlap and a week of missing data independently of W05. | Owner + Web Sonnet High |
| W10 | Trial | When available, verify the new direct route with disconnected devices, interrupted uploads, repeated deliveries and battery limits. | Owner + Web Opus High |

## Medicines

[Revised plan](docs/medicine-research-plan.md) · [Standard prompt](docs/medicine-analysis-prompt.md). The owner approved the prompt approach. A structured answer can still contain errors.

| ID | State | One conversation | Suggested lead |
|---|---|---|---|
| MED01 | Draft | Repeatable salt, ingredient, formulation and strength rows. Keep the owner's purpose separate from the dose taken and preserve earlier formulations. S03a, S03b, S04a | Duet Sonnet High |
| MED02 | Draft | Saved blank prompt, deliberate external use, structured import and deterministic validation. What can be shared, checked, rejected or undone? | Web Sonnet High |
| MED03 | Open | Who verifies the evidence before it influences analysis? Keep unsupported, conflicting and unverified claims inactive. No research browser, inferred purpose or precautions feature. | Owner + qualified clinical reviewer |
| MED04 | Draft | Physiological effects and timing. Separate onset, peak, duration, half-life, repeated use and measured experience. S04b, S06 | Duet Opus High |
| MED05 | Draft | Interactions. Check changed ingredient pairs, direction, strength and timing, including changes to half-life. Only documented bounds may exclude a rule. Include higher-order evidence when available. | Duet Opus High + clinical reviewer |
| MED06 | Audit | Integration with personal estimates. Prevent double counting, guessed doses and medication recommendations. Can the engine distinguish a combined effect from one ingredient? | Web Opus High |

## Other observations

**Paused for the foundation review.** These rows preserve the topics without designing them. [Earlier decisions](docs/recording-decisions.md) and [existing synthesis](docs/recording-research-synthesis.md) are context. No previous schema proposal is automatic approval.

| ID | State | One conversation | Suggested lead |
|---|---|---|---|
| O01 | Open | Workout detail beyond existing sets, including segments and different forms of activity. E01, E02a, E02b, C06b | Owner + Astra High |
| O02 | Open | Environment, ventilation, daylight, place and changes in surroundings. E03a, E03b, E04, C07a, C07b | Owner + Astra High |
| O03 | Open | Substances beyond existing strength, including route, purpose and uncertainty. S03b, S05a, S05b, C09a | Owner + Astra High |
| O04 | Open | Symptoms, location, severity, urges and changes over time. M04, F06, C04b | Owner + Astra High |
| O05 | Open | Directly felt guṇa and doṣa across relevant experiences. What language and distinctions work without suggesting an answer? C01a, C01b, C02a, C02b, C05b, M01, M03 | Owner + Duet Opus High |
| O06 | Open | How should felt qualities, inferred channels and classical expectations disagree, be compared and learn independently? [Current mapping](docs/adr/012-mind-gunas-and-dosha-channels.md) | Web Opus High |
| O07 | Open | Uncertain meal associations. Distinguish a suspicion from a confirmed link, allow several possible meals and preserve corrections. F05, T04b, C04a | Owner + Duet Opus High |
| O08 | Later | Should recorded food variations influence analysis beyond descriptive comparisons? [Existing proposal](docs/food-variation-inference-proposal.md). F01a, F01b, F03b, C03a, C03b | Duet Opus High |
| O09 | Later | Are focus, functioning, urge history or other optional details worth capturing? Check outstanding gaps without reopening every catalogue decision. M02a, M05, M06, M07a, M07b, C05a, C09b | Owner + Astra Medium |
| O10 | Audit | Which existing practices, sleep links, workout sets and substance details have a justified analytical use? Preserve useful diary-only information too. C06a, C08, S02 | Duet Opus High |
| O11 | Later | Remote intake assistance remains deferred. The offline app and manual medicine prompt work independently of any future external helper. [Earlier status](docs/recording-and-intake-status.md) | Owner + Web Opus High |

## Checks and release

[Device checklist](docs/recording-handoff.md#device-readiness) · [Release workflow](.github/workflows/release.yml) · [GitHub Actions](https://github.com/gauravkapadia28-dev/guna-app/actions)

| ID | State | One conversation | Suggested lead |
|---|---|---|---|
| V01 | Audit | Reconcile four open issues. [#428](https://github.com/gauravkapadia28-dev/guna-app/issues/428) has a merged fix. The #291 document merged with an unresolved transfer question. #294 awaits results. #295 remains blocked. | Web Sonnet Medium |
| V02 | Audit | Review the planning branch against main. Preserve older notes as history, mark outdated directions and decide what belongs in the next documentation merge. | Web Sonnet Medium |
| V03 | Audit | Data changes. Which proposals need new storage or a schema revision? Check old imports, encrypted drafts, restore, export compatibility, rollback and edit history. | Web Opus High |
| V04 | Audit | Privacy across the phone, watch, clipboard, notifications, widget host, logs and backup. Verify built permissions, offline operation and no unapproved data transfer. U01b | Duet Opus High |
| V05 | Audit | Build reliability. Repeat engine, Android and watch tests, formatting and lint. Check Windows UTF-8 handling, fixtures, dependencies and release workflow compatibility. | Web Sonnet High |
| V06 | Trial | Accessibility and comfort. Test TalkBack, narrow screen, largest text, keyboard, one-handed use and low-attention tasks. | Owner + Astra High |
| V07 | Trial | Recovery on the phone. Cold start, interrupted saves, process death, stale edits, simultaneous drafts and exhausted storage. | Owner + Web Sonnet High |
| V08 | Trial | Restore an encrypted backup on a test copy. Verify correct and wrong passphrases, counts, history, decisions and frozen forecasts. | Owner + Web Sonnet High |
| V09 | Blocked | Personal database upgrade only after backup and copy testing. Confirm the actual starting version and test v14 → v15 if applicable, then any newly approved migration. | Owner + Web Opus High |
| V10 | Trial | Two weeks of realistic use when ready. Include days with no logging, busy days and retrospective sessions. Use synthetic longer gaps too. Usability evidence alone cannot validate personal predictions. | Owner + Astra Medium |
| V11 | Open | Update the in-app guide and onboarding for the chosen controls, limits, permissions and recovery. U06 | Duet Sonnet Medium |
| V12 | Blocked | Owner release decision. Reconcile all eight requested feature areas, deferred work, failed checks and device evidence. A blocked feature stays visible until deliberately resolved or deferred. | Owner + Duet Opus High |
| V13 | Blocked | Phone release after V12. Choose version name, higher version code and matching notes. Verify signed install, update and data retention. The current workflow does not bump versions. | Web Sonnet High + owner |

## Research

**Existing work first.** The [73 reports](docs/Reports/) have [73 matching cards](docs/Reports/Distill/Cards/). The [research decisions](docs/recording-research-decisions.md) also cover the two earlier [habit UX](docs/Habit%20Tracker%20UX%20Pattern%20Research.pdf) and [evidence](docs/Habit%20Tracking%20App%20Evidence%20Review.pdf) studies. The [synthesis](docs/recording-research-synthesis.md) connects them. C08 means practices, C09a substances and C09b intimacy in the files. Earlier prompt lists are historical.

A new research question needs a specific unanswered decision. One short note per question is enough to preserve the finding, source, remaining uncertainty and affected row IDs. Existing sources can settle a question outright. A normal chat can have follow-ups. Device observations settle behaviour on this phone. No bulk research campaign is planned. No private records, keys or personal packs belong in research chats.

| ID | State | Question and reuse | Suggested setting |
|---|---|---|---|
| G01 | Open | Do the existing cards and device results settle a narrow question? A brief source check is enough where one fact is missing. | Gemini Helium Low, normal chat |
| G02 | Later | Are current platform limits different for this phone, OS and launcher? Compare official documentation with N01, U02a and U02b when the widget topic opens. | Gemini Helium High, normal chat |
| G03 | Later | Would another interaction example change a candidate layout? Compare a few alternatives using fictional tasks from N05–N07. | Gemini Neon Low, normal chat |
| G04 | Later | What still needs explanation after reviewing the existing evidence on recall, source conflict or weeks with little input? One focused question at a time. | Gemini Neon High, normal chat |
| G05 | Later | If G02 leaves a consequential gap, one combined widget study could cover lock screen, resizable home widgets and notification lessons. Record which earlier decisions change. | Gemini Neon High, Deep Research |
| G06 | Later | If current Samsung and Android sources leave a watch-specific question unresolved, one focused study could inform W02–W04. A study cannot establish the actual watch result. | Gemini Helium High, Deep Research |

### What is already settled or outside this round

- Phone baseline verified on GitHub at `f1ddf05`, CI successful. Latest published phone version **v1.1.0**. The signed watch trial is a separate build. Automatic branch deletion and short-lived branch guidance are in place.
- The previous 1.1.1 suggestion is provisional. No phone release is scheduled. Operating safeguards remain in force unless explicitly revised.
- The owner excluded unknown-day entries, unencrypted export, evening reminders, the Android Quick Settings tile and the Wear OS logging tile or complication. Discussing the watch app does not automatically reopen those items.
- Earlier notes remain available in [the day review](docs/intelligence-and-day-review.md), [recording plan](docs/quick-recording-plan.md), [notification plan](docs/lock-screen-grouped-actions.md) and [medicine plan](docs/medicine-research-plan.md). No screen, algorithm, prototype threshold or proposed opening default is final.
