# Guna recording review

**23 December 2026 · main at `23f5a94` plus the uncommitted files in the handoff**

**Recommendation — keep the pairing fix. Revise the sleep and sparse meal plans before release.** The current patch meets its narrow goals. The highest risks are existing write paths that can confirm a different record from the one the user reviewed, and readers that interpret missing details as observations.

## What passed

- **H01, H02a and H03d are acceptable within scope.** I ran the current baseline tests with HEAD's [baselines.py](../engine/src/guna_engine/baselines.py#L133) loaded in memory. Seven failed and six passed. All 13 pass with the working copy. The eight-hour night retains its 4/5 when a later nap is rated 1/5. A longer unrated interval borrows neither quality nor wakes. A historical view retained 4/5 after the live rating was cleared.
- I reran S1–S12. The split night still totals eight hours for forecasting and seven for the longest-night reader. [The new interval predicate](../engine/src/guna_engine/sleep_time.py#L19) has no production callers yet. It intentionally leaves confirmation and nap eligibility to each caller.
- Python 3.13.12 passed **4,437 engine tests**, Ruff lint and formatting, recording-map parity and `git diff --check`. The Android debug build, merged-manifest network permission check and **454 Android unit tests** passed with cached Gradle 8.11.1 and JDK 17. CI uses Gradle 8.14.3. No device installation, personal data, live watch sync, TalkBack or on-device backup tests were involved.

## Highest-priority findings

### 1. Save morning can confirm a hidden nap

[TodayScreen.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt#L153) offers Save before Reveal. [TodayViewModel.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt#L266) selects the last draft to end that day. [Saving](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt#L516) reads the latest version and can confirm it or edit an already confirmed record. A 07:00 night followed by a 14:00 nap sends the morning rating to the nap. This is visible in the code and is already identified in D1.

**Revise D1a.** Default to a standalone rating and leave both drafts untouched. The proposed [reload rule](recording-plan-c1-d1.md#L343) also needs refinement. Any rated sleep, even an unrelated nap, could hide an unsaved morning rating. Use the saved action's identity when available. Preserve ambiguous scratch for review. On resume, derive both the target night and the saved state from the draft's logical day.

**Regression test** — save without revealing either draft. Assert one standalone write and zero edits or confirmations. Restart with a separately rated nap and an unfinished morning draft. The draft must remain recoverable. Repeat across rollover with today's morning already saved.

### 2. Use these wake times can write a stale proposal

[SleepNightViewModel.kt](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNightViewModel.kt#L68) confirms by ID, fetches history and then edits without an expected version. [The response](../engine/src/guna_engine/sleep_bouts.py#L278) lacks the displayed version. In a synthetic store I generated a 02:00 wake proposal on an exact draft, changed the same bounds to approximate, then replayed the screen's sequence. The store confirmed the replacement and saved the old bout on version 4. A later edit failure can also leave the draft confirmed.

**Revise H04.** Return the displayed version. Use it in a single guarded edit or [draft confirmation with the merged payload](../engine/src/guna_engine/store/store.py#L759). Preserve other fields from the reviewed version. Test replacement between display and tap, changed bounds, and a failed write. Expect a conflict or validation error with no extra version and no confirmation. An old response missing version or interval eligibility should be read-only.

### 3. A generic food write can skip validation

[Store._check_payload](../engine/src/guna_engine/store/store.py#L489) exempts every row labelled passive. [Store.record](../engine/src/guna_engine/store/store.py#L594) accepts that source for food and marks the row confirmed. With a synthetic exact occurrence, the local JSON bridge accepted both an empty food payload and a follow-up referring to a nonexistent meal. Manual, draft and import controls were rejected. This is a local contract defect. I found no evidence of a remote path.

**Revise M00 and ADR-014.** Enforce supported source and kind combinations on generic recording and edits, keeping valid collector paths intact. Test all four sources for both invalid payloads and require zero new rows. Existing malformed records must remain readable without gaining any inferred portion or ingredient.

## Review A — sleep

| Decision | Verdict and resolving check |
|---|---|
| A1 · Pulse | **Acceptable with paired UI.** Use one winner and ordered separate reports with stable IDs. In S4 alone, distinguish the saved report from missing interval coverage. A seven-day report of no sleep logged is misleading. Verify S5 and S10 with different sources and after edit, retraction and historical replay. |
| A2 · Approximate times | **Revise the estimate rule.** All approximate bounds stay out of precise calculations. A manual source plus width does not prove writer intent in v13. Show approximate endpoints for unresolved long tuples. Reserve elapsed estimates for a known from–to choice. Keep an exact 30-minute interval valid. |
| A3 · Naps | **Acceptable.** Keep confirmed exact naps in the grid, HR tags and their own detail. Exclude explicit naps from main-night metrics and spreads. A nine-hour nap currently beats a six-hour night in Pulse. Require six hours and a separate nap. Leave missing nap flags unspecified. |
| A4 · Missing interval | **Revise** as in finding 2. Short-circuit before heartbeat, signal and watch lookups. Keep the report, set `interval_available=false`, `reason=interval_unknown`, null phone counts and minutes, and empty comparisons. Use zero interval coverage for the reported point. Keep numeric `unknown_hours=0.0` for the separate missing interval reason to fit [InputReport](../engine/src/guna_engine/coverage.py#L269). No range was evaluated. Never render this as observed zero wake time. |
| A5 · Compatibility | **Acceptable for bundled releases.** Pair H02b with H05a and H04a with H04b. Test missing keys, malformed responses and unknown statuses. Without the new Pulse UI an independent rating disappears from the main row with no separate row to open. |
| A6 · Day grouping | **Align Night HR with Pulse.** At rollover 3, a 02:59 UTC end landed on March 7 in Pulse and March 8 in [state.night_hr](../engine/src/guna_engine/bridge.py#L1030). Both agreed at 03:00 and with rollover 0. Pass the same validated zone and configured rollover. Retain civil days for Regularity. |

**Boundary tests for H03.** Seven approximate points produced seven known days, six pairs and a regularity score of 100. Require zero known days and no score. A single 23:00–00:00 exact sleep produced two known days and one pair. Remove the unconditional end date in [regularity.py](../engine/src/guna_engine/regularity.py#L111) and use the same half-open overlap for `_touches`. Keep end-day assignment for timing spreads separate. A 05:00–05:15 HR query with sleep ending at 05:00 yielded a null tag but 100% sleep coverage. [HR tags](../engine/src/guna_engine/hr_tags.py#L128) must check positive overlap as well as precision before reporting sources.

**Calendar and scoring.** At rollover 3, the March 8 01:30 draft was counted on March 7 in the month view and returned on March 8 in detail. Apply the same rollover in [both reads](../engine/src/guna_engine/calendar_view.py#L73). For C1 use exact intervals only, one occurrence and a separate continuation link on subsequent overlapping days. Keep a 03:00 boundary end off the new day. Separately review [quality ledger](../engine/src/guna_engine/quality_ledger.py#L240) scoring. A zero-duration nap still generated a positive day-sleep contribution. Distinguish missing timing from an unreadable zone. Preserve reported wake counts and historical ratings.

## Review B — sparse meals

**Revise before enabling writes.** Retain one food identity. Keep sparse writes deliberate and manual. Close finding 3 and these gaps in [ADR-014](adr/014-sparse-meals-and-time-shapes.md#L394).

1. **Protect Phase 1 from Phase 2 databases.** Both phases use v14, but the plan defers filtering until Phase 2. A Phase 1 reader could accept a Phase 2 snapshot and treat a date envelope as an event. Implement default exclusion and safe history/detail handling in the first v14 build or bump the schema again before dated writes. Test a newer snapshot on the immediately preceding build as well as on v13.
2. **Cover the restore preview.** With the proposed SQL in a disposable database, a date-only meal returned 03:00 as [the newest entry](../engine/src/guna_engine/backup.py#L191), which [Android formats as a clock time](../app/src/main/kotlin/app/guna/tracker/backup/BackupSection.kt#L134). The unfiltered stomach reader inferred `fed` at 04:00. Preserve the selected date in preview and Calendar even after a zone or rollover change. Test dated-only and mixed snapshots. A missing instant must not become “No entries.” Use one half-open envelope convention throughout.
3. **Filter before grouping food for analysis.** An empty confirmed meal increased [ledger confidence](../engine/src/guna_engine/quality_ledger.py#L498) from 0.5 to 1.0 and produced 19 clear pair verdicts and 15 clear taste-clash verdicts. An unportioned item got dose 1.0. A blank meal at 12:40 also joined 12:00 and 13:20 meals into one [sitting](../engine/src/guna_engine/incompatibility.py#L74). Dropping only empty groups afterward cannot undo that join. Test invariance of named groups, verdicts, linked outcomes and denominators when inserting the blank row. Keep it visible in the diary.
4. **Keep retry and edit semantics explicit.** Require instance, action ID, and reviewed version for edits. Use separate local receipts. A repeated action after edit or retraction must return the original acknowledgment and current state without rewriting history. Require the original instance before replay. Route eligible manual meal edits through the guarded diary operation. Preserve provenance and strict validation for other sources. Allow non-link corrections on an existing orphaned follow-up only if its reference is unchanged. Reject new invalid links.

An explicitly timed, confirmed eating event can support the existing inferred `fed` label with degree unknown. A date alone cannot. Keep unnamed meals out of item comparisons even with a follow-up. Verify repeated servings by key after reorder and explicit removal. [StoreView.history](../engine/src/guna_engine/store/store.py#L374) already applies the historical cutoff, so the proposed switch to a private method for that reason is unnecessary.

**Verification limits.** I applied the proposed SQL and local-only table list in an isolated Python process, using synthetic rows. Export retained the date shape and excluded receipts, a snapshot omitted the test receipt bytes, restore rotated the instance, and the v13 backup checker refused v14. The proposed diary operations, actual upgrade paths, Android encrypted round trips and physical-device behavior remain unverified. Unknown occurrence times and uncertain-link storage remain owner decisions. No approvals were granted or project files edited.
