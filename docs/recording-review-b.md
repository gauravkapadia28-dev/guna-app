# Review B · Sparse meals and time shapes

**Independent review of the uncommitted working tree on main at `23f5a94`, schema 13.** [ADR-014](adr/014-sparse-meals-and-time-shapes.md) and [consumer inventory](recording-consumers.md) reviewed against [the design checklist](recording-design-review.md#6-independent-review-checklist).

**Verdict — revise before migration or sparse writes.** The single versioned food identity and explicit manual save operation are sound. The existing v13 validation fix can proceed independently as M02a after owner direction. The remaining design changes can be folded into the next packets. No personal trial is needed. This review grants no owner approvals.

## Decisions for the six open questions

| Item | Recommendation | Acceptance test |
|---|---|---|
| 1 · Inferred eating | **Revise.** Allow inferred “fed” for an actual confirmed, precisely timed sparse meal within the existing window. Show “Eating recorded · amount unknown” and mark the inference. Explicit user reports take priority. The proposed default `instant` includes legacy approximate, part-of-day and span rows. Check precision and validity independently. | At 10:00, a 09:00–13:00 part-of-day window cannot prove earlier eating. An exact 09:00 manual marker can. Neither can supply a portion. Date-only, invalid and unconfirmed rows cannot establish proximity. |
| 2 · Schema phases | **Choose Option 2.** Use v14 for timed writes only and v15 before dated writes. Reject unsupported shapes on write and fail closed on read. Reserve any later nullable-time rebuild for separate approval. With this option update the v14 date-only examples and tests in the ADR. | Check open, inspect, restore **and pre-open backup** across v13, v14 and v15. Preserve the selected date across zone and rollover changes. A dated row is never a C1 continuation. Test 23- and 25-hour days, boundary equality and date-only ↔ timed edits including historical views. |
| 3 · Comparisons | **Accept pre-grouping exclusion, extend to fitting.** Filter missing identity or amount before building sittings, linking item outcomes or releasing dose-dependent parameters. Preserve separately useful reported facts. | Retain the 12:00 / 12:40 / 13:20 case and add the 29-use threshold case below. Verify removal and later enrichment of a portion. |
| 4 · Orphaned follow-ups | **Accept narrowly.** Allow correction of other fields on an existing follow-up whose unchanged target was subsequently retracted. Keep the unavailable label and no active backlink. A changed reference must pass the live target checks on every path, including Undo. | Follow-up originally linked to A, moved to B, then A retracted. Restoring the old follow-up must fail without a new version. Editing effects while retaining B succeeds. |
| 5 · Retries | **Accept the separate namespace, revise physical storage.** Require the original database instance before receipt lookup. Keep a distinct diary secret and no intake fallback. See the backup finding below. | Persist the pending action privately before dispatch. Simulate interruption before commit and after commit before response, retry after edit and retraction, changed payload reuse, intentional repeat, and replay after restore. |
| 6 · Edit routing | **Accept with write guards.** Route eligible manual meal edits and retractions through the diary operation. Preserve source and strict validation for other writers. Review the affected versions of both endpoints for relinks. Prevent generic edit, merge or Undo from bypassing the guards or converting time shapes accidentally. | Preserve a second serving's key across reorder, explicit removal and restart. Reject stale edits, missing versions, future variation shapes and lossy replacement. Check Recap partial success with one stable action per row. |

## Reproduced findings and required revisions

### High · A pre-open backup can retain diary receipts

[GunaApp.kt](../app/src/main/kotlin/app/guna/tracker/GunaApp.kt#L120) invokes [backUpBeforeUpdate](../app/src/main/kotlin/app/guna/tracker/backup/BackupManager.kt#L136) before engine open when the installed build changes and backups are configured. [snapshot(source=...)](../engine/src/guna_engine/backup.py#L129) copies the source without the version check used by inspect and restore. The old binary only knows its own list of local tables.

I applied the two proposed SQL blocks to a disposable v13 database, marked it v14 and inserted one synthetic receipt. The v13 source snapshot contained **one diary receipt** even though v13 inspect then refused that snapshot. Adding the table to the simulated new engine's exclusion list removed it. This is a cross-version backup issue in the proposal. No real backup or device was used.

- For future builds, refuse newer source schemas before creating or replacing a snapshot. Test that a rejected operation leaves an existing destination intact. Continue supporting older snapshots without migrating the source.
- A new check cannot patch an already installed v13 reader. For v13 compatibility, prefer a reserved `diary_action:<opaque ID>` key namespace inside the already excluded `local_state` table, with insert-only receipt semantics, distinct secret, and scoped mutation guards. Keep database IDs and other local keys writable. In a disposable test the v13 source snapshot retained zero local rows and no marker bytes, and export omitted the marker. Verify rollback, immutability, export, snapshot and rotation in the actual implementation before enabling writes. If keeping a new table instead, demonstrate equivalent protection with the unchanged v13 source-copy path.
- Store the original acknowledgement including its original shape. Return latest version and current retraction status separately, even for a retracted target. A retry must never use a live-only lookup that rejects the tombstone. Follow [the pending action contract](recording-design-review.md#persistence-retries-and-recovery) for double taps, process death and Recap rows. A restored instance requires fresh review. Never retag an old pending command with a new instance.

### High · Undo can restore an invalid reference

[Store.restore_version](../engine/src/guna_engine/store/store.py#L844) checks the kind and versions then appends the old row. I reproduced the A → B sequence in decision 4. A normal edit back to A raised `PayloadError`. Undo appended version 3 pointing at retracted A. [The inventory's row 8](recording-consumers.md#L54) needs this exception. Validate any changed link inside the transaction before append. Include draft, span, missing and wrong-kind controls. Preserve legitimate undo of a sparse manual meal and of a confirmed watch draft. This is distinct from restoring an entire backup.

### High · Write validation alone leaves malformed history active

The synthetic JSON bridge still accepts both empty food and a nonexistent meal reference as confirmed when marked passive. Manual, import and draft controls all failed correctly. In a separate v13 probe a passive food with `items=[null]` and an invalid portion caused [quality ledger](../engine/src/guna_engine/quality_ledger.py#L472) and [fit counts](../engine/src/guna_engine/analysis/fits.py#L208) to raise `AttributeError`. [Stomach reading](../engine/src/guna_engine/exposures.py#L71) returned “full”.

Keep raw history recoverable. Exclude invalid legacy rows from calculations, active references and repeat templates before interpreting their fields. Distinguish them from intentional sparse manual entries. Test malformed collections, unsupported portions and missing links with mixed valid rows. Never rewrite stored history to make the fixtures pass.

### Medium · A missing portion can unlock a learned parameter

[Fit selection](../engine/src/guna_engine/analysis/fits.py#L134) counts item names independently of the ledger. With 29 complete synthetic meals, adding one named unportioned row through the current passive exemption changed the count to 30 and made `tau.shali_rice` eligible. This demonstrates eligibility, not a fitted effect. Updating only ledger weights leaves [inventory row 29](recording-consumers.md#L81) unresolved. Test against a valid sparse manual fixture once available, requiring 29 until an actual portion is supplied and 29 again after clearing it.

### Compatibility · Single entries can override a typical food span

A synthetic typical span yielded one span exposure. A blank same-day confirmed event switched [span_days](../engine/src/guna_engine/spans.py#L85) to entries and removed that exposure. [ADR-008 §4](adr/008-spans-stretches-and-summaries.md#4-single-entries-override-a-span-for-their-day) explicitly requires this precedence. Preserve it for timed singles and document the exception to blanket invariance. Before Phase 2 specify how a date-only single participates in day-level overrides without entering timed queries. Test Calendar and exposures together, including retraction and changes of display zone. Any change to accepted precedence needs explicit review.

## Verification scope

253 existing tests passed with Python 3.13 using this checkout. The command below reproduces the focused suite in PowerShell. The counterexamples above were separate synthetic probes. The proposed operations, migrations, Android retries and upgraded encrypted round trips remain unverified. Prior full-suite results in the handoff belong to the previous implementation pass.

```powershell
python -X utf8 -m pytest -q engine/tests/test_store.py engine/tests/test_bridge.py engine/tests/test_ref_kinds_and_dates.py engine/tests/test_intake_commit.py engine/tests/test_food.py engine/tests/test_food_variations.py engine/tests/test_backup.py engine/tests/test_export.py engine/tests/test_incompatibility.py engine/tests/test_exposures.py engine/tests/test_quality_ledger.py engine/tests/test_calendar_view.py engine/tests/test_decrypt_export.py engine/tests/test_decrypt_backup.py
```

## Next implementation order

1. [M02a](recording-work-packets.md#m02a) closes the generic source validation defect on v13. No sparse operation or migration.
2. Add v13 reference restoration guards and legacy-reader regressions in bounded follow-ups. Amend the ADR and the inventory for the above decisions before implementing migration. Keep schema work subject to owner acceptance.
3. Prove the receipt and rollback design on disposable stores, then build guarded timed writes and matching UI. Date-only support follows separately. Leave nullable occurrence, candidate links, device deployment and personal database upgrade deferred.
