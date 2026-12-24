# Start here · Guna recording

**Review C recheck · two Android follow-ups on v14.** [Evidence and acceptance tests](recording-review-c.md#focused-recheck). Keep the same uncommitted checkout at `23f5a94`. No v15 or v16 approval.

## Paste into Helium

```text
Use the existing uncommitted guna-app checkout. Read CLAUDE.md, docs/queue.md
and only the Focused recheck section of docs/recording-review-c.md first.
Verify the current files include DiarySearchScreen.kt and the v14 Recap changes.
If only the committed v13 tree is available, stop and report that mismatch.

Do the search return fix first, then Recap recovery if quota allows.
Use focused Android tests with synthetic data. Save changes and update the
checkpoint after each fix, including any failing test or unverified behavior.
Leave full verification for integration. Preserve all unrelated work.
Stay on v14. No trials, personal data, installs, schema changes, network,
intake, safety, commits or pushes. No need to repeat completed packets.
```

## Latest checkpoint

| Item | State |
|---|---|
| Baseline | `main` at `23f5a94fa7014d0f58cb30374095ffcccaaa7b9c` (code/tests identical to `fdc6077dc0312a9a212c3b1668e6640b3c37bfe7`; `23f5a94` added only `docs/` and `.vscode/settings.json`), schema 13, Python 3.13.12, Windows |
| Complete | H, D1a, D2a, C1, M02a/b, M02–M05 (`v14` migration, 3-trigger `diary_action:` receipts, timed sparse meals), C2 engine & Android private diary search, and **initial fixes across all 4 Review C packets** (recovery/Undo/durable commands/bound instance; linked privacy + safe per-kind projections + pungency aliases + half-open rollover day windows; `precision == "exact"` across `fits`/`exposures`/`incompatibility`/`pairs`/`quality_ledger` + malformed `recent_meals` filter; sparse manual meal editor + serving reorder + Recap preview/`"Keep as one"` + `Screen.DiarySearch`). |
| Current | Schema 14. Focused recheck passed 128 engine tests. Two Android code review findings remain. |
| First action | [Refresh on return from Detail, then recover interrupted Recap rows](recording-review-c.md#focused-recheck). |
| Scope | Updated `PendingDiaryActionStore.kt`, `TodayViewModel.kt`, `TodayScreen.kt`, `RecapViewModel.kt`, `RecapScreen.kt`, `DetailViewModel.kt`, `Form.kt`, `FormViewModel.kt`, `FoodFields.kt`, `AppScreen.kt`, `MoreScreen.kt`, new `DiarySearchViewModel.kt`/`DiarySearchScreen.kt`/`DiarySearchViewModelTest.kt`, `FoodTest.kt`, `FormTest.kt`, `EffectCheckTest.kt`, `TodayViewModelTest.kt`, `RecapViewModelTest.kt`, `DetailViewModelTest.kt`, `PendingDiaryActionStoreTest.kt`; engine `diary_search.py`, `bridge.py`, `bridge.md`, `fits.py`, `exposures.py`, `incompatibility.py`, `pairs.py`, `quality_ledger.py`, `food.py`, and matching test files. Schema stays **v14**; no safety, signing, network, intake, personal DB, or commit/push changes. |
| Expected next | Verify both Android follow-ups and run the complete Android unit suite in one pass. Then seek the v15 decision. |
| Still open | **Separate owner decisions (NOT approved in Phase 1):** (1) **Phase 2 (`v15`)** `date_only` meals (incl. `backup.inspect`/`BackupSection.kt` selected-date preview, DST 23/25h, and `date_only` ADR-008 §4 override rule before enabling `v15` writes); (2) **Phase 3 (`v16`)** hard-rule-4 amendment for nullable `occurred_*` (`unknown_time`) and M7 uncertain-link storage (`entry_links` vs relaxed `food_after`). **M1 stays partial** until `v15` `date_only` ships. **Deferred hardware/device checks (until feature completion):** TalkBack / accessibility previews, real IME keyboard insets, 360 dp & enlarged font visual checks, cold start / real Android process death, Watch8 / Health Connect live sync, Glance widget, on-device encrypted backup/restore, and personal DB upgrade. |

### Independent review and watch handoff · 23 December 2026

At `23f5a94` with the local H changes, the independent review ran 4,437 engine tests and 454 Android unit tests successfully. Debug assembly and the manifest permission check passed with local Gradle 8.11.1. Device checks remain open. This documentation update adds `recording-independent-review.md` and `recording-watch-corrections.md` under docs and updates the handoff, PRD, UX, work packets and C1/D1 plan. Transfer these alongside all files listed above. No runtime changes.

## Switching between Antigravity and AI Studio

**Use the same revision and the same unfinished changes.** A second checkout cannot see local untracked files, unsaved editor buffers or another chat. Save work to disk first. Keep one environment editing at a time. Use the normal authorized branch workflow or transfer a reviewed patch and any new files. A plain `git diff` omits untracked files. A branch name alone does not establish that two checkouts match.

1. From the repository root, run `git branch --show-current`, `git rev-parse HEAD`, `git status --short`, `git diff --stat` and `git diff --cached --stat`. Compare with the checkpoint. Inspect the current packet files before resuming. Preserve a partial test or fix already present.
2. The v2 portable set contains seven files under `docs/` — `recording-handoff.md`, `recording-prd.md`, `recording-work-packets.md`, `recording-evidence.md`, `recording-ux.md`, `recording-research-decisions.md` and `recording-design-review.md`. Transfer these together into the matching checkout. The initial copy goes stale after the first edit. Never replace a newer checkpoint with it.
3. Leave unrelated local files alone, including `.vscode/`, research reports, prompts and planning notes. Keep sensitive content, credentials, personal databases, backups and local configuration out of handoffs. Never stage the entire working directory for this task.
4. If a quota stops the previous session mid-packet, inspect the actual diff. Rerun the last recorded command. Resume at the first unmet criterion. If the environment lacks execution tools, use the ready-to-run checks below when back in a capable checkout. Keep the packet marked “verification pending” meanwhile.
5. Update the table above and append a short entry below after a failing test, before a switch, and after verification. Record the base revision and changed paths. Include any new untracked test file. Avoid guessing a commit hash for unsaved work.

## Planning mode for Helium

Use this prompt for M00, M01 or any later journey without a ready packet. Replace the bracketed value with one journey or review identifier.

```text
Plan [packet ID] only. No production or test edits.
Read the shared checkpoint, PRD, relevant work packet, design review section,
UX section and matching rows in recording-research-decisions.md.
Trace the current path from visible action through validation, bridge, store,
readers and recovery. Cite repository paths and symbols. Separate current facts,
proposals, accepted decisions, omissions and cases needing owner review.
Draft one small packet in recording-work-packets.md. Use the checklist below.
Update the PRD first for any proposed change in meaning. Keep it marked proposed.
Record exactly what the reviewer needs to decide and one counterexample.
Update the checkpoint and stop. Never mark your own proposal approved.
```

For each new packet include the following

1. One goal, prerequisites, affected report IDs, existing behavior and explicit exclusions.
2. Exact files and symbols to inspect or edit. Name every writer, direct reader, default and generated copy affected.
3. User-visible entry point, untouched state, action, saving, success, partial failure, stale retry, Back, interruption and return. Give exact example copy.
4. Synthetic before/after payloads and IDs, field omissions, time meaning, eligibility per consumer, privacy surfaces, unsupported versions and restore behavior.
5. A failing regression, a positive control, an ambiguous case and a recovery test with expected values. Include exact runnable commands and manual checks.
6. Decision owner and status. If work crosses a review boundary, keep the blocked part proposed and identify independent work that can proceed.

**Reviewer prompt for Astra or an independent reviewer**

```text
Review the current packet and diff against docs/recording-design-review.md,
the matching PRD and UX requirements, and relevant research decision rows.
Look for one counterexample per affected reader, source, identity or surface.
Check the real code paths and actual test results. Distinguish verified behavior
from proposed behavior. Return acceptable, revise or unverified with exact
locations and a resolving test. List any owner or device decision separately.
Do not grant owner approvals or silently change scope.
```

## Checks

In a prepared Python 3.13 environment, verify `python -X utf8 -c "import guna_engine; print(guna_engine.__file__)"` points to this checkout. For a fresh environment use an isolated environment and the repo's `python -m pip install -e "engine[dev]"` when dependencies are available. No Gradle or live service is required to run engine tests. Use `-X utf8` for Python commands on Windows.

**H01 quick checks**

```shell
python -X utf8 -m pytest -q engine/tests/test_baselines.py
python -X utf8 -m pytest -q engine/tests/test_baselines.py engine/tests/test_sleep_night.py engine/tests/test_interval_entry.py
python -X utf8 -m ruff check engine
python -X utf8 -m ruff format --check engine
git diff --check
```

**Wider verification** before a PR, plus the affected tests in each packet

```shell
python -X utf8 tools/build_recording_map.py --check
python -X utf8 -m pytest -q engine
```

For Android changes, use JDK 17, the Android SDK and the repo's Gradle setup. CI uses Gradle 8.14.3. The checkout has no Gradle wrapper at the baseline. Run `gradle --no-daemon :app:assembleDebug :app:testDebugUnitTest` where available. Use `--offline` only with the necessary caches. Check the merged manifest and existing signing/permission checks. No key changes, device installation or personal restore. Mark TalkBack, real keyboard insets, large text, cold start, phone/watch sync and lock-screen behavior pending until actually tested.

## Verification log

**Planning pass · 23 December 2026 · `fdc6077`**

- Reproduced S1–S12, including S6 returning 8 h with 1/5 and S7 returning 7 h with a borrowed 1/5 and 2 wakes. S9 appeared on its start day only. See [exact inputs and output](recording-evidence.md).
- Extra H01 probes on unchanged code showed an equal-length tie returning quality 5 instead of 2 and a single wake bout returning null instead of 1. Explicit zero, draft and retraction exclusion, and removal of quality in a payload edit behaved correctly.
- H01's three-file test command passed 24 tests. A wider selection of baselines, regularity, night HR, HR tags, sleep night, sleep bouts, two lows, sign targets and Calendar passed 113 tests. These counts overlap. The tests do not yet assert the new H01 cases.
- Ruff lint passed, formatting passed for 247 files, and recording-map parity passed.
- The default Windows full run gave 4,381 passes and one `UnicodeDecodeError` in `test_kinds.py` when the platform defaulted to cp1252. Rerunning `python -X utf8 -m pytest -q engine/tests/test_kinds.py` passed all 127 tests in that file. The entire suite was not rerun in UTF-8 mode. Keep the data file unchanged.
- Documentation only. No production, test, schema, dependency or device changes.

**H01 · verified (uncommitted) · 23 December 2026 · `main` at `23f5a94`**

- Base note: `HEAD` was `23f5a94fa7014d0f58cb30374095ffcccaaa7b9c` (`major revamp prep`) rather than `fdc6077`. Diffing `fdc6077..23f5a94` confirmed only `docs/` and `.vscode/settings.json` changed; engine, app and tests matched the baseline.
- Changed files (no untracked files): `engine/src/guna_engine/baselines.py` (+13/-3), `engine/tests/test_baselines.py` (+198/-0), `docs/recording-handoff.md` (this checkpoint).
- Reproduction before editing `baselines.py`: `python -X utf8 -m pytest -q engine/tests/test_baselines.py` failed 7 and passed 6:
  - S5: `assert 1.0 == 4.0` (quality overwritten by later `within_30min` point)
  - S6: `assert 1.0 == 4.0` (quality overwritten by later exact nap)
  - S7: `assert 1.0 == None` (quality leaked from shorter entry; awakenings leakage masked after quality assertion failed)
  - S10: `assert 1.0 == None` (unrated winner filled by later `within_30min` point)
  - S12: `assert (None == 0)` (empty `wake_bouts` not counted)
  - `derived_bout_count`: `assert (None == 1)` (manual wake bout not counted)
  - `equal_duration_tie`: `assert 5.0 == 2.0` (quality overwritten by later equal-length entry)
  - Passed before fix: both original tests, `explicit_zero_over_bout`, `S4_only`, draft/retracted exclusion, rated-to-unrated edit.
- Behavior changed: imported `sleep_awakenings` from `guna_engine.sleep_bouts` into `baselines.py`. In `_sleep_durations_and_quality`, kept the existing day-only `quality` fallback when no duration is selected on a day; for every day with a selected winner in `by_day_longest`, derived `quality[d]` (or popped it when absent/non-numeric) and `awakenings[d]` (via `sleep_awakenings`, preserving the `int` and non-`bool` guard when `awakenings` is present) solely from the winning entry.
- Verification commands and actual results:
  - `python -X utf8 -c "import guna_engine; print(guna_engine.__file__)"` → `E:\GitHub\guna-app\engine\src\guna_engine\__init__.py`
  - `python -X utf8 -m pytest -q engine/tests/test_baselines.py` → `13 passed in 0.43s`
  - `python -X utf8 -m pytest -q engine/tests/test_baselines.py engine/tests/test_sleep_night.py engine/tests/test_interval_entry.py` → `35 passed in 1.54s`
  - `python -X utf8 -m ruff check engine` → `All checks passed!`
  - `python -X utf8 -m ruff format --check engine` → `247 files already formatted`
  - `git diff --check` → exit 0 (CRLF working-copy notice only)
- S1–S12 evidence rerun after H01 fix:
  - Fixed: S5 `(8.0, 4.0, None)`, S6 `(8.0, 4.0, None)`, S7 `(7.0, None, None)` with `forecastHours=8.0` and `twoLowsHours=7.0`, S10 `(8.0, None, None)`, S12 `(1.0, None, 0)`.
  - Still unchanged by design (H02–H04): S1 `(0.5, 1.0, None, gridDays=1, candidates=1, tag=asleep, phone=bouts)`, S4 `(None, 2.0, None, gridDays=0, candidates=1, tag=asleep, phone=bouts)`, S8 `(None, 5.0, None, gridDays=0, candidates=1, tag=awake, phone=no_phone_data)`, plus S3 `(8.0, 4.0, None, gridDays=2, candidates=1, tag=asleep, phone=bouts)` and S11 `(1.0, 3.0, None, gridDays=1, candidates=1, tag=asleep, phone=bouts)`.
- Checks not run and why: `python -X utf8 tools/build_recording_map.py --check`, full `python -X utf8 -m pytest -q engine`, and Android/device checks were not run (outside H01's scoped quick checks; no Kotlin, schema, map or data files changed).
- Remaining decision or regression risk: none for H01 pairing itself. A day with an unrated exact night plus a separate S4/S1 rating intentionally drops the unrelated rating from the main session (H02b will expose it via `other_sleep_reports`).
- Exact next action: Implement **H02a** (`engine/src/guna_engine/sleep_time.py` and `engine/tests/test_sleep_time.py`) per PRD §3.1, or run wider checks/commit H01 first.

**H02a, H03d, M00, Review A, M01 & C1/D1 planning · 23 December 2026 · `main` at `23f5a94` (uncommitted)**

- **H02a (verified, uncommitted):** Added [sleep_time.py](../engine/src/guna_engine/sleep_time.py) (`has_precise_sleep_interval(entry: Entry) -> bool`, stdlib only; inspects `kind == "sleep"`, `precision == "exact"`, and UTC `occurred_end > occurred_start`; raises `ValueError` on naive datetimes; leaves `confirmed`, `retracted` and `nap` filtering to callers) and [test_sleep_time.py](../engine/tests/test_sleep_time.py) (20 tests covering S1–S4, S8, S9, 1-min exact, 29/30/31-min `within_30min`, all `SOURCES`, equal/reversed bounds, wrong kinds, `nap`, `day_span`, payload-only edits, cross-offset UTC, naive datetimes). `test_interval_entry.py` untouched. `python -X utf8 -m pytest -q engine/tests/test_sleep_time.py engine/tests/test_interval_entry.py` → `26 passed in 0.79s`.
- **H03d (verified, uncommitted):** Characterization tests only in [test_forecast_ledger.py](../engine/tests/test_forecast_ledger.py) (`test_sleep_targets_characterize_evidence_cases` for S1–S12 `sleep_hours.night` and `sleep_quality.night`) and [test_two_lows.py](../engine/tests/test_two_lows.py) (`test_night_characterizes_evidence_cases` for S1–S12 `_night`). Highlights S7 (`forecastHours=8.0`, `twoLowsHours=7.0`) and `sleep_quality.night` accepting non-nap imprecise/zero-length/rating-only reports (`S5` averages to `2.5`; `S11` nap excluded → `None`). `python -X utf8 -m pytest -q engine/tests/test_interval_entry.py engine/tests/test_forecast_ledger.py engine/tests/test_two_lows.py` → `64 passed in 4.70s`.
- **M00 (proposed, not approved):** Created [recording-consumers.md](recording-consumers.md) (47 food/meal consumers across engine/app/data/tools: 13 blockers, 14 follow-up, 20 safe; 8 separate nonfood risks; SHA-256 parity verified for source vs packaged `entry_kinds.json` and `public_extraction_schema.json`).
- **Review A prep (proposed, not approved):** Created [recording-review-a.md](recording-review-a.md) with probe-verified S1–S12 before/after tables, decisions A1–A6, counterexamples, and real-code findings (`bridge.py:1030-1039` `state.night_hr` omits `tz`/`rollover_hour`; `bridge.py:1058` queries `heartbeats` before `sleep_night`; `sleep_night` labels S8 `no_events`; `regularity.py:112` unconditionally adds `ended`; `quality_ledger.py` `_hours_awake_after`/`day_sleep`/`tz_unreadable` coupling; `gunas.py` awakenings preserved; `coverage.py`, `hypothesis.py`, `similar.py`).
- **M01 (proposed, not accepted):** Created [ADR-014](adr/014-sparse-meals-and-time-shapes.md) (`Status: proposed`, Review B pending). Recommends extending `kind="food"` via trusted manual `diary.save_meal` + `time_shape`/`time_meta` + forward schema v14 barrier + separate `diary_actions` receipt table (mandatory `instance`, distinct `diary_action_secret`, no legacy `profile_items` fallback). Notes `backup.py` `_clear_local_only` and `export.py` dynamic `LOCAL_ONLY_TABLES` exclusion. Separates Review B engineering decisions from owner hard-rule-4 decision (`unknown_time` nullable occurrence bounds in Phase 3).
- **C1 & D1 planning (proposed, not approved):** Created [recording-plan-c1-d1.md](recording-plan-c1-d1.md) following the 6-item checklist. Key findings: C1 `calendar_view.py` `_read` L81 filters drafts without `rollover_hour` and `_last_day` L46–51 ignores `rollover_hour`; D1 `TodayViewModel.kt` auto-attaches/confirms `maxByOrNull { it.occurred.end }` without reveal, filters `source == "manual"` (breaking `morningSavedToday` reload for confirmed watch drafts!), re-reads `store.history` at tap time instead of reviewed version, and omits `draftLogicalDay` in `saveMorning`.
- **Full engine verification:**
  - `python -X utf8 tools/build_recording_map.py --check` → `Recording map and generated views are up to date.`
  - `python -X utf8 -m ruff check engine` → `All checks passed!`
  - `python -X utf8 -m ruff format --check engine` → `249 files already formatted`
  - `python -X utf8 -m pytest -q engine` → `4437 passed in 470.16s (0:07:50)`
  - `git diff --check` → exit 0 (CRLF working-copy notice only)
- **Checks not run and why:** Android Gradle build/unit tests (`:app:assembleDebug :app:testDebugUnitTest`), TalkBack, keyboard insets, large text, cold start, Watch8/Health Connect sync and personal DB checks were not run (no Kotlin/schema/data changes in this pass).
- **Exact next action:** Human/independent review of **Review A** (`docs/recording-review-a.md`) to unlock H02b+H05a, H03a–c and H04a+H04b, and **Review B** (`docs/adr/014-sparse-meals-and-time-shapes.md`) to unlock M02+.

**H02b · verified (uncommitted) · 23 December 2026 · `main` at `23f5a94`**

- Spec update: Recorded owner acceptance of the revised Review A recommendations from [recording-independent-review.md](recording-independent-review.md) in [recording-review-a.md](recording-review-a.md) and [recording-work-packets.md](recording-work-packets.md) (A1–A6, revised A2 estimate rule, revised A4 version-safe wake confirmation + `unknown_hours=0.0`, H03 `regularity.py:112` & `hr_tags.py:128` boundary fixes).
- Changed files in this session: `engine/src/guna_engine/baselines.py`, `engine/tests/test_baselines.py`, `engine/tests/test_bridge.py`, `docs/recording-review-a.md`, `docs/recording-work-packets.md`, `docs/recording-handoff.md`. (All prior uncommitted work preserved.)
- Reproduction before editing `baselines.py`: `python -X utf8 -m pytest -q engine/tests/test_baselines.py engine/tests/test_bridge.py` failed **12** and passed **32**:
  - `S4_only`: `assert 2.0 == None` (H01 day-only fallback still present on main row)
  - `S1`, `S3`, `S4`, `S8`, `S11` parametrized cases: failed on `sleep_pt["value"]` / `KeyError: 'sleep_entry_id'` / `KeyError: 'other_sleep_reports'`
  - `S5/S10`, `longer_nap`, `s6_and_s7`, `two_independent_impressions`, `edit_retraction_and_historical_as_of_replay`: `KeyError` on missing `sleep_entry_id` / `other_sleep_reports`
  - `test_baselines_series_separates_main_sleep_and_other_reports`: initial test typo used `settings.set_rollover_hour` (fixed to `settings.set` with `{"rollover_hour": 3}`)
- Behavior changed in [baselines.py](../engine/src/guna_engine/baselines.py):
  - Imported `has_precise_sleep_interval` from `guna_engine.sleep_time`.
  - Added pure helpers `_utc_iso`, `_sleep_quality`, `_sleep_wakes`, `_sleep_report_summary`.
  - In `_sleep_durations_and_quality`: required `has_precise_sleep_interval(e) and e.payload.get("nap") is not True` for main-night selection; dropped day-only `quality` fallback on the main row; recorded `sleep_sources` strictly from selected winners inside `shown_dates`; built `other_sleep_reports` (chronological with `entry_id` tie-break, minimal keys only, no free text, winner ID excluded) for every other visible current sleep with a rating, reported wakes, `within_30min`, or `nap=True`; tracked `interval_unknown_days` and `nap_only_days` when no main winner exists.
  - In `baselines_series`: added `sleep_entry_id` and `other_sleep_reports` to each `felt` row; in `input_report.missing` for `"sleep"`, separated `sleep` / `not_logged` (truly unlogged days) from `sleep_interval` / `interval_unknown` (`unknown_hours=0.0`) and `sleep_main` / `nap_only` (`unknown_hours=0.0`).
- Verification adjustments during pass: in `test_baselines.py`, changed synthetic `sleep_aid` from `"synthetic-aid"` to `True` (catalogue type is `bool`) and used `store.as_of(rough.logged_at)` (store's monotonic clock increments `rough` by 1 µs past `t0`); formatted both modified Python files with `ruff format`.
- Commands and actual results:
  - `python -X utf8 -m pytest -q engine/tests/test_baselines.py engine/tests/test_bridge.py engine/tests/test_sleep_time.py engine/tests/test_sleep_night.py engine/tests/test_interval_entry.py` → **`86 passed in 4.65s`**
  - `python -X utf8 -m ruff check engine` → **`All checks passed!`**
  - `python -X utf8 -m ruff format --check engine` → **`249 files already formatted`**
  - `git diff --check` → exit `0` (CRLF notices only)
- S1–S12 evidence rerun after H02b (Pulse columns updated; Regularity/Night HR/HR tags/Sleep Night unchanged pending H03a–c & H04a–b):
  - `S1`: `(None, None, None, otherN=1)` · `S2`: `(0.5, 3.0, None, otherN=0)` · `S3`: `(None, None, None, otherN=1)` · `S4`: `(None, None, None, otherN=1)` · `S5`: `(8.0, 4.0, None, otherN=1)` · `S6`: `(8.0, 4.0, None, otherN=1)` · `S7`: `(7.0, None, None, otherN=1)` · `S8`: `(None, None, None, otherN=1)` · `S9`: `(8.0, 4.0, None, otherN=0)` · `S10`: `(8.0, None, None, otherN=1)` · `S11`: `(None, None, None, otherN=1)` · `S12`: `(1.0, None, 0, otherN=0)`.
- Checks not run and why: full `pytest -q engine`, `tools/build_recording_map.py --check`, and Android Gradle/device tests were not run in this single-packet pass (no map, data, schema, or Kotlin edits; H05a will run Android checks when wiring Kotlin).
- Remaining decision or regression risk: **Do not release H02b without H05a** — existing `PulseViewModel.kt` ignores `other_sleep_reports`, so standalone S1/S3/S4/S8/S11 ratings would temporarily disappear from the Pulse main row until H05a ships.
- Exact next action: Implement **H05a** (`PulseViewModel.kt`, `PulseScreen.kt`, `PulseViewModelTest.kt`, and `AppScreen.kt` binding if needed).

**H03a–c, H04a–b, H05a–c, D1a & D2a plan · verified (uncommitted) · 23 December 2026 · `main` at `23f5a94`**

- **H03a (Regularity):** [regularity.py](../engine/src/guna_engine/regularity.py), [test_regularity.py](../engine/tests/test_regularity.py), [regularity.md](../engine/docs/regularity.md). Filtered sleeps with `has_precise_sleep_interval`, kept exact naps on grid/SRI, excluded explicit naps from timing spreads, removed unconditional `known.add(ended)` and aligned `_touches` with half-open `[start, end)`. Reproduced 7 failures before fix → `22 passed in 0.77s`.
- **H03b (HR tags):** [hr_tags.py](../engine/src/guna_engine/hr_tags.py), [test_hr_tags.py](../engine/tests/test_hr_tags.py), [hr_tags.md](../engine/docs/hr_tags.md). Filtered sleeps by `has_precise_sleep_interval` and positive UTC overlap before `_tag` and `_report` (keeping exact naps eligible). Reproduced 8 failures before fix → `25 passed in 0.68s`.
- **H03c (Night HR + A6):** [night_hr.py](../engine/src/guna_engine/night_hr.py), [bridge.py](../engine/src/guna_engine/bridge.py) (`_state_night_hr`), [test_night_hr.py](../engine/tests/test_night_hr.py), [night_hr.md](../engine/docs/night_hr.md). Filtered sleeps by `has_precise_sleep_interval and nap is not True`; aligned `state.night_hr` to pass validated `tz=_opt_zone(args)` and `settings.rollover_hour(store)`. Reproduced 10 failures before fix → `66 passed in 3.25s`.
- **H04a (`sleep.night` engine):** [bridge.py](../engine/src/guna_engine/bridge.py) (`_sleep_night`), [sleep_bouts.py](../engine/src/guna_engine/sleep_bouts.py), [test_sleep_night.py](../engine/tests/test_sleep_night.py), [sleep_bouts.md](../engine/docs/sleep_bouts.md). Skips `heartbeats`/signals/HC lookups for ineligible and retracted entries, filters imprecise other HC records in `_hc_record`, returns `entry.version` and `interval_available` (`coverage=0.0`, `unknown_hours=0.0` for `sleep_interval`/`interval_unknown`). Reproduced 15 failures before fix → `50 passed in 3.66s`.
- **H04b (`SleepNight` Android, version-safe wake confirmation):** [SleepNight.kt](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNight.kt), [SleepNightViewModel.kt](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNightViewModel.kt), [SleepNightSection.kt](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNightSection.kt), [SleepNightTest.kt](../app/src/test/kotlin/app/guna/tracker/sleep/SleepNightTest.kt). Defaults missing/malformed `interval_available` to `false` (read-only), hides `"Use these wake times"` when unavailable or missing `version`, shows `"Sleep times unknown. Your report is saved."`, and replaces 3-step unguarded confirm+edit with a single version-guarded `store.confirm_draft` / `store.edit` passing displayed `expected_version`. `SleepNightTest`: `19/19` passed.
- **H05a (`Pulse` Android, paired with H02b):** [PulseViewModel.kt](../app/src/main/kotlin/app/guna/tracker/pulse/PulseViewModel.kt), [PulseScreen.kt](../app/src/main/kotlin/app/guna/tracker/pulse/PulseScreen.kt), [AppScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt) (`Screen.Pulse` binding only), [PulseViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/pulse/PulseViewModelTest.kt). Parses nullable `sleep_entry_id` and `other_sleep_reports` (defaults safe on older/malformed responses), preserves hollow gaps and pause state, links each report to `Screen.Detail(entryId)`. Fixed test helper (`Fixtures.ok` string) and overnight expected end-date string.
- **H05b (Sleep time labels, revised A2):** [When.kt](../app/src/main/kotlin/app/guna/tracker/entry/When.kt), [EntryVersion.kt](../app/src/main/kotlin/app/guna/tracker/entry/EntryVersion.kt), [DetailScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/DetailScreen.kt), [FormScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/FormScreen.kt) (L176 `describeOccurred(it.occurred, it.kind)`), [WhenTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/WhenTest.kt). `within_30min > 30 min` shows approximate bounds only (no invented elapsed duration); `part_of_day` shows Night/part label; payload-only edits preserve bounds.
- **H05c (Boundary/DST/`as_of` regressions + bridge doc):** [test_baselines.py](../engine/tests/test_baselines.py) (rollover 3 & 0 `02:59`/`03:00`, `America/New_York` DST `2026-03-08` `1.0h` & `2026-11-01` `3.0h` before rollover 3 → `2026-10-31` in NY / `2026-11-01` in UTC, edit exact→window + `as_of` + retract), [bridge.md](../engine/docs/bridge.md) (`state.night_hr` optional `tz?`, `sleep.night` `entry.version`/`interval_available`). Full H engine tests: `232 passed`.
- **D1a (Morning standalone default + refined reload rule, Finding 1):** [TodayViewModel.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt), [TodayScreen.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt), [TodayViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/today/TodayViewModelTest.kt). Default `saveMorning()` saves standalone `manual` sleep using `draftLogicalDay ?: todayLogicalDay` (never confirms/edits watch drafts); lists all `morningSleepCandidates` with `"Open"`; excludes explicit naps from `morningSaved` and scratch stripping; fixes `source="draft", confirmed=true` reload; derives target night and saved state from `draft.logicalDay` on resume.
- **D2a plan (proposed, documentation only):** [recording-plan-d2a.md](recording-plan-d2a.md). Documents `DraftsViewModel.kt:99-120` two-write unguarded flow, unguarded `dismiss`/`merge`/`FormViewModel.editArgs`/`DetailViewModel.retract`, `DraftsScreen.kt:69-70` state wipe, `FormScreen.kt:423` missing `wake_bouts` editor, and `Store.confirm_draft`/`bridge._confirm` needing optional `occurred`/`precision`/`tz` (no schema change).
- **Full verification results:**
  - S1–S12 probe across all H engine modules: every cell matches accepted Review A (`S1/S3/S4/S8`: `hours=None, quality=None, wakes=None, otherN=1, gridDays=0, candidates=0, tag=awake, phone=no_phone_data/interval_unknown, intervalAvail=False`; `S11`: `gridDays=1, candidates=0, tag=asleep, otherN=1`; `S5/S6`: `8.0, 4.0, otherN=1`; `S7`: `7.0, None, None, otherN=1, forecast=8.0, twoLows=7.0`; `S10`: `8.0, None, None, otherN=1`; `S12`: `1.0, None, 0, otherN=0`).
  - `python -X utf8 tools/build_recording_map.py --check` → `Recording map and generated views are up to date.`
  - `python -X utf8 -m ruff check engine` → `All checks passed!`
  - `python -X utf8 -m ruff format --check engine` → `249 files already formatted`
  - `git diff --check` → exit `0` (CRLF notices only)
  - `python -X utf8 -m pytest -q engine` → **`4501 passed in 556.46s (0:09:16)`**
  - Android Gradle 8.11.1 (`--offline --no-daemon`, JDK 17): `:app:assembleDebug` + `:app:checkDebugNoInternet` **BUILD SUCCESSFUL**; `:app:testDebugUnitTest` → `477/478` passed before fixing `PulseViewModelTest.kt:148` expected end-date string, then `PulseViewModelTest` rerun → **BUILD SUCCESSFUL** (`7/7` passed).
- **Checks not run:** Physical-device tests (TalkBack, real IME keyboard insets, large text, Watch8/Health Connect live sync, cold start, Glance widget, on-device encrypted backup/restore) and personal DB upgrade remain deferred until feature completion per owner direction. CI uses Gradle 8.14.3.
- **Exact next action:** Implement **D2a** per [recording-plan-d2a.md](recording-plan-d2a.md) (engine atomic `confirm_draft` time args first, then `DraftsViewModel`/`DraftsScreen`/`wake_bouts` editor).

**D2a, C1 & Revised Review B · verified (uncommitted) · 23 December 2026 · `main` at `23f5a94`**

- **Owner decisions applied (23 Dec 2026):**
  - D2a: (1) keep retracted entries retracted (reopen deferred); (2) separate `"Save draft changes"` and `"Confirm sleep"` buttons (editing never implicitly confirms); (3) defer unrelated non-sleep write hardening; (4) add `expected_version` guards to existing sleep draft merging (new split/merge deferred to D2b).
  - C1: (1) exact positive intervals only create continuations; (2) count each occurrence once, keep continuation-only days `state="unknown"` without inflating coverage; (3) apply configured `rollover_hour` consistently to `stays`, preserving whole-day `day_span` semantics.
- **D2a Engine:** [store.py](../engine/src/guna_engine/store/store.py) (`confirm_draft` optional `occurred`/`precision`/`tz` in one `BEGIN IMMEDIATE` transaction; `merge_draft` optional `expected_draft_version`/`expected_entry_version`; `check_intervals` names offending bout index/range), [bridge.py](../engine/src/guna_engine/bridge.py) (`_confirm`, `_merge_draft`), [bridge.md](../engine/docs/bridge.md), [test_d2a_sleep_drafts.py](../engine/tests/test_d2a_sleep_drafts.py). Reproduced 10 failures → `63 passed` (+ `53` extra passive/migration/sleep_night tests). Schema remains v13.
- **D2a Android:** [DraftsViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/DraftsViewModel.kt), [DraftsScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/DraftsScreen.kt) (separate `"Save draft changes"` & `"Confirm sleep"`, version-guarded `dismiss`/`merge`, conflict-preserving `reviewGeneration` + `"Review updated record"`), [Form.kt](../app/src/main/kotlin/app/guna/tracker/entry/Form.kt) (pure elapsed/awake/estimated-sleep, `excludedWakeBouts`, count-vs-list disagreement, distinct `null`/`0`/`[]` helpers), [FormViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt) (sleep `expected_version` + atomic `confirmSleepDraft`), [FormScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/FormScreen.kt) (watch comparison, duration preview, wake-bout editor replacing `"Not editable here"`), [DetailViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/DetailViewModel.kt) (sleep `retract` `expected_version` only), [TodayScreen.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt) (`"Review last night's sleep"`), [DraftsViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/DraftsViewModelTest.kt), [SleepCorrectionTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/SleepCorrectionTest.kt). `HealthModels.kt` verified no-edit.
- **C1 Engine:** [calendar_view.py](../engine/src/guna_engine/calendar_view.py), [test_calendar_view.py](../engine/tests/test_calendar_view.py), [calendar.md](../engine/docs/calendar.md). Exact positive-interval `continuations` with `continued_from`, `state="unknown"` on continuation-only days, draft rollover fix in `_read`, `stays` configured `rollover_hour`, whole-day `day_span` preserved, `"tz"` added to `_entry_item.occurred`. Reproduced 12 failures → `48 passed`.
- **C1 Android:** [Calendar.kt](../app/src/main/kotlin/app/guna/tracker/calendar/Calendar.kt), [CalendarViewModel.kt](../app/src/main/kotlin/app/guna/tracker/calendar/CalendarViewModel.kt), [CalendarScreen.kt](../app/src/main/kotlin/app/guna/tracker/calendar/CalendarScreen.kt), [CalendarViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/calendar/CalendarViewModelTest.kt). Parses additive `continuations` safely (hardened primitive parsing), renders separate `"↳ <Kind>"` markers + tappable continuation cards, updates empty-day guard, preserves grid/sheet on refresh error. Fixed 1-word `model(engine: Engine)` test helper type.
- **Revised Review B (docs only, still `proposed`):** [ADR-014](adr/014-sparse-meals-and-time-shapes.md) and [recording-consumers.md](recording-consumers.md) updated to close Finding 3 (`Store._check_payload` passive food exemption), Phase 1→2 v14 barrier (ship filtering in first v14 or bump to v15), restore preview (`backup.py:191`, `BackupSection.kt:134`) + single half-open envelope, pre-grouping filter (`quality_ledger.py:498`, `incompatibility.py:74`), explicit retry/edit/orphan semantics, and removed unnecessary `StoreView.history` switch.
- **Full verification results:**
  - `python -X utf8 tools/build_recording_map.py --check` → `Recording map and generated views are up to date.`
  - `python -X utf8 -m ruff check engine` → `All checks passed!`
  - `python -X utf8 -m ruff format --check engine` → `250 files already formatted`
  - `git diff --check` → exit `0` (CRLF notices only)
  - `python -X utf8 -m pytest -q engine` → **`4525 passed in 544.23s (0:09:04)`**
  - Android Gradle 8.11.1 (`--offline --no-daemon`, JDK 17): `:app:testDebugUnitTest :app:assembleDebug :app:checkDebugNoInternet` → **`BUILD SUCCESSFUL in 3m 15s`** — **53 suites, 499 tests, 0 failures, 0 errors, 0 skipped** (including `PulseViewModelTest` `7/7`, `CalendarViewModelTest` `15/15`, `DraftsViewModelTest` `11/11`, `SleepCorrectionTest` `11/11`, `SleepNightTest` `19/19`, `TodayViewModelTest` `21/21`, `WhenTest` `20/20`).
- **Checks not run:** Physical-device checks (TalkBack, keyboard insets, large text, live Watch8/Health Connect sync, cold start, Glance widget, on-device backup/restore) and personal DB upgrade remain deferred until feature completion. CI uses Gradle 8.14.3.
- **Exact next action:** Owner review/approval of revised **Review B** (`docs/adr/014-sparse-meals-and-time-shapes.md` + Finding 3 passive-food fix) to unlock **M02–M05**, and/or proceed with **C2** (private local diary search) and non-sleep write hardening.

**Independent Review B · main at `23f5a94` with local changes · schema 13**

- [Results, six decisions, reproductions and test command](recording-review-b.md). 253 focused engine tests passed. No new full run or Android run. No device or personal data used.
- Added the review and M02a packet, updated this checkpoint and flagged ADR-014 and the consumer inventory. No runtime edits or schema approval. This supersedes the preceding sign-off request.

**M02a & Review B doc revisions · verified (uncommitted) · 24 December 2026 · `main` at `23f5a94` (schema 13)**

- **M02a (existing v13 validation fix):**
  - Minimal fix in [store.py](../engine/src/guna_engine/store/store.py) (`_check_payload` L502–504): raises `PayloadError("source", f"{kind} cannot be recorded with source passive")` for `kind in ("food", "food_after") and source == "passive"` before the passive early return. Covers `record`, `edit` (including time-only edits on legacy passive food), `confirm_draft`, and `merge_draft`; preserves valid manual/import/draft food, passive sensors, nonfood behavior, history, and retraction.
  - Tests added in [test_store.py](../engine/tests/test_store.py) (all 4 sources for empty `food` & missing `food_after.meal`; populated passive `food` & `food_after`; seeded legacy passive `food` blocking time-only and payload edits while preserving `history` and `retract`; valid import/draft/passive-sensor controls) and [test_bridge.py](../engine/tests/test_bridge.py) (same source matrix + populated passive meals + passive sensor control, asserting `invalid_payload` and `detail.field`).
  - Reproduction before fix: `python -X utf8 -m pytest -q engine/tests/test_store.py engine/tests/test_bridge.py` → **`5 failed, 49 passed in 3.30s`** (all 3 new passive `test_store.py` tests failed `DID NOT RAISE PayloadError`; both passive `test_bridge.py` tests returned `ok: True`). *(Initial run prior to adding `PayloadError` import showed `NameError` in `test_store.py`; re-ran with import to record exact assertions before editing `store.py`.)*
  - Post-fix verification:
    - Focused Review B suite (14 test files from [recording-review-b.md](recording-review-b.md#verification-scope)): **`264 passed in 17.68s`**
    - `python -X utf8 -m ruff check engine` → **`All checks passed!`**
    - `python -X utf8 -m ruff format --check engine` → **`250 files already formatted`**
    - `python -X utf8 tools/build_recording_map.py --check` → **`Recording map and generated views are up to date.`**
    - `git diff --check` → exit `0` (CRLF notices only)
- **Review B doc revisions (still `proposed`, no migration/sparse writes):**
  - Updated [ADR-014](adr/014-sparse-meals-and-time-shapes.md) and [recording-consumers.md](recording-consumers.md) (51 consumers: 18 blockers, 14 follow-up, 19 safe; +8 nonfood risks) with all 6 Review B decisions and reproduced findings: Decision 1 inferred `"fed"` precision check, Option 2 phasing (`v14` timed / `v15` `date_only` / `v16` nullable `unknown_time`), fitting threshold (`analysis/fits.py:134` 29→30), `Store.restore_version` Undo reference bypass (`store.py:844`), pre-open backup leak (`backup.py:129`) + revised `diary_action:<opaque ID>` receipt namespace in `local_state`, edit routing, malformed legacy history (`items=[null]` `AttributeError` / `"full"`), and ADR-008 §4 span override precedence (`spans.py:85`). Verified 289 markdown links, 0 broken.
- **Checks not run and why:** Full `pytest -q engine` and Android Gradle checks were not rerun in this engine-only M02a pass (no Kotlin, schema, map, or data changes; last full runs in the preceding checkpoint passed 4,525 engine and 499 Android tests).
- **Exact next action:** Implement the next v13 bounded follow-up packet (**`Store.restore_version` changed-reference validation** + **malformed legacy `food` reader guards** + **`backup.snapshot(source=...)` newer-schema refusal** — no schema change).

**v13 Review B safeguards · verified (uncommitted) · 24 December 2026 · `main` at `23f5a94` (schema 13)**

- **Undo changed-reference guard (`Store.restore_version`):** [store.py](../engine/src/guna_engine/store/store.py) & [test_store.py](../engine/tests/test_store.py). Validates any changed `entry_ref` inside the `BEGIN IMMEDIATE` transaction before append (rejects missing, retracted, unconfirmed draft, wrong-kind, and `food_after.meal` `day_span` targets with `PayloadError`). Leaves unchanged refs (Decision 4) and watch-draft Undo intact. Reproduced 5 failures → `75 passed in 2.70s` (`test_store.py`, `test_morning_undo.py`, `test_food_variations.py`, `test_ref_kinds_and_dates.py`). Note: `Store.edit` still refuses non-link edits when an unchanged `food_after.meal` target was retracted (tracked as a follow-up).
- **Pre-open `backup.snapshot` schema guard:** [backup.py](../engine/src/guna_engine/backup.py) & [test_backup.py](../engine/tests/test_backup.py). Added `_check_source_version` raising `SchemaTooNewError` before copying on both `store` and `source` paths; preserves existing destination byte-for-byte, writes no temp files, and leaves v12/v13 sources unmigrated. Reproduced 2 failures → `17 passed in 6.35s` (`test_backup.py`, `test_decrypt_backup.py`). *(Protects future builds; already-installed v13 binaries lack this check until upgraded.)*
- **Malformed legacy `food` reader safeguards:** [quality_ledger.py](../engine/src/guna_engine/quality_ledger.py), [fits.py](../engine/src/guna_engine/analysis/fits.py), [exposures.py](../engine/src/guna_engine/exposures.py), [test_quality_ledger.py](../engine/tests/test_quality_ledger.py), [test_exposures.py](../engine/tests/test_exposures.py), [test_fits.py](../engine/tests/test_fits.py). Added `FOOD_PORTIONS = frozenset({"small", "usual", "large", "overfull"})`, `_is_valid_food_payload`, and `_is_valid_stomach_payload`; excludes malformed legacy rows (`items=[null]`, `{}`, non-list `items`, bogus/`None` `portion`) before interpretation without rewriting stored history, preserving valid manual rows and existing unit tests. Reproduced 26 failures → `127 passed in 273.57s` (`test_quality_ledger.py`, `test_exposures.py`, `test_fits.py`, including 29-use `tau.shali_rice` guard).
- **Consolidated verification:**
  - 15-file Review B suite (`test_store.py`, `test_bridge.py`, `test_ref_kinds_and_dates.py`, `test_intake_commit.py`, `test_food.py`, `test_food_variations.py`, `test_backup.py`, `test_export.py`, `test_incompatibility.py`, `test_exposures.py`, `test_quality_ledger.py`, `test_calendar_view.py`, `test_decrypt_export.py`, `test_decrypt_backup.py`, `test_morning_undo.py`): **`299 passed in 16.19s`**
  - `python -X utf8 -m ruff check engine` → **`All checks passed!`**
  - `python -X utf8 -m ruff format --check engine` → **`250 files already formatted`**
  - `python -X utf8 tools/build_recording_map.py --check` → **`Recording map and generated views are up to date.`**
  - `git diff --check` → exit `0` (CRLF notices only)
- **Checks not run and why:** Full `pytest -q engine` and Android Gradle tests were not rerun in this engine-only v13 safeguard pass (no Kotlin, schema, map, or data changes; previous full run passed 4,525 engine and 499 Android unit tests).
- **Exact next action:** Owner approval to execute revised [ADR-014](adr/014-sparse-meals-and-time-shapes.md) (**Option 2**: v14 timed sparse only, v15 `date_only`, `local_state` `diary_action:<opaque ID>` receipts), OR proceed with independent v13 work (**C2** private local search / `Store.edit` unchanged-retracted-`meal`-ref allowance).

### Review B retest

Independent check on the uncommitted v13 tree at `23f5a94`. The 15-file suite above passed again (299 tests in 13.55s). Separately, 9 selected tests in `test_fits.py` passed (26 deselected). The existing fit regression uses a bogus portion, leaving the omitted-key case uncovered. No full suite, Android build, personal database or device checks in this retest.

- With 29 complete meals, one legacy passive row with `{"items":["shali_rice"]}` raised uses to 30, unlocked eligibility for `tau.shali_rice` and produced dose 1.0. Explicit null left 29 uses and no dose.
- `check_sittings` raised `TypeError` on integer `items`. A null item with bogus portion still formed a sitting and accepted a new confirmed follow-up. Editing only effects after a valid meal was retracted still raised `PayloadError`.
- The [proposed receipt guards](adr/014-sparse-meals-and-time-shapes.md) allowed replacement in an isolated SQLite test. The app has no diary receipt writer yet. Prove immutability and rollback on disposable stores before migration approval.
- This supersedes the prior next action. Follow [M02b](recording-work-packets.md#m02b). No runtime or schema changes made during review.

**M02b & disposable receipt proof · verified (uncommitted) · 24 December 2026 · `main` at `23f5a94` (schema 13)**

- **M02b parts 1 & 2 (omitted `portion` & sittings):**
  - [quality_ledger.py](../engine/src/guna_engine/quality_ledger.py): `_is_valid_food_payload` now requires `"portion"` present, `str`, and in `FOOD_PORTIONS` (`"small"`, `"usual"`, `"large"`, `"overfull"`). Fixes the omitted-key gap across `analysis/fits.py`, `quality_ledger.py`, and `exposures.py` while keeping `exposures._is_valid_stomach_payload` separate so direct `stomach_reading({"items": ["shali_rice"]})` stays `(FED, True)`.
  - [incompatibility.py](../engine/src/guna_engine/incompatibility.py): `group_sittings` filters `e.kind == "food" and _is_valid_food_payload(e.payload)` before grouping (prevents `TypeError` on int `items`, stops `items=[null]`/missing/bogus rows from forming sittings or bridging `12:00` and `13:20` via `12:40`).
  - Tests in [test_fits.py](../engine/tests/test_fits.py), [test_quality_ledger.py](../engine/tests/test_quality_ledger.py), [test_exposures.py](../engine/tests/test_exposures.py), [test_incompatibility.py](../engine/tests/test_incompatibility.py).
  - Pre-fix failures: `18 failed, 130 passed` (`test_quality_ledger.py`, `test_exposures.py`, `test_incompatibility.py`) and `2 failed, 9 passed, 26 deselected` (`test_fits.py -k "legacy or missing_portion"`). Direct `check_sittings` probe on `items=123` raised `TypeError`.
  - Post-fix: `148 passed in 5.03s` and `11 passed, 26 deselected in 0.92s`.
  - Note: `exposures.py:308` (`_span_rows`) also uses `_is_valid_food_payload` for `day_span` food entries — revisit if sparse/timed `v14` food lands.
- **M02b part 3 (malformed `food_after.meal` target checks + narrow Decision 4):**
  - [store.py](../engine/src/guna_engine/store/store.py): Extracted `Store._check_entry_ref` shared by `_check_payload` and `restore_version`. Rejects `day_span` (unless `allow_span_meal_ref`), `target.source == "passive"`, and any `validate("food", target.payload)` `PayloadError` for new/changed `food_after.meal` links (including Undo). Renamed `keep_legacy_span_ref` → `keep_legacy_meal_ref` in `Store.edit` and passed `allow_retracted_meal_ref=keep_legacy_meal_ref` narrowly for unchanged retracted `meal` refs (never in `record`, `confirm_draft`, or `merge_draft`).
  - Tests in [test_store.py](../engine/tests/test_store.py) (4 malformed cases across `record`, `edit`, and `restore_version`; Decision 4 non-link edit preserving `expected_version`, `effects` validation, and non-revival; changing retracted A → retracted B refused). `test_ref_kinds_and_dates.py` and `test_food_variations.py` confirmed compatible with zero edits.
  - Pre-fix failures: `13 failed, 36 passed` in `test_store.py`. Post-fix: `115 passed in 5.63s` across 5 files.
- **Disposable receipt immutability & rollback proof (schema stays v13):**
  - Created [test_receipt_namespace_proof.py](../engine/tests/test_receipt_namespace_proof.py) testing the proposed `local_state` `diary_action:` exact-prefix (`substr(key, 1, 13) = 'diary_action:'`) 3-trigger guard on disposable v13 stores under **both `PRAGMA recursive_triggers = 0` and `= 1`**:
    - Reproduces that UPDATE/DELETE-only triggers leave an `INSERT OR REPLACE` gap when `recursive_triggers=0`.
    - Proves all 12 cases pass with the 3 triggers: initial insert, duplicate `INSERT`, `INSERT OR REPLACE` / `REPLACE INTO`, `ON CONFLICT DO UPDATE`, `UPDATE`, `DELETE`, rename out of namespace, rename into namespace, `LIKE` wildcard control (`diaryXaction:act-1`), unrelated keys (`db_id`, `diary_action_secret`, `other_key`) writable/updatable/deletable, transactional rollback removing both entry and receipt, and real `backup.snapshot` / `export.dump` / `backup.restore` sanitization.
    - **No technical blocker for ADR-014:** `backup._clear_local_only()` (`backup.py:72-86`) drops triggers on the copy, deletes rows, recreates all 3 triggers, and runs `VACUUM`. Zero receipt/secret marker bytes leaked (raw `b"diary_action:"` appears only as the quoted DDL literal `b"'diary_action:'"` in `sqlite_master`). `export.dump()` omits receipts and secret; `backup.restore()` rotates `db_id` and preserves all 3 triggers.
  - Result: **`8 passed in 1.07s`**.
- **Full verification run (once after all fixes):**
  - `python -X utf8 tools/build_recording_map.py --check` → **`Recording map and generated views are up to date.`**
  - `python -X utf8 -m ruff check engine` → **`All checks passed!`**
  - `python -X utf8 -m ruff format --check engine` → **`251 files already formatted`**
  - `git diff --check` → exit `0` (CRLF notices only)
  - 16-file Review B suite + receipt proof → **`339 passed in 22.40s`**
  - `python -X utf8 -m pytest -q engine/tests/test_fits.py -k "legacy or missing_portion"` → **`11 passed, 26 deselected in 0.74s`**
  - `python -X utf8 -m pytest -q engine` → **`4619 passed in 582.09s (0:09:42)`**
- **Checks not run and why:** Android Gradle tests/build were not rerun in this engine-only pass (no Kotlin, schema, or data changes; previous run passed 499 Android unit tests / 53 suites, `:app:assembleDebug`, and `:app:checkDebugNoInternet`). Personal trials and physical-device checks remain deferred until feature completion.
- **Remaining blockers to ADR-014 approval:** No technical blocker remains on the `local_state` receipt design. Execution awaits explicit owner approval of revised [ADR-014](adr/014-sparse-meals-and-time-shapes.md) (**Option 2**: `v13 → v14` timed sparse writes only, separate `v15` for `date_only`), confirmation of ADR-008 §4 span override precedence for timed sparse singles (`spans.py:85`), and (separately for Phase 3 / `v16`) hard-rule-4 nullable occurrence bounds for `unknown_time` and M7 uncertain-link storage.
- **Exact next action:** Owner decision on [ADR-014](adr/014-sparse-meals-and-time-shapes.md) (`v14` timed sparse writes), **or** proceed with independent v13 work (**C2** private local diary search).

**ADR-014 Option 2, Phase 1 (`v14` timed sparse meals: M02–M05) & C2 · verified (uncommitted) · 24 December 2026 · `main` at `23f5a94` (schema 14)**

- **Owner approval applied (24 Dec 2026):** ADR-014 Option 2, Phase 1 (`v13 → v14` migration, timed sparse `food` writes only, three-trigger `local_state` `diary_action:` receipt design, ADR-008 §4 override precedence preserved for timed singles). Updated [ADR-014](adr/014-sparse-meals-and-time-shapes.md) status to mark Phase 1 approved while keeping `v15` `date_only` and `v16` `unknown_time`/uncertain-link decisions separate/proposed.
- **M02 (Engine & storage `v14`):**
  - Schema: [schema.py](../engine/src/guna_engine/store/schema.py) (`_V14`, `SCHEMA_VERSION = 14`, `time_shape`/`time_meta`, 3 exact-prefix `substr(key, 1, 13) = 'diary_action:'` triggers on `local_state`, `TIME_SHAPES`, `DIARY_ACTION_PREFIX`, `DIARY_ACTION_SECRET_KEY`).
  - Store/Kinds/Bridge: [common.py](../engine/src/guna_engine/store/common.py) (`DiaryConflictError`), [__init__.py](../engine/src/guna_engine/store/__init__.py), [kinds.py](../engine/src/guna_engine/kinds.py) (`validate_sparse_food`; `validate`/`entry_kinds.json`/`public_extraction_schema.json` unchanged), [store.py](../engine/src/guna_engine/store/store.py) (`Entry.time_shape`/`time_meta`, fail-closed `time_shape = 'instant'` in `current`/`drafts`/`live_by_external_ref`, guarded `edit`/`restore_version`, `save_manual_meal`, `retract_meal`, `diary_action`, `put_diary_action`, distinct `diary_action_secret`, mandatory `instance` before receipt lookup, tombstone-safe replay), [bridge.py](../engine/src/guna_engine/bridge.py) (`diary.save_meal`, `diary.retract_meal`, `time_shape`/`time_meta` in `entry_json`), [bridge.md](../engine/docs/bridge.md).
  - Readers & compatibility: [exposures.py](../engine/src/guna_engine/exposures.py) (Decision 1 `_is_eligible_for_stomach`: exact, confirmed, non-retracted, `time_shape='instant'`, non-passive; `09:00–13:00` `part_of_day` at `10:00` → unknown; exact `09:00` manual sparse → `("fed", True)`; explicit user report wins; `_span_rows` L308 keeps strict `_is_valid_food_payload`), [habituation.py](../engine/src/guna_engine/habituation.py) (`taste_habit` skips unnamed sparse meals), [pairs.py](../engine/src/guna_engine/analysis/pairs.py) & [monthly.py](../engine/src/guna_engine/analysis/monthly.py) (`_meal_outcomes(view, now)` bounds by `now` and filters live valid meals).
  - Tests: [test_migration_v14.py](../engine/tests/test_migration_v14.py) (new: `v9–v13 → v14`, rollback, `v14`/`v15` downgrade refusal incl. pre-open `backup.snapshot` preserving existing dest, `export`/`backup`/`restore`, `variations.version=2`, `public_extraction_schema.json` SHA-256 `9BA331690927` unchanged), [test_diary_meals.py](../engine/tests/test_diary_meals.py) (new: M1 timed, M2, M8, M9, Decision 1, sittings 12:00/12:40/13:20, ledger `NO_FOOD_FACTOR`, `taste_habit`, `effect_checks`, `pairs`, strict `food_after.meal` refusal, fit threshold `29→30→29`, ADR-008 §4 span override across `span_days`+`exposures`+`calendar_view`), [test_receipt_namespace_proof.py](../engine/tests/test_receipt_namespace_proof.py) (preserved genuine `v13` fixture `MIGRATIONS[:13]` + verified actual migrated `v14` triggers). Updated current-version checks in `test_analysis_store.py`, `test_migration_v11.py`, `test_migration_v12.py`, `test_passive_reconcile_v13.py`, `test_day_span_store.py`.
  - Pre-fix M02 failures: `15 failed, 1 passed, 1 error` → post-fix `test_migration_v14.py`, `test_diary_meals.py`, `test_receipt_namespace_proof.py` `25 passed in 3.31s`.
- **M03 (Android Today `"I ate now"` & pending action recovery):** [PendingDiaryActionStore.kt](../app/src/main/kotlin/app/guna/tracker/entry/PendingDiaryActionStore.kt) (new), [GunaApp.kt](../app/src/main/kotlin/app/guna/tracker/GunaApp.kt), [AppScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt), [TodayViewModel.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt), [TodayScreen.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt), [TodayViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/today/TodayViewModelTest.kt), [PendingDiaryActionStoreTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/PendingDiaryActionStoreTest.kt) (new). Double-tap guard, private pre-dispatch persistence, retry reuse, restored `db_id` fails closed without retagging, `"Undo"` calls `diary.retract_meal`, `TodayDraft` scratch untouched.
- **M04 (Android shared parser, duplicate check, serving keys, Recap `action_id`):** [Food.kt](../app/src/main/kotlin/app/guna/tracker/entry/Food.kt) (`parseFoodItems`, `hasAmbiguousFoodSeparator`, `addFoodItems`, `moveFoodItem`), [Form.kt](../app/src/main/kotlin/app/guna/tracker/entry/Form.kt), [FormViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt) (`expected_version` on all edits, `diary.save_meal` routing for confirmed manual `food`, `store.edit` fallback), [RecapViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/RecapViewModel.kt) (ordered `List<String>` `findDuplicates`, per-row stable `action_id`, partial-save retry), [FoodFields.kt](../app/src/main/kotlin/app/guna/tracker/ui/FoodFields.kt) (`"Keep as one"` preview), [FoodTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/FoodTest.kt), [FormTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/FormTest.kt), [RecapViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/RecapViewModelTest.kt) (new).
- **M05 (Android meal detail & link guards):** [DetailViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/DetailViewModel.kt) (`fixMealRef` sends `expected_version` and validates target in `mealChoices`, `retract` routes confirmed manual `food` through `diary.retract_meal`, Decision 4 unavailable labels), [DetailScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/DetailScreen.kt) (no active backlink on retracted ref, hides `"How did it sit?"` on sparse/invalid `food`, renders `sparseFoodLabel`), [DetailViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/DetailViewModelTest.kt) (new).
- **C2 (Engine private local diary search, independent, no schema change):** [diary_search.py](../engine/src/guna_engine/diary_search.py) (new, stdlib-only), [bridge.py](../engine/src/guna_engine/bridge.py) (`diary.search`), [bridge.md](../engine/docs/bridge.md), [test_diary_search.py](../engine/tests/test_diary_search.py) (new). Privacy filtering before matching/snippets/counts/`input_report`, `occurred` vs `logged_at`/`recently_changed`, sparse food snippet, fail-closed non-instant exclusion. `41 passed in 4.42s` (`test_diary_search.py` + `test_bridge.py`).
- **Verification results:**
  - `python -X utf8 tools/build_recording_map.py --check` → **`Recording map and generated views are up to date.`**
  - `python -X utf8 -m ruff check engine` → **`All checks passed!`**
  - `python -X utf8 -m ruff format --check engine` → **`255 files already formatted`**
  - `git diff --check` → exit `0` (CRLF notices only)
  - Full `python -X utf8 -m pytest -q engine` → **`30 failed, 4621 passed in 725.40s (0:12:05)`** (29 from `monthly.py:360` missing `now` on `pairs._meal_outcomes(view)`, 1 from `test_day_span_store.py:252` hardcoded `== 13`). After fixing both: targeted 5-file rerun (`test_day_span_store.py`, `test_effect_forecasts.py`, `test_fits.py`, `test_monthly.py`, `test_runner.py`) → **`138 passed in 386.20s (0:06:26)`** (full 12-min suite not re-run whole after those 2 one-line fixes).
  - Android Gradle 8.11.1 (`--offline --no-daemon`, JDK 17):
    - First run: `:app:assembleDebug` + `:app:checkDebugNoInternet` **PASSED**; `:app:testDebugUnitTest` `522/533` (11 failures from missing `"engine.info"` stub in `FoodTest.kt` and `"store.current"` stub in `DetailViewModelTest.kt`, causing `UncaughtExceptionsBeforeTest` in `EffectCheckTest` and `HealthCollectorTest`).
    - After adding both test stubs: `:app:testDebugUnitTest` → **`BUILD SUCCESSFUL in 4m 41s`** — **56 suites, 533 tests, 0 failures, 0 errors, 0 skipped**.
- **Checks not run and why:** Full 12-minute engine suite was not re-run a second time after the 2 one-line fixes (`monthly.py:360`, `test_day_span_store.py:252`); the 5 affected files all passed (138/138). Physical-device checks (TalkBack, real IME keyboard insets, large text, cold start, Watch8/Health Connect sync, on-device backup/restore) and personal DB upgrade remain deferred until feature completion per owner direction. CI uses Gradle 8.14.3.
- **Explicit partial/deferred status:** **M1 remains partial** (past-day `date_only` gated on Phase 2 `v15`). **M7 uncertain candidate links** and **`unknown_time` nullable bounds** remain gated on Phase 3 (`v16` / hard-rule-4 owner decision). C2 Android search screen UI not started yet.
- **Exact next action:** Independent **Review C** of Phase 1 (`M02–M05`, `v14`) + `C2` engine, then owner decision on **Phase 2 (`v15` `date_only`)** (and separately **Phase 3 (`v16`)**).

**Review C corrective packets 1–4 · verified (uncommitted) · 24 December 2026 · `main` at `23f5a94` (schema 14)**

- **Packet 1 — Recovery, Undo, durable pending commands & load-time instance binding:**
  - [PendingDiaryActionStore.kt](../app/src/main/kotlin/app/guna/tracker/entry/PendingDiaryActionStore.kt): `save(...)` returns `Boolean` (synchronous `.commit()` check; `MemoryPendingDiaryActionStore(failSaves)`), plus `payloadJson`, `clearVariations`, and `backfilled` persisted privately.
  - [TodayViewModel.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt) & [TodayScreen.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt): `SavedMeal` carries `currentVersion` and `canUndo`. On `retracted == true` replay, clears pending and shows `"That earlier meal was already removed."` (no Undo, no `"Meal saved"`). On `currentVersion != originalVersion`, hides Undo (`canUndo = false`, keeps `"Add details"`). Aborts dispatch when `save(...)` returns `false`. Surfaces pending `"ate_now"` tap with `"Discard"` (`hasPendingAteNow`, `pendingAteNowAt`, `discardPendingAteNow()`).
  - [RecapViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/RecapViewModel.kt): Dropped in-memory maps; persists full command per row under `"recap_row_${row.id}"`, recovers across new ViewModel instances, aborts on `save(...) == false`, fails safely when `engine.info`/`db_id` is missing (zero `store.record` fallback), handles `retracted == true` & `stale_instance`, clears only succeeded/removed rows.
  - [DetailViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/DetailViewModel.kt): Binds `reviewedInstance` at `load()`, persists stable retract `action_id` under `"retract_${entryId}_v${version}"`, aborts on `save(...) == false`, fails safely when `reviewedInstance` is missing (zero `store.retract` fallback for confirmed manual `food`), invalidates screen on `stale_instance` / changed `db_id` on `fixMealRef`. Wired `pendingDiaryActions` in [AppScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt).
  - [FormViewModel.kt](../app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt): Binds `reviewedInstance` at `load()`, persists full command under `"edit_${entryId}_v${version}"`, recovers across new ViewModels, aborts on `save(...) == false`, fails safely when `reviewedInstance` is missing (zero `store.edit` fallback for confirmed manual `food`), keeps unsaved edits on conflict/`stale_instance`.
  - Tests: [PendingDiaryActionStoreTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/PendingDiaryActionStoreTest.kt), [TodayViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/today/TodayViewModelTest.kt), [RecapViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/RecapViewModelTest.kt), [DetailViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/DetailViewModelTest.kt), [FoodTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/FoodTest.kt), [EffectCheckTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/EffectCheckTest.kt).
- **Packet 2 — Linked privacy, safe per-kind projections, pungency aliases & half-open day boundaries:**
  - [diary_search.py](../engine/src/guna_engine/diary_search.py), [bridge.py](../engine/src/guna_engine/bridge.py) (`diary.search`), [bridge.md](../engine/docs/bridge.md), [test_diary_search.py](../engine/tests/test_diary_search.py). Replaced recursive dumps with explicit per-kind allowlists (no raw `meal`/`exposure`/`external_ref`/`item_keys`, no unsupported `food.note`, unknown kinds metadata-only); zero cross-link leaks in both directions (excluded parent `food` + visible `food_after` returns 0 hits on parent ID); reuses `food_variations.meal_observations` for pungency serving annotations and aliases (`"more spicy"`, `"spicier"`, `"less spicy"`, `"usual spice"`, `"spicy"`, `"pungency"`); added `half_open`, `day`, and `rollover_hour` using `logical_day_bounds`. `47 passed in 3.75s` (`test_diary_search.py` + `test_bridge.py`).
- **Packet 3 — Meal precision rules & `food.recent_meals` malformed filter:**
  - [fits.py](../engine/src/guna_engine/analysis/fits.py) (`_uses`), [exposures.py](../engine/src/guna_engine/exposures.py) (`exposures` food window), [incompatibility.py](../engine/src/guna_engine/incompatibility.py) (`group_sittings`), [pairs.py](../engine/src/guna_engine/analysis/pairs.py) (`_meal_outcomes`, `_sittings`), [quality_ledger.py](../engine/src/guna_engine/quality_ledger.py) (`_counted`, `_in_report_window`, `_report` for `kind == "food"`): require `precision == "exact"` and `time_shape == "instant"` before counting/grouping/outcomes (imprecise reports stay in diary; ADR-008 spans preserved).
  - [food.py](../engine/src/guna_engine/food.py) (`recent_meals`): excludes passive, malformed (`items=["Bad", null]`, `portion="bogus"`), sparse, non-`instant`, and `day_span` rows via `_is_valid_food_payload` while preserving valid repeated names and raw history.
  - Tests: [test_fits.py](../engine/tests/test_fits.py), [test_exposures.py](../engine/tests/test_exposures.py), [test_incompatibility.py](../engine/tests/test_incompatibility.py) (updated `test_overlapping_part_of_day_entries_have_no_order`), [test_quality_ledger.py](../engine/tests/test_quality_ledger.py), [test_food.py](../engine/tests/test_food.py). Fixed test setup in `test_fits.py` (pre-insert `MAX(logged_at)` cutoff) and `test_food.py` (raw SQL seed for legacy passive row + midnight `day_span` bounds).
- **Packet 4 — Android sparse manual meal editing, serving reorder, Recap preview & C2 private diary search screen:**
  - [Form.kt](../app/src/main/kotlin/app/guna/tracker/entry/Form.kt) (`allowSparseFood = true` only for confirmed manual non-`day_span` `food` edits; generic new `Form("food")` stays strict), [FoodFields.kt](../app/src/main/kotlin/app/guna/tracker/ui/FoodFields.kt) (`Move up`/`Move down` 48 dp buttons wired to `model.moveFoodItem`), [RecapScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/RecapScreen.kt) (multi-line input, parsed preview, `"Keep as one"`/`"Split items"` toggle chip).
  - [DiarySearchViewModel.kt](../app/src/main/kotlin/app/guna/tracker/search/DiarySearchViewModel.kt) (new) & [DiarySearchScreen.kt](../app/src/main/kotlin/app/guna/tracker/search/DiarySearchScreen.kt) (new), wired as `Screen.DiarySearch` in [AppScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt) and `"Search diary"` in [MoreScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/MoreScreen.kt). Separate from Guide; preserves query/sort/filters/dayFilter/scroll on return; immediately invalidates cached private results on `privateMode`/`excludeKinds`/`db_id` change; calm empty/hidden/stale/error states; `>= 48.dp` targets with `FlowRow` wrapping for 360 dp/large text.
  - Tests: [FormTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/FormTest.kt) (fixed `food.min_fields = 0` & typed `FieldType.NUMBER` field assertions), [FoodTest.kt](../app/src/test/kotlin/app/guna/tracker/entry/FoodTest.kt) (updated 3 Recap assertions to `diary.save_meal`), [DiarySearchViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/search/DiarySearchViewModelTest.kt) (new).
- **Exit verification results:**
  - `python -X utf8 -m ruff check engine` → **`All checks passed!`**
  - `python -X utf8 -m ruff format --check engine` → **`255 files already formatted`**
  - `python -X utf8 tools/build_recording_map.py --check` → **`Recording map and generated views are up to date.`**
  - `git diff --check` → exit `0` (CRLF notices only)
  - Full `python -X utf8 -m pytest -q engine` → **`4663 passed in 517.44s (0:08:37)`** (0 failures, 0 errors!)
  - Android Gradle 8.11.1 (`--offline --no-daemon`, JDK 17):
    - `:app:assembleDebug` + `:app:checkDebugNoInternet` → **PASSED** (`BUILD` ran alongside full tests; 559/564 passed on first run before updating 3 `FoodTest` Recap checks and 2 `FormTest` assertions).
    - Full `:app:testDebugUnitTest` after `FoodTest` fixes → **563/564 passed** (only `FormTest.sparseManualFoodEditAllowsEmptyOrItemsOnlyWithoutInventingPortion` failed on segmented `hunger_before`).
    - Targeted `:app:testDebugUnitTest --tests app.guna.tracker.entry.FormTest` after switching to typed `FieldType.NUMBER` → **`20/20 passed`, `BUILD SUCCESSFUL in 2m 41s`** (**564/564 unique Android tests passing**; full Android suite was not re-run whole solely for that 1 test fix).
- **Deferred hardware/device checks & remaining owner gates:** Real Android process death, TalkBack/accessibility previews, IME keyboard insets, 360 dp/large-text rendered inspection, cold start, Watch8/Health Connect live sync, Glance widget, on-device encrypted backup/restore, and personal DB upgrade remain deferred until feature completion. **v15 `date_only`** (incl. ADR-008 date-only precedence & `backup.inspect` preview) and **v16 `unknown_time`/M7 uncertain links** remain separate pending owner decisions. **M1 stays partial** until `v15`.
- **Exact next action:** Focused **Review C re-verification** of this uncommitted `v14` tree.

**Review C remaining corrections (React v14 rewrite) · verification pending · 24 December 2026 · schema 14**

- **Base branch and scope:** React + Vite + TypeScript offline rewrite (`localStorage`, schema v14; zero network, no schema migration, no personal data, no commits/pushes). Preserves v14 invariants: unknown ≠ zero, append-only version history, `diary_action:<actionId>` idempotent receipts, separate private `guna.pending_diary_actions.v1` store excluded from backups, strict privacy filtering before matching/snippets, exact-interval sleep & meal rules.
- **Changed files (React rewrite + Review C fixes):**
  - Core: `src/types/guna.ts`, `src/lib/time.ts`, `src/lib/catalogue.ts`, `src/lib/store.ts`, `src/lib/useGuna.tsx`, `src/App.tsx`, `src/main.tsx`.
  - Views: `src/components/Ui.tsx`, `src/components/Layout.tsx`, `src/components/TodayView.tsx`, `src/components/DiarySearchView.tsx`, `src/components/RecapView.tsx`, `src/components/EntryFormView.tsx`, `src/components/DetailView.tsx`, `src/components/DraftsView.tsx`, `src/components/CalendarView.tsx`, `src/components/PulseView.tsx`, `src/components/PatternsView.tsx`, `src/components/HabitsView.tsx`, `src/components/GuideView.tsx`, `src/components/MoreView.tsx`, `src/components/SettingsView.tsx`, `src/components/SecondaryViews.tsx`.
  - Hand-off: `docs/recording-handoff.md`.
- **Both Review C corrections completed:**
  1. **Diary Search return refresh (`DiarySearchView.tsx` + `useGuna.tsx`):** Single initial query via `didInitialMountRef`, automatic refresh when returning from Detail/History (`searchReturnToken` and `revision`), monotonic `requestSeqRef` stale-response guard, preserved query/sort/filters/day/scroll, immediate preview clearing on `privateMode`/`excludeKinds`/stale DB instance, and explicit reload prompt without silent rebinding.
  2. **Recap recovery independent of row position (`RecapView.tsx` + `PendingDiaryActionStore`):** Stable `rowKey` + persistent `actionId` per row (never array index), automatic recovery banner from `pendingDiaryActionStore.loadRecapPending()` without retyping, `"Resume saved attempt"` / `"Save as new repeat"` / `"Dismiss"`, changed-DB safety, separator ambiguity preview (`"Keep as one"` / `"Split items"`), duplicate detection, future-time guard, and sequential partial-save handling.
- **Next independent UI work packets (no schema change — stay on v14):**
  - **E1 (`bowel`, `body_signs`):** Short path for gas alone / mixed movement / relief, plus clearer detail check.
  - **E2 (`mood_moment`, `phase_rating`, `mind`, `low_signs`):** Energy-alone & independent check-in ergonomics.
  - **E3 (`exercise`, `measure_log`):** Habit-linked walks & skipped vs unreported polish.
  - **E4 (`ac_fan`, `fresh_air`, `daylight`, `stay`, `season_mark`):** Intermittent use & comfort independence.
  - **E5–E7 (`substance`, `effect_check`, `company`, `laughing`, `cravings`, `libido`, `sexual_activity`, `note`, `hunch`, `hunch_outcome`):** Private recall & non-forced optional fields.
  - **D2a read-only comparison UI polish:** Side-by-side watch/draft inspection (pure read-only stays v14-safe).
  - **Intake disabled preview UI (F):** Expanded synthetic-only review walkthrough (strictly off by default).
- **Schema-gated (NOT v14-safe — held for owner decision):**
  - **Phase 2 (`v15`):** `date_only` meals (M1 past-day completion) & ADR-008 date-only precedence.
  - **Phase 3 (`v16`):** Nullable `unknown_time` occurrence bounds & M7 uncertain-link storage (`entry_links`).
- **Checks not run and why:** Android Gradle tests, Health Connect/Watch sync, background workers, encrypted Android backup, personal trials, and physical-device checks are out of scope for the browser rewrite. TypeScript/Vite build + lint verification runs next.

### Copy for the next checkpoint

```text
Packet and status (in progress / verification pending / verified / blocked)
Base branch and revision
Changed files including untracked files
Reproduction and failing assertion
Behavior changed or work still in progress
Commands and actual results
Checks not run and why
Remaining decision or regression risk
Next packet or exact next action
```
