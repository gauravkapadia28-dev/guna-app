# Medicine lookup and analysis

Pre-release plan 1. Replaces the catalogue proposal. Keep Guna offline. The user runs a standard prompt elsewhere and imports a structured response. The app has no research reader, precautions screen, prescribing advice or mechanism-of-action section.

## 1. Record what was prescribed or taken

- In Medicines → Add/Edit retain a private display name and add optional “Why I take it” in the user's own words. Never infer purpose from the ingredient, model response or a diagnosis. Exclude this text from matching, prompts and analytics.
- Add repeatable component rows with salt or ingredient as written, formulation or release, and strength. Allow a shared formulation with per-row overrides. Represent strength as a decimal numerator and unit per denominator and unit, for example mg per tablet or mg per 5 mL. Support mixtures, an unspecified strength, and free text when structured units do not fit. No mandatory brand, manufacturer or registry search.
- Keep product strength distinct from the amount actually taken. For a synthetic tablet with A 10 mg and B 5 mg per tablet, two confirmed tablets give A 20 mg and B 10 mg. A dose in unspecified mg cannot be split between A and B. Keep the original log and mark the component amounts unknown. Never infer salt equivalence or assume one tablet.
- Give each component a stable local ID. Require confirmation before treating two spellings as the same ingredient. Version changes to composition. Bind logs to their applicable formulation version and preserve old records. Older profiles without rows keep current behaviour. A change to purpose alone does not invalidate evidence.
- In MedicinesViewModel and MedicinesScreen preserve hidden doses and incomplete rows. Extend pack validation, personal-pack schema, versioned profile reads and writes, backup/restore and export tests together. Keep old pack imports from erasing newer fields. Review storage requirements before implementation. No migration for unknown dates is requested.

## 2. Manual research workflow

Medicines → Analysis data → Copy blank prompt. Keep [the full template](medicine-analysis-prompt.md) as the source for a bundled, versioned text resource. Copying the blank version includes no private data. Offer an optional local worksheet assigning A, B, C to selected components and listing uncovered pairs. Preview the exact text before any filled copy. Never include purpose, times taken, symptoms, personal notes or profile IDs. Explain that pasting the filled text into another service shares those details with it. No automatic network request.

The user fills the blanks outside Guna, runs the prompt and pastes the JSON into Import analysis data. Match the echoed formulation, strength and identifiers against the worksheet. Show a concise import preview with matched, incomplete, conflicting and rejected items. Unknown components require manual mapping. A changed formulation requires a fresh review. Allow cancellation, removal and rollback. No raw transcript retained.

**Deterministic boundary.** The research model can vary or be wrong even with a fixed prompt. Guna uses only schema validation, exact controlled terms, explicit unit rules and versioned calculations. No free-text inference, fuzzy auto-match or second model. A valid response is a candidate. Keep source identifiers and applicability internally for verification and retraction. Require evidence verification before enabling a rule. Unverified data remains inactive. User approval of an import alone does not validate the science.

## 3. Interaction model

**Build the ingredient list once.** Deduplicate confirmed equivalent identities across products, retaining every dose contribution and formulation. Include components in the same product. Repeated A counts toward the exposure ledger once per actual contribution, never as an A–A interaction. Two reports of the same dose must first be reconciled.

**Check pairs incrementally.** For n unique ingredients there are n(n−1)/2 unordered pairs. Six ingredients give 15 pairs. Adding a seventh adds six checks. Cache reviewed results by normalized pair, applicable formulations, evidence revision and conditions. Separate directions A→B and B→A. Recheck only changed or stale conditions. Strength and timing are conditions evaluated against the record, not separate combinations to research. Batch open pairs into short worksheets. No evidence found, not checked and conflicting remain distinct. None means “no interaction”.

**Apply only documented rules.** Distinguish a change in exposure of one ingredient from a shared physiological outcome. Shared effects alone do not establish an interaction. Support explicitly documented multi-ingredient findings as a named set with all members required. Do not enumerate every subset, chain effects transitively, multiply pairwise ratios or add several weights for one signal. If several rules overlap, retain their IDs and mark the combined magnitude unknown. The method cannot rule out higher-order effects.

**Timing.** Use confirmed taken events only. Preserve approximate time ranges. Evaluate reported onset, peak and duration only for the corresponding endpoint, preparation and context. Keep half-life as separate evidence. Never derive an effect window, interaction duration or clearance from half-life alone. Evaluate interval-specific rules using dose order and the range of possible gaps. For A at 08:00–09:00 and B at 10:00, the gap is 60–120 minutes. A documented maximum gap of 90 minutes yields uncertain applicability. Support repeated-use and lingering effects only with explicit evidence and sufficient history. Missing timing, incompatible strength, uncertain adherence or an unverified condition yields unknown. See [FDA clinical pharmacology context](https://www.fda.gov/media/167545/download).

## 4. Use in overall analysis

- Implement pure engine functions for component exposure, rule applicability and signal context. Return the signal, affected time window, contributing event IDs, evidence revision, applicability and missing inputs. Never mutate the original measurement or infer that a prescription was taken.
- Start with context flags. For example, an energy observation within a supported joint-effect window remains visible. The pattern engine compares like contexts and reports when it cannot distinguish the two ingredients. For baseline and state estimation retain the raw estimate and show uncertainty when medication context could explain a shift. Never subtract a guessed effect.
- In comparisons and effect learning, group observations by supported exposure context. Require adequate comparable observations, independent variation and the existing data-quality gates. If A and B always occur together, learn only an association with the combined context. Never propose changing timing or doses to obtain variation. Validate any future numerical correction against held-out data before enabling it.
- Keep extracted evidence separate from personal observations and the existing [medicine curve](../engine/docs/medicine.md). Never map an interaction into a second ordinary effect or use the engine's default effect magnitude. Freeze evidence and model versions for prior forecasts. Corrections invalidate affected derived windows only. No medication advice, safety verdict, alerts or suggested regimen changes.

## 5. Build and verify in order

1. Version profiles, repeatable rows and user purpose. Test old imports, edits, stopped medicines, combination strengths, liquid units, history and restore.
2. Ship the blank prompt, worksheet, strict parser and preview. Validate schema version, bounds, exact IDs, units, duplicate keys, finite numbers, enums and source locators. Reject prose, unknown keys and incomplete responses atomically. Make repeated imports idempotent. Store accepted data in encrypted versioned storage. Confirm backup and deletion behaviour before enabling import.
3. Implement pair coverage and time-window tests with synthetic data. Cover duplicate ingredients, combinations, directional pairs, unknown dose, delayed effects, changed formulation, three-way evidence and contradictory sources.
4. Run analysis in comparison mode against the existing engine. Require identical results without active evidence, no double counting, preserved frozen forecasts and no medication recommendations. Verify that removal restores the previous analysis on recomputation.
5. Check offline operation, clipboard preview, process interruption, phone usability and absence of private data from logs. Only reviewed evidence can influence analysis. No interaction database completeness claim.
