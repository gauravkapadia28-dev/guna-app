# Effect checks in learning (ADR-010 §2, #336)

An effect check (`effect_check`, #334) rates how strongly he feels an exposure, 0-3, on a `mind` and a `body` scale. Here each rating is a sign judged by forecasts, and a felt fade time is learned per item. Everything is ours, not classical (hard rule 6), and no output is an action on a substance or a medicine (hard rule 5).

## Targets

`effect.mind.at_check` and `effect.body.at_check` (`analysis/targets.py`, `EFFECT_TARGETS`): Gaussian on 0-3, one observation per effect check that has the scale and a known elapsed time. They are not daily targets: the daily methods, the ensemble and backtests skip them. The item key is the exposure's substance value, `measure_id`, first food item (trimmed, case-folded), exercise `type` or `medicine_id` (`effect_checks.item_key`).

A check with a coarse time (elapsed unknown, ADR-010 §1) makes no forecast and no observation. `ledger.make_effect_forecasts` returns it in `coarse` with `missing` holding `effect_check / coarse_time`; forecasts and fit rows that left such checks out carry the same entry in their input report.

## Forecasts

`ledger.make_effect_forecasts(store)` (run by `analysis.run` after today's forecasts) makes one forecast per method, check and rated scale. Origin = the exposure's occurred start; window = the instant of the check; the method reads only `store.as_of(origin)`, so it knows nothing logged after the exposure. Mode is `prospective`. A repeat adds nothing (frozen, hard rule 4). Scoring is the usual one (`score_due`); several checks share one exposure origin, so the rotation keys an effect forecast by its check time.

| Method | Forecast |
| --- | --- |
| `effect_baseline` | Mean of his earlier checks of the same item and scale in the same elapsed band (0-60, 60-180, 180-480, over 480 minutes), SD = their SD (floor 0.5). Under 2 earlier checks: mean 1.5, SD 1.0, `basis: "prior"`. |
| `felt_fade` | `a * t / 30` for `t < 30` minutes, else `a * exp(-(t - 30) / tau)`, SD 0.75. `a` and `tau_felt` from the newest `parameter_fits` rows of the item and scale; prior medians when unfitted. |

Both start in `shadow`. On these targets `effect_baseline` is the reference a method must beat (climatology does not serve them); it stays in `shadow` as the yardstick. No states are written until a first effect forecast exists.

## Fit

`analysis.fits.fit_felt` (analysis priority 4, once per run, standard library only) fits each item and scale on the ADR-006 §3 grids: 25 points for `tau_felt` (log spaced, prior 1st to 99th percentile) and 25 points on 0-3 for `a`; coordinate ascent, 3 sweeps; Gaussian likelihood, SD 0.75.

- Rows: `parameter_fits` name `tau_felt` (hours) and `a`, scope `<item>.<scale>`.
- Prior of `tau_felt`: the item's fade prior (a catalogue item's main class, else the agreed modern prior of that input name such as caffeine, else the `effect` class default, median 12 h). Prior of `a`: Normal(1.5, 0.75) truncated to [0, 3].
- Released (`basis: "learned"`, with an 80% interval) only with at least 10 checks with known elapsed time over at least 3 exposures; otherwise the prior values with `basis: "prior"` and no interval. `n` is the number of checks.
- A row is appended only when value, basis or `n` changed. Each row has an input report.
- With 16 checks the likelihood (SD 0.75, integer ratings) is weak against the prior, so a fitted `tau_felt` leans toward the prior median; it moves further with more checks.

## Shown, and what it does not touch

`fits.felt_parameters(store, now)` lists the rows for the app: "felt fade: learned from n checks" only while `felt_fade` is `active` for that scale, otherwise the prior with "default, not yet learned". The ledger's `tau` is separate: `learned_settings`, `ledger_parameters`, the ledger fit and washout proposals (`comparisons`) read only `tau`, `tau.<class>`, `beta` and `w_*`, never `tau_felt` or `a`. Medicine items are fitted and shown like any other.
