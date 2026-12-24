# guna-app: operating manual for build runs

Read this file and `docs/queue.md` before touching anything. Three scheduled runs build this app from the issue queue (Haiku every hour, Sonnet every 2 hours, Opus every 3 hours); Gaurav steers through issues and labels.

## What we're building

A private, self-correcting guṇa–doṣa tracker for Gaurav's Android phone. It records inputs (sleep, food, light, medicines, mood, body signs, environment), estimates his state on three timescales, offers small menus of coherent corrective measures ("option sets"), and learns from what he actually does. Everything runs and stays on the phone.

The full design is a Claude Doc, "Self-Correcting Guṇa–Doṣa Tracker on Android: Feasibility Study", with four tabs: main, Food, Measures and Engine plan. Only the Opus lane reads it (Claude Docs connector; ids in `docs/queue.md`). Issues carry everything the other lanes need.

## Hard rules

These change only with Gaurav's yes. Propose a change in an issue labelled `needs:gaurav`.

1. **On-device only.** The app declares no `INTERNET` permission. No analytics, crash reporting, ads, cloud backup or sync SDKs. Android auto-backup is off (`android:allowBackup="false"`, data extraction rules that exclude everything). Data leaves the app only as a file Gaurav exports himself or as the app's encrypted backups in a folder he picked; his words (12 Dec 2026): "There should be strict guardrails on this app's data going anywhere (except for local export and backups)."
   - **Watch link (the one exception, Gaurav's yes on 12 Dec 2026, [#291](https://github.com/gauravkapadia28-dev/guna-app/issues/291)).** A companion watch app may send its own sensor readings to the phone app through Google Play services' Wearable Data Layer, under these guardrails:
     - one way, watch to phone; the phone sends back only delivery acknowledgements that carry no health data, and nothing from the phone app's store ever goes to the watch or anywhere else;
     - only while the watch is directly connected to the phone (`Node.isNearby`); otherwise the watch keeps its readings and waits;
     - messages only (`MessageClient` or `ChannelClient`); never `DataClient` items, which can sync through Google's cloud;
     - neither app declares `INTERNET`, and the watch app also has no analytics, crash reporting, backup or other SDKs that send data; the watch deletes a reading once the phone acknowledges it.
     Any widening of this needs Gaurav's yes like any other hard rule.
2. **No personal data in this repo.** That covers code, data files, tests, fixtures, issues, PRs and commit messages. Leave out his medicine names and doses, health or phase history, his foods, routines, places and dates. Use synthetic examples. His personal setup (medicine profile, phase history, dish seeds) is imported on the phone from a file that never enters the repo. `personal/` and `*.personal.*` are git-ignored as a guard.
3. **Entries always start with him.** No timed prompts, reminders or notifications that ask for input. Passive capture (Health Connect, phone sensors, Bluetooth sensors) is allowed. Anything detected, such as a sleep a band recorded or a delivery order, becomes an unconfirmed draft that counts for nothing until he confirms it.
4. **Two clocks, editable past.** Every entry stores `occurred_at` with a precision (exact, within 30 minutes, part of day, or a span of whole days for stretches and period summaries, which is never read as exact events: [ADR-008](docs/adr/008-spans-stretches-and-summaries.md), Gaurav's yes on 13 Dec 2026) and `logged_at` (set automatically, never edited). Edits create new versions; nothing is overwritten or silently deleted. A change to the past marks everything after it for recomputation. What the engine offered at each moment (menus, scores, randomisation) is frozen and never rewritten.
5. **Safety gates for measures.**
   - G0: offered freely.
   - G1: offered only with a 7-day watch for hypomania signs afterwards.
   - G2: never offered; listed only as a question for his psychiatrist.
   - G3: never offered or listed. That covers changing, skipping or retiming a medicine; alcohol or cannabis as a regulator; fasting, skipped meals or withstanding thirst; classical purification procedures; more than one night of reduced sleep in a row.
   - The engine never changes medicines, but it never ignores them either. Doses taken and the profile (class, timing curve, known effects) are inputs: state estimation, signal reading and effect learning account for them. Menus never recommend medicine changes.
   - No crisis-phrase detection or safety-contacts screen: Gaurav dropped that feature (Dec 2026). Don't plan it from the design doc.
6. **Classical rules are priors to test.** Each rule carries its source (text and verse) and whether the mapping is classical or ours. The app shows evidence counts and never presents a classical claim as established.

**Next to the hard rules:** passive sources are optional, every construct has a manual entry path, and missing data never blocks a feature or loosens a gate. Gaps are read as unknown, never zero, and every derived result reports the inputs it used and lacked ([ADR-003](docs/adr/003-missing-data.md)).

## Architecture (baseline; change it only through an ADR in `docs/adr/`)

Decided so far: [ADR-001](docs/adr/001-engine-app-boundary.md) (engine owns storage, the JSON bridge, Python 3.13, encryption at rest, passive data and drafts, the personal pack), [ADR-002](docs/adr/002-database-encryption.md) (stage 1 stays on file-based encryption; SQLCipher deferred), [ADR-003](docs/adr/003-missing-data.md) (passive sources optional, missing data read as unknown, input reports on every result), [ADR-004](docs/adr/004-analysis-engine.md) (randomised comparisons of G0 measures, a scored and rotating portfolio of forecasting methods, evidence tiers, background analysis through WorkManager), [ADR-005](docs/adr/005-item-properties.md) (item properties by the texts, two channels into the doṣa loads, rule kinds, fade classes and fade priors; modern research sets safety gates and four agreed fade priors, never effect priors), [ADR-006](docs/adr/006-learning-from-properties-pace-and-pairs.md) (stage-5 learning: parameters judged by forecasts of the signs he logs, the ledger as a family of methods, fitted weights and fade times, learned pairs, exposures from partly followed sets, the falsification ledger, re-scoring on new knowledge), [ADR-007](docs/adr/007-seasons-and-places.md) (a season calendar he can correct with `season_mark`, ṛtusandhi pacing, land type for place), [ADR-008](docs/adr/008-spans-stretches-and-summaries.md) (spans of days: stretches and period summaries as one `day_span` precision, the calendar), [ADR-009](docs/adr/009-wake-bouts-and-sleep-sources.md) (wake bouts from phone signals by set rules, three sleep sources side by side, heart rate tagged by sleep), [ADR-010](docs/adr/010-effect-checks-past-exposures-and-hunches.md) (effect checks, the past-exposure view, hunches scored beside the engine), [ADR-011](docs/adr/011-agni-estimate.md) (the agni estimate from logged signs, scored by forecasts), [ADR-012](docs/adr/012-mind-gunas-and-dosha-channels.md) (rajas and tamas as the mind's doṣas, competing body-doṣa channels, no fixed high = pitta), [ADR-013](docs/adr/013-kshaya-dosha-running-low.md) (kṣaya: a doṣa running low, warnings and held-back measures), [ADR-014](docs/adr/014-sparse-meals-and-time-shapes.md) (sparse meals and date-only meals through schema v15), [ADR-015](docs/adr/015-sleep-links-splits-and-joins.md) (a rating names its sleep, splitting and joining sleeps, one undo), [ADR-016](docs/adr/016-a-walk-as-a-practice.md) (a practice names the walk it was, counted once each way), [ADR-017](docs/adr/017-quick-recording-notification.md) (one quiet opt-in notification that keeps a time; the only allowed use of notification APIs). ADR-004 §5a (amended for #311) sets scheduling by need, battery and heat.

- `engine/`: Python package `guna_engine` (Python 3.13, the version Chaquopy runs on the phone; standard library plus numpy unless an ADR adds more; the core modules use the standard library only, per ADR-001). It owns the event store (SQLite), the quality ledger, state estimation, option-set building, the safety layer and learning. It runs on the phone through Chaquopy and is tested here with pytest.
- `app/`: Android app in Kotlin with Jetpack Compose. Entry screens, Health Connect and sensor collectors, WorkManager jobs, and the bridge to the engine (JSON in, JSON out).
- `data/`: generic reference data (classical tables, nutrient tables, rule sets) as JSON or CSV. Each file names its source and has a schema in `data/schemas/`.
- `docs/`: the queue protocol, ADRs and the glossary.

## Building and checking

- **Engine:** `pip install --break-system-packages -e "engine[dev]"`, then `pytest -q engine`. It must pass before you open a PR.
- **App:** it can't be built in these sessions, because they can't reach the Android SDK or Maven. GitHub Actions builds and tests it on every PR, and uploads a debug APK on success.
  - Wait for the result with `tools/wait-for-ci.sh <pr>` (REST underneath: `gh api repos/gauravkapadia28-dev/guna-app/commits/<sha>/check-runs`).
  - The Actions API is blocked from these sessions. Instead, CI posts the tail of a failing log as a PR comment: `gh api repos/gauravkapadia28-dev/guna-app/issues/<pr>/comments`.
- **GitHub from these sessions: REST only** (`gh api ...`). GraphQL is blocked, so `gh issue list`, `gh pr create` and similar fail. Recipes are in `docs/queue.md`.
- **Pushing:** `git -c push.negotiate=true push -u origin <branch>`.

## Style

- **Python:** type hints; small, pure functions; ruff-clean. Every public function has a test. Docstrings cite the spec section or verse for any classical rule.
- **Kotlin:** official style; UI state in ViewModels; no networking libraries.
- **Sanskrit terms:** use the ASCII identifiers in `docs/glossary.md` (once it exists).
- **Commit messages:** `#<issue>: <summary>`, followed by the attribution lines your session gives you.
