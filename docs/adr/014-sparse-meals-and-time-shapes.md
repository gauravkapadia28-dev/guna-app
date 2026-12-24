# ADR-014: Sparse manual meals, time shapes, and idempotent diary actions

- Status: **Phase 1 approved (2026-12-24)** — **Option 2, Phase 1 (`v14` timed sparse meals, `v13 → v14` migration, three-trigger `local_state` `diary_action:` receipt design, ADR-008 §4 override precedence preserved for timed singles)**; **Phase 2 (`v15` `date_only`) approved by the owner on 2026-12-24 and implemented**; Phase 3 (`v16` nullable `unknown_time` / uncertain links) remains **proposed** pending separate owner approval.
- Date: 2026-12-23
- Amends (if accepted): ADR-001 §1 (store schema **Option 2**: v13 → v14 timed sparse only, v15 `date_only`, forward barriers), ADR-001 §2 (new `diary.*` bridge ops); Phase 3 (`v16` or later separate approval) *only* would additionally amend hard rule 4 in `CLAUDE.md` (requires separate owner approval)
- References: ADR-001, ADR-003, ADR-004, ADR-008 ([§4 single-entry span override](008-spans-stretches-and-summaries.md#4-single-entries-override-a-span-for-their-day)), `G-MIG-1`–`G-MIG-3`, `G-RULE-1`, `G-INFER-1`, `G-PRIV-1`, `G-AI-1` (`docs/recording-and-intake-status.md`), `docs/recording-consumers.md` (M00), `docs/recording-prd.md` (§5.1, M1–M9), `docs/recording-design-review.md` (§3 Review B, §5, [pending action contract](../recording-design-review.md#persistence-retries-and-recovery)), `docs/recording-independent-review.md` (2026-12-23), `docs/recording-review-b.md`

> [!WARNING]
> Phases 1 and 2 are approved and implemented: `SCHEMA_VERSION = 15` ([engine/src/guna_engine/store/schema.py](../../engine/src/guna_engine/store/schema.py#L510)). The sections below are the design record, revised on 2026-12-23 to incorporate all independent review findings from [docs/recording-independent-review.md](../recording-independent-review.md) and all six decisions and reproduced findings from [Review B](../recording-review-b.md). [Phase 2 as built](#phase-2-as-built) records what the code does now. Phase 3 (`v16`, unknown time, uncertain links) is still **proposed** and authorizes **no** schema changes, sparse writes, validator relaxations, code edits, or migrations until separate approval is granted. All identifiers, entries, and payloads below are synthetic.

> **Independent v13 prerequisite:** Closing the generic `source="passive"` validation bypass for `food` and `food_after` on v13 does not depend on schema migration or sparse writes and is tracked separately as [M02a](../recording-work-packets.md#m02a) (now ready on owner direction).

## Context

In schema v13, saving a confirmed `food` entry requires both `items` and `portion` ([engine/src/guna_engine/kinds.py](../../engine/src/guna_engine/kinds.py#L234-L259); `data/kinds/entry_kinds.json`). A person who remembers only *"I ate"* cannot save a meal without inventing a dish name, a portion size, or a clock time they do not remember. Adding detail later should enrich the **same** meal identity rather than creating a duplicate or replacing it.

The M00 consumer audit ([docs/recording-consumers.md](../recording-consumers.md)) and independent review ([docs/recording-independent-review.md](../recording-independent-review.md)) identified the following blockers across the engine and Android app:

- **Top Blocker (Finding 3 — passive validation bypass; v13 fix tracked as [M02a](../recording-work-packets.md#m02a)):** [Store._check_payload](../../engine/src/guna_engine/store/store.py#L489-L504) exempts **every** row labelled `source="passive"` from payload validation, and [Store.record](../../engine/src/guna_engine/store/store.py#L594-L626) accepts `source="passive"` for `food` / `food_after` and marks them confirmed (`confirmed = source != "draft"`). With a synthetic exact occurrence, the local JSON bridge accepted both an empty `food` payload and a `food_after` referring to a nonexistent meal (`manual`, `draft`, and `import` controls were rejected).
- **HIGH — Write validation alone leaves malformed history active ([Review B](../recording-review-b.md)):** In a disposable v13 probe, a passive `food` row with `items=[null]` and an invalid portion caused [quality_ledger.py](../../engine/src/guna_engine/quality_ledger.py#L472) (`_items`) and [analysis/fits.py](../../engine/src/guna_engine/analysis/fits.py#L208) (`_uses`) to raise `AttributeError`, while [exposures.py](../../engine/src/guna_engine/exposures.py#L71) (`stomach_reading`) returned `"full"`.
- **HIGH — Pre-open backup receipt leak ([Review B](../recording-review-b.md)):** [GunaApp.kt](../../app/src/main/kotlin/app/guna/tracker/GunaApp.kt#L120) invokes [backUpBeforeUpdate](../../app/src/main/kotlin/app/guna/tracker/backup/BackupManager.kt#L136) before engine open when the installed build changes and backups are configured. [snapshot(source=...)](../../engine/src/guna_engine/backup.py#L129) copies the source without the schema version check used by `inspect` and `restore`. An unchanged v13 binary only knows its own `LOCAL_ONLY_TABLES`, so a proposed new `diary_actions` table is **not** cleared — a disposable test retained **1 synthetic receipt** in the v13 source snapshot even though v13 `inspect` then refused it.
- **HIGH — Undo reference bypass ([Review B](../recording-review-b.md)):** [Store.restore_version](../../engine/src/guna_engine/store/store.py#L844) checks kind and versions and appends the old row without re-validating `food_after.meal`. Reproduced: link A → B, retract A; a normal edit back to A raises `PayloadError`, whereas Undo to v1 appends v3 pointing to retracted A.
- **MEDIUM — Missing portion unlocks a learned parameter ([Review B](../recording-review-b.md)):** [analysis/fits.py](../../engine/src/guna_engine/analysis/fits.py#L134) (`parameters`) and [L208](../../engine/src/guna_engine/analysis/fits.py#L208) (`_uses`) count item names independently of the ledger. With 29 complete synthetic meals, adding one named unportioned row changed the count to 30 and made `tau.shali_rice` eligible (`30 >= 30`).
- **Compatibility — ADR-008 §4 single-entry span override precedence ([Review B](../recording-review-b.md)):** A blank same-day confirmed event switches [span_days](../../engine/src/guna_engine/spans.py#L85) from `span` to `entries` and removes a typical span exposure per [ADR-008 §4](008-spans-stretches-and-summaries.md#4-single-entries-override-a-span-for-their-day).
- `quality_ledger.py` substitutes `usual` (`1.0`) whenever `portion` is absent, `None`, or unrecognized, and skips `NO_FOOD_FACTOR` when an empty-`items` meal sits in the 24 h window (verified counterexample: an empty confirmed meal raised ledger confidence from **`0.5` to `1.0`**).
- `exposures.py` emits **`dose=1.0`** per item when `portion` is absent (verified counterexample on an unportioned item), and infers `stomach = ("fed", True)` for any recent `food` entry regardless of time shape or precision (verified: a `date_only` envelope starting at `03:00` caused an unfiltered reader to infer `"fed"` at `04:00`).
- `incompatibility.py`, `analysis/targets.py`, and `analysis/pairs.py` assume every `food` row has a real clock occurrence and do not filter sparse/unportioned/unnamed meals before grouping (verified counterexamples: an empty confirmed meal produced **19 clear pair verdicts** and **15 clear taste-clash verdicts**, and a blank meal at `12:40` bridged `12:00` and `13:20` meals into one sitting — dropping empty groups afterward cannot undo that join).
- `backup.py:191` and `BackupSection.kt:134` read/format `MAX(occurred_start)` directly (verified: a `date_only` meal returned **`03:00`** as the newest entry, which Android formats as a clock time).
- `store.py` and `bridge.py` lack a trusted manual sparse operation, `(source, kind)` enforcement, mandatory `instance` and `expected_version` on edits/relinks, and a local-only idempotency receipt namespace safe under unchanged v13 pre-open backup.
- `Form.kt`, `FormViewModel.kt`, `RecapViewModel.kt`, and `DetailViewModel.kt` enforce strict required fields, omit `expected_version` on edits/relinks, or use `Set`-based duplicate checks that conflate repeated servings (`["B", "B"]` vs `["B"]`).
- `food_after.meal` enforces a strict definite live confirmed non-`day_span` `food` reference (`G-MIG-2`), with no representation for uncertain/candidate meal links (M7).

This ADR proposes the storage, validation, reader-isolation, time-shape, link, idempotency, migration, and backup/restore contracts needed before M02 writes.

## Decision comparison

### Option A (Recommended): Extend `kind="food"` via a trusted manual sparse operation + explicit time shape + schema barrier

Keep one canonical `entry_id` with `kind = "food"` in `entry_versions`. First, close Finding 3 on v13 as [M02a](../recording-work-packets.md#m02a) by enforcing allowed `(source, kind)` combinations on generic `store.record` and `store.edit` (keeping valid passive collector paths intact; rejecting `source="passive"` for manual-only kinds like `food` and `food_after`). Add a dedicated trusted bridge/store write path (`diary.save_meal`) that validates supplied fields and variation invariants (`check_food_variations`, `check_food_edit`) while allowing omitted `items` and `portion` **only** for deliberate manual sparse meal saves. Keep generic `store.record`, `store.confirm_draft`, `store.merge_draft`, `intake.py`, `intake_commit.py`, and `public_extraction_schema.json` strictly unchanged. Use **Option 2** schema phasing (chosen in [Review B](../recording-review-b.md)): **`v14`** adds `time_shape` (default `'instant'`) and enables **timed sparse writes ONLY** (`date_only` rejected on write and failed closed on read); **`v15`** enables `date_only` support behind its own forward barrier; **`v16`** (or later separate owner approval) handles nullable `unknown_time` rebuild and uncertain links. Store idempotency receipts under a reserved `diary_action:<opaque ID>` key namespace inside the **already-excluded `local_state` table** (insert-only receipt semantics, distinct `diary_action_secret`, scoped mutation guards) so unchanged v13 pre-open snapshots never retain receipts.

- **Pros:**
  - Preserves one `entry_id`, one append-only version history, `Store.edit` (which cannot change `kind`), `Store.restore_version` (which requires matching `kind`), and `G-MIG-2` `food_after.meal` compatibility (`ref_kinds: ["food"]`).
  - Zero identity translation between "quick observation" and "detailed meal" as details arrive (M1 → M3 → M5 → M9).
  - Mirrors ADR-008's forward-barrier and opt-in reader-visibility pattern; clean v14 vs v15 separation prevents any Phase 1 build from misreading Phase 2 `date_only` rows.
  - Using `local_state` avoids the cross-version v13 pre-open backup receipt leak without patching already-installed v13 binaries.
  - Keeps `public_extraction_schema.json` and `intake_commit.py` completely isolated.
- **Cons:**
  - Requires resolving every existing `food` reader that assumes `portion`/`items`/instant time (including malformed legacy rows, `analysis/fits.py`, and `Store.restore_version`) before enabling writes.
  - Requires sequential schema bumps (`v14` timed sparse only, `v15` `date_only`) to prevent older binaries from misreading newer shapes.

### Option B (Fallback): Separate generic observation kind with read-only typed projections

Introduce a new kind (e.g., `meal_observation`) for sparse records and project it into a read-only `food` view once `items` and `portion` are present.

- **Pros:** Existing v13 `kind="food"` readers ignore an unknown kind automatically without immediate food-loop edits.
- **Cons:**
  - `Store.edit` forbids changing `kind`, and `Store.restore_version` checks matching `kind`, so promoting an observation into a real `food` row (or linking `food_after.meal`, which requires `ref_kinds: ["food"]`) forces either a second parallel ID or a complex identity-translation layer across `Calendar`, `Detail`, `food_variations`, `effect_checks`, and `history`.
  - Violates the simplicity requirement in PRD §5.1 unless Option A cannot prove reader isolation. Because M00 enumerated every reader in the repo and Option A isolates them cleanly with a v14 schema barrier, Option B is **not** recommended.

### Explicitly rejected alternatives

1. **Second journal in Android SharedPreferences / local JSON.** Splits the single source of truth (PRD §2.4), breaks `as_of`, backups, exports, version history, and `food_after` links.
2. **Abusing `draft_incomplete=1` / incomplete `exercise` drafts (`G-MIG-1`).** `G-MIG-1` authorizes incomplete drafts *only* while unconfirmed (`confirmed=0`). Confirmed manual sparse meals are real diary facts, not unconfirmed drafts. Using drafts would violate PRD §2.3 (three distinct states) and leave meals uncounted and trapped in the review inbox.
3. **Fake `"usual"` portion or placeholder dish name (e.g. `"unknown meal"`).** Corrupts `quality_ledger`, `exposures`, `food.recent_items`, `food.recent_meals`, and `habituation` by fabricating data the user never stated (hard rule 4, ADR-003).
4. **Blanket loosening of `kinds.validate` or `entry_kinds.json`.** Would allow accidental empty `store.record("food", {})`, incomplete `confirm_draft`, incomplete `merge_draft`, and sparse `intake_commit` payloads to silently enter the store.

## Resolving all M00 blockers (#1–#11) & Finding 3

Every unresolved case from [docs/recording-consumers.md §4](../recording-consumers.md#4-unresolved-cases-blocking-sparse-writes) and [docs/recording-independent-review.md](../recording-independent-review.md) has an explicit resolution rule below before M02 writes are permitted.

| M00 Blocker | Affected Paths & Verified Symbols | Resolution Rule |
|---|---|---|
| **#1** Identity, `(source, kind)` gate (Finding 3 / [M02a](../recording-work-packets.md#m02a)), malformed legacy history & validator isolation | [engine/src/guna_engine/kinds.py](../../engine/src/guna_engine/kinds.py#L234-L259) `validate`; [engine/src/guna_engine/store/store.py](../../engine/src/guna_engine/store/store.py#L489-L525) `Store._check_payload`; [L594-L626](../../engine/src/guna_engine/store/store.py#L594-L626) `Store.record`; [L618-L714](../../engine/src/guna_engine/store/store.py#L618-L714) `Store.edit`; [L759-L824](../../engine/src/guna_engine/store/store.py#L759-L824) `Store.confirm_draft` | **Top blocker (Finding 3, v13 fix tracked independently as [M02a](../recording-work-packets.md#m02a)):** labelling a row `source="passive"` currently exempts `food` and `food_after` from payload validation in `Store._check_payload` (`store.py:489`) and `Store.record` (`store.py:594`) marks them confirmed (`confirmed = source != "draft"`). **Required fix:** enforce allowed `(source, kind)` combinations on generic `store.record` and `store.edit` (keeping valid passive collector paths intact; rejecting `source="passive"` for manual-only kinds like `food` and `food_after`). Keep `validate` strict (`items`/`portion` required in `entry_kinds.json`). Add a separate internal validator `validate_sparse_food(payload)` called **only** by `Store.save_manual_meal(...)` (enforcing `kind="food"`, `source="manual"`, `confirmed=True`, `check_food_variations`, and `check_food_edit`). `store.record`, `confirm_draft`, `merge_draft`, and `intake_commit` accept **no** flag to invoke it. Invalid supplied enums, unknown keys, and orphan `item_keys`/`variations` are still rejected. **Malformed legacy history (HIGH):** write validation alone leaves malformed history active (verified probe: `items=[null]` + invalid portion caused `AttributeError` at `quality_ledger.py:472` and `analysis/fits.py:208`, and `exposures.py:71` returned `"full"`). Exclude invalid legacy rows from calculations, active references, and repeat templates **before** interpreting fields; keep raw history recoverable, **never** rewrite stored history, and distinguish invalid legacy rows from intentional sparse manual entries. |
| **#2** `quality_ledger.py` fallback removal & malformed-row guard | [engine/src/guna_engine/quality_ledger.py](../../engine/src/guna_engine/quality_ledger.py#L213-L216) `_portion_weight`; [L236-L250](../../engine/src/guna_engine/quality_ledger.py#L236-L250) `_amount`; [L472](../../engine/src/guna_engine/quality_ledger.py#L472) `_items`; [L498-L518](../../engine/src/guna_engine/quality_ledger.py#L498-L518) `_report`; [L592-L600](../../engine/src/guna_engine/quality_ledger.py#L592-L600) **Food Loop 1**; [L611-L647](../../engine/src/guna_engine/quality_ledger.py#L611-L647) **Food Loop 2** | **Verified counterexamples:** (a) an empty confirmed meal raised ledger confidence **`0.5 → 1.0`**; (b) `items=[null]` raised `AttributeError` at `_items` (`quality_ledger.py:472`). Exclude invalid legacy rows before interpreting fields (never rewriting stored history). Change `_portion_weight(payload)` from `float` to `float \| None`: return `None` when `"portion"` is absent, `None`, or unrecognized (explicit `"usual"` still returns `1.0`). Update callers: (a) **Food Loop 1 (quality axes, L592–L600):** if `weight is None` or `not items`, `continue` (0 contribution to `ledger`, `contributions`, and `unprofiled`). (b) **Food Loop 2 (action channel, L611–L647):** if `weight is None` or `not items`, `continue` (0 contribution to `action`, `pushed`, `missing_properties`, `rules_used`, and `lacked` — do **not** emit `"item_identity"`). (c) **`_report` (L498–L518):** filter **before** confidence calculation using `portioned_food = [e for e in window["food"] if _items(e) and _portion_weight(e.payload) is not None]`; skip unportioned/unnamed entries in the `total`/`profiled` loop **and** test `if not portioned_food:` before applying `NO_FOOD_FACTOR` (`0.5`). (d) **`_amount` (L248–L249, `type == "portion"`):** returns `None` when `_portion_weight` returns `None`, without relabeling missing food portion as `tz_unreadable` (guard explicitly in `quality_reading` so `input_qualities.json` `food_*` rules skip cleanly with reason `missing_portion` instead of setting `tz_unreadable = True`). |
| **#3** `exposures.py` `_food_rows` fallback & invalid-portion guard | [engine/src/guna_engine/exposures.py](../../engine/src/guna_engine/exposures.py#L71) `stomach_reading`; [L184-L209](../../engine/src/guna_engine/exposures.py#L184-L209) `_food_rows` | **Verified counterexamples:** (a) an unportioned item received **`dose=1.0`**; (b) an invalid portion string fell through `exposures.py:71` and returned `("full", True)`. Guard `weight = _portion_weight(meal.payload)`: when `weight is None`, `continue` (do not emit a fabricated `dose=1.0` exposure row per item). Real `portion="usual"` still emits `1.0`. Exclude invalid legacy rows and non-instant / imprecise entries before day bucketing and stomach inference. |
| **#4** Time-shape contract, Option 2 schema split (`v14`/`v15`/`v16`), pre-grouping exclusion (incl. fitting) & ADR-008 §4 span override | [engine/src/guna_engine/store/store.py](../../engine/src/guna_engine/store/store.py#L303-L338) `StoreView.current`; [engine/src/guna_engine/incompatibility.py](../../engine/src/guna_engine/incompatibility.py#L74-L93) `group_sittings`; [engine/src/guna_engine/exposures.py](../../engine/src/guna_engine/exposures.py#L60-L74) `stomach_reading`; [engine/src/guna_engine/similar.py](../../engine/src/guna_engine/similar.py#L127-L141) `_stomach`; [engine/src/guna_engine/analysis/targets.py](../../engine/src/guna_engine/analysis/targets.py#L255-L276) `_entries`; [engine/src/guna_engine/analysis/pairs.py](../../engine/src/guna_engine/analysis/pairs.py#L214-L255) `_sittings`; [engine/src/guna_engine/analysis/fits.py](../../engine/src/guna_engine/analysis/fits.py#L134) `parameters` & [L208](../../engine/src/guna_engine/analysis/fits.py#L208) `_uses`; [engine/src/guna_engine/spans.py](../../engine/src/guna_engine/spans.py#L85) `span_days` | **Verified counterexamples:** (a) an empty confirmed meal produced **19 clear pair verdicts** and **15 clear taste-clash verdicts**; (b) a blank meal at **`12:40` bridged `12:00` and `13:20` meals into one sitting** (dropping empty groups afterward cannot undo that join); (c) **MEDIUM — fit threshold (`analysis/fits.py:134`, `:208`):** adding one named unportioned row raised `tau.shali_rice` uses from **29 → 30** and made it eligible (`30 >= 30`). **Pre-grouping & fitting rule:** filter invalid, sparse, unportioned, unnamed, and non-`'instant'` meals **before** sitting grouping, confidence calculation, verdicts, linked outcomes, **and parameter fitting** (require 29 until an actual portion is supplied, and 29 again after clearing it). **Option 2 schema phases (chosen):** **`v14`** = timed sparse writes ONLY (`date_only` rejected on write, failed closed on read); **`v15`** = `date_only` support; **`v16`** (or later separate approval) = nullable `unknown_time` rebuild. **ADR-008 §4 exception (`spans.py:85`):** a blank same-day confirmed event switches `span_days` from `span` to `entries` and removes a typical span exposure per [ADR-008 §4](008-spans-stretches-and-summaries.md#4-single-entries-override-a-span-for-their-day). Preserve this for timed singles, document the exception to blanket invariance, and specify how `date_only` singles participate in day-level overrides before Phase 2 (`v15`) without entering timed queries. Dated rows are never C1 continuations. Note: default `time_shape='instant'` includes legacy approximate, `part_of_day`, and span rows — callers must check precision and validity independently. |
| **#5** Timed sparse meal → inferred `"fed"` (Review B Decision 1) | [engine/src/guna_engine/exposures.py](../../engine/src/guna_engine/exposures.py#L60-L74) `stomach_reading`; [engine/src/guna_engine/similar.py](../../engine/src/guna_engine/similar.py#L127-L141) `_stomach` | Allow inferred `"fed"` **ONLY** for an actual confirmed, **precisely timed** sparse meal within the existing 3 h window. Display **`"Eating recorded · amount unknown"`** and mark the inference explicitly; explicit user reports take priority. **Crucial precision rule:** the default `time_shape='instant'` includes legacy approximate, `part_of_day`, and span rows — callers must check precision and validity independently. At `10:00`, a `09:00–13:00` `part_of_day` window **cannot** prove earlier eating; an exact `09:00` manual marker **can**; neither supplies a portion. `date_only`, invalid, and unconfirmed rows cannot establish proximity and yield `(None, False)` / `("unknown", None)`. |
| **#6** Idempotent write contract, `local_state` receipt namespace (pre-open backup fix), edit routing & `expected_version` | [engine/src/guna_engine/bridge.py](../../engine/src/guna_engine/bridge.py#L263-L464); [engine/src/guna_engine/backup.py](../../engine/src/guna_engine/backup.py#L129) `snapshot`; [app/src/main/kotlin/app/guna/tracker/GunaApp.kt](../../app/src/main/kotlin/app/guna/tracker/GunaApp.kt#L120); [app/src/main/kotlin/app/guna/tracker/backup/BackupManager.kt](../../app/src/main/kotlin/app/guna/tracker/backup/BackupManager.kt#L136); [app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt](../../app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt#L698-L716) `editArgs`; [app/src/main/kotlin/app/guna/tracker/entry/DetailViewModel.kt](../../app/src/main/kotlin/app/guna/tracker/entry/DetailViewModel.kt#L105-L125) `fixMealRef`; [app/src/main/kotlin/app/guna/tracker/entry/RecapViewModel.kt](../../app/src/main/kotlin/app/guna/tracker/entry/RecapViewModel.kt#L150-L223) | Add `diary.save_meal` / `diary.retract_meal` (and Phase 3 `diary.link` / `diary.unlink`) with **required** `instance` (`store.db_id`, checked **before** replay), `action_id`, and (for edits/relinks/retracts) **required** reviewed `expected_version`. **Revised physical storage (HIGH pre-open backup leak fix):** store receipts under a reserved `diary_action:<opaque ID>` key namespace inside the **already-excluded `local_state` table** (insert-only receipt semantics, distinct `diary_action_secret`, scoped mutation guards; keep `db_id` and other local keys writable) — see [§2 below](#2-local-only-diary-action-receipts-revised-for-v13-pre-open-backup-compatibility). Store original ack including original `time_shape`; return latest `current_version` and current `retracted` status separately (never use a live-only lookup rejecting the tombstone). Follow the [pending action contract](../recording-design-review.md#persistence-retries-and-recovery) for double taps, process death, and Recap rows; a restored instance requires fresh review (never retag an old pending command with a new instance). **Edit routing (Decision 6):** route eligible manual meal edits and retractions through the diary op; preserve source and strict validation for other writers; review affected versions of **both** endpoints for relinks; prevent generic edit, merge, or Undo from bypassing guards or converting time shapes accidentally. Update `FormViewModel.editArgs` and `DetailViewModel.fixMealRef` to pass `expected_version` (preserving unsaved input on conflict) and `RecapViewModel.save` to mint one stable `action_id` per row (checking partial success). |
| **#7** Uncertain/possible meal link, orphaned follow-up edits & **Undo reference guard** | [engine/src/guna_engine/store/store.py](../../engine/src/guna_engine/store/store.py#L505-L525) `_check_payload`, [L667-L675](../../engine/src/guna_engine/store/store.py#L667-L675) `Store.edit`, [L844](../../engine/src/guna_engine/store/store.py#L844) `Store.restore_version`; `food_after.meal` (`G-MIG-2`) | Keep `food_after.meal` strictly for **one** definite live confirmed non-`day_span` `food` target (`G-MIG-2` unchanged). Keep `allow_span_meal_ref=True` only when `meal` is unchanged on an existing legacy `food_after`. **Orphaned follow-up rule (Decision 4):** allow correction of other fields (e.g., `effects`) on an existing follow-up whose **unchanged** target was subsequently retracted (`keep_legacy_retracted_ref`), keeping the unavailable label and no active backlink. **HIGH — Undo reference bypass (`Store.restore_version` at `store.py:844`):** currently checks kind and versions and appends without re-validating `food_after.meal` (reproduced: A → B, retract A; edit back to A raises `PayloadError`, Undo to v1 appends v3 pointing to retracted A!). Require validating **any changed link inside the transaction before append** on every path, including Undo (incl. draft, span, missing, and wrong-kind controls). Preserve legitimate undo of a sparse manual meal and of a confirmed watch draft. Distinct from restoring an entire backup. **Owner decision (hard rule 4 / Phase 3):** uncertain-link storage (`entry_links` vs relaxed `food_after`) remains an owner decision — do not abuse `food_after.meal` for candidate links. |
| **#8** Shared parser & duplicate-preserving repeat check | [app/src/main/kotlin/app/guna/tracker/entry/RecapViewModel.kt](../../app/src/main/kotlin/app/guna/tracker/entry/RecapViewModel.kt#L110-L147) `findDuplicates`; [app/src/main/kotlin/app/guna/tracker/entry/Form.kt](../../app/src/main/kotlin/app/guna/tracker/entry/Form.kt#L37-L81) | Replace `RecapViewModel`'s comma-only split and `Set`-based `setKey in existingItemSets` with a shared ordered parser/preview helper (in `entry/Food.kt` or `entry/ItemParser.kt`) used by both Form and Recap. Preserve duplicates (`["B", "B"] != ["B"]`), order, Unicode, case, and internal punctuation; offer *"Keep as one"* on ambiguous separators; consume IME pending text exactly once. Change `findDuplicates` to compare ordered folded **multisets/lists** (`List<String>`), never `Set<String>`. Verify repeated servings by key after reorder and explicit removal. |
| **#9** Public extraction & forward schema barriers (Option 2) | [data/generated/recording/public_extraction_schema.json](../../data/generated/recording/public_extraction_schema.json); [engine/src/guna_engine/intake_commit.py](../../engine/src/guna_engine/intake_commit.py#L200-L270); [engine/src/guna_engine/store/schema.py](../../engine/src/guna_engine/store/schema.py#L450-L473) | Keep `public_extraction_schema.json` **byte-for-byte unchanged** — no `diary.*`, `time_shape`, `time_meta`, `action_id`, or `instance` keys enter extraction. **Option 2 (chosen):** bump `SCHEMA_VERSION` from `13` → **`14`** (timed sparse writes ONLY; `date_only` rejected on write and failed closed on read), then bump to **`15`** before enabling `date_only` writes (Phase 2), and reserve **`16`** (or later separate owner approval) for the nullable `unknown_time` rebuild (Phase 3). Older binaries hit `SchemaTooNewError` instead of misreading newer rows. Future builds must also refuse newer source schemas in `backup.snapshot(source=...)` before creating/replacing a snapshot. |
| **#10** Secondary denominator & fitting rules | [engine/src/guna_engine/habituation.py](../../engine/src/guna_engine/habituation.py#L174-L211) `taste_habit`; [engine/src/guna_engine/effect_checks.py](../../engine/src/guna_engine/effect_checks.py#L47-L100) `item_key`, `check_rows`; [engine/src/guna_engine/analysis/pairs.py](../../engine/src/guna_engine/analysis/pairs.py#L183-L255) `_meal_outcomes`, `_sittings`; [engine/src/guna_engine/analysis/fits.py](../../engine/src/guna_engine/analysis/fits.py#L134) `parameters` & [L208](../../engine/src/guna_engine/analysis/fits.py#L208) `_uses` | **Unnamed/unportioned meals stay out of item comparisons and dose-dependent fitting even with a follow-up.** (a) **`habituation.taste_habit` (L186–L206):** filter `meals` to entries with non-empty `items` before counting `unknown` and computing `confidence = 1 - unknown / len(meals)` (default: skip unnamed sparse meals). (b) **`effect_checks.check_rows` (L80–L100):** continue returning `None` from `item_key` for unnamed meals and keep them out of item-keyed `CheckRow` stats (document omission reason `unnamed_exposure` for M05). **Note:** independent review verified [StoreView.history](../../engine/src/guna_engine/store/store.py#L374) already applies the historical cutoff, so switching to a private method for that reason is unnecessary. (c) **`analysis/pairs.py` (`_meal_outcomes`, `_sittings`):** bound `_meal_outcomes` with `now` and exclude `day_span`/non-instant targets via `_link_problem`; filter sparse/unnamed/non-instant/invalid meals **before** grouping/verdicts/linked outcomes so unnamed meals never inflate `len(sittings)` or enter item comparisons even when linked to a follow-up. (d) **`analysis/fits.py` (`parameters` L134, `_uses` L208):** exclude unportioned, unnamed, invalid (`items=[null]`), and non-instant/imprecise meals before counting uses — verified 29→30 threshold case for `tau.shali_rice` must stay at 29 until an actual portion is supplied, and return to 29 after clearing it. |
| **#11** Restore preview, pre-open backup & single half-open envelope | [engine/src/guna_engine/backup.py](../../engine/src/guna_engine/backup.py#L129) `snapshot`, [L175-L205](../../engine/src/guna_engine/backup.py#L175-L205) `inspect` ([L191](../../engine/src/guna_engine/backup.py#L191)); [app/src/main/kotlin/app/guna/tracker/backup/BackupSection.kt](../../app/src/main/kotlin/app/guna/tracker/backup/BackupSection.kt#L130-L138) ([L134](../../app/src/main/kotlin/app/guna/tracker/backup/BackupSection.kt#L134)) | **Verified defects:** (a) a `date_only` meal yields **`03:00`** as the newest entry in `backup.py:191`, and `BackupSection.kt:134` formats it as a clock time; (b) `snapshot(source=...)` at `backup.py:129` copies without schema check, leaking a proposed new table on unchanged v13. For future builds, refuse newer source schemas before creating/replacing a snapshot (preserving existing destination on rejection; continue supporting older snapshots without migrating the source). For `v15` `date_only`, preserve the **selected date** (not clock time!) in backup/restore preview and Calendar even after a zone or rollover change; forbid turning a missing instant into `"No entries"`; test date-only-only and mixed snapshots; enforce **one half-open envelope convention** (`[day_start_utc, next_day_start_utc)`) throughout. Require open, inspect, restore, **and pre-open backup** checks across `v13`, `v14`, and `v15`. |

> [!NOTE]
> Nonfood risks N1–N8 from [docs/recording-consumers.md §5](../recording-consumers.md#5-nonfood-risks-table) (e.g., `ac_fan` `MIN_HOURS`, `fresh_air.default_minutes`, `_hours_awake_after`, `medicine._relative_amount`, `buildTernaryDays`, `_eating_rules`, `habits.log_key`, `gunas` awakenings) remain on their own review paths and are **not** changed by ADR-014.

## Schema phases (Option 2 chosen: v14 → v15 → v16)

### 1. New columns on `entry_versions` (additive in v14; Option 2 phasing)

**Option 2 (chosen in [Review B](../recording-review-b.md)):** Phase 1 (`v14`) and Phase 2 (`v15`) keep `occurred_start` and `occurred_end` `NOT NULL` and keep existing `CHECK` constraints untouched (no table rebuild needed, preserving hard rule 4's two-clock rule), while separating timed sparse writes from `date_only` writes across distinct schema versions:

```sql
-- v14 (Phase 1 — timed sparse writes ONLY):
ALTER TABLE entry_versions ADD COLUMN time_shape TEXT NOT NULL DEFAULT 'instant'
    CHECK (time_shape IN ('instant', 'date_only', 'unknown_time'));
ALTER TABLE entry_versions ADD COLUMN time_meta TEXT;
```

- Existing rows receive `time_shape = 'instant'`, `time_meta = NULL`. No existing row changes meaning.
- **Precision caveat:** the default `time_shape = 'instant'` includes legacy `exact`, `within_30min`, `part_of_day`, and `day_span` rows. Callers (such as `stomach_reading`, sitting grouping, and fitting) must check `precision` and validity independently — never treat `time_shape == 'instant'` alone as proof of a precise clock point.
- **`v14` (Phase 1 — timed sparse writes ONLY):** writes only `time_shape = 'instant'`, `time_meta = NULL` (using existing `exact`, `within_30min`, `part_of_day` rules). **`date_only` and `unknown_time` are rejected on write and failed closed on read** in `v14`.
- **`v15` (Phase 2 — `date_only` support, separate schema bump):** enables writing `time_shape = 'date_only'` with `time_meta` holding canonical JSON:
  `{"local_date":"YYYY-MM-DD","basis":"logical_day","rollover_hour":3,"tz":"UTC"}`
  (or `"basis":"civil_day"` when rollover does not apply).
  For `date_only`, `occurred_start` and `occurred_end` store **only a half-open local-day lookup envelope** — `[day_start_utc, next_day_start_utc)` using the day's own `tz` and `rollover_hour` at save time (**one half-open envelope convention throughout**, never mixed inclusive `02:59:59.999999Z` bounds, never noon, midnight point, capture time, or a `day_span` / `stay`). Every reader that asks "when did it happen?" (including `backup.inspect`, `BackupSection.kt`, and Calendar) reads `time_shape` and `time_meta`, **never** the lookup envelope. **Dated rows are never C1 continuations.** Before enabling `v15` writes, specify how a `date_only` single participates in [ADR-008 §4](008-spans-stretches-and-summaries.md#4-single-entries-override-a-span-for-their-day) day-level overrides without entering timed queries.
- **`v16` (or later separate owner approval — Phase 3 `unknown_time`):** `'unknown_time'` is **not writable** in `v14` or `v15` (rejected by the store until Phase 3 owner approval). Making `occurred_start`/`occurred_end` nullable requires a table rebuild in `v16` (preserving `row_id`, indexes, and append-only triggers as `_V10` did in [schema.py](../../engine/src/guna_engine/store/schema.py#L294-L327)) **and** an explicit owner amendment to hard rule 4.

### 2. Local-only diary action receipts (revised for v13 pre-open backup compatibility)

> [!CAUTION]
> **Reproduced HIGH cross-version leak ([Review B](../recording-review-b.md)):** [GunaApp.kt](../../app/src/main/kotlin/app/guna/tracker/GunaApp.kt#L120) calls [backUpBeforeUpdate](../../app/src/main/kotlin/app/guna/tracker/backup/BackupManager.kt#L136) before engine open when the installed build changes and backups are configured. [snapshot(source=...)](../../engine/src/guna_engine/backup.py#L129) copies the source **without** the schema version check used by `inspect` and `restore`. An already-installed v13 reader only knows its own `LOCAL_ONLY_TABLES = frozenset({"intake_actions", "local_state"})` ([schema.py](../../engine/src/guna_engine/store/schema.py#L444)). In Review B's disposable test, adding a proposed new `diary_actions` table caused the unchanged v13 source snapshot to retain **1 synthetic receipt** even though v13 `inspect` then refused that snapshot. Adding `diary_actions` to a simulated new engine's exclusion list removed it, but a new check cannot patch already-installed v13 readers.

**Revised recommendation (preferred for v13 compatibility):**

- Store diary action receipts in a **reserved `diary_action:<opaque ID>` key namespace inside the already-excluded `local_state` table** (no new `diary_actions` table required):
  - `local_state` is already in v13's `LOCAL_ONLY_TABLES` and excluded by both `backup._clear_local_only()` and `export.dump()`. In Review B's disposable test, the unchanged v13 source snapshot retained **zero local rows and zero marker bytes**, and `export` omitted the marker.
  - Enforce **insert-only receipt semantics** in `local_state`. In a disposable v13 store with `recursive_triggers=0`, update and delete guards alone allowed `INSERT OR REPLACE` to overwrite a synthetic receipt. Before migration, prove duplicate inserts, replacement, upsert, deletion, and key renames into or out of the namespace cannot mutate a receipt. Include a duplicate-key check before insertion, use an exact prefix match (the underscore is a wildcard in SQL `LIKE`), and test both recursive trigger settings. Keep `db_id`, `diary_action_secret`, and unrelated local keys writable. Verify cleanup on a backup copy still works.
  - Keep a **distinct HMAC-SHA256 secret** key `diary_action_secret` in `local_state` (separate from `intake_commit.SECRET_KEY = "intake_action_secret"` at [intake_commit.py](../../engine/src/guna_engine/intake_commit.py#L32)).
  - **No** legacy `profile_items` replay fallback (unlike `intake_commit.py` L162–L167).
  - *Alternative requirement:* if a separate `diary_actions` table is ever kept instead of the `local_state` namespace, the proposal must demonstrate equivalent protection against the **unchanged v13 `snapshot(source=...)` path**.
- **Future-build pre-open backup guard:** In future builds, `snapshot(source=...)` must refuse newer source schemas (`user_version > SCHEMA_VERSION`) **before** creating or replacing a snapshot, preserving any existing destination file intact on rejection. Continue supporting older snapshots without migrating the source.
- **Verification before enabling writes:** Verify rollback, receipt immutability, export omission, snapshot sanitization, and `db_id`/secret rotation in the actual implementation before enabling diary writes.
- **Receipt payload & replay semantics:**
  - `value` stores minimal non-text metadata representing the **original acknowledgment including original `time_shape`**: `{"entry_id": "...", "version": 1, "op": "create", "time_shape": "instant", "retracted": false}`.
  - On replay, return the original acknowledgment (`"version": 1`, `"time_shape": ...`, `"replayed": true`) plus the latest `current_version` and current `retracted` status computed separately — **never** use a live-only lookup that rejects a retracted tombstone.
- **Pending action contract ([design review](../recording-design-review.md#persistence-retries-and-recovery)):**
  - Persist the pending action privately before dispatch (covering double taps, process death, and Recap rows — one stable `action_id` per Recap row).
  - A restored database instance requires **fresh review** — **never** retag an old pending command with a new `instance` / `db_id`.
- **`instance` (`store.db_id`) is mandatory** on every `diary.*` write (stricter than `intake_commit.py` L145 where `reviewed_db_id` is optional). Check order inside `BEGIN IMMEDIATE`:
  1. Verify `instance == store.db_id` (**before** replay lookup — stale post-restore actions fail immediately with `stale_instance`).
  2. Compute HMAC-SHA256 fingerprint of the canonicalized request (op, intent, entry_id, expected_version, occurred/time, payload, flags).
  3. Look up `local_state` at key `diary_action:<action_id>`:
     - Found + `hmac.compare_digest` matches → return stored original ack (including original `time_shape`) with `"replayed": true`, plus latest `"current_version"` and current `"retracted"` status (never failing because the entry was later edited or retracted).
     - Found + digest differs → raise `ConflictError` / `action_id_reused`.
  4. Validate authorization, `expected_version` (mandatory on edit/relink/retract), live target guards (including any changed link on Undo/edit), and payload rules.
  5. Append `entry_versions` row(s) + insert `local_state` receipt (`diary_action:<action_id>`) atomically.

### 3. Phase 3 (deferred pending owner review): `entry_links` table for uncertain/relative links

Deferred out of v14/v15 so Phases 1–2 ship minimally. Sketched here so M7 wire contracts stay forward-compatible:

- Append-only `entry_links (row_id, link_id, version, from_id, from_version, to_id, to_version, relation, certainty, note, logged_at, retracted)` with `no_update`/`no_delete` triggers.
- One authoritative representation per link; reciprocal backlinks are derived on read.
- `certainty` in `('possible', 'confirmed')`; `relation` in `('after_meal', 'associated')`.
- Rejects self-links, wrong endpoint kinds, stale `from_version`/`to_version`, and cycles in ordering relations.
- Independent from `food_after.meal`: an uncertain/candidate reaction **never** writes to `food_after.meal`, and if a reaction is later upgraded to a definite single-meal `food_after.meal`, the `possible` candidate links are closed in the same transaction so no reaction is double-counted.
- Retracting a target removes it from active backlinks immediately; the owning observation remains untouched and private history shows the earlier unavailable reference.

## Phase 2 as built

Phase 2 is in `SCHEMA_VERSION = 15` (`store/schema.py`). `_V15` only adds an index on `(time_shape, occurred_start) WHERE time_shape != 'instant'`. The forward barrier is `migrate`, which raises `SchemaTooNewError` when `user_version` is above the engine's own version. Code: `store/time_shape.py`, `store/store.py`, `bridge.py`.

- **Stored shape.** `time_shape = 'date_only'`. `time_meta` is canonical JSON with keys `basis`, `local_date`, `tz`, and `rollover_hour` for `logical_day` only, for example `{"basis":"logical_day","local_date":"2026-03-07","rollover_hour":3,"tz":"UTC"}`. Stored `precision` is `part_of_day` (`ENVELOPE_PRECISION`). It never means a part of the day was stated.
- **Lookup envelope, never shown.** `occurred_start` and `occurred_end` hold only `[day start, next day start)` in UTC. Readers that say *when* use `local_date`. The envelope is not shown to him.
- **Opt-in reads.** `StoreView.current(include_date_only=True)` and the `store.current` argument of the same name; the default is off. Timed readers (exposures, sittings, stomach, fits, pairs, targets, habituation, quality ledger) use the default, so a date-only meal never enters timed proximity, sittings, stomach, fits or exposures. Opt-in readers: `calendar.month` and `calendar.day`, `diary.search`, `span_days`, food-variation templates and `food.recent_items` (names only), and the weekly review.
- **Fails closed.** A date-only row is readable only when it is `kind = food`, `source = manual` and its `local_date` parses (`_shape_ok`, `read_date_only`).
- **Write.** `diary.save_meal` takes `time: {shape: "date_only", local_date, basis, rollover_hour?, tz}` in place of the timed fields. `shape: "instant"` is the timed form. Giving both is refused.
- **Refused day.** A chosen date whose day has not begun (its start is after `logged_at`) is refused with `PayloadError` on `time.local_date`. Today is allowed.
- **Edits.** An edit that gives no time keeps the entry's shape and date. A new `date_only` time replaces the date. Giving a timed time to a date-only meal needs `occurred`, `precision` and `tz` together, and the meal becomes `instant`.
- **Spans.** A date-only meal overrides a span on its chosen local date, whatever its zone or rollover (ADR-008 §4; `spans.span_days`).
- **No C1 continuation.** Continuations require `time_shape == 'instant'` (`calendar_view._can_continue`), so a dated row is never a continuation.
- **Backup.** `backup.inspect` returns `newest_entry` (the latest timed `instant` entry) and `newest_date` (the latest date-only meal date). The envelope is never reported as a time.
- **Forward barrier.** An engine with `SCHEMA_VERSION` 14 or lower refuses a v15 file with `SchemaTooNewError`, so it cannot open, inspect or restore it.
- **Not built.** The `include_unplaced` flag in the Phase 2 example in section D does not exist. Calendar uses `include_date_only`.
- **Open.** `analysis/runner.py` (`_earliest_occurred`) reads `MIN(occurred_start)` without a `time_shape` filter. A date-only envelope starts at or before any time that day, so this only reaches back further. Not yet changed.

## Before / after JSON examples (v13 → v14)

All bridge calls keep the existing envelope (`{"v": 1, "id": "...", "op": "...", "args": {...}}` → `{"v": 1, "id": "...", "ok": true|false, ...}`).

### A. Minimal meal (`"I ate now"` — M1, Phase 1)

- **v13:** Rejected by `store.record` (`PayloadError("items", "items is required")`).
- **v14 request (`diary.save_meal`):**
```json
{
  "op": "diary.save_meal",
  "args": {
    "instance": "db-A",
    "action_id": "act-001",
    "intent": "ate",
    "occurred": {
      "start": "2026-03-08T13:00:00Z",
      "end": "2026-03-08T13:00:00Z",
      "precision": "exact",
      "tz": "UTC"
    },
    "payload": {}
  }
}
```
- **v14 stored row (`entry_versions`):** `entry_id="meal-A"`, `version=1`, `kind="food"`, `payload="{}"`, `occurred_start="2026-03-08T13:00:00.000000Z"`, `occurred_end="2026-03-08T13:00:00.000000Z"`, `precision="exact"`, `time_shape="instant"`, `time_meta=null`, `source="manual"`, `confirmed=1`.
- **v14 response:**
```json
{
  "ok": true,
  "result": {
    "action_id": "act-001",
    "entry_id": "meal-A",
    "version": 1,
    "current_version": 1,
    "time_shape": "instant",
    "replayed": false
  }
}
```

### B. Full pre-existing meal (unchanged strict meaning)

- **v13 & v14 payload:** `{"items": ["A"], "portion": "small"}` via either `store.record` or `diary.save_meal`.
- **Behavior:** Identical in v13 and v14 (`time_shape="instant"`, `time_meta=null`). Contributes to `quality_ledger` (small weight), `exposures._food_rows`, `food.recent_meals`, and `incompatibility.group_sittings` exactly as before.

### C. Enriched meal edit (`items`, `item_keys`, `variations` — M3–M5)

- **v14 request (`diary.save_meal`, intent `"edit"`):**
```json
{
  "op": "diary.save_meal",
  "args": {
    "instance": "db-A",
    "action_id": "act-002",
    "intent": "edit",
    "entry_id": "meal-A",
    "expected_version": 1,
    "payload": {
      "items": ["A", "B", "B"],
      "item_keys": ["K1", "K2", "K3"],
      "variations": {
        "version": 1,
        "observations": [
          {
            "dimension": "pungency",
            "scope": "item",
            "item_key": "K3",
            "comparison": "more"
          }
        ]
      }
    }
  }
}
```
- **Behavior:** Appends `version=2` under `entry_id="meal-A"`, preserving `occurred_*`, `precision`, `tz`, `time_shape`, and `time_meta` because `occurred`/`time` are omitted. `portion` remains absent (so quantity-dependent readers still skip it). Removing `K3` or its observation without `"clear_variations": true` fails `check_food_edit`.

### D. Date-only meal (**v15** / Phase 2 — rejected in **v14**; never midnight/noon/now/`day_span`/`stay`)

- **v13:** No valid representation; callers would be forced to invent a clock time or misuse `day_span`.
- **v14 (Option 2):** `time.shape="date_only"` is **rejected on write** and **failed closed on read** — timed sparse writes only in v14.
- **v15 request (Phase 2):**
```json
{
  "op": "diary.save_meal",
  "args": {
    "instance": "db-A",
    "action_id": "act-003",
    "intent": "ate",
    "time": {
      "shape": "date_only",
      "local_date": "2026-03-07",
      "basis": "logical_day",
      "rollover_hour": 3,
      "tz": "UTC"
    },
    "payload": {}
  }
}
```
- **v15 stored row:** `time_shape="date_only"`, `time_meta="{\"basis\":\"logical_day\",\"local_date\":\"2026-03-07\",\"rollover_hour\":3,\"tz\":\"UTC\"}"`, `precision="part_of_day"` (half-open lookup envelope only: `[2026-03-07T03:00:00.000000Z, 2026-03-08T03:00:00.000000Z)` — strictly tagged `time_shape="date_only"` so no reader treats it as a continuous meal, a point at `03:00`, or an inclusive endpoint; **never** a C1 continuation).
- **Old-reader & restore-preview behavior:** Older `v13` and `v14` engines refuse to open/inspect/restore a `v15` DB (`SchemaTooNewError`). In `v15`, `StoreView.current()` omits `time_shape != "instant"` by default; `calendar_view` / diary reads pass `include_unplaced=True` and render *"7 Mar · time not recorded"*, preserving the selected date even after a zone or rollover change. `backup.inspect` and `BackupSection.kt` preserve `"7 Mar"` (never `03:00` clock time and never `"No entries"` when date-only rows exist). Before enabling `v15` writes, specify how a `date_only` single participates in [ADR-008 §4](008-spans-stretches-and-summaries.md#4-single-entries-override-a-span-for-their-day) day-level overrides without entering timed queries.

### E. Unknown-time meal (**v16** / Phase 3 — **requires owner approval for hard rule 4**)

> [!IMPORTANT]
> Hard rule 4 requires every entry to carry a real occurrence time. Storing a truly unknown-time meal with `occurred_start = NULL, occurred_end = NULL` amends hard rule 4 and is **blocked on owner yes**. Until approved, both `v14` and `v15` reject `shape: "unknown_time"`.

- **Proposed Phase 3 request (illustrative only):**
```json
{
  "op": "diary.save_meal",
  "args": {
    "instance": "db-A",
    "action_id": "act-004",
    "intent": "ate",
    "time": { "shape": "unknown_time", "tz": "UTC" },
    "payload": { "note": "Remembered eating yesterday or earlier" }
  }
}
```
- **Proposed storage (`v16` or later separate owner approval):** `occurred_start = NULL`, `occurred_end = NULL`, `time_shape = "unknown_time"`, `logged_at` set automatically as always (never copied to occurrence time). Excluded from all dated and timed readers; shown only in a searchable *"Time unknown"* diary section.

### F. Relative / uncertain observation vs strict definite `food_after.meal` (M7 & M9)

- **Strict definite `food_after` (unchanged `G-MIG-2`):**
```json
{
  "op": "store.record",
  "args": {
    "kind": "food_after",
    "source": "manual",
    "occurred": {
      "start": "2026-03-08T15:00:00Z",
      "end": "2026-03-08T15:00:00Z",
      "precision": "exact",
      "tz": "UTC"
    },
    "payload": { "meal": "meal-A", "effects": ["heavy"] }
  }
}
```
- **Uncertain/candidate observation (Phase 3 proposed `diary.link`, leaving `food_after.meal` empty):**
  Save the observation independently (e.g. `kind="note"` or future `food_after`-without-definite-`meal` pending schema decision), then attach candidate links:
```json
{
  "op": "diary.link",
  "args": {
    "instance": "db-A",
    "action_id": "act-005",
    "from_id": "obs-R",
    "from_version": 1,
    "to_id": "meal-A",
    "to_version": 2,
    "relation": "after_meal",
    "certainty": "possible"
  }
}
```
  (Repeated for `meal-B` with `act-006`.) Neither link touches `food_after.meal` or asserts causality. Unlinking writes a retracted version of that `link_id` and leaves `obs-R`, `meal-A`, and `meal-B` untouched.

### G. Replay, conflicts, unlink, and retract wire examples

- **Replay of `act-001` after `act-002` already bumped `meal-A` to version 2:**
  Request repeats `act-001` verbatim → returns:
```json
{
  "ok": true,
  "result": {
    "action_id": "act-001",
    "entry_id": "meal-A",
    "version": 1,
    "current_version": 2,
    "time_shape": "instant",
    "replayed": true
  }
}
```
  Does **not** revert version 2.
- **Same `action_id`, changed payload (`act-001` reused with `{"items": ["X"]}`):**
```json
{
  "ok": false,
  "error": {
    "code": "conflict",
    "message": "action_id was already used for a different diary action",
    "detail": { "reason": "action_id_reused" }
  }
}
```
- **Stale `expected_version` (new `action_id` `"act-007"`, `expected_version: 1` when current is `2`):**
```json
{
  "ok": false,
  "error": {
    "code": "conflict",
    "message": "entry meal-A is at version 2, expected 1",
    "detail": { "entry_id": "meal-A", "expected_version": 1, "actual_version": 2 }
  }
}
```
- **Post-restore stale action (`instance: "db-A"` after restore rotated `store.db_id` to `"db-B"`):**
  Fails **before** `local_state` receipt lookup (`diary_action:<action_id>`):
```json
{
  "ok": false,
  "error": {
    "code": "conflict",
    "message": "database instance changed since this action started; review again",
    "detail": { "reason": "stale_instance" }
  }
}
```
- **Undo / `restore_version` restoring a changed invalid reference (HIGH — reproduced on `store.py:844`):**
  Follow-up originally linked to A (`v1`), moved to B (`v2`), then A retracted. Calling `store.restore_version` to `v1` must validate the changed `meal` link inside the transaction **before** append and reject it without creating `v3` (draft, span, missing, and wrong-kind controls included). Editing non-link fields while retaining B succeeds; editing non-link fields on an existing orphaned follow-up whose target is unchanged succeeds via `keep_legacy_retracted_ref`. Legitimate undo of a sparse manual meal or confirmed watch draft remains allowed.
- **Unlink (Phase 3):**
```json
{
  "op": "diary.unlink",
  "args": {
    "instance": "db-A",
    "action_id": "act-008",
    "link_id": "link-1",
    "expected_version": 1
  }
}
```
- **Retract (Phase 1+, e.g. Undo on M1):**
```json
{
  "op": "diary.retract_meal",
  "args": {
    "instance": "db-A",
    "action_id": "act-009",
    "entry_id": "meal-A",
    "expected_version": 1
  }
}
```
  Appends `version=2` with `retracted=1`, `retract_reason='user'`. Replaying `act-001` afterwards returns the original ack (including original `"time_shape": "instant"`, `"version": 1`, `"replayed": true`) plus current state (`"current_version": 2`, `"retracted": true`) without using a live-only lookup that rejects the tombstone, without rewriting history — and **never** resurrects `meal-A`.

## M1–M9 acceptance walkthroughs

| ID | Wire Calls & State (`entry_id`, `version`, `action_id`) | Expected Result & Old-Reader Behavior |
|---|---|---|
| **M1** | Today `"I ate now"` (`v14`): `diary.save_meal(act-M1, intent="ate", occurred=exact now, payload={})` → `meal-1` v1. Past day (**`v15` / Phase 2**): `diary.save_meal(act-M1d, intent="ate", time=date_only 2026-03-07, payload={})` → `meal-2` v1 (`v14` rejects `date_only`). Undo calls `diary.retract_meal(act-M1u, meal-1, expected_version=1)` → `meal-1` v2 retracted. | Both Recent and Calendar open `meal-1` after restart. No portion/name invented. Cancel before tap dispatches no op. **Decision 1:** confirmed **precisely timed** sparse meal (`meal-1`) can support inferred `"fed"` (**`"Eating recorded · amount unknown"`**, inference marked explicitly; explicit user reports take priority). At `10:00`, a `09:00–13:00` `part_of_day` window cannot prove earlier eating; an exact `09:00` manual marker can; neither supplies a portion. `date_only` (`meal-2`), invalid, and unconfirmed rows cannot establish proximity. `quality_ledger` skips `meal-1` (still applies `NO_FOOD_FACTOR`); `exposures._food_rows` emits 0 rows; `food.recent_meals` omits `meal-1`. Analysis groups/verdicts and fitting counts remain invariant with/without `meal-1` while it stays visible in the diary (**ADR-008 §4 exception:** a blank same-day confirmed event overrides a typical span on `span_days`). **M1 stays marked partial until Phase 2 (`v15`) `date_only` also passes.** |
| **M2** | Generic `Form("food")` Save with empty fields → disabled / `store.record("food", {})` fails `PayloadError` under **all four sources** (`manual`, `draft`, `import`, `passive` — Finding 3 fixed independently as [M02a](../recording-work-packets.md#m02a)). Unsaved text stays in `DraftScratchStore` with `Resume`/`Discard`. | Generic strict path rejects empty `food` and nonexistent-meal `food_after` across all four sources (zero new rows). Invalid legacy rows (e.g., `items=[null]`, invalid portion) remain recoverable in raw history without rewriting history, and are excluded before field interpretation (distinct from intentional sparse manual entries). Saving a separate `diary.save_meal` leaves the unresolved draft untouched. |
| **M3** | Open `meal-1` v1, paste `"A, B\nB"`, preview 3 items (with *"Keep as one"* option), dispatch `diary.save_meal(act-M3, intent="edit", meal-1, expected_version=1, payload={items:["A","B","B"], item_keys:["K1","K2","K3"]})` → `meal-1` v2. | Unicode, case, internal punctuation, and both `B` servings preserved. Cancel returns original text. Saving never splits an already-saved item label. |
| **M4** | Single item + IME Done + Save (in both Form and Recap) using shared parser. Identical intentional repeat mints fresh `action_id`. | Pending text committed exactly once. `RecapViewModel.findDuplicates` compares ordered lists (so `["B","B"]` ≠ `["B"]`). |
| **M5** | Mark `K3` (`B #2`) as `pungency: more` (`act-M5a`, `expected_version=2` → v3). Reorder to `["B","B"]` keeping `["K3","K2"]`, remove `A` (`K1`), edit `K2` text, save (`act-M5b`, `expected_version=3` → v4). Explicit clear sends `"clear_variations": true` (`act-M5c`, `expected_version=4` → v5). | Repeated servings (`["B", "B"]`) verified by key (`K3` vs `K2`) across reorder, edit, and explicit removal. Dropping `K3` or its observation without `"clear_variations": true` raises `PayloadError` (`check_food_edit`). Future unsupported `variations.version` stays read-only. |
| **M6** | Repeat tomorrow calls `diary.save_meal(act-M6, intent="ate", payload={items:["A","B","B"]})` (no `item_keys`, no `variations`, no `portion`, no links) → **new** `meal-3` v1. Editing yesterday calls `intent="edit"` on `meal-1` with `expected_version`. | `meal-3` gets a new ID and fresh keys when annotated later; zero carryover of portion, variations, reaction, or time. Existing complete-meal shortcut (`food.recent_meals`) keeps explicit visible `portion`. |
| **M7** | Save observation `obs-R` v1 without score or cause. Phase 3 (pending owner decision on uncertain-link storage): attach `possible` links to `meal-1` and `meal-3` via `diary.link`. Choosing one definite meal writes `food_after` (`G-MIG-2`) with live confirmed non-`day_span` `meal` ref and closes candidate links atomically. | Unnamed meals stay out of item comparisons even with a follow-up. While uncertain, legacy `food_after.meal` stays empty. Definite `food_after.meal` still refuses retracted, draft, wrong-kind, and `day_span` targets (legacy `allow_span_meal_ref=True` stays narrow for unchanged edits only). |
| **M8** | Double-tap / process death / lost response / restart → retry sends identical `act-M8` (persisted privately before dispatch) → returns original ack including original `time_shape` (`replayed: true`, `current_version`, `retracted`). New deliberate tap mints `act-M8b` → new `meal-4`. Stale edit sends `expected_version` → conflict, input kept. Recap partial success keeps one stable `action_id` per row. | Receipts stored under `local_state` key `diary_action:<opaque ID>` (safe under unchanged v13 pre-open backup). Exactly one entry for `act-M8`, two for `act-M8` + `act-M8b`. Replay after edit or retraction never uses a live-only lookup rejecting the tombstone and never rewrites history. Restored instance requires fresh review (never retag old pending command). No false *"Saved"* on failure. |
| **M9** | Correct `meal-1` time (`expected_version` bump), unlink `obs-R` (`diary.unlink`), retract `meal-1` (`diary.retract_meal`), reopen `obs-R`, edit `obs-R` non-`meal` fields, attempt Undo of `obs-R` from B back to retracted A (`Store.restore_version`), restore synthetic backup (rotates `db_id` to `db-B`). | Eligible manual meal edits/retractions route through `diary.save_meal` / `diary.retract_meal`; other sources preserve provenance & strict validation; relinks review affected versions of both endpoints; generic edit, merge, or Undo cannot bypass guards or convert time shapes accidentally. Calendar day projections move `meal-1`. Unlink leaves both facts. Retracted `meal-1` has no active backlink; history explains past link privately. Non-link edits on an existing orphaned `food_after` succeed **only** when `meal` is unchanged via `keep_legacy_retracted_ref`. **Undo to retracted A fails without appending a new version** (legitimate undo of sparse manual meal and confirmed watch draft remain allowed). Stale pre-restore `act-M1` (`instance="db-A"`) fails `stale_instance` **before** receipt lookup. |

## Phased rollout

> [!IMPORTANT]
> **Independent v13 prerequisites before schema work:**
> 1. **[M02a](../recording-work-packets.md#m02a) (now ready on owner direction):** Close the generic `source="passive"` exemption for `food` and `food_after` in `Store._check_payload` / `Store.record` / `Store.edit` on v13 (no sparse op, no migration).
> 2. **Bounded v13 follow-ups:** Add `Store.restore_version` changed-reference validation (`store.py:844`), malformed legacy reader exclusion regressions (`quality_ledger.py:472`, `analysis/fits.py:208`, `exposures.py:71`), and `analysis/fits.py:134` portioned-use gating.

1. **Phase 1 — `v14`: Timed sparse `"I ate now"` (`time_shape="instant"` ONLY):**
   - **Option 2 chosen ([Review B](../recording-review-b.md)):** Schema `v14` migration adds `time_shape` and `time_meta` (default `'instant'`) plus scoped insert-only receipt triggers on `local_state` for `diary_action:<opaque ID>` and `diary_action_secret`. **`date_only` and `unknown_time` are rejected on write and failed closed on read.**
   - Future builds refuse newer source schemas in `backup.snapshot(source=...)` before creating/replacing a snapshot (preserving any existing destination file).
   - M00 blockers `#1`–`#11` fixed and tested (pre-grouping filtering in `quality_ledger.py`, `exposures.py`, `incompatibility.py`, `analysis/pairs.py`, **and `analysis/fits.py:134` / `:208`**, malformed legacy history exclusion, Undo reference validation on `store.py:844`, Decision 1 precision check, ADR-008 §4 exception documented).
   - `diary.save_meal` (`intent="ate"|"edit"`) and `diary.retract_meal` wired; eligible manual meal edits/retractions routed through the diary op; `FormViewModel.editArgs` and `DetailViewModel.fixMealRef` pass `expected_version`; `RecapViewModel` uses one stable `action_id` per row.
   - **M1 stays explicitly partial** after Phase 1 (`v14`) because the past-day `date_only` branch is not yet enabled.
2. **Phase 2 — `v15`: `date_only` time shape (separate schema bump):**
   - **Bump `SCHEMA_VERSION` from `14` → `15`** before enabling `time.shape="date_only"` writes so both `v13` and `v14` binaries refuse `v15` snapshots with `SchemaTooNewError`.
   - Before enabling `v15`, specify how `date_only` singles participate in [ADR-008 §4](008-spans-stretches-and-summaries.md#4-single-entries-override-a-span-for-their-day) day-level overrides without entering timed queries.
   - Store `local_date`, `basis`, `rollover_hour`, `tz` and a single half-open lookup envelope `[day_start_utc, next_day_start_utc)`. Dated rows are never C1 continuations.
   - Diary/Calendar surfaces and restore preview (`backup.inspect`, `BackupSection.kt`) preserve the selected date (not `03:00` clock time and never `"No entries"`), even after a zone or rollover change.
   - **M1 exits partial → complete** once both Phase 1 (`v14` timed) and Phase 2 (`v15` dated) acceptance tests pass.
3. **Phase 3 — `v16` (or later separate owner approval): `unknown_time` and `entry_links`:**
   - Requires explicit owner amendment to hard rule 4 for nullable `occurred_start`/`occurred_end` (table rebuild in `v16`) **and** owner decision on uncertain-link storage.
   - Adds append-only `entry_links`, `diary.link`, and `diary.unlink` for M7 uncertain/candidate observations.

## Migration, backup, export, restore, downgrade refusal, and compatibility test plan

### Subtle interactions verified in existing code

- **HIGH — Pre-open backup receipt leak on unchanged v13 ([Review B](../recording-review-b.md)):** [GunaApp.kt](../../app/src/main/kotlin/app/guna/tracker/GunaApp.kt#L120) → [backUpBeforeUpdate](../../app/src/main/kotlin/app/guna/tracker/backup/BackupManager.kt#L136) → [snapshot(source=...)](../../engine/src/guna_engine/backup.py#L129) copies the source **without** a schema version check, using only the running binary's `LOCAL_ONLY_TABLES`. An unchanged v13 binary does not know about a new `diary_actions` table (retained **1 synthetic receipt** in Review B's disposable test), **but already excludes `local_state`** (retained **0 local rows / 0 marker bytes**; export omitted the marker). Future builds must refuse newer source schemas before creating/replacing a snapshot.
- **`backup.restore()` clears `LOCAL_ONLY_TABLES` and rotates `db_id`:** [backup.py](../../engine/src/guna_engine/backup.py#L59-L106) (`_clear_local_only`) wipes **both** `intake_actions` and `local_state` (including `diary_action:<opaque ID>` receipts and HMAC secrets) on the copy and runs `VACUUM` when non-empty; [L246-L250](../../engine/src/guna_engine/backup.py#L246-L250) rotates `local_state.db_id` to a new `uuid4().hex`. Keeping `diary_action:<opaque ID>` inside `local_state` ensures sanitization on **v13, v14, and v15** snapshots/restores alike.
- **`instance` must be mandatory, not optional:** In [intake_commit.py](../../engine/src/guna_engine/intake_commit.py#L145-L148), `reviewed_db_id` is skipped when `None`. `diary.save_meal` must require `instance` on every write so no caller can bypass the post-restore check.
- **`backup.snapshot()` does not migrate:** [backup.py](../../engine/src/guna_engine/backup.py#L129-L150) preserves the source's `user_version`, so pre-upgrade v13 snapshots remain valid v13 archives.
- **Forward barrier & downgrade refusal:** [schema.py](../../engine/src/guna_engine/store/schema.py#L457-L463) and [backup.py](../../engine/src/guna_engine/backup.py#L153-L166) raise `SchemaTooNewError` whenever `user_version > SCHEMA_VERSION`. Restoring a `v14` backup onto `v13`, or a `v15` backup onto `v13`/`v14`, is refused cleanly without altering the live DB.
- **`export.dump()` excludes `LOCAL_ONLY_TABLES` automatically:** [export.py](../../engine/src/guna_engine/export.py#L34-L38) calls `store.dump_tables(exclude=LOCAL_ONLY_TABLES)`, keeping `entry_versions` (with `time_shape` and `time_meta`) while omitting `intake_actions` and `local_state` (including `diary_action:<opaque ID>` receipts and `diary_action_secret`).
- **HIGH — `Store.restore_version` does not re-validate `food_after.meal` ([store.py:844](../../engine/src/guna_engine/store/store.py#L844)):** Currently checks kind and versions and appends the old row directly; Undo can restore a reference to a retracted meal.
- **ADR-008 §4 single-entry span override ([spans.py:85](../../engine/src/guna_engine/spans.py#L85)):** Any confirmed single entry of the same kind on a day inside a span switches `span_days` from `span` to `entries` and removes a typical span exposure. Preserve for timed singles and specify `date_only` participation before `v15`.
- **`mark_stale()` leaves `entry_versions` untouched:** [backup.py](../../engine/src/guna_engine/backup.py#L211-L222) updates only tables carrying both `engine_version` and `stale`. New durable tables (`entry_links` in Phase 3) must **not** carry a `stale` column (hard rule 4).
- **Transaction safety on `backup.restore()`:** `restore()` prepares work in `store.path + ".restoring"` and removes it in `finally` before calling `prepared.backup(store.connection)`, so a bad/newer/corrupt backup leaves the live DB untouched. Callers must never invoke `restore()` inside an open transaction; test that explicitly.
- **Interrupted migration rollback:** [schema.py](../../engine/src/guna_engine/store/schema.py#L463-L472) wraps each migration step in `BEGIN; ... PRAGMA user_version = N; COMMIT;` with `ROLLBACK` on error.

### Required compatibility tests before M02 writes

1. **Migration v9/v10/v11/v12/v13 → v14 (and v14 → v15 for Phase 2):** Synthetic fixtures across every precision (`exact`, `within_30min`, `part_of_day`, `day_span`) and source (`manual`, `passive`, `draft`, `import`) migrate cleanly; every existing row gets `time_shape='instant'`, `time_meta=NULL`; `entry_versions` append-only triggers and `local_state` scoped `diary_action:%` insert-only triggers fire while `db_id` and other `local_state` keys remain writable.
2. **Interrupted v13 → v14 (and v14 → v15) migration rollback:** Inject a failure mid-migration; confirm `user_version` remains unchanged, partial table/column/trigger changes are absent, and store reopens cleanly.
3. **Cross-version open, inspect, restore AND pre-open backup (`v13`, `v14`, `v15`):** Exercise open, `inspect`, `restore`, **and `backup.snapshot(source=...)`** across `v13`, `v14`, and `v15` (including `v14` opening `v15` and `v13` opening `v14`/`v15`). Confirm `SchemaTooNewError` / refusal on newer schemas, **existing destination preserved on rejected pre-open snapshot**, and older snapshots still supported without migrating the source.
4. **Backup sanitization, unchanged v13 source-copy & byte check:** Write a synthetic `diary_action:<opaque ID>` receipt in `local_state`, take `backup.snapshot()` (both from current engine and **unchanged v13 `snapshot(source=...)`**) and `export.dump()`. Confirm zero `local_state` rows, zero receipt/secret marker bytes after `VACUUM`, and omitted marker in export. (If a separate table is proposed instead, it must pass this same test against unchanged v13 `snapshot(source=...)`.)
5. **Restore rotation, replay, pending actions & pre-restore action refusal:** Restore a `v13`, `v14`, and (for Phase 2) `v15` snapshot; verify `store.db_id` rotated, old `diary_action_secret` and receipts wiped, and replaying a pre-restore `action_id` with the old `instance` fails with `stale_instance` **before** receipt lookup. Test double taps, interruption before commit and after commit before response, process death, Recap partial success (one stable `action_id` per row), changed payload reuse, intentional repeat, and replay after edit and retraction (original ack including original `time_shape` + separate `current_version` and `retracted`, never using a live-only lookup rejecting the tombstone). Verify restored instance requires fresh review (never retag old pending command).
6. **Failed restore rollback:** Pass a truncated/corrupt/newer-schema snapshot to `backup.restore()`; verify the prior live DB remains readable and writable with identical entries and `db_id`.
7. **Export/import parity:** Verify `export.dump()` includes `time_shape` and `time_meta` on `entry_versions`, excludes `intake_actions` and `local_state` (including `diary_action:%` receipts and `diary_action_secret`), and preserves unknown future payload fields (e.g. `variations.version = 2`) verbatim.
8. **Validator, `(source, kind)` gate ([M02a](../recording-work-packets.md#m02a)), malformed legacy history & Undo reference guard:**
   - Test **all four sources** (`manual`, `draft`, `import`, `passive`) against both an empty `food` payload and a `food_after` referring to a nonexistent meal, asserting **zero new rows**; reject fully populated passive food/follow-up; verify valid passive collector paths remain intact.
   - Probe malformed legacy history (`items=[null]`, invalid portion string, missing links) with mixed valid rows: verify raw history remains recoverable (never rewritten), excluded before field interpretation (no `AttributeError` at `quality_ledger.py:472` or `analysis/fits.py:208`, no `"full"` at `exposures.py:71`), and distinct from intentional sparse manual entries.
   - **Undo reference bypass (`store.py:844`):** follow-up linked to A (`v1`), moved to B (`v2`), A retracted; normal edit back to A raises `PayloadError` **and** Undo to `v1` fails without appending `v3`; editing non-link fields while retaining B succeeds; editing non-link fields on an existing orphaned follow-up succeeds **only** when `meal` is unchanged (`keep_legacy_retracted_ref`); include draft, span, missing, and wrong-kind controls; verify legitimate undo of a sparse manual meal and of a confirmed watch draft still succeeds.
   - Verify eligible manual meal edits/retractions route through the diary op, other sources keep provenance & strict validation, relinks review affected versions of both endpoints, and generic edit/merge/Undo cannot bypass guards or convert time shapes accidentally.
9. **Public schema parity & isolation:** `python tools/build_recording_map.py --check` passes and `public_extraction_schema.json` contains none of `time_shape`, `time_meta`, `action_id`, `instance`, or `diary.*`.
10. **Unknown future payload / read-only guard:** Round-trip a `food` entry with `variations.version = 2` through export, backup/restore, and `diary.save_meal` edit; confirm lossy edits are refused and read paths preserve the raw payload.
11. **`v15` `date_only` semantics, restore preview, DST & C1 non-continuation:**
    - Run `backup.inspect` and `BackupSection.kt` on date-only-only and mixed `v15` snapshots (including after a zone or rollover change); assert the selected date is preserved (never `03:00` clock time), a missing instant never becomes `"No entries"`, and a single half-open envelope convention (`[day_start_utc, next_day_start_utc)`) holds throughout.
    - Verify `date_only` rows are **never** C1 continuations; test **23- and 25-hour days** (DST transitions), **boundary equality** (`02:59`/`03:00`), and **date-only ↔ timed edits including historical `as_of` views**.
    - Verify `v14` rejects `date_only` on write and fails closed on read.
12. **Pre-grouping analysis invariance, fitting threshold, Decision 1, ADR-008 §4 & repeated servings:**
    - Insert a blank confirmed meal (including at `12:40` between `12:00` and `13:20` meals) and an unportioned named meal; assert invariance of sitting groups, `quality_ledger` confidence (`NO_FOOD_FACTOR = 0.5`, not `1.0`), pair verdicts (no 19 spurious clear verdicts), taste-clash verdicts (no 15 spurious clear verdicts), exposure doses (no `dose=1.0`), linked outcomes, and item comparisons (unnamed meals stay out even with a follow-up) — while keeping the blank row visible in the diary.
    - **Fit threshold (`analysis/fits.py:134`, `:208`):** 29 complete synthetic meals + 1 named unportioned row keeps `tau.shali_rice` at **29** (ineligible) until an actual portion is supplied, and returns to **29** after clearing it.
    - **Decision 1 (inferred eating):** at `10:00`, a `09:00–13:00` `part_of_day` window **cannot** prove earlier eating; an exact `09:00` manual marker **can** (showing `"Eating recorded · amount unknown"`, inference marked explicitly; explicit user reports take priority); neither supplies a portion; `date_only`, invalid, and unconfirmed rows cannot establish proximity.
    - **ADR-008 §4 span override (`spans.py:85`):** test Calendar and exposures together, including a blank same-day confirmed event overriding a typical span (`span` → `entries`), retraction, and changes of display zone.
    - Verify repeated servings (`["B", "B"]`) by key across reorder and explicit removal.

## Review B dispositions, Owner decisions & adversarial counterexamples

### Review B dispositions (incorporated here — ADR remains `proposed` pending final approval)

1. **Decision 1 — Inferred eating:** Allow inferred `"fed"` **ONLY** for an actual confirmed, precisely timed sparse meal within the existing window (`"Eating recorded · amount unknown"`, inference marked explicitly; explicit user reports take priority). Default `time_shape='instant'` includes legacy approximate, `part_of_day`, and span rows — callers must check precision and validity independently.
2. **Decision 2 — Schema phases (`Option 2` chosen):** **`v14`** = timed sparse writes ONLY (`date_only` rejected on write, failed closed on read); **`v15`** = `date_only` support; **`v16`** (or later separate approval) = nullable `unknown_time` rebuild. Open, inspect, restore, **and pre-open backup** checked across `v13`, `v14`, `v15`.
3. **Decision 3 — Comparisons & fitting:** Accept pre-grouping exclusion and extend to fitting (`analysis/fits.py:134`, `:208`). Keep `tau.shali_rice` at 29 until an actual portion is supplied, and 29 again after clearing it.
4. **Decision 4 — Orphaned follow-ups & Undo reference guard:** Accept narrow non-link correction only when `meal` is unchanged on an existing orphaned follow-up (unavailable label, no active backlink). Fix HIGH `Store.restore_version` bypass (`store.py:844`) by validating any changed link inside the transaction before append (incl. draft, span, missing, wrong-kind controls).
5. **Decision 5 — Retries & pre-open backup storage:** Revise physical storage to reserved `diary_action:<opaque ID>` namespace inside already-excluded `local_state` (insert-only receipt semantics, distinct `diary_action_secret`, scoped mutation guards; `db_id`/other keys writable). Store original ack including original `time_shape`; return latest `current_version` + `retracted` separately. Follow pending action contract; restored instance requires fresh review.
6. **Decision 6 — Edit routing:** Route eligible manual meal edits/retractions through the diary op; preserve source & strict validation for other writers; review affected versions of both endpoints for relinks; prevent generic edit, merge, or Undo from bypassing guards or converting time shapes accidentally; check Recap partial success with one stable action per row.

### Owner decisions (hard-rule / policy change — separate from Review B)

1. **Phase 3 (`v16`) `unknown_time` nullable `occurred_start`/`occurred_end`:** Hard rule 4 requires every entry to carry an occurrence time. Storing a truly unknown-time meal with `NULL` occurrence bounds requires an explicit owner amendment to hard rule 4 before Phase 3 design proceeds (`v14` and `v15` do **not** require this).
2. **Phase 3 `entry_links` and uncertain-link storage:** Confirm whether M7's *"felt different later"* observation uses `kind="note"` + `entry_links` until a meal is chosen, or a relaxed `food_after` schema.
3. **ADR-008 §4 span override precedence (if ever changed):** Preserve current single-entry override precedence for timed singles; any change to accepted precedence needs explicit review.
4. **Personal DB upgrade gate:** Remains on hold until physical-device checks in `docs/recording-and-intake-status.md` pass.

### Concrete adversarial counterexamples (one per major decision)

| Major Decision | Adversarial Counterexample | Guard That Stops It |
|---|---|---|
| Finding 3 `(source, kind)` gate ([M02a](../recording-work-packets.md#m02a)) | A client calls `store.record("food", {}, source="passive", ...)` or `store.record("food_after", {"meal": "missing", "effects": ["heavy"]}, source="passive", ...)`; today `Store._check_payload` skips validation and `Store.record` marks the row confirmed. | Allowed `(source, kind)` matrix rejects `source="passive"` for manual-only kinds (`food`, `food_after`) on both `store.record` and `store.edit`; valid passive collector paths stay intact; all 4 sources tested for zero new rows. |
| Malformed legacy history (HIGH) | A passive v13 `food` row with `items=[null]` and an invalid portion string caused `AttributeError` at `quality_ledger.py:472` and `analysis/fits.py:208`, and `exposures.py:71` returned `"full"`. | Readers exclude invalid legacy rows before interpreting fields (raw history stays recoverable and unrewritten; distinct from intentional sparse manual entries). |
| Option A (`kind="food"` sparse op) | A client calls `store.record("food", {}, occurred=now, precision="exact", source="manual", tz="UTC")` with an injected `"sparse": true` flag. | `store.record` ignores/rejects unknown flags and always runs strict `validate()`; only `Store.save_manual_meal` invokes `validate_sparse_food`. |
| `quality_ledger` & `exposures` pre-filtering | An empty confirmed meal raised ledger confidence **`0.5 → 1.0`**, and an unportioned item received **`dose=1.0`**. | `_portion_weight` returns `float \| None`; `_report` filters to `portioned_food` **before** applying `NO_FOOD_FACTOR`; Food Loops 1 & 2 and `_food_rows` skip unportioned/unnamed rows. |
| Filter **before** sitting grouping & **fitting** | An empty confirmed meal produced **19 clear pair verdicts** and **15 clear taste-clash verdicts**; a blank meal at **`12:40` bridged `12:00` and `13:20` meals into one sitting**; adding one named unportioned row raised `tau.shali_rice` from **29 → 30** (`analysis/fits.py:134`, `:208`). | Invalid, sparse, unportioned, unnamed, and non-instant/imprecise meals are excluded **before** `group_sittings`, confidence calculation, verdicts, linked outcomes, and fitting (29 until an actual portion is supplied, and 29 again after clearing it). |
| Decision 1 (`stomach_reading` precision check) | At `10:00`, a legacy `09:00–13:00` `part_of_day` meal (which carries default `time_shape='instant'`) would wrongly prove earlier eating if callers checked only `time_shape`. | Callers check precision and validity independently: `09:00–13:00` `part_of_day` yields unknown; exact `09:00` manual marker yields inferred `"fed"` (`"Eating recorded · amount unknown"`, inference marked); neither supplies a portion. |
| `v15` `time_shape="date_only"` lookup envelope & Option 2 | A `date_only` meal for `2026-03-07` (`rollover_hour=3`) yielded **`03:00`** in `backup.py:191` (formatted as a clock time by `BackupSection.kt:134`) and caused an unfiltered `stomach_reading` to infer **`"fed"` at `04:00`**. | Option 2 keeps `v14` timed-only (`date_only` rejected on write, failed closed on read); `v15` bumps `SCHEMA_VERSION` before `date_only` writes. `backup.inspect` / `BackupSection.kt` / Calendar preserve `"7 Mar"` (never `03:00`, never `"No entries"`) using one half-open `[day_start_utc, next_day_start_utc)` envelope. |
| ADR-008 §4 span override (`spans.py:85`) | A blank same-day confirmed event switches `span_days` from `span` to `entries` and removes a typical span exposure. | Explicit documented exception to blanket invariance for timed singles per ADR-008 §4; specify `date_only` day-level override participation before `v15` without entering timed queries. |
| Pre-open backup receipt leak (HIGH) | Unchanged v13 `GunaApp.kt:120` → `BackupManager.kt:136` → `backup.py:129` `snapshot(source=...)` copies without schema check, so a proposed new `diary_actions` table retained **1 synthetic receipt** on v13 even though v13 `inspect` refused it. | Store receipts under `diary_action:<opaque ID>` inside already-excluded `local_state` (0 local rows / 0 marker bytes on v13 source snapshot; omitted in export), and refuse newer source schemas in future `snapshot(source=...)` calls before touching destination. |
| `local_state` receipt + mandatory `instance` | App saves `meal-1` with `act-1` (`db-A`), user restores a backup from yesterday (rotating `db_id` to `db-B`), app restarts and replays `act-1` with `instance="db-A"`. | `instance != store.db_id` is checked first inside `BEGIN IMMEDIATE`, before `local_state` receipt lookup, failing immediately with `stale_instance`. Restored instance requires fresh review (never retag old pending command). |
| Replay after edit or retraction + `expected_version` | User taps *"I ate now"* (`act-1` → `meal-1` v1), response drops, user edits `meal-1` to `["A","B","B"]` (`act-2`, v2) or retracts it (`act-3`, v2), then OS retries `act-1`. | `act-1` hits `local_state` (`diary_action:act-1`), matches HMAC fingerprint, returns original ack (including original `time_shape`, `version: 1`, `replayed: true`) plus separate `current_version: 2` and `retracted` (never live-only lookup rejecting tombstone), and writes nothing. |
| Undo reference bypass (HIGH — `store.py:844`) | Follow-up linked to A (`v1`), moved to B (`v2`), A retracted; normal edit back to A raises `PayloadError`, whereas `Store.restore_version` to `v1` appended `v3` pointing to retracted A. | Validate any changed link inside the transaction before append on every path including Undo (incl. draft, span, missing, wrong-kind controls); keep non-link edit exemption narrow (`keep_legacy_retracted_ref`) when `meal` is unchanged. |
| Forward schema barriers (`v14` / `v15`) | An older `v13` app opens a `v14` DB, or a `v14` app opens a `v15` DB containing a `date_only` row. | `PRAGMA user_version` (`14` / `15`) triggers `SchemaTooNewError` in `migrate()` and `backup._check()` (and future `backup.snapshot(source=...)`). |
| Duplicate-preserving shared parser | User logs `"A, B\nB"` in Recap after already eating `"A, B"` earlier; `RecapViewModel.findDuplicates` converts both to `Set(["a","b"])` and falsely flags the three-item meal as a duplicate. | Shared ordered parser preserves duplicates and `findDuplicates` compares ordered `List<String>` keys; repeated servings verified by key after reorder and explicit removal. |
