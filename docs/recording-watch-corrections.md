# D2 · Correct a watch night in Guna

**D2a and D2b are implemented** (24 December 2026; D2b per [ADR-015](adr/015-sleep-links-splits-and-joins.md)). The text below is the original plan. See [PRD §7](recording-prd.md#7-d--morning-and-source-reconciliation), [UX4](recording-ux.md#ux4--one-day-and-one-night), [D1](recording-plan-c1-d1.md) and [independent findings](recording-independent-review.md). Preserve D2's original source reconciliation and cross-link work.

## D2a · One reviewed session

After the H04 safeguards and D1a standalone Morning decision, prepare a test-first packet for one session. Entry points are More → Drafts → Change time / Change details, saved Sleep → Edit, and a proposed “Review last night's sleep” after Reveal. Opening, revealing or navigating back never confirms anything. Keep manual Sleep available when the watch missed a night. Dismiss a false detection, retract a mistaken confirmation with history, or explicitly mark a nap.

Show the retained watch version, reported account and phone suggestions separately. Let the user correct onset, final waking, awakening count and individual awake periods, including adding, moving or removing a period. Distinguish being in bed awake from sleeping. Keep an independent restedness rating separate. Allow approximate reports with their original precision. Never infer precise duration from them. Do not invent missing stages, treat phone silence as sleep or write back to Health Connect.

Preview the changes. If shortening the session excludes a wake period, identify it and ask the user to adjust or remove it before saving. Never silently trim it. Keep unknown, explicit zero and an empty confirmed list distinct. If an explicit count disagrees with the list, explain the difference and preserve the explicit count unless the user changes it.

Use one transaction for correction and optional explicit confirmation. Check the displayed ID and version inside the transaction. Preserve source, reference, original logging history and earlier versions. A conflict keeps input and offers “Review updated record”. No partial confirmation. Reopen and Undo must preserve later edits. Repeated sync of the same source must not overwrite a correction or revive a dismissal. Test source changes and deletion separately from user dismissal. Preserve reviewable differences where available. Do not promise recovery of discarded upstream details.

## D2b · Multiple sessions and analysis

Require a reviewed identity and rollback design before split, merge or cross-source links. Keep every original source traceable. Count each corrected occurrence once. A whole-night impression remains one report. Joining sessions cannot turn an awake or unknown gap into sleep. Distinguish start-to-end elapsed time, time in bed if actually supplied, and estimated time asleep. Do not change Pulse hours, forecast targets, scoring or inference without a separate reader decision. Automatic learning or proposed corrections from historical watch errors are deferred.

## Code and tests to trace

- Android under `app/src/main/kotlin/app/guna/tracker/` — `health/HealthModels.kt`, `ui/DraftsScreen.kt`, `entry/DraftsViewModel.kt`, `entry/FormViewModel.kt`, `sleep/SleepNight.kt`, `sleep/SleepNightViewModel.kt`, `sleep/SleepNightSection.kt`, `today/TodayViewModel.kt`. Draft time editing currently performs two writes. Guard the actual save and the screen.
- Engine under `engine/src/guna_engine/` — `bridge.py`, `store/store.py` (check_intervals, edit, confirm_draft, record_passive, retract_external, restore_version), `sleep_bouts.py`, `sleep_time.py`, `baselines.py`, `hr_tags.py`, `night_hr.py`. Check current and historical reads, retraction and recomputation.
- Synthetic example in UTC — watch 22:30–07:30, corrected 23:15–06:45, continuous known awake period 02:00–02:45. Elapsed is 7 h 30 min. If all awake time is accounted for, estimated sleep is 6 h 45 min. A count alone cannot supply those minutes. Preserve the original 9 h range in history. Verify approximate, midnight, DST, nap, missing watch, stale sync, duplicate source, failed save, restart and Undo cases.
- Start with `python -X utf8 -m pytest -q engine/tests/test_store.py engine/tests/test_sleep_night.py engine/tests/test_baselines.py` and `gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug`. Add focused tests for the reviewed packet. Verify TalkBack, large text, real sync and keyboard on hardware before claiming device readiness.
