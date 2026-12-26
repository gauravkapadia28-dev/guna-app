# Recording audit brief for DeepSeek · cbed768 · supersedes the 6233ecf brief

## Assignment

Act as an independent reviewer. Decide whether to trial the manual recording UI with synthetic data, whether to upgrade an existing personal v10 database to v11, and whether offline intake is safe to enable for rehearsal. Give three separate verdicts. This is a review pass. Do not implement fixes, migrate a real database, commit, push, open issues, or proceed to the next work item.

Review the full 12-commit range **5983a2c..cbed768** (119 files), including earlier work and changed tests. The target is local and may be absent from the remote. Verify both commits and ancestry with Git. If HEAD differs, use an isolated checkout at the target for execution. If unavailable, report the missing revision rather than reviewing a different build. Preserve the original working tree. Use synthetic data, throwaway databases and local test doubles only. No additional model or application inference calls, accounts, device data, personal files, logs, keys or uploads. Inspect only tracked project inputs and synthetic outputs.

Read [plan](recording-and-intake-plan.md), [status](recording-and-intake-status.md), [rules](../CLAUDE.md), [queue](queue.md) and relevant ADRs. Use the status table as claims to verify. Distinguish regressions, pre-existing defects, documented pending work and future design risks. A pending UI is not itself a bug. A shipped path that corrupts a new record is. The following are hypotheses to test, not findings to repeat.

The final five commits cover food UI and comparisons (f995056), migration and Watch (44d6b74), guide (1dbf7b4), offline intake (63443ef) and polish/test updates (cbed768). Verify the actual build against the original user priorities, especially low-effort logging, no gamification and privacy. W3-3 stable library upgrade, physical validation and live AI are outside this review. Do not deploy, upgrade dependencies or use a phone.

## Method

1. Record exact revisions, clean/dirty state, tool versions and changed paths. Start with hand-written code and prior test expectations. Inspect generated material via generator, reproducibility check and representative samples. Check every changed/deleted assertion against the original requirement. Flag tests that only mirror implementation or use fakes that disagree with the real bridge.
2. Run the checks below on the unmodified target. Then run focused probes in disposable copies. Use the real store and bridge for persistence cases. Cross-check at least one Kotlin-produced payload against Python validation. For a suspected regression, repeat on the base when compatible. Preserve minimal failing examples and exact commands in the report. Never change expectations just to obtain a pass.
3. Work through passes A–F, starting with E1 and E2 before dependent food and intake probes. For short context windows keep one compact local evidence log with case ID, outcome, path/line and next step. If blocked on Android, finish Python and source review. Mark missing evidence explicitly. No permission to weaken a gate or transmit a sample.

## A. Food identity, compatibility and corrections

Trace `kinds.py`, `store/store.py`, `bridge.py`, `food.py`, catalogue copies, Kotlin `Form.kt`, `FormViewModel.kt`, `FormScreen.kt`, recent meals, recap, drafts, export and restore.

- **A1 Real downgrade.** In a throwaway database create a tagged meal on the target, close it, copy it, then try opening and editing that copy with the actual base engine and base client payload shape. Inspect the result on the target. Also submit a stripped payload to the new engine. Report these as separate guarantees. A check in new code cannot protect a running old binary by itself. Separately create a tagged v10 meal using f995056 and attempt edits on copies with 6233ecf and the pre-variation base so a schema refusal cannot mask same-version data loss. If old access is unsupported, identify the actual barrier and safe restore route.
- **A2 Same-length mutation.** Create two identical servings with keys A and B, mark only B spicier. Reorder, remove the first, replace one name, delete then append another item, edit only portion, cancel and resume. Try preserving keys while dropping observations and changing items while leaving key order unchanged. Check exact stored versions after every operation. Either preserve identity and unaffected observations or visibly block unsafe edits. Distinguish intentional clearing from silent loss. Test ordinary legacy meals with no keys too.
- **A3 Reuse and analysis.** Repeat through recents, typed entry, keyboard Done, recap and edit. One pending item must be added once, two intended servings must survive. No exception, key identity, subjective state or timing carries into a new meal silently. Compare identical confirmed meals with and without annotations in isolated stores at a fixed clock. Existing ledger, exposures and scores must match. Check malformed values, orphan keys, meal/item conflicts, explicit usual versus absent, and absolute spicy versus relative more.
- **A4 Links.** Build legacy invalid links using the base. Test read, history, export/restore, unrelated edit, correction and retraction. Reject new links to wrong kinds, missing, unconfirmed or retracted entries through every write path. Test a target retracted after linkage. Verify historical data survives and exercise the implemented Detail repair, including cancelled and stale selection. Verify only the new version changes.
- **A5 Count outcomes by hand.** Build a fixed set for one dish with more, explicit usual, less, spicy and omitted labels. Include duplicate follow-ups, no answer, mixed dishes, two servings with conflicting labels, a meal-wide label and an edited or retracted link. Write expected denominators, exclusions and missing counts before calling food.variation_summary. Compare bridge, screen, history and drill-down. Verify sparse data stays descriptive and the reader does not shift scores.

## B. Can a save, retry or undo lose the wrong data?

- **B1 Draft lifecycle.** Inspect `entry/DraftScratchStore.kt` and actual preferences, not only memory fakes. Today has a shared slot and forms are keyed by kind. Test two food forms for different days, two linked follow-ups for different targets, an edit while a new draft exists, and typing before choosing Resume/Discard. Exercise rotation, real recreation with fresh state, midnight/rollover, invalid serialized data, back navigation and save followed by reopen. Compare items, date, precision, links, hidden fields and note text. Check for cross-day relabelling, overwrites, stale resurrection and partial saves duplicated after resume.
- **B2 Undo race.** Inspect `TodayViewModel.undoSavedPiece` and engine retract semantics. Interleave a later edit between the history check and retraction using a deterministic test double plus a real store sequence. Does the write itself check the expected version? Test a morning rating merged with watch sleep, widget toggle followed by an app edit, repeated taps, and another entry of the same kind. Undo must preserve subsequent work and unrelated sensor data.
- **B3 Partial failure.** Inject a failure after one successful write in check-in and meal recap. Retry twice and reopen. Count actual live records, retained unsaved fields and displayed successes. Verify note-only, sleep-only and practice-only saves do not incorrectly reveal readings or imply a completed evening check-in after reload.

## C. Privacy and offline intake

- **C1** Verify merged APK manifest, backup/data extraction rules, application export, app-managed backups, diagnostic paths, widget previews and draft clearing with synthetic marker strings. Check the real draft store after Save and Discard. Distinguish Android private credential-protected storage from stronger guarantees. Use ADR-002 as the baseline. Check widget shortcuts open only the intended editor once on warm/cold launch, with no implicit write or send.
- **C2** Compare `intake.py`, generated public schema, recording map and ordinary validators. Supply schema-valid but semantically unsupported proposals, “might walk”, negation, missing portion, ambiguous “hot”, invalid temporary links, repeated servings, medicine references, unsupported kinds and extra fields. Include an emoji before an evidence span to check Python versus Kotlin indexing. Ensure incomplete or sensitive proposals remain reviewable without being save-ready. Separate structural validation from what only human review can establish. Use synthetic responses and fake transport only. Check a rejected proposal leaves the store unchanged.
- **C3** Sample the declared reader paths for food variations, sleep, habits, medicine and notes. Confirm the named reader actually consumes that field. Verify sensitive local data and internal operations cannot enter the public extraction view. Reproducible output alone does not establish semantic accuracy.

- **C4 Preview and revocation.** Trace production wiring versus test doubles. Capture the actual fake request and compare with what is shown, including schema, hints and any hidden fields. Test off on fresh install, opt-in declined, edited text after preview, cancellation, rotation, disabling from another screen mid-request, delayed response after disable/re-enable, double send, and Save as note while off. Verify no stale preview can save a changed input, no automatic selection, no persistent raw responses or unrequested note writes. Verify the UI honestly explains what NoIntakeTransport can do.
- **C5 Commit integrity.** In intake_commit.py inspect action history and overlap checks relative to transaction start. Test identical replay, same ID with changed selection/text, two overlapping proposals in one batch, simultaneous requests if reachable, live/draft overlap, parent unselected, out-of-order links, invalid/cyclic refs, medicine and a failure on write two. Compare rows, profile/action receipts and actual displayed results after reopen. Check a literal text value resembling a temporary reference. Preview before midnight and save after rollover. Verify ordinary manual validation still runs and no rejected selection changes state.

## D. Recording experience

Run `RecordingUiBaselineTest` with a fresh `GUNA_SCREENSHOTS_DIR`. Verify actual PNGs exist, are nonblank and depict the intended states. Inspect light 360 dp, dark with large text, and 12 habits. If image inspection is unavailable say so. Check what the tests assert beyond rendering. Exercise real controls where possible. For each task report taps, scrolls, keyboard transitions, unclear decisions and whether the recorded result matches intent.

| Task | Trial target from Today |
|---|---|
| Phase only, including explicit zero | 2 taps, unset distinguishable |
| Mood and energy | 3 taps, incomplete pair clearable |
| Repeat meal | 3 taps with visible portion |
| Quick note | 2 taps plus typing, Save reachable |
| Correct a wrong entry and recover a draft | No duplicate or lost fields |

Check warnings, hidden fields, narrow widths, empty and saved states. Identify the three highest-friction moments with screenshot or interaction evidence. Assess visual calm, readability and hierarchy without gamification. Render or exercise the food editor, repeated meal with a spicier second serving, linked summary, draft recovery, intake preview, guide, and saved/error states with disposable UI tests where possible. Verify secondary links and glyphs remain legible and accessible, and shortcuts stay reachable with warnings and 12 habits. Home PNGs alone cannot verify editor flows, TalkBack, real keyboard insets, thumb reach or Watch sync. Put these in a short device checklist.

## E. Upgrade and Watch integrity

- **E1 Run the actual migration.** Use both a pristine base v10 and f995056 v10 with variations. Create real synthetic files with each revision's own code. Include manual, pending, merged, confirmed, dismissed and edited events, identical-looking moderate exercise drafts of different provenance, linked meals, profiles, version chains and frozen offers. Snapshot the expected rows before opening a copy in cbed768. Compare identifiers, timestamps, payloads, history, source flags, links, analysis and frozen results after two opens. Inspect schema.py and the updated legacy tests for assertions lost when version numbers changed. Try interrupted migration, retry, v10 backup restore, v11 round-trip, prior-client open and recovery from an untouched copy. Report the tested recovery path and anything untested. Never downgrade a real file.
- **E2 Unknown effort.** Verify new and migrated incomplete exercise drafts cannot affect analysis or become confirmed through UI, direct bridge or merge without a valid final effort. An explicit manual value must win. Verify exercise confirmation survives resync and originally confirmed moderate history stays unchanged. Check sleep merge, stage boundaries, unknown gaps and duplicate stages separately.
- **E3 Reconciliation.** Run identical synthetic streams through initial read and incremental pages, then compare final results. Cover full and partial overlaps, changing priorities without new records, preferred-source deletion, corrected intervals, expired tokens, revoked access, restart between provenance and database writes, and repeated import. Inspect real HealthSync persistence and production injection alongside HealthCollectorTest fakes. Compare steps to one authoritative total. No double-counting or resurrected dismissed events. Test night_hr.py and baselines.py with unequal sample counts, overlapping buckets, rollover and DST. Verify actual values as well as coverage.
- **E4 Diagnostics.** For all eight signals distinguish unsupported, denied, empty, delayed, error, read, stored and used. Check per-signal requests and whether sensitive permissions are optional in practice. Confirm client dependency version and describe the remaining hardware checks without claiming Watch8 results.

## F. Offline guide and truthful status

Enumerate all nine intents and verify the eleven pages against real entry points and navigation destinations. Exercise search, empty results, contextual links, back navigation and offline access with intake disabled. Cross-check ordinary task steps, examples, privacy, unsaved drafts, Watch provenance, undo and live AI claims against the production paths. Check whether staleness tests catch a wrong destination or unsupported description, beyond matching copied JSON. Reconcile Done, Partial and still-pending claims with evidence, including W3-3 and the actual scope of screenshot review.

## Reproduction and handoff

Use the existing isolated Python environment and project JDK/Gradle if available. Record unavailable prerequisites. Reported reference counts are 4,352 Python tests and Android build success with no final test count supplied. Verify fresh reports, failures and skips independently.

```text
git diff --stat 5983a2c..cbed768
git diff --check 5983a2c..cbed768
ruff check engine
ruff format --check engine
python tools/build_recording_map.py --check
python -m pytest -q engine
gradle --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest --rerun-tasks
```

Return one Markdown report in the conversation. Lead with the three verdicts (go, conditional, hold) and why. For every finding give severity, affected action, revision/path/line, expected and actual result, shortest reproduction, consequence, smallest proposed correction and regression test. Distinguish reproduced defects, code-supported risks and unverified hypotheses. Group duplicate symptoms by root cause. Treat data loss, privacy breaches and silent record misattribution as trial blockers when reachable. Identify which defects only become reachable once a pending feature ships.

End with a compact A–F coverage table, exact verification results, status-document corrections, physical checks and a dependency-ordered fix list. Ask for owner input only on genuine policy or irreversible tradeoffs. Stop after the report. No fixes in this pass.
