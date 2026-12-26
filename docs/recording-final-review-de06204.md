# Final review at de06204 — targeted handoff for 6.2 Sol High

Implement the outstanding repairs below. Scope is the four commits cbed768..de06204 plus directly affected paths. Preserve unrelated changes and existing audit documents. Work with synthetic data and throwaway databases only. No networked intake, owner database, device deployment, personal logs, live services or changes to inference. Keep core no-INTERNET and existing privacy checks. Review [previous remediation](recording-remediation-cbed768.md) for invariants. Do not repeat the entire redesign.

## 1. Restore legitimate sensor corrections without resurrecting user dismissals — release blocker

**Reproduced against the actual Python store.** In engine/src/guna_engine/store/store.py, retract_external calls ordinary retract. record_passive returns unchanged on any retracted row. Reproduce in memory with this minimal case (PYTHONPATH=engine/src).

```python
from datetime import UTC, datetime, timedelta
from guna_engine.store.store import Store

s = Store(":memory:")
t = datetime(2026, 1, 1, tzinfo=UTC)
ref = "hc:steps:day:2026-01-01"
def put(count, revision):
    return s.record_passive("steps", {"count": count}, (t, t + timedelta(days=1)),
                            ref, t + timedelta(days=revision), "UTC", origin="example")
put(10, 2)
assert s.retract_external(ref) == 1
status, row = put(20, 3)
assert not row.retracted and row.payload["count"] == 20
```

The last assertion fails. The returned row is retracted and there are zero live steps. The Android collector treats this as success. This matters when a daily total disappears and returns, or a passive source loses priority then wins again.

- Distinguish system reconciliation from user removal explicitly. Preserve historical versions. Support a currently authoritative passive record reappearing, including a priority reversal with unchanged upstream modification time. Do not revive user-dismissed drafts, replace confirmations or edits, or accept stale unrelated updates. Avoid broad removal of the existing guard. Where old records cannot distinguish user intent, default to preserving user choices. If durable metadata is necessary, use a forward-compatible migration with upgrade and restore tests.
- Test the real engine through bridge operations as well as collector fakes. Assert live rows, source, history and idempotence for delete/re-add, A→B→A, changed buckets, explicit dismissal, manual edit, repeated reads, and restart. Verify provenance is only marked current for actual live data.

**Related source findings requiring tests and repairs.** Android paths are under app/src/main/kotlin/app/guna/tracker/.

- health/HealthConnectSource.kt:157–190 swallows per-day aggregate exceptions. health/HealthCollector.kt:450–503 chooses one origin across the full window, filters active days and retracts unchosen days. A single failed day can disappear when another succeeds. With A preferred but only present Monday and B only Tuesday, Tuesday can be discarded. Pick one authoritative available source **per day**, honour priority on overlap, preserve real zero and handle unavailable, failed and empty separately. Propagate cancellation. Stage results before retracting anything. On temporary failure keep previous data and a retriable cursor. Test Monday A, Tuesday B, Wednesday both, partial aggregate failure, a true deletion, and DST.
- HealthCollector.kt:365–378 reads only FIRST_READ on expiry but passes a potentially wider dirty interval to writeReconciled. Never retract outside a successfully read range. Also test DB restore with empty provenance and pre-existing raw and aggregate steps. Rebuild source-owned provenance from actual live rows or equivalent so obsolete raw rows cannot double-count. Check that a later aggregate failure cannot permanently switch between raw and aggregate records.
- HealthSync.kt persists dirty state and tokens via apply in different preferences. Demonstrate recovery after process death between writes. Prefer a single durable checkpoint for each page or retain the old token until final reconciliation. Verify on disk across a fresh store instance, not just a fake in memory.

## 2. Undo morning rating without removing Watch sleep — release blocker

**Reproduced the engine sequence used by Today.** In today/TodayViewModel.kt:444–533, saveMorning confirms an existing Watch draft with added quality or edits a previously confirmed row. The resulting SavedPiece is indistinguishable from a newly created manual entry. At 697–722 undoSavedPiece retracts the whole record. In a synthetic store, import a seven-hour sleep draft with two awakenings, confirm it with quality 4, retract with the exact returned version and reimport the same external ref with a later timestamp. Observed zero live sleeps, zero drafts and the reimport remained retracted. The old version still exists in history.

- Track whether this action created a manual entry, confirmed a draft or edited a confirmed entry. Use a version-checked atomic compensating operation. For a new manual entry undo may retract. For a Watch draft restore the prior unconfirmed draft with source linkage and wake information. For an edit restore the prior answer and preserve all other data. Never silently overwrite a later edit. Ensure confirmation/edit also guards against a change between the history read and write.
- Test all three using the real store plus Today UI state. Verify repeat undo, restart, late Watch correction and subsequent confirmation. A restored draft must not count as confirmed sleep. Before rerender, refresh the correct morning state.

## 3. Saving a different entry can still erase an unresolved draft — high

**Source path, verify with a UI test.** entry/FormViewModel.kt:115–149 protects pending drafts from typing, but canSave ignores pendingDraft and successful new saves unconditionally clear draftStorageKey around line 610. ui/FormScreen.kt offers Resume and Discard while leaving the form active. TodayViewModel.kt:138, 319, 529, 586 and 687 likewise allows normal, morning and partial saves to replace or clear the shared Today slot. Protecting the first keystroke is insufficient.

- Leave an unfinished meal A. Reopen the same shortcut, ignore the banner, enter and save B, restart. A must remain available until resumed and saved or explicitly discarded. Repeat with an old Today note and a new phase, morning save, interrupted multi-piece check-in, backdated entry, and different linked meals. Verify resuming A cannot silently replace B's unsaved edits.
- Prefer separate draft identity and revision with compare-and-clear, including on discard. If using a simpler single-slot policy, resolve the conflict before accepting new input and offer a safe route to save a separate entry. Avoid a mandatory extra decision on ordinary launches. Keep old draft data recoverable and private.

## 4. Bind preview, evidence, selection and commit to one input revision — before any helper

**Source risk in the offline harness.** intake/IntakeViewModel.kt setText clears visible state but does not advance generation. buildPreview captures text then awaits schema/hints. A delayed preview of A can land after editing to B. send takes current.text and current.preview independently. The field is editable while waiting for review. Production uses NoIntakeTransport so I found no current external disclosure.

- Invalidate the entire request on edit, cancel, dismissal, switch-off, superseding preview or Save as note. Check the specific immutable input revision at preview publication, send, response, review and commit. Never silently submit A after it has been removed. Reject stale completions without wiping newer text. Use deterministic suspended fake schema, hints and helper replies to exercise edits and cancellation at every boundary. One explicit action per send. Hide or disable repeat Send during review.
- Render review as ordinary editable entries. Show labels, local time with its real precision, recognisable meal links and missing answers. Move raw JSON, temporary IDs and UTC timestamps to optional technical details. Support correcting a missing portion or opening the ordinary editor without another model request. Keep selection explicit and preserve manual-only restrictions. Verify offline with fakes. Do not enable a remote provider.

## 5. Make the short path genuinely short

The 360 × 800 renders were reproduced at this revision. These are interface priorities, separate from the data blockers.

- Home light barely shows Phase, with Mood cut off. Dark large-font after a gap shows no inline rating at all. Move tile management and the standalone help row out of the main path, condense the return message and make morning secondary when appropriate. Preserve warnings and explicit favourites. Avoid duplicating Phase/Mood shortcuts and expanded scales by default. Give the first rating and Save predictable positions without the layout jumping after a selection. Use equal unset tick colours on both halves in TodayScreen.kt (currently only the track is neutral). Verify unset vs explicit zero.
- In food_edit_360 the spice observation appears three times, while the required portion choice is partly below the fold. Place portion nearer the items. Keep a single concise exception summary, move Duplicate/Remove behind the selected row and collapse whole-meal variations by default. Replace ambiguous Less/Usual/More/Spicy with a named spiciness comparison and a distinct absolute choice. Preserve item identity and reachable undo. Test with identical names and long labels.
- Regenerate and inspect actual PNGs, including after a gap, selected phase, keyboard up, and two servings. Verify the Compose font scale really reaches 1.3. Assert visible controls and tap outcomes, beyond presence in the semantics tree. Respect 48 dp targets. Keep the quiet style, without streaks or prompts. Update the offline guide and status to describe only verified behaviours.

## Exit criteria

- Commit each independently verified repair group. Run Ruff check/format check, map check, full pytest with skips explained, offline debug assembly and Android tests. Include targeted failure-before/pass-after evidence for 1–4, real engine assertions, screenshot paths and remaining physical checks. Keep working through other items if one test environment is blocked.
- Personal upgrade stays on hold until 1–3 pass, with a tested synthetic restore and no regression on v10, v11 or v12. Before relying on Watch sync, verify one paired phone/Watch8 night, a walk, a correction, interrupted sync, real permission loss and restart. Keep the stable Health Connect dependency update separate. No live AI or provider qualification in this pass.

## Evidence from this review

Fresh offline Android build with rerun tasks, 433 tests across 51 suites, zero failures/errors/skips. All 11 fresh PNGs matched the earlier remediation renders byte for byte. Inspected light and dark Home, food edit and intake review. Python selection `python -m pytest -q engine -k "migration_v or intake or food or night_hr or guide or backup or retract"` passed 290 tests with 4,083 deselected. Ruff, formatting, generated recording map and git diff whitespace checks passed. The two in-memory store probes above identified cases missing from that coverage. No personal data, paired device, live helper or complete Python rerun was involved.
