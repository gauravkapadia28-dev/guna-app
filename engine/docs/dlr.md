# Distributed-lag regression (`dlr`)

Module `guna_engine.analysis.methods.dlr` (#170; ADR-004 roster, ADR-006 §5). Tier C evidence.

`fit_dlr` fits one sign target on exposures: intercept, each item's dose at lags 0 to L (L at most 3), one habit term per item (dose × habit level) and the covariates `phase`, `medicine:<id>`, `sandhi`, `away`, `others_done` and the season and `state_at_offer` dummies. Ridge priors come from `analysis.priors.text_direction_prior`; the intercept is flat.

- **Guard:** items with fewer than 8 known days are pooled into `other`; lags 3, then 2, then 1 are dropped until parameters ≤ known days ÷ 10 (`lags_dropped` says how many). Days where no pooled item is known are not read as a zero dose: `other` carries a known-flag column per lag (`known:other:lagK`, a missing-indicator term, ours), so its slope is learned from known days only. Such days are listed as `other_unknown_days`; the flag columns count toward the guard like an item.
- **Unknown stays unknown:** an unknown dose or covariate drops the row; a covariate with no known value is left out and listed in `missing`.
- **Output:** per item `effect` (sum of the lag coefficients), `sd`, `interval80`, `interval95`, `n`, `tier` `"C"`.
- **Forecast:** `DistributedLag` (`dlr`) forecasts `signs.<dosha>.next_day` and starts in shadow. The forecast day's unknown doses are taken at the item's mean and listed as missing; covariates unknown for the forecast day are left out of the fit.
