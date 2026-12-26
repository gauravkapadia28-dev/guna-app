# Proposal: Using Food Variations in Analytical Scoring (`G-INFER-1`)

Status: **Proposal only — deferred for owner review.** No scoring weights, ledger rules, exposure aggregates, fade priors, or downstream analyses have been changed.

## Current state (what ships now)

- `food.items` remains an unchanged list of dish/food strings matching `quality_ledger.py`, `exposures.py`, `incompatibility.py`, `habituation.py`, `agni.py`, and `similar.py`.
- Optional per-occurrence `item_keys` and `variations` record perceived chilli heat/pungency (`less` / `usual` / `more` / absolute `spicy` / unanswered) at explicit scope (`item` or `meal`) with meal-local identities aligned to `items`.
- `food.temperature` (`hot` / `warm` / `room` / `cold`) stays strictly separate from pungency (`"Cold but extra spicy"` carries both facts without conflation).
- First analytical use is **local retrieval by dish + variation** and **descriptive linked `food_after` outcome counts** (showing answered denominators, missing follow-ups separately, mixed-meal flags, and excluding conflicting repeated-item labels). No causal claim or numerical score change.

## Why naive adjustments fail

1. **Multiplying every ingredient's pungent strength** invents spice on rice/mild accompaniments when only a stew was hotter.
2. **Adding a second serving** distorts portion mass, `heavy`/`light` qualities, and `exposures.py` daily counts.
3. **Modifying the classical catalogue or private recipe** corrupts the baseline dish expectation for future meals.
4. **Recovering meal-level variation from day-level aggregates** (`exposures.py:_food_rows`) loses which meal carried the variation when multiple dishes or repeated servings share a day.
5. **Conflating subjective heat with a dose** treats "spicier than usual" as a calibrated capsaicin/ingredient mg value it cannot measure.

## Candidate analytical mechanisms (for future ADR)

| Option | Mechanism | What it needs before adopting | Main risk |
| --- | --- | --- | --- |
| **A. Descriptive only (recommended baseline)** | Retrieve same-dish meals by variation; show linked `food_after` outcome counts with answered `n` and missing follow-ups. | Current implementation (`W2-4`). | Sparse counts on uncommon dishes; requires manual follow-up logging. |
| **B. Per-meal exposure stratification in `analysis/pairs.py`** | Stratify meal-to-`food_after` pairs by `dish + variation` (or `meal`-scoped variation) when both `more` and `usual` have answered follow-ups (`min n` per stratum, e.g. `>= 5`). | ADR defining minimum evidence, mixed-meal exclusion, and BH false-discovery correction (matching ADR-006). | Confounding by time, hunger, portion, and side dishes; small sample sizes. |
| **C. Additive `pungent` delta in the `action` channel (`quality_ledger.py`)** | Treat `scope="item", dimension="pungency", comparison="more"` as a bounded, **learned** (zero-prior or small classical-prior) adjustment on that single item's pungent taste channel (`mapping: "ours"`), leaving `ten-axis`, `portion`, and `temperature` unchanged. | Separate ADR; classical source check (rasa/vipaka pungent raises `pitta`/`vata`, lowers `kapha`, Ca. Sū. 26); explicit `fade_prior` and cancellation tests; `ledger_variant` comparison in ADR-006 forecasting portfolio (`quality_only` vs `+variation`) to test whether out-of-sample `food_after`/`body_signs` forecasts improve. | Arbitrary prior magnitude could degrade forecasts; subjective "usual" drifts over time across seasons/cooks. |
| **D. Dish-local relative baseline shift** | Compare a meal's `thermal` / `heaviness` / `bowel` outcomes against the user's own historical outcomes for that same dish marked `usual` (within-dish contrast). | At least `n >= 5` `usual` and `n >= 5` `more` occurrences with matching `portion` bucket and non-mixed dish or explicit scope; uncertainty interval reported. | Still observational (not randomized); should remain Tier C evidence at best. |

## Required gates before any ADR changes scores

1. **Demonstrated utility in the two-week recording trial**: Verify the user actually logs pungency variations cleanly without friction or confusion against `temperature`.
2. **Evidence & uncertainty rules**: Define minimum answered denominators (`n`), missing-data handling (ADR-003: unanswered ≠ `usual`), mixed-meal handling, and Tier C labeling.
3. **Portfolio validation (ADR-006)**: Implement as a **separate ledger variant** judged strictly on out-of-sample forecasts of logged signs (`agni` heaviness, `body_signs.thermal`, next-day `bowel`), never replacing the baseline silently.
4. **Invariance guarantees**: Meals with no variations produce bit-identical ledger loads, exposures, cancellation checks, fade curves, pairs, and forecasts.
5. **Recomputation & rollback**: Versioned `knowledge_version` / ADR reference so enabling or disabling triggers full downstream recomputation while keeping frozen offers immutable (hard rule 4).

## Owner questions when revisiting

1. After 2 weeks of real use, is **descriptive comparison (A/B)** sufficient, or is there enough paired signal to test a **zero-prior learned delta variant (C)**?
2. Should any future adjustment apply only to `item`-scoped variations, or also `meal`-scoped variations with a separate weight?
3. Should additional dimensions (`oily`, `salty`) wait until `pungency` clears the trial (plan §2 recommendation)?
