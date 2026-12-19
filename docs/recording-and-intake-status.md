# Guna Recording and Intake — Implementation Status

Durable resume document for [recording-and-intake-plan.md](recording-and-intake-plan.md). Updated as each verified group lands on `main`. Baseline started at `5983a2c` (with pre-existing Batch 2 failures fixed during verification).

## Owner decisions (19 Dec 2026)

| Gate | Decision | Constraint |
| --- | --- | --- |
| `G-MIG-1` | **Approved** | Incomplete `exercise` drafts allowed only while unconfirmed (`draft_incomplete=1`); strict validation on `confirm_draft` and `merge_draft`; never manufacture `"moderate"`; preserve confirmed history and manual edits. |
| `G-MIG-2` | **Approved** | Enforce valid, confirmed, unretracted `food` reference for new `food_after.meal` writes; preserve historical invalid rows on read; offer correction path in Detail. |
| `G-MIG-3` | **Approved** | Versioned per-occurrence food variations with stable meal-local item identities aligned to unchanged `items`; distinguish unknown, explicitly `usual`, relative (`less`/`more`), and absolute (`spicy`); review deduplication vs repeated servings. |
| `G-RULE-1` | **Approved** | Minimal local source provenance (`source_origin`) coordinated with `G-MIG-1` in a single `SCHEMA_VERSION` 10 → 11 migration; test v10 upgrade, backup restore, changes, overlaps, deletions, rollback compatibility. |
| `G-INFER-1` | **Deferred** | Recording, retrieval, and descriptive comparisons only. No score adjustments. Proposal written in [food-variation-inference-proposal.md](food-variation-inference-proposal.md). |
| `G-PRIV-1` | **Approved in principle** | Isolated-helper architecture, local intake UI, extraction contract, privacy controls, mock transport, synthetic tests only. Core APK keeps no-`INTERNET` guarantee; default off; intake-only. |
| `G-AI-1` | **Deferred** | No live inference, API keys, accounts, purchases, or personal transmission. |

## Verification toolchain (this environment)

- Python: isolated scratch venv (`pytest 9.2.0`, `ruff 0.17.6`, `numpy`, `tzdata`, `cryptography`).
- Android: JDK 17 + `%LOCALAPPDATA%\Android\Sdk` + cached Gradle `8.11.1` (runs outside sandbox; `local.properties` is git-ignored). Note: CI runs Gradle `8.14.3`.

## Plan completion checklist

| ID / Plan section | Status | Notes |
| --- | --- | --- |
| `W0-1` Recording map, companion mapping, 3 generated views, schema, tests | **Done (verifying baseline)** | `recording_map.py`, `data/kinds/recording_map.json`, `data/schemas/recording_map.schema.json`, `data/generated/recording/*`, `tools/build_recording_map.py`, `test_recording_map.py`. |
| `W0-2` Non-breaking engine validation hardening | **Done (verifying baseline)** | `validate_span` `span_amount_field` bounds; `record_passive` `tz` change + `check_intervals`; `entry_ref` confirmed check on typed refs; `store.current` `include_spans`. |
| `W0-3` Compose/Robolectric phone-size baseline & screenshot harness | **Done (verifying baseline)** | `RecordingUiBaselineTest` drives `MainActivity` with scenario test apps (`LightBaselineApp`, `DarkLargeBaselineApp`, `ManyHabitsBaselineApp`); PNGs written when `GUNA_SCREENSHOTS_DIR`/`-Dguna.screenshotsDir` is set; light + dark 1.3 font reviewed. |
| `W1-1` Home screen order, persistent `home_tiles.order`, direct `+ Note` | **Done (verifying baseline)** | `settings.py`, `HomeViewModel.kt`, `HomeScreen.kt`. |
| `W1-2` Consistent check-in flags, morning scope, gap banner cleanup | **Done (verifying baseline)** | `TodayViewModel.kt`, `TodayScreen.kt`. |
| `W1-3` Discrete single-line scales, large-target toggle, reachable Save | **Done (verifying baseline)** | Needs visual polish pass & screenshot review. |
| `W1-4` Midnight rollover fix & compact `"Now"` offsets | **Done (verifying baseline)** | `LogicalDay.kt`, `WhenControl.kt`. |
| `W1-5` Form payload correctness (`substanceFields`, empty `wake_bouts: []`, missing list) | **Done (verifying baseline)** | `Form.kt`, `FormScreen.kt`. |
| `W1-6` Safe grouped saves, guarded Undo, practices isolation, **unsaved draft persistence** | **Done (verifying baseline)** | Grouped save version tracking, Edit/Undo guard, practices isolation, `saveMorning` retry. Drafts: `DraftScratchStore.kt` (`PrefsUnsavedDraftStore`, private `unsaved_drafts` prefs excluded from backup/export/DB) + Today/Form auto-save, Resume/Discard banners, clear on save; tests in `DraftScratchStoreTest`, `TodayViewModelTest`, `ViewModelTest`. |
| `W2-1` Recent complete meals (`food.recent_meals`), `ImeAction.Done`, dedupe | **Done (verifying baseline)** | Pending-item dedupe vs repeated servings resolved in `W2-2`: typed pending text is added exactly once; repeated identical servings are kept. |
| `W2-2` `G-MIG-3` food variations schema + downgrade guard + `G-MIG-2` `food_after.meal` | **Done (verifying baseline)** | `food.item_keys` (meal-local keys aligned with unchanged `items`) + versioned `variations` (`pungency`: `less`/`usual`/`more`/absolute `spicy`; `item`/`meal` scope; unique keys, alignment, conflict, bound and orphan checks); `store.edit` refuses dropping `item_keys` (old-client downgrade guard); `food_after.meal` enforces live confirmed `food` ref (`ref_kinds`); map + generated views updated; tests in `test_kinds.py`, `test_entry_kinds.py`, `test_intake.py`. Generic food form hides managed fields but preserves them on edit. |
| `W2-3` Food variation UI (shared editor, review, history, edit, repeat-clean) | **Done** | `Food.kt` model (`FoodVariation`, key alignment, remove drops own key/obs, replacement clears, repeat clean, managed payload); `FormViewModel` actions; `FoodFields.kt` per-dish + whole-meal chips and summary; `FormScreen.kt` pre-save summary; `describePayload` plain words; `FoodTest`. Keys emitted only when variations exist or an edit already has them. |
| `W2-4` Local retrieval & descriptive linked `food_after` view + invalid legacy ref correction | **Done** | `food_variations.py` + `food.variation_summary` bridge op; counts by dish/comparison with answered denominators, missing follow-ups, mixed/conflicting/unclear exclusions, sparse entry list; `FoodVariationsViewModel`/`Screen` + Detail/More links; Detail flags broken legacy links and relinks via new version; tests in `test_food_variations.py`, `FoodTest`. |
| `W2-5` Selective repeat/vary expansion table & regression tests | **Done** | `docs/recording-repeat-vary-expansion.md` + `test_repeat_vary_expansion.py` (one ordinary/exception/ambiguous case per area with real readers). No new dimensions or scores. |
| `W3-1` `G-MIG-1` draft-only incomplete exercise + strict confirm/merge + `SCHEMA_VERSION` 11 | **Done** | Schema v11 adds `draft_incomplete` (flags untouched version-1 legacy `moderate` exercise drafts; confirmed history untouched; trigger restored). `kinds.validate_incomplete`, strict `confirm_draft(payload?)` and `merge_draft` result validation, draft-only incomplete `record_passive`, engine + bridge error paths; Kotlin `passiveWrites` drops invented intensity and sends `incomplete`; Drafts asks effort once and confirms with chosen payload. Tests: `test_migration_v11.py`, `DraftsViewModelTest`, `HealthCollectorTest`. |
| `W3-2` `G-RULE-1` `source_origin` provenance + interval reconciliation + steps aggregate audit | **Done** | Same v11 migration adds `source_origin`; `record_passive(origin, incomplete)` and `entry_json` expose it; `PreferenceProvenanceStore` persists ids/origins/intervals only. Collector reconciles by provenance across changes, deletions, priority change and token expiry; per-bucket conflict resolution keeps partial overlaps; steps use one authoritative daily Health Connect aggregate (`dailyStepTotals`) never raw sums; drafts stay separate and dismissed drafts are not revived. Tests: `test_migration_v11.py`, `HealthCollectorTest` replay cases. |
| `W3-3` Individual HC permissions, feature-support checks, stable `connect-client` upgrade PR | **Partial** | Per-signal UI + dismissed-dialog fix + 0-granted card done. Feature-support checks added for skin temperature and background read before requesting each permission. **Remaining:** stable `connect-client` upgrade not possible in this offline environment (only `1.1.0-alpha10` cached; CI/Maven fetch required) — keep pinned and re-check on device/CI. |
| `W3-4` Sleep stage end boundaries, HR bucket sample counts, baseline/night_hr fixes | **Done** | `HcStage(end, stage)` retained from Health Connect stages with `SleepStage` kinds and `sleepStageSummary` (covered/gap/awake/light/deep/rem); wake bouts use stage end boundaries; HR buckets write `samples`; `night_hr` dedupes overlapping windows by sample count and weights the mean by samples; three sleep sources side by side already tested. Tests: `SleepStageSummaryTest`, `HealthCollectorTest`, `test_night_hr.py`. |
| `W3-5` Expanded 8-signal HC diagnostic probe & updated `docs/health-connect-check.md` | **Done** | `HealthConnectProbe` reads all eight signals with feature checks, background status, eight states (ok/denied/unsupported/empty/stale/error/disabled), counts, samples, most recent, origins, coverage, dropped invalid, last read, persisted count and actual use; screen adds local stored counts; `docs/health-connect-check.md` rewritten. Tests: `HealthConnectReportTest`. |
| `W4-1` Recap duplicates, Calendar refresh, archived-habit bug, More link | **Done (verifying baseline)** | Needs test for Recap duplicates + archived habit edit. |
| `W4-2` Glance widget `Food`/`Note` open-editor, `singleTop`, `removeExtra`, exact retract, `discreet=true` | **Done (verifying baseline)** | Needs device verification. |
| `W4-3` Bundled offline searchable guide & contextual links + staleness CI test | **Pending** | Build after `W1`–`W3` settle. |
| `W5-1` Public extraction contract, local validator, synthetic suite | **Partial** | `intake.py` + `test_intake.py`: strict schema/span/ref/value validation, local time resolution, sensitive hints, medicine local-confirm gate; food-variation rules now validate via `kinds.check_food_variations` (`W2-2`). **Remaining:** composer/transport is `W5-2`. |
| `W5-2` Local composer, exact payload preview, fake transport, off switch, backup/crash safety | **Pending** | Strictly offline, default off, no `<service>` in core manifest. |
| `W6-*` Optional remote intake helper & live ≥10-route qualification | **Deferred (`G-AI-1`)** | Architecture contract documented only; no live network, keys, or calls. |
| **Visual polish pass** | **Pending** | Render synthetic Compose screens at 360dp, S23, dark, large font, empty/error/saved, keyboard-up; inspect PNGs and refine. |

## Physical device checks remaining (Samsung Galaxy S23 + Watch8)

- One-handed thumb accuracy comparison (discrete scale vs large buttons), cold/warm tap timings (phase/restedness 2, mood+energy 3, phase+both 4, practice 1, repeated meal 3, single-item food 4, repeated exercise 3, note 2+typing), TalkBack, dark mode, reduced motion, keyboard insets.
- Paired Watch8 → Samsung Health → Health Connect delayed sync, late stages, duplicate origins, deleted workout, revocation, reboot, midnight rollover, repeat import, 7-day coverage review.
- Glance widget cold/warm launch, lockscreen privacy, discreet mode toggle.
- Two-week recording trial before expanding dashboards.
