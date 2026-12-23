# Recording PRD companion · Decisions before implementation

[PRD](recording-prd.md) · [Work packets](recording-work-packets.md) · [UX](recording-ux.md) · [Evidence decisions](recording-research-decisions.md)

**Status — design recommendations against `fdc6077`, schema 13.** No implementation, new permission or accepted ADR. This file separates work that can be checked mechanically from decisions whose effects cross features. A more capable reviewer can review the latter in a few batches. No task depends on one particular model.

## 1. Readiness and review order

| Work | Helium can do independently within the PRD | Review before moving on |
|---|---|---|
| H01 | Write failing tests, select one existing winner, read its fields, run checks. | Ordinary diff and test review. No decision about ranking or precision belongs here. |
| H02a and H03d | Test a pure precise-interval predicate and preserve existing exact-only reader behavior. | Compare the distinction between eligibility and source confirmation. No change to caller policy yet. |
| Review A · before H02b, H03a–c and H04 | Prepare a consumer-by-consumer before/after table using S1–S12, with expected nulls, coverage, source IDs, input reports and display. | Resolve approximate intervals, nap-only days, old/new bridge compatibility and late-night quality interpretation together. Check the proposed policy below against ADR-003 and ADR-009. |
| H05 and UX | After A, implement one view at a time, add parser and render tests, update Guide, test actual device behavior when available. | Compare a real night, a rough point, a standalone impression and a nap across Pulse, detail, Calendar and Morning. No claims about unseen device behavior. |
| M00 and M01 | Finish the consumer inventory and convert §§3–5 into a proposed ADR with actual examples, rollback and compatibility test plans. | Review B · storage, typed reader isolation, time shapes, migration, retries, references, backup, restore and exposure. No sparse writes before review. |
| M02–M05, C1–C2 | Derive short packets from the reviewed ADR. Implement in dependency order with recovery tests. | Review C · privacy-filtered projections, summaries, historical behavior and the full meal journey with a restored snapshot. |
| D, E and F | Expand each approved journey into state tables and tests. Reuse contracts below. | Review source conflict handling, practice identity, medicine uncertainty, classical claims, privacy and public actions before those respective changes. Route hard-rule changes to the owner. |

**Trial for the implementation model.** Evaluate the H01 diff, not a claim about model capability. It must reproduce S6 before the fix, also catch S7 and S10, handle zero and missing, keep independent entries and historical cutoffs, preserve H01's S4 behavior, leave eligibility unchanged and pass the named tests. A patch that skips a failing test, coalesces missing to zero or changes other screens fails review. Give the next small packet only after the checks are reproducible.

## 2. Review A · Time and association

The store's `_range` has no original UI choice field. `within_30min` can encode at least two intents. An exact point also needs exclusion. The proposed conservative policy gives priority to preserving the report and withholding unsupported calculations. A long approximate tuple is evidence for the existing approximate display convention, not independent proof of measurement.

| Question | Proposed disposition | Adversarial check |
|---|---|---|
| Which fields may Pulse pair? | Same winning entry version only. H01 keeps existing selection. H02b adds exact eligibility, explicit nap exclusion and separate reports together. | With S7, replacing the shorter row must remove both its rating and wakes. With S4 alone, retain day rating until the replacement UI exists. |
| Can an estimate stay useful? | Show approximate bounds. For a supported manual from–to under the existing convention show an explicitly labeled estimate. For unresolved old/imported data show bounds without an elapsed claim. No backfill or automatic precision upgrade. | S3 retains both ends. A 30-minute approximation is not a precise half hour. An exact 30-minute range remains valid. |
| Does a nap establish anything? | A confirmed exact nap contributes to the diary, valid grid epochs and enclosed HR tags. Exclude explicit naps from main-night hours, night HR and main spreads. A missing nap flag stays unspecified. | A nap longer than the night must never take its main rating. A nap alone cannot create a main night. |
| Can a missing interval report be truthful? | For the proposed unavailable branch preserve the reported fields. Indicate missing boundaries rather than no phone permission. Omit duration-based coverage and any claim of an observed interval. | Ensure no `heartbeats`, overlap, unlock or HR lookup for that detail. Do not invent an eight-hour gap for S4. |
| What do old clients see? | Ship H02b and H05a together, and H04a with H04b. Test an old response without new keys, an unknown status, absent provider and null fields. Default unavailable or malformed comparisons to a safe read-only presentation. | A previous parser must not crash or enable confirmation of a made-up interval. If the old shape cannot safely express the state, review a versioned operation before changing it. |
| Which dates can views use? | Keep explicit configured rollover where supported, civil-day epochs for Regularity and occurrence-day counts for Calendar. Show the grouping in the view. | Test `baselines.series` versus `state.night_hr` at 02:59. The latter bridge currently passes only store, now and days. Do not assume the same settings are supplied. |

**Additional audit.** `quality_ledger._hours_awake_after` uses occurred start. `_amount` returning None presently sets the unreadable-zone branch. Correcting elapsed facts cannot silently change a scoring rule, or relabel absent timing as a broken zone. Give the rule a separate decision and fixtures. Preserve reported awakening counts used by `gunas.py` even when precise bounds are unknown. Check `coverage.py` and all readers calculating with `occurred_start` or `occurred_end`, including input provenance. A filter in one graph cannot repair every reader.

**Already mispaired writes.** No reader knows whether an existing rating on a confirmed session was originally chosen deliberately. Do not automatically split, relabel or transfer historical ratings. Offer an explicit correction. D1 handles future writes.

## 3. Review B · Recommended meal design

### Decision to take into M01

Prefer extending the **same versioned food identity** for deliberately sparse manual meals, conditional on proving isolation for every strict reader. Preserve `entry_id`, `kind=food` and append-only versions as details arrive. Keep strict legacy writer and public extraction contracts. Introduce an explicit trusted manual operation for the sparse path so an accidentally empty generic payload cannot become a meal. Use one validator for known supplied fields and item-key invariants plus operation-specific required fields. A normal `store.record` request, failed draft confirmation or intake payload must not opt in by passing an arbitrary flag.

Why this is preferable here — `Store.edit` changes payload and time but not kind, `restore_version` checks kind, and existing `food_after.meal` guards demand a live confirmed food ID. Starting with a different generic kind and later inserting a parallel typed meal would require permanent identity translation for history, navigation, references and deduplication. A generic observation is the fallback only if the inventory cannot prove typed isolation. In that case design one canonical ID and read-only projections, review the reference protocol and do not add a second independently editable occurrence.

**Phase the implementation.** First support deliberate “I ate now” with the user-authorized current instant and existing exact-time semantics. Keep the existing detailed path. Separately add known-date-only, relative and unplaced forms when their time contract is approved. A past-day action cannot use the current instant. Until the dated variant is ready keep that milestone explicitly partial. No claim that M1 is complete until both branches pass.

### Required time representation

The current [schema](../engine/src/guna_engine/store/schema.py) requires non-null occurred bounds, a precision in a closed set and ordered ends. [StoreView.current](../engine/src/guna_engine/store/store.py) filters by bounds and only excludes day spans by default. A new precision alone would still leak rows into existing readers.

- For a known date only, propose storing a separate **date-only meaning**, original local date, zone and day basis. A selected Calendar logical day uses its chosen rollover context. Any stored range for indexing is only a lookup envelope, never an onset, continuous event or sleep interval. Preserve the selected date across later rollover or zone changes. Define query and invalidation behavior in the ADR.
- For completely unknown occurrence time, keep the automatic logging clock and a searchable unplaced section. A new nullable occurrence contract affects the hard two-clock rule and needs owner review before implementation. Do not synthesize midnight, noon, now or a whole-day event. Keep words through the supported note route only when the person explicitly chooses that meaning.
- For a relative observation preserve the relationship, optional offset as actually reported, and independent known time if any. A moved or retracted anchor must not rewrite an independently reported time. Preserve original wording and mark ambiguous or unavailable links. If the only anchor disappears, the relation cannot manufacture an absolute timestamp.
- Distinguish point, containment window, continuous interval, ongoing as last reported, end unknown, interrupted segments, repeated occurrences and summary. Allow a duration without deriving start/end unless supported. Never interpret a still-open report as proof through the current clock.

### Illustrative requests for ADR review

These are **proposed examples**, not callable operations. Preserve the existing bridge envelope. Action and instance identifiers below are synthetic. Do not add these keys to the current strict payload or public extraction schema.

```json
[
  {"op":"diary.save_meal","args":{"instance":"db-A","action_id":"act-A","intent":"ate","occurred":{"start":"2026-03-08T13:00:00Z","end":"2026-03-08T13:00:00Z","precision":"exact","tz":"UTC"},"payload":{}}},
  {"op":"diary.save_meal","args":{"instance":"db-A","action_id":"act-B","intent":"edit","entry_id":"meal-A","expected_version":1,"payload":{"items":["A","B","B"],"item_keys":["K1","K2","K3"],"variations":{"version":1,"observations":[{"dimension":"pungency","scope":"item","item_key":"K3","comparison":"more"}]}}}},
  {"op":"diary.save_meal","args":{"instance":"db-A","action_id":"act-C","intent":"ate","time":{"shape":"date_only","local_date":"2026-03-07","basis":"logical_day","rollover_hour":3,"tz":"UTC"},"payload":{}}}
]
```

A and B return the same ID with versions 1 then 2. B omits occurrence and preserves it. Its payload is the complete reviewed replacement. Edits must merge untouched recognized fields from the version being edited, validate keys and preserve annotated items. Reject a lossy edit of an unknown future representation. C is a new entry and requires the new time contract. For comparison a valid existing typed meal remains `{"items":["A"],"portion":"small"}` with unchanged strict meaning. Clearing a previously reported portion is an explicit versioned change and must remove eligibility where required.

### Persistence, retries and recovery

1. The UI mints one opaque action ID per deliberate action and persists the pending intent privately before dispatch. Capture the chosen timestamp once. A retry must not use a new clock value. A new intentional repeat has a fresh ID, even for identical contents.
2. In one engine transaction check current database instance, replay receipt, authorization of the operation, expected versions, required live links and typed validation. Append version(s), affected-history markers and the local receipt together. Compare a canonicalized reviewed request using the existing local keyed-fingerprint approach. Use a separate namespace from intake. Never use external source references for retries.
3. A retry of A after B returns the original acknowledgement with `replayed=true` and opens the current version. It must never revert B. Same ID with changed payload returns a conflict. A stale edit with a new action ID returns conflict and keeps unsaved input. After retraction, a replay never resurrects the entry. An operation interrupted before commit leaves no partial history. After commit with a lost response, replay resolves the uncertainty.
4. Keep durable observations, links and history in backup and export according to their contracts. Keep device-local receipts, draft command tokens and pending UI operations out. Rotate database instance on restore. A stale action from before restore fails **before** replay lookup. Invalidate widget and notification actions too. Preserve recoverable owner text safely without silently applying it to the restored store.
5. Require a forward schema version barrier if a new reader contract can be misread by an older build, even if the data fits existing columns. A database newer than the running engine must refuse opening through the existing mechanism. No automatic downgrade or destructive reinstall. Exercise supported old backups, interrupted migration, failed restore rollback, valid restored history and an unknown future payload. Verify with disposable stores and both encrypted backup and export tools.

## 4. M00 starting inventory

This is a source-based risk register. It does not certify every downstream call. Before M01, complete the consumer inventory against the working commit with exact symbols, tests, and an explicit verdict for each use. Include query-all readers and callers of helpers.

| Code path | Why it needs attention | Test to require |
|---|---|---|
| `kinds.validate`, `check_food_variations`, `check_food_edit`, `Store._check_payload` | Current items and portion are required. Incomplete-draft validation alone does not authorize a manual fact. | Empty generic write fails, named sparse operation succeeds, invalid supplied enum still fails and orphan annotation is rejected. |
| `StoreView.current`, `as_of`, history, changed-since, version restore, `bridge.py` | Many callers see all current rows. Filtering centrally can also hide diary facts. | Before and after enrichment compare diary read, eligible reader, history cutoff and retraction. No unexpected duplicate or missing entry. |
| `quality_ledger._portion_weight` and both food loops | Unknown portion maps to usual and each item can receive a share. | Named food with missing portion reaches neither quantity-dependent path. A real usual portion still does. |
| `exposures.stomach_reading`, exposure rows, `effect_checks.py` | An unportioned recent meal can currently imply inferred “fed”. An envelope start can create false proximity. | Keep eating and felt fullness distinct. Document existing inference explicitly. Do not add sparse or date-only inputs to that inference without review. |
| `incompatibility.group_sittings`, `_plate`, `_eating_rules`, `agni.py`, `residual.py` | Midpoint grouping and context can imply an order or verdict. An empty plate can look reassuring. | Insert an unplaced meal between two timed meals. It cannot join sittings, infer conduct or establish a clear result. |
| `food.recent_items`, `recent_meals`, `food_variations.variation_summary`, `similar.py` | Name history, repeat templates, comparisons and recognition have different requirements. | Two B items remain distinct while a name suggestion can be unique. Sparse meals never inherit a portion. A missing follow-up is outside outcome denominators. |
| `habituation.py`, `analysis/fits.py`, `analysis/pairs.py`, `analysis/targets.py` | Partial food identity can reach learning or move a reaction into a time window. | Hold other facts constant and compare derived outputs with and without the sparse row. Only explicitly reviewed facts can affect outputs. Frozen offers remain byte-for-byte unchanged. |
| `entry/Food.kt`, `FormViewModel.kt`, `RecapViewModel.kt`, `DetailViewModel.kt`, `EntryVersion.kt`, `EffectCheck.kt` | Required fields, existing keys, pending text, empty summaries and live link validation. | Create, enrich, clear, reorder, repeat, undo and relink both sparse and legacy meals. No blank row or unsupported editor dropping data. |
| Today, tiles, Calendar, search, widget, Guide, kinds, map, generated views and `intake_commit.py` | A new local action can accidentally relax another writer or expose data. | Verify local-only fields are absent from public extraction, no private snippet escapes, and a proposal still needs review. Check map parity and packaged catalogues. |

## 5. Relationships and reconciliation

**One link has one authoritative representation.** A link records endpoint IDs, endpoint versions reviewed, relationship type, certainty and its own edit history. Reciprocal navigation is derived. An association is not permission to duplicate the referenced value. Reject self-links, invalid kinds, stale versions and cycles in ordering relationships. Plain associations need no chronological order. Apply visibility to both endpoints before counting or describing a link.

| Action or conflict | Required outcome |
|---|---|
| Reaction R names two possible meals | Preserve alternatives without choosing a cause. No legacy `food_after.meal` link. If a definite typed follow-up later qualifies, avoid two paths counting the same reaction. |
| Unlink R from A or retract A | Keep R and B. No live link to A after retraction. History can show an unavailable past reference privately. No silent relinking on restore or revision. |
| Existing typed follow-up has a required meal | Keep strict validation. Unlinking requires an approved lossless conversion or explicit replacement target. Until supported, offer correction and never discard the observation. |
| Duplicate or late source | Match by source identity and revision, never by timestamp alone. Respect current `record_passive` distinction between user dismissal and external reconciliation. Duplicate revision is inert. A permissible source reappearance is still tentative. |
| Revised or deleted confirmed source | Preserve confirmed data and words. Current store protects edited and confirmed drafts. Represent later source differences separately only through a reviewed contract. Do not promise source versions already discarded upstream. |
| Morning with night plus nap | Default to a standalone impression. Preserve reveal choice. Separate “link” and “confirm”. If an explicit combined action is supported it must validate both versions and commit atomically. A changed draft is a conflict, never permission to rate its replacement. |
| Two goals name one action | `habits.py` currently uses a shared catalogue log key for linked goals, and Today writes that key. New links must name the personal practice ID and occurrence ID. Leave ambiguous legacy attribution unresolved. Never multiply the underlying exposure. |

## 6. Independent review checklist

For each review, return **acceptable**, **revise** or **unverified** with a concrete counterexample, the affected file or screen and one test that would resolve it. A decision affecting hard rules, an ADR, a migration, retained data or user safety follows the repository's existing owner and review process. A model cannot grant those approvals.

- **A:** Trace a point, uncertain range, real short sleep, nap, unknown wakes and split night through each consumer. Check the before/after numbers, confidence, historical views, mixed-version UI and limits on existing mispaired data.
- **B:** Try to make one meal appear twice, become a standard portion, lose its second-serving identity, acquire time from the save clock, bypass a reference guard or reappear via an old action after restore.
- **C:** Trace a unique private phrase through linked entries, filters, counts, history, diagnostics, restore and public surfaces. Check the same journey without permissions, on a small screen and after a gap. Review across D and E before enabling sensitive paths.
- **Source and policy:** Unverified attribution, medical meaning, external intake eligibility and public-device behavior require the appropriate original source, permission or hardware evidence. They cannot be established by another language model's agreement.
