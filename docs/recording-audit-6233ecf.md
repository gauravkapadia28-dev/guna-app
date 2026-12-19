# Recording audit brief for DeepSeek

## Assignment

Act as an independent reviewer. Decide whether the current recording build is safe for a personal trial, what must change before W2-3, and whether the data contracts are ready for the W3 schema migration. Give three separate verdicts. This is a review pass. Do not implement fixes, migrate a real database, commit, push, open issues, or proceed to the next work item.

Review the full seven-commit range **5983a2c..6233ecf** (74 files), including earlier work and changed tests. The target is local and may be absent from the remote. Verify both commits and ancestry with Git. If HEAD differs, use an isolated checkout at the target for execution. If unavailable, report the missing revision rather than reviewing a different build. Preserve the original working tree. Use synthetic data, throwaway databases and local test doubles only. No external inference calls, accounts, device data, personal files, logs, keys or uploads. Inspect only tracked project inputs and synthetic outputs.

Read [plan](recording-and-intake-plan.md), [status](recording-and-intake-status.md), [rules](../CLAUDE.md), [queue](queue.md) and relevant ADRs. Use the status table as claims to verify. Distinguish regressions, pre-existing defects, documented pending work and future design risks. A pending UI is not itself a bug. A shipped path that corrupts a new record is. The following are hypotheses to test, not findings to repeat.

## Method

1. Record exact revisions, clean/dirty state, tool versions and changed paths. Start with hand-written code and prior test expectations. Inspect generated material via generator, reproducibility check and representative samples. Check every changed/deleted assertion against the original requirement. Flag tests that only mirror implementation or use fakes that disagree with the real bridge.
2. Run the checks below on the unmodified target. Then run focused probes in disposable copies. Use the real store and bridge for persistence cases. Cross-check at least one Kotlin-produced payload against Python validation. For a suspected regression, repeat on the base when compatible. Preserve minimal failing examples and exact commands in the report. Never change expectations just to obtain a pass.
3. Work through passes A–E in order. For short context windows keep one compact local evidence log with case ID, outcome, path/line and next step. If blocked on Android, finish Python and source review. Mark missing evidence explicitly. No permission to weaken a gate or transmit a sample.

## A. Food identity, compatibility and corrections — first priority

Trace `kinds.py`, `store/store.py`, `bridge.py`, `food.py`, catalogue copies, Kotlin `Form.kt`, `FormViewModel.kt`, `FormScreen.kt`, recent meals, recap, drafts, export and restore.

- **A1 Real downgrade.** In a throwaway database create a tagged meal on the target, close it, copy it, then try opening and editing that copy with the actual base engine and base client payload shape. Inspect the result on the target. Also submit a stripped payload to the new engine. Report these as separate guarantees. A check in new code cannot protect a running old binary by itself. If old access is unsupported, identify the actual barrier and safe restore route.
- **A2 Same-length mutation.** Create two identical servings with keys A and B, mark only B spicier. Reorder, remove the first, replace one name, delete then append another item, edit only portion, cancel and resume. Try preserving keys while dropping observations and changing items while leaving key order unchanged. Check exact stored versions after every operation. Either preserve identity and unaffected observations or visibly block unsafe edits. Distinguish intentional clearing from silent loss. Test ordinary legacy meals with no keys too.
- **A3 Reuse and analysis.** Repeat through recents, typed entry, keyboard Done, recap and edit. One pending item must be added once, two intended servings must survive. No exception, key identity, subjective state or timing carries into a new meal silently. Compare identical confirmed meals with and without annotations in isolated stores at a fixed clock. Existing ledger, exposures and scores must match. Check malformed values, orphan keys, meal/item conflicts, explicit usual versus absent, and absolute spicy versus relative more.
- **A4 Links.** Build legacy invalid links using the base. Test read, history, export/restore, unrelated edit, correction and retraction. Reject new links to wrong kinds, missing, unconfirmed or retracted entries through every write path. Test a target retracted after linkage. Verify historical data survives and identify correction work still needed for W2-4.

## B. Can a save, retry or undo lose the wrong data?

- **B1 Draft lifecycle.** Inspect `entry/DraftScratchStore.kt` and actual preferences, not only memory fakes. Today has a shared slot and forms are keyed by kind. Test two food forms for different days, two linked follow-ups for different targets, an edit while a new draft exists, and typing before choosing Resume/Discard. Exercise rotation, real recreation with fresh state, midnight/rollover, invalid serialized data, back navigation and save followed by reopen. Compare items, date, precision, links, hidden fields and note text. Check for cross-day relabelling, overwrites, stale resurrection and partial saves duplicated after resume.
- **B2 Undo race.** Inspect `TodayViewModel.undoSavedPiece` and engine retract semantics. Interleave a later edit between the history check and retraction using a deterministic test double plus a real store sequence. Does the write itself check the expected version? Test a morning rating merged with watch sleep, widget toggle followed by an app edit, repeated taps, and another entry of the same kind. Undo must preserve subsequent work and unrelated sensor data.
- **B3 Partial failure.** Inject a failure after one successful write in check-in and meal recap. Retry twice and reopen. Count actual live records, retained unsaved fields and displayed successes. Verify note-only, sleep-only and practice-only saves do not incorrectly reveal readings or imply a completed evening check-in after reload.

## C. Privacy and offline intake

- **C1** Verify merged APK manifest, backup/data extraction rules, application export, app-managed backups, diagnostic paths, widget previews and draft clearing with synthetic marker strings. Check the real draft store after Save and Discard. Distinguish Android private credential-protected storage from stronger guarantees. Use ADR-002 as the baseline. Check widget shortcuts open only the intended editor once on warm/cold launch, with no implicit write or send.
- **C2** Compare `intake.py`, generated public schema, recording map and ordinary validators. Supply schema-valid but semantically unsupported proposals, “might walk”, negation, missing portion, ambiguous “hot”, invalid temporary links, repeated servings, medicine references, unsupported kinds and extra fields. Include an emoji before an evidence span to check Python versus Kotlin indexing. Ensure incomplete or sensitive proposals remain reviewable without being save-ready. Separate structural validation from what only human review can establish. No model, transport or real personal text. Check a rejected proposal leaves the store unchanged.
- **C3** Sample the declared reader paths for food variations, sleep, habits, medicine and notes. Confirm the named reader actually consumes that field. Verify sensitive local data and internal operations cannot enter the public extraction view. Reproducible output alone does not establish semantic accuracy.

## D. Recording experience

Run `RecordingUiBaselineTest` with a fresh `GUNA_SCREENSHOTS_DIR`. Verify actual PNGs exist, are nonblank and depict the intended states. Inspect light 360 dp, dark with large text, and 12 habits. If image inspection is unavailable say so. Check what the tests assert beyond rendering. Exercise real controls where possible. For each task report taps, scrolls, keyboard transitions, unclear decisions and whether the recorded result matches intent.

| Task | Trial target from Today |
|---|---|
| Phase only, including explicit zero | 2 taps, unset distinguishable |
| Mood and energy | 3 taps, incomplete pair clearable |
| Repeat meal | 3 taps with visible portion |
| Quick note | 2 taps plus typing, Save reachable |
| Correct a wrong entry and recover a draft | No duplicate or lost fields |

Check warnings, hidden fields, narrow widths, empty and saved states. Identify the three highest-friction moments with screenshot or interaction evidence. Assess visual calm, readability and hierarchy without gamification. Home PNGs alone cannot verify editor flows, TalkBack, real keyboard insets, thumb reach or Watch sync. Put these in a short device checklist.

## E. Health and migration readiness

Review actual changes in `night_hr.py`, `baselines.py`, permissions and sync code. Probe overlapping and nested HR buckets, sample weighting, missing coverage, midnight, non-default rollover and DST. Verify coverage and computed values separately. Distinguish permission, available records and successful writes. Trace initial import versus change pages, duplicates, source deletion and later corrections. Identify existing exercise placeholders and whether they affect a personal trial. Keep known W3 gaps separate from new regressions.

Prepare a **test matrix only** for v10 → v11 using synthetic old databases with manual, pending, confirmed, merged, dismissed and edited events. Include legacy moderate drafts, missing origins, repeat import, strict confirmation, backup restore, interrupted migration, prior-client open and rollback. Identify any irreversible ambiguity that must be decided before implementation. Do not implement v11.

## Reproduction and handoff

Use the existing isolated Python environment and project JDK/Gradle if available. Record unavailable prerequisites. Reported reference counts are 4,312 Python and 367 Android tests. Verify fresh reports, failures and skips independently.

```text
git diff --stat 5983a2c..6233ecf
git diff --check 5983a2c..6233ecf
ruff check engine
ruff format --check engine
python tools/build_recording_map.py --check
python -m pytest -q engine
gradle --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest --rerun-tasks
```

Return one Markdown report in the conversation. Lead with the three verdicts (go, conditional, hold) and why. For every finding give severity, affected action, revision/path/line, expected and actual result, shortest reproduction, consequence, smallest proposed correction and regression test. Distinguish reproduced defects, code-supported risks and unverified hypotheses. Group duplicate symptoms by root cause. Treat data loss, privacy breaches and silent record misattribution as trial blockers when reachable. Identify which defects only become reachable once a pending feature ships.

End with a compact A–E coverage table, exact verification results, status-document corrections, physical checks and a dependency-ordered fix list. Ask for owner input only on genuine policy or irreversible tradeoffs. Stop after the report. No fixes in this pass.
