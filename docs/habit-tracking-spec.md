# Guna App: Habit-Tracking Redesign Specification

> **Status:** Approved spec (19 Dec 2026). All unblocked Releases 1–3 code is implemented in the working tree (pending CI, Galaxy S23 2-week dogfooding, and `needs:gaurav` decisions `#GA`, `#GB`, `#GC.1–3`).  
> **Codebase baseline:** `main` at `77be6db` (read-only audit, verified against live files on 19 Dec 2026).  
> **Evidence base:**
> - **UX Report:** `docs/Habit Tracker UX Pattern Research.pdf` (*"UI and UX Research for a Private, Āyurvedic Android Self-Tracking App"*, 50 pp.)
> - **Evidence Report:** `docs/Habit Tracking App Evidence Review.pdf` (*"Evidence-Based Design for a Private Habit and Self-Observation Android App"*, 40 pp.)
> - **Repo contract:** [CLAUDE.md](../CLAUDE.md), [docs/queue.md](queue.md), ADR-001 through ADR-013.

---

## 0. Success Metric & Design Rule

The owner (and only user) built the app but has not been using it. Every decision in this spec is ranked by one test first:

> **Does it lower the cost of a daily check-in or the chance of quitting after a miss?**

Items that only add analysis, visualization, or secondary Android surfaces come strictly after the core check-in loop works for two weeks.

### Fixed Constraints (Unchanged Without a `needs:gaurav` Yes)

| Constraint | Enforcement in Repo | Effect on This Spec |
| --- | --- | --- |
| **On-device only; no network** (hard rule 1) | `CheckNoInternet` in [app/build.gradle.kts](../app/build.gradle.kts#L102-L133), [ManifestPrivacyTest.kt](../app/src/test/kotlin/app/guna/tracker/ManifestPrivacyTest.kt), `allowBackup="false"` | No AI coach, no cloud sync, no analytics/crash SDKs, no network WorkManager constraints. |
| **Watch link exception** (hard rule 1, #291) | One-way watch → phone **sensor readings only** (`MessageClient`/`ChannelClient`, `Node.isNearby`, watch deletes after ACK) | A Wear OS **logging tile** (manual entries) and a Wear OS **complication** (phone → watch state) **both widen hard rule 1** and stay gated behind `needs:gaurav`. |
| **No personal data in repo** (hard rule 2) | Convention across code, fixtures, tests, issues, PRs | All examples, test fixtures, and issue drafts below use synthetic values only. |
| **Entries always start with him** (hard rule 3) | [NoPromptApiTest.kt](../app/src/test/kotlin/app/guna/tracker/NoPromptApiTest.kt) bans `NotificationManager`, `NotificationCompat`, `NotificationChannel`, `Notification.Builder`, `POST_NOTIFICATIONS`, `AlarmManager`, `AlarmClock`, `SCHEDULE_EXACT_ALARM`, `USE_EXACT_ALARM` | Default ships **zero** prompts/notifications/alarms. The quiet evening prompt stays gated behind `needs:gaurav`. Weekly review is **pull-only**. |
| **Two clocks, append-only history** (hard rule 4) | `entry_versions`, `profile_items`, frozen records in [schema.py](../engine/src/guna_engine/store/schema.py) | Check-ins save ordinary entries. Habits, if–then plans, tile prefs, and rollover hour live in append-only `profile_items`. Retired items archive, never delete. |
| **Safety gates G0–G3** (hard rule 5) | Engine gates + `kshaya` holdback + `residual.check` | Active habit toggles never bypass gates or offer medicine changes. |
| **Classical rules are priors to test** (hard rule 6) | `gunas.py`, `agni.py`, `kshaya.py`, `claims` ledger | Evidence counts (`n =`), uncertainty, and `mapping: ours`/`classical` stay visible; never present rules as established. |
| **Missing ≠ zero** ([ADR-003](adr/003-missing-data.md)) | `InputReport`, no placeholder rows, drafts ignored until confirmed | Gaps stay blank/unknown; no silent zero-filling by a "Usual" button; missing never blocks a screen or loosens a gate. |
| **Engine owns storage** ([ADR-001](adr/001-engine-app-boundary.md#L15-L24)) | Single Python `sqlite3` DB (`guna.db`) via Chaquopy 3.13; **no Room** | All data reads/writes go through the JSON bridge (`EngineClient`). |
| **Encrypted exports** ([ADR-001 §4](adr/001-engine-app-boundary.md#L67-L73)) | [ExportCrypto.kt](../app/src/main/kotlin/app/guna/tracker/settings/ExportCrypto.kt), [export.py](../engine/src/guna_engine/export.py) | Plain CSV/SQLite export requires changing ADR-001 §4 with Gaurav's yes. |
| **No foreground service** ([ADR-004 §5](adr/004-analysis-engine.md#L121-L139), [ManifestPrivacyTest.kt](../app/src/test/kotlin/app/guna/tracker/ManifestPrivacyTest.kt#L47-L52)) | `assertFalse("<service" in manifest)` in `ManifestPrivacyTest.kt` | Quick Settings `TileService` later requires narrowly updating `ManifestPrivacyTest.kt` (it is user-initiated, not a foreground service). |

---

## 1. Evidence & Codebase Reconciliation

### 1.1 Disagreements Between the Plan, UX Report, and Evidence Report

| Topic | Plan of Action | UX Report | Evidence Report | Resolution in This Spec |
| --- | --- | --- | --- | --- |
| **Guṇa / doṣa input widget** | Compare ternary touchpad vs 3 sliders after ADR-012 decision | **Dual equilateral ternary touchpads** (100% sum), "Avoid six separate sliders" (p. 23) | **3 functional guṇa sliders** (3–5 pt anchors) + optional *vikṛti* quality tag (pp. 6, 22) | **Gated (`needs:gaurav` Issue A).** Release 1 keeps ADR-012 intact and makes existing sign fields fast on the `Today` screen. Ternary 100%-sum does **not** fit separate `rajas`/`tamas` + independent channels; only prototype both if Gaurav opts into a `felt_state` kind. |
| **Daily reminders** | Conflicting with hard rule 3 | Max **1–2** user-chosen, DND/alarm-aware notifications with inline actions (pp. 25–26) | At most **1** quiet, transition-anchored prompt; back off if ignored (pp. 9, 23) | **Gated (`needs:gaurav` Issue B).** Default = **0 notifications**. If approved later, start with **1** quiet evening transition-anchored prompt (Evidence Report). |
| **Active-item cap** | Soft cap ~5–12 | Soft cap **5–12** active items (p. 23) | Start with **1–3** self-selected habits in weeks 1–2; 66-day+ ramp (p. 22) | Default onboarding shows **0–3** active habits on `Today`, with a **soft cap at 12** (warn gently above 12, never block). |
| **Storage & export** | Encrypted backup + optional CSV | **Room/SQLite** + SAF encrypted backup + open **CSV & SQLite** export (pp. 25–26) | **Room/SQLite** + offline **CSV/PDF** export (p. 22) | Reports assumed greenfield Kotlin. **Repo uses Chaquopy Python `sqlite3` (no Room)** and encrypted JSON export (ADR-001 §1, §4). CSV/PDF export stays optional behind `needs:gaurav` Issue C. |
| **Weekly review** | Pull-only screen | Invited review pop-ups / seasonal snapshots (pp. 14, 23) | **Calendar-scheduled** weekly review card (e.g., Sunday evening) to offset privacy penalty `d+ = 0.19` vs `0.47` (pp. 6, 22) | Hard rule 3 rules out pop-ups/notifications. Ship a **pull-only Weekly Review screen** (Release 3) reachable in 1 tap from Patterns/Home, with an unobtrusive passive label on Sundays when opened ("Weekly review ready" — never a modal or alert). |
| **If–then & backup plans** | **Omitted from plan** | Not emphasized | Core design principle #5: cue (time + place) + first action + obstacle plan + brief mental rehearsal (pp. 2–3, 22) | **Restored in Release 1** as optional fields on active habits (`profile_items`), shown during setup/edit, never cluttering daily check-in taps. |
| **Emergency reserves & x/week targets** | Mentioned as "optional" in P2 | 7-day run → 1 shield (HabitBox) or grey skip (Way of Life) | Core principle #3–4: 1–2 weekly reserve skips + `x times/week` targets for effortful practices (pp. 8–9, 13, 22) | **Included in Release 1** for habits (`cadence: daily | per_week`, optional `skip_reserves_per_week = 0..2`, default `0` unless enabled). |
| **Binary "No" tags** | Not specified | Keep `"No"` as 1-tap as `"Yes"` (Garmin pattern, pp. 8, 23) | Not detailed | Existing `Flags` in [KindFields.kt](../app/src/main/kotlin/app/guna/tracker/ui/KindFields.kt#L192-L216) are Yes-only (omitted = unknown, ADR-003). For any new habit toggle on `Today`, offer explicit **4-state** (`Done` / `Not done` / `Skipped` / `?`). Leave existing entry-kind `Flags` Yes-only so we don't invent `false` values. |
| **Baseline window** | 7–28 d median + band; skin temp 14 d | Pulse: 7 d & 28 d median + IQR; Patterns ternary: **90 d** baseline (pp. 23–24) | 7 d & 14 d ribbons; skin temp **14 d** median (p. 22) | **Unified:** Skin temp = `Δ°C vs 14-day nocturnal median`; HR/Sleep/SpO2 = toggleable `7 / 14 / 28 d` (default **14 d**) median + IQR ribbon; centered ternary = **90-day median centre** (falling back to all available days with `n =` shown). |
| **Wear OS & QS tile** | Optional / later | Wear OS Tile + Complication + QS `TileService` (pp. 17–18, 25–26) | Not specified | **Deferred & gated:** Wear OS Tile & Complication conflict with hard rule 1 (#291). QS `TileService` conflicts with `ManifestPrivacyTest.kt` (`<service`). |

### 1.2 Audit Corrections & Newly Found Code Issues (vs Plan §2)

Every item below was verified directly in the repo at `77be6db`:

| Area | Plan §2 Claim | Verified Reality in Repo | Severity |
| --- | --- | --- | --- |
| **Screen & tile counts** | "22 screens"; "about 26 entry tiles + Hunch tile" | [AppScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt#L70-L101) has **20** `Screen` variants. [entry_kinds.json](../data/kinds/entry_kinds.json) has **27** kinds; [HomeViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/HomeViewModel.kt#L28) hides 3 (`food_after`, `hunch`, `hunch_outcome`), yielding **24** kind tiles + 1 `Hunch` tile = **25** tiles. | Minor doc fix |
| **BUG: `candidate_doshas` hidden on Home** | Not reported | [HomeViewModel.kt:182](../app/src/main/kotlin/app/guna/tracker/entry/HomeViewModel.kt#L182) reads `guna.string("band")`, but [state_now.py:57,66,218-229](../engine/src/guna_engine/state_now.py#L218-L229) puts `band` at the **top level** of `StateReading`, not inside `guna`. `candidates` is always `null` on Home. | **Bug** (fix in R1) |
| **BUG: Comparison outcome lines empty** | "Check they show raw paired points, n and a minimum count" | [ComparisonsViewModel.kt:202-211](../app/src/main/kotlin/app/guna/tracker/comparison/ComparisonsViewModel.kt#L202-L211) reads `result["itt"]` and `result["n_unknown"]` at root, whereas [comparisons_analysis.py:374-390](../engine/src/guna_engine/comparisons_analysis.py#L374-L390) nests them inside `result["outcomes"][i]`. Also `min n = 2` per arm ([line 212](../engine/src/guna_engine/comparisons_analysis.py#L212)), and raw `UnitObservation` points are **not** returned in JSON. | **Bug + gap** (fix in R1/R3) |
| **GAP: `backfilled` never sent by app** | "backfill with flag: Built" | **Zero** Kotlin files in `app/src/main/kotlin` send `backfilled = true`. Neither [FormViewModel.kt:393-398](../app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt#L393-L398) (calendar add-for-day) nor [RecapViewModel.kt:127-138](../app/src/main/kotlin/app/guna/tracker/entry/RecapViewModel.kt#L127-L138) passes it, and [store.py:496](../engine/src/guna_engine/store/store.py#L496) defaults to `False` — even though **5 engine modules** (`agni.py`, `gunas.py`, `kshaya.py`, `state_now.py`, `changepoint.py`) explicitly filter `not e.backfilled`. | **High gap** (fix in R1) |
| **GAP: `"skipped"` missing from `measure_log`** | "Only for measures (`measure_log.status`) and medicines (`skip_reason`)" | [entry_kinds.json:855-858](../data/kinds/entry_kinds.json#L855-L858) allows only `["done", "not_done"]` — **no `"skipped"` state exists**. For `medicine_dose`, [KindFields.kt:248](../app/src/main/kotlin/app/guna/tracker/ui/KindFields.kt#L248) treats `taken = false` as a logged zero. | **Gap** (fix in R1) |
| **Misread: `SourcePreferenceViewModel`** | Listed as "source preference for measures" under HC source priority | [settings.py:21-26](../engine/src/guna_engine/settings.py#L21-L26) and [SourcePreferenceViewModel.kt](../app/src/main/kotlin/app/guna/tracker/settings/SourcePreferenceViewModel.kt) choose **classical vs modern evidence sources for *measures*** (`both_by_data`, `classical_first`, `classical_only`, `research_first`). It is unrelated to Health Connect writers. [HealthConnectSource.kt](../app/src/main/kotlin/app/guna/tracker/health/HealthConnectSource.kt) does **not** capture `record.metadata.dataOrigin.packageName` at all. | **Audit correction** |
| **Edge case in `gunas.py` label order** | Check alongside #428 | In [gunas.py:201-208](../engine/src/guna_engine/gunas.py#L201-L208), `sattva` is checked *before* `pitta`. Verified via Python: `{wanting: 0, inertia: 0, thermal: +2, thirst: 2}` returns **`sattva`** even though `pitta = 0.67`. Flagged for #428 check (do not silently alter classical prior without testing). | **Note for #428** |
| **Glance / SDK version** | UX Report cites Glance 1.2.0 / SDK 37 | [app/build.gradle.kts:12,17,78](../app/build.gradle.kts#L12-L78) uses `compileSdk = 35`, `targetSdk = 35`, `minSdk = 28`, `compose-bom:2024.12.01`, `work-runtime-ktx:2.10.0`, `connect-client:1.1.0-alpha10`. Use **Glance `1.1.1`** (compatible with `compileSdk 35` / Compose BOM 2024.12). | **Build constraint** |
| **Health Connect record types** | Plan §4 asked to verify; said `HealthModels.kt` | Verified in [HealthConnectSource.kt:26-35](../app/src/main/kotlin/app/guna/tracker/health/HealthConnectSource.kt#L26-L35): all **8** record types (`SleepSessionRecord`, `ExerciseSessionRecord`, `SexualActivityRecord`, `StepsRecord`, `HeartRateRecord`, `HeartRateVariabilityRmssdRecord`, `SkinTemperatureRecord`, `OxygenSaturationRecord`) plus `READ_HEALTH_DATA_IN_BACKGROUND` ([AndroidManifest.xml:27](../app/src/main/AndroidManifest.xml#L27)) are already declared and read. Missing: `Sync` toggle, `Manage access` intent, `Insufficient access`, `Cancelled twice` recovery, and `dataOrigin`. | Verified |
| **Existing wording / colour hotspots** | Plan §2 flagged `HomeViewModel.kt`, `SleepNightSection.kt` | Confirmed: [HomeViewModel.kt:127-128](../app/src/main/kotlin/app/guna/tracker/entry/HomeViewModel.kt#L127-L128) (`"driven, wanting"`, `"dull, heavy"`), [mahagunas.json:182](../data/classical/mahagunas.json#L182) (`"the dulled mind"`), [SleepNightSection.kt:53,69](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNightSection.kt#L53-L69) (`MaterialTheme.colorScheme.error` on disagreement & `"Not confirmed"`), [ForecastViewModel.kt:94](../app/src/main/kotlin/app/guna/tracker/analysis/ForecastViewModel.kt#L94) (raw `%`), [HunchResultsViewModel.kt:128,146,167](../app/src/main/kotlin/app/guna/tracker/hunch/HunchResultsViewModel.kt#L128-L167) (raw `%`). | Verified |
| **`docs/queue.md` pointer** | Plan §1: "the plan doc is named in docs/queue.md" | Added in [docs/queue.md](queue.md). | Done |

### 1.3 Evidence Quality Summary (What Is Proven vs Indicative)

| Finding Used in This Spec | Tier | Key Figure / Caveat |
| --- | --- | --- |
| Item count reduces completion & degrades quality | Observational EMA telemetry (`PMC12005599`, 146,753 prompts, 454 people) | `r = −0.433` completion vs questions; careless responding `+0.022`; variance shrinkage `−0.363`; evening peak `82.31%`, weekday `80.43%`. |
| Habit formation takes ~2 months+, not 21 days | Meta-analysis (`Singh et al. 2024`, k = 20, N = 2,601) + prospective (`Lally 2010`) | Median `59–66 d`, mean `106–154 d`, range `4–335 d`. 11/20 high risk of bias; only 4 studies reported days. |
| Physical recording beats mental noticing; private lags reported | Meta-analysis (`Harkin et al. 2016`, 138 RCTs, N = 18,398) | Recording `d+ = 0.43` vs `0.29`; private `d+ = 0.19` vs reported `0.47` vs public `0.55`. |
| Broken streaks hurt continuation; repair & reserves help | Experiments (`Silverman & Barasch 2023`, 7 exp.; `Sharif & Shu 2017/2021`; `Milkman et al. 2021`, N = 61,293) | Repairable `85%` vs broken `69%`; return-after-miss #1 arm (`b = 0.403`). Note: short online tasks & cash incentives — treat effect sizes as directional. |
| If–then plans help modestly (not magic) | Meta-analysis (`Sheeran et al. 2025`, 642 tests) | `d = 0.27–0.66` unadjusted; strict Bayesian `d = 0.15`; time + place `d = 0.46` vs time alone `0.25`. |
| Evaluative feedback & extrinsic rewards backfire | Meta-analyses (`Kluger & DeNisi 1996`, 607 ES; `Deci et al. 1999`, 128 exp.) | `>38%` of feedback effects negative; expected tangible rewards `d = −0.34` intrinsic motivation. |
| No validated watch → *vikṛti*/*guṇa* mapping | Scoping review (`Gupta et al. 2025`, 32 studies, `PMC12269270`) | 1/11 *prakṛti* devices validated & reproducible; zero *vikṛti* sensor mappings. |
| Consumer sleep/PPG/SpO2 errors & nocebo sleep | Validation meta-analyses (`Nelson et al. 2024`, `Chinoy et al. 2022`, `Draganich & Erdal 2014`) | Wake specificity `0.35–0.45`; SpO2 Arms `3.96–4.71%` (>3% FDA limit); sham sleep feedback impairs attention/memory. |
| HARKing & common-control inflation | Meta-analysis (`Aguinis et al. 2016`, 247 ES) + mathematical identity | Post-hoc `r = 0.20` vs non-hypothesized `0.09`; shared-control contrast induces `r ≈ 0.50` on i.i.d. normals. |
| Zero-latency Glance widget redraw; 2-week attrition | Forum (`r/hellohabit` S23 Ultra), vendor telemetry (`Daily Pact`), agency (`Instrument` Oura) | **Indicative only** — selection bias, unaudited internal numbers, no controlled A/B. |
| **Evidence gaps (no studies retrieved)** | — | No independent tap-count/stopwatch benchmarks; no QS tile UX studies; no RCTs of digital Āyurvedic trackers; no RCTs of "2-minute MVHs" or open goals. |

---

## 2. Architecture & Data-Layer Specification

### 2.1 Storage Placement (No Schema Migration Required for Release 1)

Because `profile_items` ([schema.py:45-59](../engine/src/guna_engine/store/schema.py#L45-L59)) is already append-only, versioned, included in `export.dump`, and included in `BackupManager` snapshots, **Release 1 needs zero SQLite schema version bumps** (`SCHEMA_VERSION` stays `10`):

| Data | Where Stored | Why |
| --- | --- | --- |
| Daily check-in mood, energy, phase, mind, low_signs, body_signs, sleep quality | `entry_versions` (ordinary kinds: `mood_moment`, `phase_rating`, `mind`, `low_signs`, `body_signs`, `sleep`) | Zero engine/ADR-003/hard-rule-4 change. |
| Habit toggles (done / not_done / skipped) | `entry_versions` (`measure_log` with `status` widened to include `"skipped"`) | JSON payload column; only catalogue + 3 engine files change. |
| `rollover_hour` (int `0..5`, default `3`) | `profile_items` (`section="settings"`, `item_id="rollover_hour"`) | Affects engine logical-day grouping (`calendar_view`, `gunas`, `state_now`); versioned & backed up. |
| Active habits & if–then plans (`id`, `label`, `measure_id?`, `status: active\|archived`, `cadence: daily\|per_week`, `target_per_week?`, `preferred_days[]`, `skip_reserves_per_week: 0..2`, `cue`, `first_action`, `obstacle_plan`, `created_at`) | `profile_items` (`section="habits"`, `item_id=<habit_id>`) | Survives backup/restore/phone switch; archiving writes new version with `status="archived"`, never deletes (hard rule 4). |
| Pinned / hidden home entry tiles (`pinned_kinds[]`, `hidden_kinds[]`) | `profile_items` (`section="settings"`, `item_id="home_tiles"`) | Survives phone switch via backup. |
| Pure device/display prefs: `theme_mode` (`system\|light\|dark\|pure_black`), `haptics_enabled`, `animations_enabled`, `data_dark_until` (ISO date or null), `widget_discreet_mode`, `today_more_signs_expanded`, `morning_collapsed_until`?, `backup_schedule` (`off\|daily\|weekly`), `hc_sync_enabled`, `hc_source_priority[]` | `SharedPreferences("display")` / existing `SharedPreferences("backup")` | Strictly device/UI prefs; matching existing pattern (`WakeBoutSettings`, `PreferenceLevelStore`). |
| Artifact exclusion flags for watch nights (`exclude_from_baseline: bool`, reason: `loose_strap\|illness\|travel\|other`) | `profile_items` (`section="biometric_flags"`, `item_id=<date>`) | Non-destructive: raw passive rows stay untouched (hard rule 4), Pulse/baseline medians skip flagged nights. |

> [!NOTE]
> **Optional future ADR check:** `measure_log.status = "skipped"` is a **catalogue-level** widening (JSON payload, no SQLite DDL change). Verify `engine/src/guna_engine/data/entry_kinds.json` stays byte-identical to `data/kinds/entry_kinds.json` (both exist in the repo) and check `test_data_contract.py` / `test_entry_kinds.py`.

### 2.2 Logical Day, Rollover Hour, and `backfilled` Rules

1. **Logical day helper** (new pure function in `guna_engine.logical_day`, standard library only):
   - Given `(moment_utc, tz, rollover_hour)`: convert to local time in `tz`; if `local.hour < rollover_hour`, subtract 1 day.
   - Default `rollover_hour = 3` (configurable `0..5` in Settings; `0` = standard midnight).
2. **Evening check-in logged after midnight (before rollover):**
   - E.g. logging at `01:20` with `rollover_hour = 3` assigns `logical_day = yesterday`, `occurred = Part(yesterday, NIGHT)` (or `Part(yesterday, EVENING)`), **`backfilled = false`** — so late-night check-ins still feed `gunas.py` and `state_now.py` without falsely marking them as retrospective!
3. **Genuine backfill rule (fixes the missing Kotlin wiring):**
   - Any new manual entry saved from `Calendar` / `AddForDay` or `Recap` where `target_logical_day < today_logical_day` **must** pass `"backfilled": true` to `store.record` (and show a subtle `"Backfilled"` chip on `DetailScreen`).
   - Show an editable override toggle `"Logged right away / Backfilled"` only in the generic `FormScreen` when the picked date is before `today_logical_day` (default = `true` when earlier than today, `false` for today or post-midnight before rollover).
4. **Engine consumers of `measure_log.status == "skipped"`** (only 3 files in `engine/src` reference `"not_done"`):
   - [comparisons_analysis.py:155-163](../engine/src/guna_engine/comparisons_analysis.py#L155-L163): `"skipped"` counts as `unknown` adherence (never `followed` or silently `not_followed`; keep ITT untouched).
   - `exposures.py`: `"skipped"` is **not** a known `0.0` dose (ADR-003); it is excluded/unknown for effect estimation while still counted in the habit's calm dot strip.
   - [residual.py:121](../engine/src/guna_engine/residual.py#L121): `"skipped"` is treated as not done (so no warning fires for a measure he skipped).

### 2.3 Verified `Today` Screen Field Matrix (Resolving Plan §4)

Verified directly by executing `guna_engine.gunas._label` with shipped [mahagunas.json](../data/classical/mahagunas.json) thresholds (`min_known_pieces = 2` distinct fields, `guna_label_min = 0.4`, `sattva_below = 0.2`, `channel_min = 0.33`, `pitta_label_min = 0.5`, `racing_min = 2`):

| Input Combination | `gunas.py` Output Label | `known_fields` | Notes |
| --- | --- | --- | --- |
| `mood` + `energy` only (no mind/low/body fields) | `unknown` | 0 | `mood_moment` and `phase_rating` are **not** in `INPUT_KINDS` (`mind`, `low_signs`, `body_signs`, `bowel`, `sleep`). |
| `mind.wanting=0`, `mind.inertia=0` | `sattva` | 2 | Minimum 2-tap path to `sattva`. |
| `mind.irritation=2`, `mind.inertia=0` | `rajas` | 2 | `rajas = 0.67`, `tamas = 0.0`. |
| `mind.irritation=0`, `mind.inertia=2` | `tamas` | 2 | `tamas = 0.67`, `kapha = None`. |
| `mind.inertia=2`, `low_signs.slow_start=2` | `kapha` | 2 | `tamas = 0.67`, `kapha = 0.67 >= 0.33`. |
| `mind.inertia=2`, `low_signs.slow_start=0` | `mixed` | 2 | `tamas = 0.33 < 0.4`! |
| `mind.inertia=3`, `low_signs.slow_start=0` | `tamas` | 2 | `tamas = 0.50 >= 0.4`, `kapha = 0.0`. |
| `body_signs.thermal=+2`, `body_signs.thirst=2` (no mind) | `pitta` | 2 | `pitta = 0.67 >= 0.5`, `vata = 0.0`. |
| `wanting=0`, `inertia=0`, `thermal=+2`, `thirst=2` | **`sattva`** | 4 | **Edge case:** line 201 checks `sattva` *before* line 203 checks `pitta`, masking `pitta = 0.67`. Flagged for #428. |
| `mind.racing=2`, `racing_object=about_nothing`, `body_signs.dryness=1` | `vata` | 3 | `vata = 0.50 >= 0.33`. Without a body vāta sign, returns `mixed`. |
| `mind.racing=2`, `racing_object=about_something` | `rajas` | 2 | `rajas = 0.67`. |

**Design consequence — progressive disclosure on `Today`:**

- **Evening Check-In (always shown, anchor; peak EMA response `82.31%`):**
  1. `phase_rating.phase` (`−4..+4`, 1 tap; feeds `state_now` band + `high_pitta` + `phase.next_day`).
  2. `mood_moment.mood` (`−3..+3`, 1 tap) & `mood_moment.energy` (`−3..+3`, 1 tap; both required by `entry_kinds.json` if saving `mood_moment`).
  3. **Core mind triad (`0..3`, all optional, re-tap clears to `?`):** `mind.wanting`, `mind.irritation`, `mind.inertia`.
     - Every one of `sattva`, `rajas`, `tamas` is reachable in **2 optional taps** (note `mind.min_fields = 1`, so even 1 tap saves cleanly!).
  4. **Habit toggles** (0–3 starting items, soft cap 12): 1 tap cycles/picks `Done` / `Not done` / `Skipped` / `?` (segmented compact pills, zero scrolling for ≤ 3 items).
  5. **Collapsed drawer: `"More signs"`** (remembers preference; 1 tap to open):
     - `mind.racing` (`0..3`) + `mind.racing_object` (`about_something` / `about_nothing` / `unsure`) — unlocks `vata` label!
     - `low_signs.fog`, `low_signs.slow_start` — unlocks `kapha` vs `tamas` + feeds `kshaya`!
     - `body_signs.thermal` (`−3..+3`), `body_signs.dryness`, `body_signs.thirst`, `body_signs.heaviness` — unlocks `pitta`, `vata` body signs, and `kshaya`!
  6. **Collapsed link: `"+ Add note"`** (1 tap deeper, opens `note` text field, never required).
  7. **No silent `"Usual"` zero-fill!** If we offer a `"Prefill 0 (calm/steady)"` convenience chip, it must visibly highlight the exact fields it sets (`wanting = 0, irritation = 0, inertia = 0`) and require tapping **Save** — preventing both fabricated observations (ADR-003) and mindless straight-lining (`PMC12005599`).

- **Optional Morning Restedness Card (shown before any watch/sleep draft data is revealed):**
  - `"How rested do you feel?"` (`sleep.quality`, `1..5`, **1 tap** + Save = **2 taps**).
  - If an unconfirmed Health Connect `sleep` draft exists for the night: save **merges** `quality` into a new confirmed version of that draft (preserving watch start/end and `wake_bouts`, avoiding duplicate sleep entries, ADR-003 §7).
  - If no Health Connect draft exists: save creates a `sleep` entry with `precision = "part_of_day"` (`DayPart.NIGHT`, `logical_day - 1` → night ending today) containing only `quality`. ([regularity.py:43](../engine/src/guna_engine/regularity.py#L43) and `night_hr.py` handle this cleanly without inventing bed/wake times!)
  - If Gaurav skips mornings on ≥ 10 of 14 days, collapse the morning card to a single subtle row `"Morning restedness"` (still 1 tap to expand; zero nagging).

- **Evening Tap Budget (measured to `Save`):**
  - Minimum day (phase + mood + energy + Save) = **4 taps** (~6–8 s).
  - Full state + guṇa reading (phase + mood + energy + 2 mind taps + Save) = **6 taps** (~10–14 s).
  - Full state + guṇa + 2 habits + Save = **8 taps** (~15 s).
  - *(Note: saving emits sequential `store.record` calls on `EngineClient`, each with the same `occurred = Part(logical_day, part)` and `backfilled = false`. Add a single Kotlin helper `saveCheckIn(...)` so partial failure reports clearly which sub-entry succeeded without duplicating already-saved entries on retry — matching [RecapViewModel.kt:146-148](../app/src/main/kotlin/app/guna/tracker/entry/RecapViewModel.kt#L146-L148)!)*

### 2.4 Navigation & Information Architecture (Calm Home-First Hierarchy)

Adapt Oura's progressive disclosure into **4 shallow bottom tabs** in Release 3 (while Release 1 keeps the existing back stack and simply elevates `Today` to the top of `HomeScreen` so diff scope stays small and low-risk):

```mermaid
flowchart TD
    W["Glance Widget 1<br/>(inline habits + Check in)"] -->|deep link| TODAY
    HOME["Tab 1: Now (Home)<br/>R1: Top of HomeScreen"] --> TODAY["Today Check-in<br/>Morning (pre-watch) · Evening anchor"]
    HOME --> REVEAL["Reveal Gate (collapsed until saved)<br/>Forecast · Agni · Guṇa · Kṣaya · Warnings"]
    HOME --> TILES["Pinned Entry Tiles (max ~6 visible)<br/>+ All 25 kinds expander + Hide/Pin"]
    HOME --> REC["Recent Entries (collapsed to 5, See all)"]
    PULSE["Tab 2: Pulse (R3)<br/>Baselines & Sleep"] --> BANDS["7/14/28d Median + IQR Ribbons<br/>Skin temp Δ°C vs 14d · Rough sleep stages<br/>Artifact flag · 14d Data-Dark pause"]
    PATTERNS["Tab 3: Patterns (R3)<br/>Explore & Review"] --> TERN["Centered Ternary (90d centre)<br/>+ Dot strips + Last Time I…"]
    PATTERNS --> LAB["Hypothesis Lab (Comparisons, n≥15)<br/>Claims · Hunches · Pull-only Weekly Review"]
    DATA["Tab 4: More / Archive & Data<br/>(Settings link in R1)"] --> OPS["Calendar · Drafts · Habits & If-Then<br/>Health Connect UX · Phone Signals<br/>Backup & Export · Theme/Haptics/Rollover · Debug"]
```

> **Release 1 minimal-churn rule:** Keep existing `Screen` routes intact (no mass refactor of all 20 screens in R1 — avoiding Finch-style disruptive mid-stream redesign backlash). Introduce the 4-tab bottom bar only in Release 3 once Pulse and Patterns actually exist; in R1, `HomeScreen` simply reorders sections to: **(1) Resume/Fresh Start banner (only after gap > 2 days) → (2) Morning / Evening Today check-in → (3) Collapsed "Readings & Forecast" reveal card → (4) Drafts count (subtle) + Pinned tiles + "All kinds" → (5) Recent 5 + links drawer**.

---

## 3. `needs:gaurav` Decisions (File Before Speccing Conflicting Items)

Each issue uses **one plain question**, synthetic examples only (hard rule 2), and blocks only the feature it covers.

### Issue A: Direct felt-guṇa / doṣa input (`ADR-012` conflict)
- **Question:** *"Should you be able to log how your guṇas or doṣas feel directly (e.g., as a quick touchpad or 3 sliders) alongside the engine's estimate from logged signs, or keep only the sign-based estimate?"*
- **Options:**
  1. **Keep sign-based estimate only (default for R1).** Use the `Today` screen's 3 core mind fields (+ expandable `"More signs"`). Zero ADR conflict; avoids double-asking the same thing.
  2. **Add a `felt_state` entry kind via a new ADR.** Log direct felt state beside the engine's estimate and score their agreement over time.
     - *If yes:* Prototype both candidates during a 1-week side-by-side test: (a) dual equilateral triangle touchpads (**only** if re-framed as relative *balance* with explicit sum-to-100% disclaimer, noting ADR-012 models `rajas`/`tamas` independently rather than summing to 100%), vs (b) 3 independent `0–3` functional scales (`sattva: clear/steady`, `rajas: driven/restless`, `tamas: resting/heavy`) + optional body-channel tag. Pick by taps, seconds, and `% "can't tell"` used.

### Issue B: One quiet evening prompt (hard rule 3 conflict)
- **Question:** *"May the app send at most one quiet, Do Not Disturb–aware evening notification (with inline Log / Skip / Snooze 1 h) — backing off if ignored — or keep hard rule 3 strictly zero notifications?"*
- **Note:** Currently enforced in CI by [NoPromptApiTest.kt](../app/src/test/kotlin/app/guna/tracker/NoPromptApiTest.kt). Until yes, only pull surfaces (app + Glance home-screen widget) are built.
- **Evidence nuance:** `Bidargaddi et al. 2018` measured only a `+3.9%` lift in 24-hour self-monitoring (CI `1.01–1.08`); `PMC12005599` found evening check-ins peaked at `82.31%`. Gains are real but modest — zero risk of leaving it off if Gaurav prefers pure silence.

### Issue C (Optional / Release 2–3): Privacy & Surface Boundaries
File as **three separate** single-question issues when ready (none block R1):
1. **Plain CSV / SQLite export (ADR-001 §4):** Allow an optional unencrypted CSV summary export (for autonomous sharing with a clinician/friend, `Harkin et al. 2016`), warning clearly on screen before writing, or keep exports encrypted-only?
2. **Wear OS logging tile & complication (hard rule 1, #291):** May the watch link carry manual quick-log entries watch → phone (and/or a tiny abstract count phone → watch for a complication), or keep #291 strictly one-way sensor readings only?
3. **Quick Settings `TileService` (`ManifestPrivacyTest.kt`):** Allow one non-foreground `<service>` entry in `AndroidManifest.xml` solely for a user-tapped Quick Settings tile launching a translucent check-in sheet?

---

## 4. Detailed Feature Specifications by Release

### Release 1: The Daily Check-In Loop (P1 + Remaining P2 + Reveal Gate + Bug Fixes)

#### R1.1 Today Check-In Screen (Embedded at Top of Home + Direct Widget Target)
- **Goal:** Full check-in in 4–6 taps (< 15 s), one-handed in lower/reachable half, zero cognitive sprawl.
- **Sections (in order):**
  1. **Morning Card (optional, collapsible):** Shown until saved for today (or auto-collapsed if skipped ≥ 10 of last 14 days).
     - `"How rested do you feel?"` (`1`–`5`, tapping selected clears to unknown).
     - **Reveal guard:** Watch sleep hours, awakenings, and wake bouts stay hidden until morning `quality` is saved or `"Reveal last night"` is tapped.
     - On save: if a confirmed/unconfirmed HC `sleep` draft overlaps last night, confirm + merge `quality` (never overwrite user values, never duplicate); else record `sleep` with `precision = "part_of_day"` (`NIGHT`).
  2. **Evening Check-In Card (anchor):**
     - `Phase today` (`−4..+4` compact `ScaleButtons`, re-tap clears).
     - `Mood` (`−3..+3`) & `Energy` (`−3..+3`) — if only one of `mood`/`energy` is set, prompt gently inline: `"Pick Energy (or clear Mood) to save mood_moment"` (matching `entry_kinds.json` required pair; never block saving `phase` or `mind`!).
     - **Mind (optional, 0–3, neutral subtitles):**
       - `Wanting` (`"pursuit / comparing"`), `Irritation` (`"sharp / annoyed"`), `Inertia` (`"resting / slow to move"`).
     - Expandable `"More signs"` (collapsed by default; state saved in `SharedPreferences`):
       - `Racing` (`0..3`) + `Racing about` (`something` / `nothing` / `unsure`) — enables `vata` reading.
       - `Fog`, `Slow start` (`low_signs`, `0..3`).
       - `Thermal` (`−3 chilled .. +3 hot`), `Dryness`, `Thirst`, `Heaviness` (`body_signs`, `0..3`).
     - Explicit optional shortcut chip: `"Prefill 0 (calm/steady)"` — visibly highlights which fields will be written as `0`; does **not** auto-save.
     - **Active habits** (≤ 3 by default; soft cap 12): each row shows habit label + 4-state pill selector (`Done` / `Not done` / `Skipped` / unset `?`), plus tiny muted rolling label `"19/28d"` (or `"2/3 this wk"` for `per_week` habits).
     - `"+ Note"` link opens inline optional text field (`note` kind) one tap deeper.
     - Single bottom `"Save check-in"` button: saves only changed/populated kinds with `occurred = Part(logical_day, EVENING|NIGHT)` and `backfilled = false`. Uses per-kind completion tracking so partial errors retry cleanly without duplicates.
     - After save: brief calm confirmation (`"Saved · Observed 19 of last 28 days"` — **no confetti, no points, no praise, no sound**), and unlocks the collapsed `"Readings & Forecast"` section.

#### R1.2 Calmer Home Screen & Forecast/Reading Reveal Gate
- **Move below check-in and collapse by default until today's check-in is saved OR `"Reveal"` is tapped:**
  - `ForecastSection` (today's mood, energy, phase forecasts — breaks anchoring/nocebo bias!)
  - `Agni`, `Guṇa` (+ fixed `candidate_doshas`!), and `Kṣaya` lines
  - `Suggestions` button (stays reachable in 1 tap from a compact secondary row or inside the revealed card — never hidden 3 menus deep; **any active safety warning from `residual.check` shows a compact neutral pill `"1 safety note — tap to view"`** so hard rule 5 is never suppressed!)
- **Pin / hide / archive entry tiles:**
  - Store `pinned_kinds` and `hidden_kinds` in `profile_items` (`settings/home_tiles`).
  - Default home shows pinned tiles (initial default: top 6 most-used, or `food`, `sleep`, `bowel`, `medicine_dose`, `exercise`, `substance`) + `"All kinds (N)"` toggle + `"Manage tiles"` sheet (pin/unpin, hide/unhide — **never deletes historical entries**).
- **Recent entries:** show **5** most recent (down from 20) with `"See all"` / `Calendar` link.
- **Links drawer:** collapse the 10 flat text links under a clean `"More"` expandable section (or 2 clean groups: *Data & Sync* / *Explore*).

#### R1.3 Remaining P2 Items (Cheap Misses, Rollover, Backfill, If–Then, Emergency Reserves)
- **Four day states** everywhere habits/days render: `Done`, `Not done`, `Skipped` (context/rest/travel/reserve), `Unknown` (`?`, blank — never red, never 0).
- **Habits management screen (`More → Habits`, soft cap 5–12):**
  - Create / edit / **archive** (never delete). Warn gently if active count > 12 (never hard-block).
  - Optional link to a `measure_id` from `measures.list` (G0 only for auto-linked experiment tracking; G2/G3 excluded per hard rule 5).
  - Fields per habit: `label`, `cadence` (`daily` | `per_week`), `target_per_week` (`1..7`), `preferred_days[]`, `skip_reserves_per_week` (`0..2`, default `0`; shows `"1 of 2 reserve skips used this week"` only when `> 0`), and **optional If–Then & backup-plan card**:
    - `"When [time + place / existing anchor]"`
    - `"Then I will [concrete tiny first action]"`
    - `"If [obstacle], then [backup plan]"`
    - One-line hint: *"Picture the cue and first step once when you save this."* (`Sheeran et al. 2025`, rehearsal `d = 0.45 vs 0.33`).
  - **66-day+ ramp framing:** When showing a habit's history, use calm rolling counts (`"Observed 19 of last 28 days"` or `"2 of 3 this week"`) with a 1-line explainer (`"Days with a log out of the last 28. Blank days are unknown, not missed."`). Never show reset-to-zero streaks, `"21-day"` goals, or `"broken streak"` copy.
- **Day rollover hour** (`0..5`, default `3` AM): stored in `profile_items` (`settings/rollover_hour`), exposed in `Settings`. Engine `logical_day` helper aligns `Today`, `calendar_view`, `gunas`, `state_now`, and rolling habit rates.
- **Backfill flag wiring:** `FormViewModel` & `RecapViewModel` pass `backfilled = true` when saving entries for an earlier logical day. `DetailScreen` displays `"Backfilled"` chip when `entry.backfilled == true`.
- **"Resume today" / Fresh Start banner:** Only shown when `days_since_last_manual_entry >= 3` (no overdue queue, no backlog count shaming):
  - Copy: `"3 days paused — ready to log today or backfill from Calendar."` + button `"Log today (tiny version counts)"` and link `"Open Calendar"`.

#### R1.4 Neutral, Non-Moralised Wording & Colour Pass
- **Principle:** Treat all three guṇas and doṣas as dimensional and functional (`Evidence Report` pp. 19–20, 22; `Kluger & DeNisi 1996`). Keep classical Sanskrit text & verse notes untouched in `mahagunas.json` sources/glosses; update UI descriptors:
  - `HomeViewModel.kt:126-135`:
    - `rajas`: `"Mind leans rajas (energised, driven, restless)"` *(was `"driven, wanting"`)*
    - `tamas`: `"Mind leans tamas (resting, heavy, slow)"` *(was `"dull, heavy"`)*
    - `sattva`: `"Mind leans sattva (clear, steady)"` *(was `"settled"`)*
    - `vata`: `"Restless, with vāta body signs"`
    - `kapha`: `"Slow, with kapha body signs"`
    - `pitta`: `"Warm / sharp signs (pitta)"`
    - `mixed`: `"Mind signs point several ways"`
  - `SleepNightSection.kt:53,69`: Replace `MaterialTheme.colorScheme.error` on disagreement notes and `"Not confirmed"` with neutral `onSurfaceVariant` / `tertiary` muted label (reserve `error` colour strictly for actual failures/invalid input!).
  - **Audit all `"Not confirmed"` / `"unknown"` / empty states** to remove red/green pass-fail hues and evaluative words (`"poor"`, `"bad"`, `"failed"`, `"great"`).
  - **Uncertainty / frequency wording** (`ForecastViewModel.kt:94`, `HunchResultsViewModel.kt`, `comparisons_analysis.py`): append or replace raw percentages with frequency framing where natural (e.g., `"about 7 of 10"` beside probability, `"~6.5–7.5 h (watch estimate)"` instead of faux-precise decimals).

#### R1.5 Glance Home-Screen Widget 1 (Zero-App-Open Check-In)
- **Dependency:** `androidx.glance:glance-appwidget:1.1.1` and `androidx.glance:glance-material3:1.1.1` (verify compatibility with `compileSdk = 35` and `compose-bom:2024.12.01` in CI!).
- **Privacy / Manifest checks:**
  - Must pass `CheckNoInternet` (`INTERNET` and `ACCESS_NETWORK_STATE` absent from merged manifest).
  - Must pass [ManifestPrivacyTest.kt](../app/src/test/kotlin/app/guna/tracker/ManifestPrivacyTest.kt) (verify no unexpected `<service` in `app/src/main/AndroidManifest.xml`).
- **Layout (`4×1` or `2×2` resizable, `SizeMode.Exact`, `GlanceTheme`, corner radius ≤ `28 dp`, inner = outer − padding):**
  - Up to **3 active habit toggle chips** (1-tap cycles `Done` / `Skipped` / `?` via `ActionCallback` — writes via `app.engine` `store.record`!).
  - 1 primary button: `"Check in"` → launches `MainActivity` with intent extra `EXTRA_OPEN_TODAY = true` (scrolls directly to / focuses `Today` check-in!).
  - **Discreet icon-only mode** toggle in Settings (replaces habit names with neutral glyphs/initials for shoulder-surfing privacy).
- **Immediate redraw (prevents HelloHabit S23 Ultra phantom-failure bug):**
  1. On tap, `ActionCallback` immediately writes optimistic pending state to `GlanceStateDefinition` (Preferences) and calls `widget.update(context, glanceId)`.
  2. Runs `app.startup.await()` + `engine.call("store.record", ...)` off main thread.
  3. On `Ok`: writes confirmed state + calls `widget.updateAll(context)`. On `Err`: rolls back state + shows calm `"Retry"` glyph.
- **Refresh schedule:** `updatePeriodMillis = 0` (no polling drain!), refreshed on every app save/write, on `appOpened()`, and once daily via existing `CollectorWorker` / lightweight WorkManager hook. Add Android 15+ `providePreview` with `previewImage` fallback for older versions (`minSdk = 28`).

#### R1.6 Verified Bugs Fixed in Release 1
1. [HomeViewModel.kt:182](../app/src/main/kotlin/app/guna/tracker/entry/HomeViewModel.kt#L182): change `guna.string("band")` → `obj.string("band")` + add unit test in `ViewModelTest.kt`.
2. [ComparisonsViewModel.kt:202-211](../app/src/main/kotlin/app/guna/tracker/comparison/ComparisonsViewModel.kt#L202-L211): parse `itt` and `n_unknown` from `result["outcomes"][i]` instead of root + add unit test in `ComparisonsViewModelTest.kt`.
3. Cross-check [gunas.py:201-208](../engine/src/guna_engine/gunas.py#L201-L208) `sattva`-before-`pitta` ordering against open issue `#428` (do **not** duplicate or collide with `#428`).

---

### Two-Week Dogfooding Protocol (Gate Between Release 1 and Releases 2–3)

Run on the Samsung Galaxy S23 for **14 days** before building Pulse/Patterns charts:

| Check | How Measured (On-Device / Manual, Zero Telemetry) | Pass / Adjust Threshold |
| --- | --- | --- |
| Evening check-in speed | Time 3 typical check-ins with a stopwatch; count taps | Target `≤ 6 taps` (core) / `≤ 15 s`. If slower, trim a default field. |
| Field usage | After day 14, inspect `entry_versions` counts locally (or debug screen summary) | Any field left empty ≥ 80% of days → move into `"More signs"`. |
| Morning card usefulness | Count days morning `quality` was logged vs skipped | If skipped ≥ 10/14 days, default morning card to collapsed. |
| Deliberate 3-day gap + backfill | Pause logging for 3 consecutive days; reopen app | Confirm `"3 days paused — ready to log today or backfill"` appears; backfill 1 past day from Calendar; verify `backfilled = true` in `DetailScreen` and excluded from `gunas.py`. |
| Widget instant redraw | Tap habit toggle on Galaxy S23 One UI launcher 5 times | Visual update within `< 300 ms` optimistic / `< 2 s` confirmed; zero stale state after screen lock/unlock. |
| Habit pruning | Review active habits on day 14 | Archive any habit ignored ≥ 10/14 days. |
| Reveal gate feel | Notice whether hiding forecasts until after save reduces anchoring | Keep if helpful; keep toggleable if annoying. |

---

### Release 2: Durability, Comfort & Health Connect Contract (Small, Shippable Anytime)

#### R2.1 Recurring Automatic Encrypted Backup
- Add `BackupWorker` (`CoroutineWorker`) scheduled in [GunaApp.kt:99](../app/src/main/kotlin/app/guna/tracker/GunaApp.kt#L99) (`ExistingPeriodicWorkPolicy.KEEP`, **no network constraint**, `requiresBatteryNotLow = true`).
- Setting in [BackupSection.kt](../app/src/main/kotlin/app/guna/tracker/backup/BackupSection.kt): `Off` / `Daily` (default once folder + passphrase are set) / `Weekly`.
- Reuses `BackupManager.backUp()` verbatim (encrypted `.gunabak`, `KEEP_NEWEST = 5`, `-keep` files untouched).
- Silent on success (hard rule 3); on error stores message in `backupPreferences.error` and shows a neutral banner in `Settings` (and a subtle indicator on `More` / `Home` drawer).

#### R2.2 Pure-Black Dark Mode, Colour-Blind-Safe Palette & Sensory Toggles
- Replace `Theme.Material.Light.NoActionBar` in [AndroidManifest.xml:53](../app/src/main/AndroidManifest.xml#L53) with `Theme.Material.NoActionBar` (or DayNight-compatible base + `GunaTheme` Compose wrapper in [MainActivity.kt:18](../app/src/main/kotlin/app/guna/tracker/MainActivity.kt#L18)).
- Theme modes: `Follow system` (default), `Light`, `Dark`, **`Pure black` (`#000000` background, `#0D0D0D`/`#141414` elevated surfaces for AMOLED nighttime use & Wear OS parity)**.
- Palette: **desaturated, colour-blind-safe earth tones** (no red/green pass-fail hues; e.g., slate-blue, ochre/sand, muted sage/grey-taupe; verify WCAG AA contrast `≥ 4.5:1` for text in both light and pure-black themes).
- Explicit toggles in `Settings` (stored in `SharedPreferences("display")`):
  - **Haptics** (default `off` for calm feel; gates any `LocalHapticFeedback` calls).
  - **Animations** (default `Follow system` `animator_duration_scale`; gates Compose transitions when `off`).
  - *(Optional later)* Breathwork audio cue toggle if breathwork timers are ever added.

#### R2.3 Health Connect Full UX Contract & Source Priority / Dedup
- **Extend [HealthModels.kt](../app/src/main/kotlin/app/guna/tracker/health/HealthModels.kt) & [HealthConnectSource.kt](../app/src/main/kotlin/app/guna/tracker/health/HealthConnectSource.kt):**
  - Read `record.metadata.dataOrigin.packageName` onto every `HcRecord` and pass `data_origin` in payload / metadata (without overwriting manual entries).
  - **Source priority picker** (new `HealthSourcesSection` in `HealthPermissionsScreen`, distinct from `SourcePreferenceViewModel` which ranks *classical vs modern measures*!): lists discovered `dataOrigin` packages per signal (e.g., `com.sec.android.app.shealth`, future watch companion) so overlapping passive streams (`steps`, `heart_rate`, `hrv`, `spo2`, `skin_temp_delta`) don't double-count!
  - **Sleep sources remain side-by-side by design** ([ADR-009](adr/009-wake-bouts-and-sleep-sources.md)) — priority applies to passive aggregates, never hiding a conflicting sleep source.
- **Extend [HealthPermissionsScreen.kt](../app/src/main/kotlin/app/guna/tracker/health/HealthPermissionsScreen.kt):**
  - **Sync toggle** (`hc_sync_enabled`, default `true`; when off, collector skips HC reads without deleting stored data).
  - **Manage access** button launching `HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS` (fallback `ACTION_APPLICATION_DETAILS_SETTINGS`).
  - **Insufficient access card:** lists per-signal status (`Granted` / `Not granted` / `Background read off`).
  - **Cancelled twice recovery card:** track refusal count per permission request; after 2 cancelled/denied launches where permissions stay ungranted, replace `"Allow access"` with explicit explanation + `"Open Health Connect Settings"` button (Android blocks further in-app prompts after 2 denials).

---

### Release 3: Honest Physiology, Charts, Review & Hypothesis Lab (P3 Rest + P4)

#### R3.1 Pulse / Baselines View (Tab 2)
- **Metrics:** Sleep duration (timing & regularity), Night HR (`state.night_hr` low/mean), SpO2 (nocturnal trend only — **zero alerts or single-night cutoffs**), Skin temp (`Δ°C vs 14-day nocturnal median` only — arrives with Watch app #291/#294/#295), HRV (when Watch app arrives).
- **Visual encoding (Compose `Canvas`):**
  - Toggleable rolling window: `7 / 14 / 28 d` (default **14 d**).
  - Translucent **median + IQR ribbon** with **raw individual daily dots** overlaid.
  - **Hollow gaps** for unworn/missing nights (never zero, never linearly interpolated across gaps).
  - **1-tap artifact flag** on any night dot: `"Exclude from baseline"` (`loose_strap` / `illness` / `travel` / `other`), saved in `profile_items` (`biometric_flags`). Raw data stays visible as a hollow ringed dot.
  - **Sleep stages** (if present) tucked inside a collapsed `"Rough estimates (watch algorithm)"` drawer with a 1-line validation caveat (wake specificity `0.35–0.45`; deep-sleep biases vary widely across devices).
  - **Side-by-side divergence, never auto-mapping:** display felt mood/energy/guṇa dots on a separate aligned strip directly above/below physiology so divergence (e.g., calm day with elevated HR) stays visible. Zero mapping of HR/HRV/SpO2/skin-temp into guṇa or doṣa scores.
  - **14-day Data-Dark pause:** 1-tap toggle (`"Pause biometric views for 14 days"`, also supports 7 days) hides Pulse charts while Health Connect / collectors keep recording silently in the background. Clear `"Paused until <date> — Resume early"` card.

#### R3.2 Patterns / Explore View (Tab 3)
- **No automatic "Top Correlations" feed** (guards against HARKing & multiple comparisons).
- **Centered Ternary Plot** (Compose `Canvas`, only when meaningful 3-part composition exists — e.g., body-channel balance `(vata, pitta, kapha)` OR, if Issue A adds `felt_state`, guṇas):
  - Map any non-negative triad $(a, b, c)$ with $a + b + c > 0$ onto vertices $a = (0, 0)$, $b = (1, 0)$, $c = (1/2, \sqrt{3}/2)$:
    $$x = \frac{1}{2} \cdot \frac{2b + c}{a + b + c}, \qquad y = \frac{\sqrt{3}}{2} \cdot \frac{c}{a + b + c}$$
  - Toggle: `Absolute %` vs `Relative to my 90-day median` (Schöley's centered ternary scheme; falls back to all available days if `< 90` days and displays `n =`).
  - **Maximum 1 overlay at a time** (radio chip): `None` | `7-day trajectory trail` | `Monthly contour`.
  - Tap any point → lightweight sheet with date, exact shares, linked note, and that day's physiology (respecting Data-Dark pause!).
  - Clearly show axis ticks/vertex labels + `"n = X days · Y days missing/unlogged"` so novices can read it.
- **Multi-month dot strips:** Way-of-Life-style neutral monochrome/earth-tone grids (4 states: done / not done / skipped / blank unknown; zero red/green!) for habits and key check-in coverage. Always show numeric rolling count beside the grid (avoids the r/Habits "no numbers" confusion).
- **`"Last time I…"` lookup tool:** pick any rare event kind/tag (note keyword, `season_mark`, `stay`, herb/measure change, medicine profile change) → shows date + `"N days ago"` and overlays faint vertical hairline markers on timelines.

#### R3.3 Pull-Only Weekly Review Screen
- Accessible in 1 tap from `Patterns` (and shows a quiet text label `"Weekly review"` on Sundays inside `More`/Patterns — **never** a notification, badge count, or blocking modal, obeying hard rule 3).
- Fixed, short 3-step structure (**Noticing → Understanding → Next week's tiny adjustment** — `Kocielnik et al. 2018`):
  1. **This week's counts:** days checked in (`X of 7`), rolling 28-day rate, habit counts (`done / skipped / blank`), sleep timing range (no grade!).
  2. **Divergences & notable events:** open drafts count, active comparison status, `"Last time I…"` markers from the week.
  3. **Optional 1-line note & habit tune:** `"Keep / adjust if–then / archive"` shortcuts for each active habit. Saves as an ordinary `note` entry with optional tag if he writes something.

#### R3.4 Hypothesis Lab & Comparison Upgrades
- **Engine (`comparisons_analysis.py` + `bridge.py`):**
  - Return raw per-unit paired observations (`unit_index`, `arm`, `start`, `end`, `outcome`, `adherence`, `covered`) inside `OutcomeResult` (no raw personal data leaves the phone!).
  - Expose an **observational manual Hypothesis View** (1 user-picked trigger × 1 user-picked outcome, optional lag 0/1 d) using **within-week or lag-1 differences** to reduce autocorrelation.
  - **Display gates (both required before showing a comparison summary):**
    1. **`n ≥ 15` paired observations** per compared state (higher than Garmin's 5-log floor; existing `comparisons_analysis.py` `min n = 2` keeps returning `basis: "prior"` below 2 and adds a clear `"early data — fewer than 15 paired days"` label between 2 and 14 so randomized N-of-1 results stay transparent without false confidence!).
    2. **Meaningful outcome variance** (e.g., `IQR > 0` or `SD > 0.1 × scale_range`) — suppresses flat-mood `"+2%"` Daylio illusions with a plain line: `"Ratings barely varied across these days, so no difference can be read."`
- **UI (`ComparisonsScreen` + Hypothesis Lab):**
  - Raw **strip/scatter dot plot** (Compose `Canvas`, untruncated axis origins matching the field's natural range, e.g. `−3..+3` or `0..3`!), showing median/IQR ribbon + `n =` per arm.
  - **Frequency wording** alongside effect estimate: e.g., `"Across 18 nights with A vs 24 without, median resting HR was +2.4 bpm higher, with wide overlap (about 6 of 10 pairs higher). Not certain."`
  - **Optional ABAB alternating phase mode** in `ComparisonSetup` (extending ADR-004 §2) as a later enhancement once R3.4 lands.

---

### Deferred / Gated Surfaces (Do Not Build Until Approved)

| Item | Gate / Reason |
| --- | --- |
| **Quiet evening notification** (`Log / Skip / Snooze 1 h`, DND-aware) | `needs:gaurav` Issue B (hard rule 3 + `NoPromptApiTest.kt`). |
| **Direct felt-guṇa prototype** (ternary touchpad vs 3 scales) | `needs:gaurav` Issue A (ADR-012 conflict). |
| **CSV / SQLite unencrypted export** | `needs:gaurav` Issue C.1 (ADR-001 §4). |
| **Wear OS logging Tile & Complication** | `needs:gaurav` Issue C.2 (hard rule 1 watch exception, #291). |
| **Quick Settings `TileService`** | `needs:gaurav` Issue C.3 (`ManifestPrivacyTest.kt` `<service` ban). |
| **Glance Widget 2** (read-only 14-day dot matrix / miniature triangle trail) | Optional polish after R3.2 charts exist. |

---

## 5. Build-Lane Issue Breakdown

Follows `.github/ISSUE_TEMPLATE/task.md` and [docs/queue.md](queue.md) (`S`/`M` sized, synthetic examples only, ADR-003 & hard-rule checks).

```mermaid
flowchart LR
    A["#GA: needs:gaurav<br/>Felt guṇa (ADR-012)"] -.-> OPT["Optional Prototype"]
    B["#GB: needs:gaurav<br/>Evening prompt (HR3)"] -.-> NOTIF["Optional Notification"]
    I1["I1: Fix HomeViewModel<br/>band + Comparisons nesting"]
    I2["I2: logical_day +<br/>rollover_hour setting"]
    I3["I3: measure_log 'skipped'<br/>(catalogue + 3 engine files)"]
    I4["I4: habits profile_items<br/>+ if-then + skip reserves"]
    I5["I5: Wire backfilled flag<br/>in Form & Recap + Detail chip"]
    I6["I6: Neutral wording &<br/>error-red pass"]
    I7["I7: Today check-in screen<br/>(evening + optional morning)"]
    I8["I8: Calmer Home, reveal gate,<br/>pin/hide tiles, Resume banner"]
    I9["I9: Habits & If-Then screen<br/>(soft cap 5-12, archive)"]
    I10["I10: Glance Widget 1<br/>(inline habits + Check in)"]
    DG["2-Week S23 Dogfood"]
    I11["I11: Recurring BackupWorker"]
    I12["I12: Pure-black dark mode +<br/>palette + haptics/anim toggles"]
    I13["I13: HC UX contract +<br/>dataOrigin priority"]
    I14["I14: Pulse tab + Data-Dark"]
    I15["I15: Patterns: ternary,<br/>dot strips, Last Time I…"]
    I16["I16: Pull-only Weekly Review"]
    I17["I17: Hypothesis Lab +<br/>raw paired points + n≥15"]

    I2 --> I7
    I3 --> I4
    I4 --> I7
    I4 --> I9
    I5 --> I7
    I1 --> I8
    I6 --> I8
    I7 --> I8
    I7 --> I10
    I8 --> DG
    I9 --> DG
    I10 --> DG
    I11 --> DG
    I12 --> DG
    DG --> I14
    DG --> I15
    DG --> I16
    I13 --> I14
    I1 --> I17
    DG --> I17
```

| ID | Title | Lane | Size | Depends On | Primary Files | Key Acceptance Checks |
| --- | --- | --- | --- | --- | --- | --- |
| **#GA** | `needs:gaurav`: Direct felt-guṇa input (ADR-012) | `opus` | — | none | issue only | One plain question; synthetic examples only. |
| **#GB** | `needs:gaurav`: One quiet evening prompt (hard rule 3) | `opus` | — | none | issue only | One plain question; references `NoPromptApiTest.kt`. |
| **I1** | Fix `HomeViewModel` `band` lookup & `ComparisonsViewModel` `outcomes` nesting | `haiku` | S | none | `entry/HomeViewModel.kt`, `comparison/ComparisonsViewModel.kt`, tests | `candidate_doshas` renders on `high`/`rising`; `outcomeLines` & `unknownWords` populate from `outcomes[i]`. |
| **I2** | Engine: `logical_day` helper + `rollover_hour` setting (`0..5`, default `3`) | `sonnet` | S | none | `engine/src/guna_engine/logical_day.py`, `settings.py`, `bridge.py`, `calendar_view.py`, tests | Post-midnight `01:30` with `rollover_hour=3` maps to previous logical day; `settings.get/set` persists in `profile_items`; `pytest -q engine` green; no numpy. |
| **I3** | Catalogue & engine: add `"skipped"` to `measure_log.status` | `sonnet` | S | none | `data/kinds/entry_kinds.json`, `engine/src/guna_engine/data/entry_kinds.json`, `comparisons_analysis.py`, `exposures.py`, `residual.py`, tests | `"skipped"` accepted; `exposures` treats as unknown (not `0.0`); `comparisons_analysis` never counts as `followed`; `residual` raises no warning. |
| **I4** | Engine: `habits` module (`profile_items` CRUD, archive, if–then, cadence, skip reserves, rolling rate) | `sonnet` | M | I2, I3 | `engine/src/guna_engine/habits.py`, `bridge.py`, `tests/test_habits.py` | Zero SQLite DDL change; archive never deletes; rolling rate ignores blank days as unknown (ADR-003); soft-cap metadata returned; `pytest -q engine` green. |
| **I5** | App: send `backfilled = true` for past logical days in Form & Recap + `DetailScreen` chip | `haiku` | S | I2 | `entry/FormViewModel.kt`, `entry/RecapViewModel.kt`, `ui/DetailScreen.kt`, tests | Earlier logical day sends `backfilled: true`; post-midnight before rollover sends `false`; unit tests cover both. |
| **I6** | App: neutral non-moralised wording & remove error-red on non-error labels | `haiku` | S | none | `entry/HomeViewModel.kt`, `sleep/SleepNightSection.kt`, `ui/OptionLabelTest.kt` / `ViewModelTest.kt` | No `"dull"`, `"poor"`, or error red on `"Not confirmed"` / sleep disagreement; classical sources unchanged. |
| **I7** | App: `Today` check-in screen (evening anchor, optional morning pre-watch merge, collapsible More signs) | `sonnet` | M | I2, I4, I5 | `today/TodayViewModel.kt`, `today/TodayScreen.kt`, tests | Core save ≤ 4–6 taps; `sattva`/`rajas`/`tamas` reachable in 2 mind taps; morning merges `quality` into HC draft without duplicating; partial-error retry safe; `NoPromptApiTest` green. |
| **I8** | App: calmer Home, forecast/readings reveal gate, pin/hide tiles, Fresh Start banner | `sonnet` | M | I1, I6, I7 | `ui/HomeScreen.kt`, `entry/HomeViewModel.kt`, `ui/AppScreen.kt`, `analysis/ForecastSection.kt`, tests | Forecasts & readings collapsed until today's check-in saved or `Reveal` tapped; pin/hide persisted via `profile_items`; Fresh Start appears only after ≥ 3-day gap (no overdue count). |
| **I9** | App: Habits & If–Then setup/archive screen (soft cap 5–12, weekly targets, reserves) | `sonnet` | M | I4 | `habits/HabitsScreen.kt`, `habits/HabitsViewModel.kt`, `ui/AppScreen.kt`, tests | Archive preserves history; soft warning above 12 (never blocks); cue + first action + obstacle plan optional; G2/G3 measures excluded from picker. |
| **I10** | App: Glance Widget 1 (inline 3-habit toggle, `Check in` deep link, discreet mode, instant redraw) | `opus` | M | I7 | `app/build.gradle.kts`, `AndroidManifest.xml`, `widget/*`, tests | Glance `1.1.1` builds on `compileSdk 35`; `CheckNoInternet` & `ManifestPrivacyTest` pass; optimistic `update()` on tap; `updatePeriodMillis=0`; discreet icon-only mode works. |
| **I11** | App: recurring encrypted `BackupWorker` (Off / Daily / Weekly, no network constraint) | `sonnet` | S | none | `backup/BackupWorker.kt`, `backup/BackupSection.kt`, `GunaApp.kt`, tests | WorkManager job has zero network constraint; keeps newest 5 + `-keep`; silent on success; error banner on failure. |
| **I12** | App: pure-black dark mode (`#000000`), colour-blind-safe earth palette, haptics & animation toggles | `sonnet` | M | none | `AndroidManifest.xml`, `MainActivity.kt`, `ui/Theme.kt`, `settings/SettingsScreen.kt`, tests | Light/Dark/Pure black/System switch works; no hardcoded light-only background; contrast ≥ 4.5:1; haptics default off; animation toggle respected. |
| **I13** | App: Health Connect UX contract (`Sync` toggle, `Manage access`, `Cancelled twice`) + `dataOrigin` priority | `sonnet` | M | none | `health/HealthConnectSource.kt`, `health/HealthModels.kt`, `health/HealthPermissionsScreen.kt`, `engine` passive metadata, tests | `dataOrigin` captured; Settings has Sync toggle + HC settings intent + 2-denial recovery card; sleep sources stay side-by-side (ADR-009). |
| **I14** | App & engine: Pulse tab (7/14/28 d median + IQR ribbons, skin temp `Δ°C` 14 d, artifact flag, Data-Dark pause) | `opus` | M | I13, Dogfood | `engine/src/guna_engine/baselines.py`, `pulse/*`, `ui/AppScreen.kt`, tests | Hollow gaps (never 0); stages hidden in `"Rough estimates"`; no SpO2 alerts; no watch → guṇa mapping; 7/14 d Data-Dark hides views while ingestion continues. |
| **I15** | App: Patterns tab (centered ternary 90 d, dot strips, `"Last time I…"` hairline markers) | `sonnet` | M | Dogfood | `patterns/*`, `ui/AppScreen.kt`, tests | Exact barycentric mapping tested; max 1 overlay at a time; numeric counts beside dot strips; missing days blank (ADR-003). |
| **I16** | App: pull-only Weekly Review screen (Noticing → Understanding → Next week) | `haiku` | S | I4, Dogfood | `review/WeeklyReviewScreen.kt`, `review/WeeklyReviewViewModel.kt`, tests | Zero notifications/pop-ups (`NoPromptApiTest` green); no evaluative labels; shows `n =`, skipped & blank counts, habit archive/tune links. |
| **I17** | Engine & app: Hypothesis Lab (raw paired points, `n ≥ 15` gate, variance guard, frequency wording) | `opus` | M | I1, Dogfood | `comparisons_analysis.py`, `bridge.py`, `comparison/*`, `hypothesis/*`, tests | Bridge returns raw `UnitObservation`s; suppresses flat-variance illusions; `< 15` paired days clearly gated/labelled; untruncated dot plot; lag-1 / within-week differences; no auto-correlation feed. |

> **Filing note:** File **#GA**, **#GB**, and **I1–I10** first. Note that **I10** touches `app/build.gradle.kts` and `AndroidManifest.xml`, so it should hand over to `status:review` for Opus verification of the merged manifest and CI APK signing digest (`92667e1acd99f8623821d2bbba47ab22d2b4715b52dcf7e1da48dace95c68f69`).

---

## 6. Verification Checklist (CI & On-Device)

- [ ] `pytest -q engine` passes locally and in CI on Python 3.13 (including new `test_logical_day.py`, `test_habits.py`, updated `test_gunas.py`/`test_comparisons_analysis.py`/`test_exposures.py`/`test_residual.py`).
- [ ] `ruff` clean on Python engine; no `numpy` imported in core modules (`logical_day.py`, `habits.py`, `settings.py`, `bridge.py`).
- [ ] GitHub Actions Android job green: `CheckNoInternet`, `ManifestPrivacyTest`, `NoPromptApiTest`, debug signing SHA-256 unchanged, Robolectric tests green.
- [ ] Glance `1.1.1` dependency resolves cleanly against `compileSdk = 35` / `compose-bom:2024.12.01` and adds zero forbidden permissions to merged manifest.
- [ ] On-device Samsung Galaxy S23 check after R1 APK install: tap count ≤ 6 for core evening check-in, `< 15 s`, widget updates visibly immediately, `backfilled = true` confirmed on calendar-added entry, `01:30` post-midnight entry stays in previous logical day with `backfilled = false`.
- [ ] Zero personal data anywhere in commits, fixtures, tests, issues, or PRs.
