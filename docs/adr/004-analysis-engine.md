# ADR-004: Analysis engine: personal randomised comparisons, a scored portfolio of methods, background compute

- Status: accepted; amended by [ADR-005](005-item-properties.md) §7 (tier D wording, comparison priors) and [ADR-006](006-learning-from-properties-pace-and-pairs.md) §7 (claim states: `holding`, `weakening`, `reversed`)
- Date: 2026-12-07
- Issue: #45
- Binds: every comparison, forecast, effect estimate and learning method from stage 3 on, and the menus of stage 4 where they feed learning

## Context

Gaurav asked for the strongest analysis the phone can run: personal randomised comparisons of measures (N-of-1 trials), and as many analysis methods as are useful, each scored on how well it predicts for him, so the engine keeps, rotates or retires methods by what works. Compute may go up to a constant background process (the music-player model) but no further.

The design doc already fixes three things this ADR builds on: menus vary at random among near-ties so that "was it on the menu" can serve as an instrument (an encouragement design); the menu policy is a contextual bandit with Thompson sampling; outcomes are scored that night, the next day and over weeks. Hard rules 1, 3, 4, 5 and 6 and ADR-003 bind everything here.

## Decisions

### 1. Evidence tiers

Every effect claim the engine shows carries one tier, shown in words next to the result:

| Tier | Source | Label shown |
| --- | --- | --- |
| A | A randomised comparison he set up (§2), primary outcome, registered before data | "Tested: randomised comparison" |
| B | Menu randomisation among near-ties (encouragement design, stage 4) | "Partly tested: menu varied at random" |
| C | Observational models adjusted for phase and other inputs (§3) | "Observed, not tested" |
| D | Classical rule only, or a study only (ADR-005 §7) | "Prior only: classical rule, not yet checked on you" or "Study only: not yet checked on you" |

A higher tier never borrows a lower tier's label. A tier-C result that disagrees with a tier-A result for the same measure and outcome is shown as a disagreement, never averaged away. Hard rule 6 applies to every tier: results are shown with size, uncertainty and the number of units behind them, never as established.

### 2. Personal randomised comparisons (N-of-1)

**Setup (he starts it, hard rule 3).** A comparison has:

- `arms`: two or three measures from the measure catalogue, or one measure against `none`. **Only G0 measures.** The engine checks each arm's gate against the catalogue at registration and refuses anything else. Free-text arms are refused, because a typed measure can't be gated.
- `unit`: `half_day`, `day`, or `block` of 2 to 7 days.
- `washout_hours`: outcome data in the first `washout_hours` of a unit whose arm differs from the previous unit's is ignored (default 0 for half-day and day units, 24 for blocks).
- `outcomes`: one `primary` and up to three `secondary`. Each outcome is either a field of a manual kind (`{"kind": "mood_moment", "field": "energy"}`) or a passive signal with an aggregate (`{"kind": "steps", "agg": "sum"}`), plus a `better` direction (`higher` or `lower`).
- `target_units`: a whole number of blocks (below).

**Randomisation.** Permuted blocks: each block holds every arm once, in a random order (AB/BA pairs for two arms, the classic N-of-1 design). A 64-bit seed comes from `secrets.randbits(64)` at registration and is stored with the comparison. Blocks are shuffled with `random.Random(seed)`, block after block, so the schedule can be reproduced from the seed.

**Freezing (hard rule 4).** The whole schedule for `target_units` is drawn at registration and stored, one row per unit, with `drawn_at`. Rows are never changed. Extending a comparison draws new blocks from the same seeded stream and appends them. Stopping it early writes a new version of the comparison with `status: "stopped"`. Units he didn't follow, or has no outcome for, stay in the record as they are; nothing is re-drawn.

**Showing it.** Today's assignment shows on the home screen and the comparison screen when he opens the app. No notification, reminder or prompt (hard rule 3). Past units with no adherence record show "did you do it?" on the comparison screen only, where he can answer or ignore it.

**Adherence.** He records what he did with the `measure_log` entry kind (`measure_id`, `status: done | not_done`), from stage 1 on. A unit's adherence is `followed`, `not_followed` or `unknown`. No entry means `unknown`, never "not done" (ADR-003 §3).

**Outcome per unit.** The mean of the outcome's known values inside the unit, after washout. Passive aggregates report their covered fraction (ADR-003 §3). A unit with no known outcome value is `unknown` and is left out of the analysis, counted, and listed. It is never imputed as "no effect".

**Analysis.** Standard library only, so it runs if numpy fails to load.

- **Intention-to-treat** (by assigned arm) is the headline. **Per-protocol** (units with `followed` adherence only) is shown beside it. Both list their units used and missing.
- **Effect:** for each arm against the reference arm (`none`, or the first arm), the difference in unit means. Its posterior is Normal, combining a prior `Normal(0, s)` with the data. `s` is the outcome's own standard deviation across all units, or a classical prior from the catalogue once stage 5 has them. A study's effect size never sets it (ADR-005 §7). The data's standard error is inflated by `sqrt((1 + r) / (1 - r))`, where `r` is the lag-1 autocorrelation of unit residuals, clipped to [0, 0.8]. Intervals use Student's t with `n - 2` degrees of freedom.
- **Reported:** the difference in the outcome's units, 80% and 95% intervals, the probability the difference goes in the `better` direction, units per arm, and units missing. With fewer than two known units per arm the result is the prior, with `basis: "prior"` (ADR-003 §4).
- **Randomisation check:** re-draw 2,000 schedules from the same block design (seeded from the comparison seed) and report how often a random schedule gives a difference at least as large. This is a design-based check that needs no model.
- **Carry-over check:** refit with the previous unit's arm as a covariate. If its coefficient's 80% interval excludes zero, flag "possible carry-over; consider longer units or a washout".
- **Plain words:** "On days with A, your energy rating was 0.6 higher than with B (likely 0.1 to 1.1). 24 units, 3 without data. This is not certain." Secondary outcomes are labelled exploratory.
- **Interim:** results can be looked at any time. Before `target_units` they are labelled "interim". A comparison stopped early is labelled "stopped early".

**Menus during a comparison.** The comparison's measures are held out of menu randomisation and the bandit while it runs, so neither biases the other. Other measures appear on menus as usual.

**G1 measures stay out.** G1 measures need the 7-day hypomania watch, which the stage-4 safety layer builds. Whether they may be randomised with the watch running is a question for Gaurav once that layer exists, not now.

### 3. A portfolio of methods, scored and rotated

**One interface.** Each method is a class in `guna_engine.analysis.methods` with `name`, `version`, `targets`, `key_signals`, and `forecast(view, origin, target) -> Forecast`. Each `Forecast` carries an `InputReport` (ADR-003 §4, #65), and every method registers with the missing-data harness (#66). A code change that alters output bumps `version`. A new version starts in shadow (below).

**Targets.** A target is one outcome over one window: the next day's mean `mood_moment.mood`, `mood_moment.energy` and `phase_rating`; the coming night's sleep quality and duration. Stages add targets (weekly swing size, time in band) as their methods arrive.

**Forecast ledger.** A forecast is made at an origin: a data cutoff on the logged clock, by default 04:00 local each day. It is written to the `forecasts` table and frozen (hard rule 4). It holds a predictive distribution: Gaussian `{mu, sigma}` for continuous targets, `{p}` for binary, and `{probs}` for categorical (phase rating).

**Scoring.** Once a target's window has ended and at least one known observation exists, each forecast gets scored:

- the log score, which is the primary score and drives weights;
- CRPS for Gaussian forecasts and the Brier score for binary ones, shown alongside;
- the PIT value, for calibration plots.

A target with no known observation leaves its forecast unscored. It is never scored as zero or as a miss. When he edits an outcome in the past, it is rescored as a new row (the ledger keeps both).

**Baselines that never retire.** `climatology` (his own trailing 28-day mean and SD of the target) and `persistence` (the last known value, with the trailing SD). A method earns weight only by beating them.

**Weights.** For each target, a method's weight is proportional to `exp(sum of λ^(T−t) · log_score_t)` over the days that every compared method forecast, with `λ = 0.98` (about a 35-day half-life). This is model averaging with forgetting, so methods that suited an earlier phase fade. The weighted mixture is itself recorded as the method `ensemble` and scored, so it is visible whether averaging helps.

**States.**

- **shadow:** forecasts and is scored, but has weight 0. Every new method or version starts here.
- **active:** after 30 scored prospective forecasts, if its mean log score beats `climatology`'s on the same days with at least 80% one-sided confidence. The test is a paired t on daily differences, with the same autocorrelation inflation as §2.
- **retired:** an active method whose weight stays below 0.02 for 60 scored days in a row, or that falls below `climatology` by the same test. Retired methods still forecast once a week in shadow, so they can come back when his pattern changes. That is the rotation.

Every state change is a row in `method_states` with its reason. He can see the ledger: methods, states, weights, scores and the number of forecasts behind each.

**Backtests.** A method can be replayed on past data with `store.as_of(origin)`. That view holds only what had been logged by each origin, so a replay is honest. Backtest forecasts are stored with `mode: "backtest"`. They can count for at most 15 of the 30 forecasts needed for promotion, because data reused for tuning overfits.

**The roster.** The roster is placed by stage, and Opus files each row as its stage opens. Methods that need numpy import it lazily (ADR-001 §3).

| Method | Use | Stage | numpy |
| --- | --- | --- | --- |
| `climatology`, `persistence` | Baselines | 3 | no |
| Local-level Kalman filter | Fast and middle layers: smoothed rating level and its uncertainty | 3 | no |
| Bayesian online change-point detection (Adams & MacKay 2007) | Slow layer: shifts in phase rating and sleep pattern | 3 | no |
| Four-state hidden Markov model (low, rising, high, sliding) | Slow layer, with durations seeded from the imported phase history (back-filled rows train state models only, ADR-001 §6) | 3 | yes |
| Interrupted time series around profile changes | Before and after a known change (for example, a change to the medicine profile that he made with his prescriber). It's an input that's read, never a suggestion (hard rule 5) | 3 | yes |
| Contextual bandit, Thompson sampling | Menu choice among option sets, logging each option's offer probability (§4) | 4 | yes |
| Bayesian logistic uptake model | Chance he acts on an offered set | 4 | yes |
| Bayesian distributed-lag regression with ridge (Gaussian) priors | Effects of actions at lags 0 to 3 days, adjusted for phase, medicine curves, weather and habituation; priors from classical rules | 5 | yes |
| Hierarchical pooling across his comparisons | Shares strength between related measures and outcomes; partial pooling also guards against multiplicity | 5 | yes |
| Inverse-probability weighting / marginal structural model | Observational effects with time-varying confounding by phase (tier C) | 5 | yes |
| Instrumental-variable estimate from menu randomisation | Tier-B effects, using logged offer probabilities | 5 | yes |

Lasso and elastic net are left out. Their sparse point estimates carry no uncertainty for hard rule 6 to show, and ridge priors inside the Bayesian regression do the same work. They can be added by a new row if a later issue shows a need.

### 4. Guards

- **Registration before data.** Every comparison, every method version and every claim the engine will test is written to `registrations` (frozen) before any data it will be judged on exists. A comparison's registration holds its arms, unit, outcomes, primary outcome, target units, seed and analysis plan.
- **Multiplicity.** Tier-A primary outcomes are judged on their own. Exploratory claims (secondary outcomes, tier C, every measure × outcome pair a model reports) are filtered with Benjamini–Hochberg at q = 0.10 at each monthly recalibration. A claim filtered out is still shown, labelled "may be chance".
- **Falsification ledger (stage 5).** Every claim enters it, with its tier, registration, evidence count and state (`open`, `supported`, `refuted`, `inconclusive`).
- **Small samples.** A model's free parameters may not exceed its known units ÷ 10. Ridge priors are the default. Every result shows its n.
- **Bandit kept apart.** Menus log every option's offer probability, clipped to [0.1, 0.9] among near-ties so the instrument keeps variation. Measures in an active comparison are held out (§2). Effect estimates use the logged probabilities and never the bandit's own posterior.
- **Medicines.** Doses and the profile are inputs to every model where relevant (hard rule 5). No method outputs a medicine suggestion, and no claim may have a medicine change as its action.
- **Missing data.** As ADR-003: every method returns an input report, unknown is never zero, and low coverage lowers `confidence` instead of blocking a result.

### 5. Compute: WorkManager jobs, not a foreground service

Analysis runs in batches, and data arrives at most every 15 minutes, so nothing gains from running all the time.

- **Engine op `analysis.run {budget_ms}`.** Works through a priority queue in chunks of up to 500 ms, so other bridge calls on the single engine thread can interleave. It returns what it did and the backlog. Priorities:
  1. recompute what an edit to the past marked (`Store.earliest_change_since`);
  2. make forecasts that are due;
  3. score resolved forecasts and update weights and states;
  4. refit methods whose inputs changed;
  5. heavy work: backtests and randomisation checks.
- **Triggers.**
  - App open: an expedited one-shot job, 3 s budget, priorities 1 to 3.
  - Periodic: every 6 hours, `requiresBatteryNotLow`, 30 s budget.
  - Nightly: `requiresCharging` and `requiresDeviceIdle`, up to 10 minutes, all priorities.
  - Off the charger: at most 2 minutes of analysis a day.
- **Foreground service: not used.** Its persistent notification would ask for nothing, so it wouldn't break hard rule 3. Still, it gains nothing here. Android 15 caps the `dataSync` and `mediaProcessing` types at 6 hours a day, and Samsung kills background work aggressively. The music-player model stays the stated upper limit. If the backlog on the debug screen keeps growing, a new ADR may adopt it.
- **Edits to the past.** A change marks everything after its `occurred_at` for recomputation (hard rule 4). Fits, states and scores after that point are recomputed as new rows. Prospective forecasts, comparison schedules, menus and offer probabilities are never rewritten.
- Nothing leaves the phone (hard rule 1).

### 5a. Scheduling by need and phone conditions (amended 2026-12-14, #311)

This replaces the fixed off-charger cap above. The triggers stay as they are, and a foreground service stays out.

1. **Priorities 1–2 never wait for a charger.** Any trigger, charging or not, first runs priorities 1 (recompute what a past edit marked) and 2 (due forecasts), up to the trigger's own total. No daily budget counts against them. `analysis.run` takes a new argument, `max_priority` (1–5). The app's loop calls it first with `max_priority: 2` until that backlog is empty, then with the higher priorities the budget allows. `allow_heavy` stays as an alias for `max_priority: 5`.
2. **Adaptive off-charger budget for priorities 3–4.** A pure function sets the day's allowance as 120 s × battery factor × screen factor:

   | Battery | Factor |
   | --- | --- |
   | 80% or more | 1.5 |
   | 50–79% | 1.0 |
   | 30–49% | 0.5 |
   | below 30% | 0 |

   | Screen | Factor |
   | --- | --- |
   | off, not interactive | 1.0 |
   | on | 0.5 |

   The allowance is capped at 360 s a day. It is 0 when the backlog of priorities 3–4 is empty. Heavy work (priority 5) never runs off the charger.
3. **Thermal guard, on every trigger, charging or not.** At `PowerManager.getCurrentThermalStatus()` of `THERMAL_STATUS_MODERATE` or above, only priorities 1–2 run. The same applies when `getThermalHeadroom(10)` (API 30 and later) is at least 0.85. When the headroom is unavailable (`NaN`), the status alone decides.
4. **Fallback when charging and idle never coincide.** When the nightly job hasn't completed for 36 hours, the periodic trigger enqueues a unique one-shot job (`analysis-charging`) with `requiresCharging` only. It does nightly work under the thermal guard. The same job is also enqueued, with KEEP, whenever a run ends with heavy backlog left. Short top-ups then make progress.
5. **Checkpoints.** Heavy work is done in chunks of at most 500 ms, each committed before the next begins. A backtest slice stores its forecasts as it goes, and the next slice starts after the latest stored origin. A job stopped mid-run, by unplugging or by WorkManager, loses at most the chunk in progress and never redoes a finished one.
6. **Heavy work in order of value.** Each heavy item gets a value in [0, 1] (ours):
   - shadow methods: closeness to a promotion or retirement decision, from the backtest count against 15 and the score gap against the threshold;
   - comparisons: closeness of the posterior to a decision bound;
   - claims: closeness of their evidence to a state boundary.

   The highest value goes first. Ties go to the item that was run longest ago. Long-settled items go last.
7. **What each run reports, and what results say.**
   - The run report gives the backlog per priority, and for each trigger: when it last ran, its budget, and the reason for that budget (for example `battery 64%, screen off, thermal none: 180 s`). The debug screen shows these.
   - A result computed while related work was still pending says so in its input report, as `missing: [{"signal": "backtests", "reason": "pending", "count": n}]`. Budgets never block a result (ADR-003).

### 6. Storage (schema version 5)

New append-only tables in the engine database. Each has no-update and no-delete triggers, as the existing tables do.

| Table | Columns (besides `row_id`) |
| --- | --- |
| `registrations` | `reg_id` unique, `subject` (`comparison`, `method`, `claim`), `subject_id`, `spec` JSON, `registered_at` |
| `comparisons` | `comparison_id`, `version`, `spec` JSON (arms, unit, washout, outcomes, target units, seed), `status` (`active`, `stopped`, `completed`), `logged_at`; unique (`comparison_id`, `version`) |
| `comparison_units` | `comparison_id`, `unit_index`, `block_index`, `unit_start`, `unit_end`, `arm`, `drawn_at`; unique (`comparison_id`, `unit_index`) |
| `forecasts` | `forecast_id` unique, `method`, `method_version`, `target`, `window_start`, `window_end`, `origin`, `mode` (`prospective`, `backtest`), `distribution` JSON, `input_report` JSON, `made_at` |
| `forecast_scores` | `forecast_id`, `observed` JSON, `log_score`, `crps` (nullable), `brier` (nullable), `pit` (nullable), `engine_version`, `computed_at` |
| `method_states` | `method`, `method_version`, `target`, `state`, `weight`, `reason`, `engine_version`, `computed_at` |

For `forecast_scores` and `method_states`, the newest row per key is current. Older rows stay, for the audit trail and for the backup reuse in #35.

## Consequences

- Stage 1 gains one entry kind, `measure_log`, so he can record measures he did or skipped from now on, and comparisons and later models can use that history.
- Issues filed now: `measure_log` kind; scoring rules; schema v5 and store methods; method interface with baselines and the forecast ledger; weights and rotation; comparison registration and randomisation; comparison analysis; the background analysis job. The rest of the roster is filed by Opus as each stage opens.
- Stage-4 menu issues must log offer probabilities and hold out comparison measures (§4).
- The comparison screen in the app waits for the measure catalogue (stage 4), because arms must come from it. The engine side is built and tested before that with a synthetic catalogue.

## Rejected

- **A continuous foreground service** (§5).
- **Re-drawing skipped units** breaks the randomisation and hard rule 4.
- **Frequentist stopping rules with alpha spending.** Bayesian intervals labelled "interim" are honest about peeking and simpler to read. The randomisation check gives a model-free second opinion.
- **Comparisons with free-text arms**, because they can't be gated.
- **Scoring by in-sample fit or by RMSE alone.** Only proper scores on forecasts made before the outcome was known count.

## Sources

- Adams R.P., MacKay D.J.C. (2007), Bayesian online changepoint detection: https://arxiv.org/abs/0710.3742
- Klasnja P. et al. (2015), micro-randomised trials: https://pmc.ncbi.nlm.nih.gov/articles/PMC4732571
- Gneiting T., Raftery A.E. (2007), Strictly proper scoring rules, prediction and estimation, JASA 102:359–378
- Yao Y. et al. (2018), Using stacking to average Bayesian predictive distributions, Bayesian Analysis 13:917–1007
- Benjamini Y., Hochberg Y. (1995), Controlling the false discovery rate, JRSS B 57:289–300
- Android foreground-service timeouts: https://developer.android.com/develop/background-work/services/fgs/timeout
