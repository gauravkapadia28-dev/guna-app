# ADR-006: Learning from item properties, pace and pairs: what is fitted, against what, and how claims are tested

- Status: accepted
- Date: 2026-12-08
- Issue: #117
- Binds: stage 5 (effect learning, monthly recalibration, the falsification ledger), and the parts of stages 2 to 4 it reads (the quality ledger, incompatibility checks, option sets, habituation, comparisons)
- Amends: [ADR-004](004-analysis-engine.md) §4 (claim states) and [ADR-005](005-item-properties.md) §5 (washout)

## Context

ADR-004 set up how the engine learns: randomised comparisons, a portfolio of forecasting methods scored on proper scores and rotated, evidence tiers, registration before data, and background compute. ADR-005 gave items their classical properties, two channels into the doṣa loads, starting weights from the override order (Ca. Sū. 26.72), fade classes with priors, and rules of several kinds. Since then the engine has gained:

- the ledger's doṣa-action channel with `β` (#125) and taste exceptions (#140, #146);
- incompatibility checks per sitting, stored with versions (#139);
- option sets with structure and a purity check (#112), and a check on partly followed sets (#113);
- habituation, the taste-habit grade and the quarter-step pace (#114);
- the source preference (#116).

The design doc's Engine plan ("How it learns and gets revised") asks for:

- nightly refits with lags, phase, medicines and habituation;
- partly followed sets counted as data on single items, adjusted for state;
- learned pair effects that need repeated co-occurrence and start near zero;
- washout taken from fade times;
- a monthly falsification ledger that marks each classical rule as holding, weakening or reversed for him, and says which property (taste, potency or qualities) predicts best;
- new rules from research re-scoring stored entries without re-entry.

The roster of ADR-004 §3 has only its baselines so far. This ADR says how the new structure joins that roster rather than adding a second learning system.

## Decisions

### 1. Loads are hidden; parameters are judged by the signs he logs afterwards

The doṣa loads are a reading, not an observation. Nothing he logs is "kapha load". So every parameter of the ledger (`β`, the property weights, the fade times, the acute relief of habituation) is judged by **how well the loads it produces forecast what he logs later**. The forecasts are scored with the proper scores of ADR-004 §3.

**Sign targets** join the target list of ADR-004 §3:

| Target | From | Window | Distribution |
| --- | --- | --- | --- |
| `signs.vata.next_day`, `signs.pitta.next_day`, `signs.kapha.next_day` | `body_signs` fields, grouped per doṣa by the mapping `kriyakala` already uses (ours) | next day | Gaussian, 0–3 |
| `meal_after.heavy.next_day` | Share of the day's meals rated in `food_after` whose effects include `heavy` or `bloated`; meals rated only `sleepy` or `wired` don't count | next day | Gaussian, 0–1 |
| `bowel.next_day` | `bowel.bristol` | next day | Gaussian, 1–7 |

The mood, energy, phase and sleep targets stay. A sign target with no known observation leaves its forecast unscored (ADR-003).

### 2. The ledger joins the portfolio as a family of methods

A **measurement model** links loads to a sign target: `sign = a + b · load(doṣa) + c · phase`, fitted per target over the trailing 90 days with ridge priors (ADR-004 §4). `b` must be positive for the doṣa the target maps to. The model turns a ledger reading into a forecast with a distribution.

The family, each a method under ADR-004 §3 (shadow first, scored, weighted, rotated):

| Method | Ledger used |
| --- | --- |
| `ledger_quality` | Quality channel only (`β = 0`) |
| `ledger_rasa`, `ledger_vipaka`, `ledger_virya` | Quality channel plus the action channel with only that property |
| `ledger_texts` | Both channels with ADR-005 §3's starting weights |
| `ledger_fitted` | Both channels with the fitted parameters of §3 |

**Which property predicts best for him** is read from this family: each variant's weight, and the paired test of ADR-004 §3 between each single-property variant and `ledger_quality`, on prospective forecasts only, with n. Backtests count as ADR-004 §3 allows and no further.

**What the app shows as the ledger** uses `ledger_fitted`'s parameters once that method is `active`. Until then it uses the starting weights, labelled "default, not yet learned". A fit that has not beaten the texts' version on forecasts made before the outcomes were known never drives the screen.

### 3. Fitted parameters

| Parameter | Prior (ours unless noted) |
| --- | --- |
| `β` | Log-normal, median 1, 90% between ½ and 2 |
| `w_rasa`, `w_vipaka`, `w_virya`, `w_dosha_action` | Log-normal, median at ADR-005 §3's starting weight, 90% between ½× and 2× it |
| `τ` per fade class (`taste`, `potency`, `post_digestive`, `effect`) | The fade prior of ADR-005 §5 (two-piece log-normal) |
| `τ` per item | The same prior, only for items with at least 30 logged uses; otherwise the class value |
| `acute_relief` (habituation) | Beta(2, 2): median ½, as #114 set it |

- **Fit.** A posterior mode on a grid. Each parameter has a 1-D grid of 25 points spanning its prior's 1st to 99th percentile, on a log scale for the log-normals. Coordinate ascent runs three sweeps. Standard library only, so it runs if numpy fails to load.
- **Likelihood.** The sum over sign targets of the measurement model's Gaussian log-likelihood (Bernoulli for binary targets), on known observations only.
- **Order.** `τ_taste ≤ τ_potency ≤ τ_post_digestive` (ADR-005 §5): grid points that break it are skipped.
- **Interval.** The 80% interval comes from the normalised grid posterior with the other parameters held at their modes. It is shown as approximate.
- **Small samples.** Free parameters never exceed known sign-days ÷ 10 (ADR-004 §4). Parameters are released in this order as data allows: `β`, `τ_potency`, the four weights, the other fade-class `τ`s, `acute_relief`, then per-item `τ`. Each one not yet released stays at its prior median with `basis: "prior"`.
- **Stored** in `parameter_fits` (§9), one row per parameter per fit, with value, interval, n, basis, prior and input report.
- **Shown** as "learned from n days" or "default, not yet learned" (ADR-005 §5). A fade time is never shown as classical.
- Nightly, priority 4 of `analysis.run` (ADR-004 §5).

### 4. Pair effects learned from his data

Effects add up through the shared profile by default (ADR-005 §6). Departures from that are learned only as follows.

- **Candidates.**
  - Every classical `pair` rule and every `taste_clash` (each also a claim, §7).
  - Any two items that occur together (in one sitting for food, on one day for measures) at least 8 times, where each has also occurred at least 8 times without the other (ours). Without both, there is no contrast to learn from.
- **Model.** For each outcome (per sitting: whether a `food_after` for one of its meals says `heavy` or `bloated`; per day: the sign targets), item main effects plus one interaction term per eligible pair, adjusted for phase and the state at the time. Each interaction has the prior `Normal(0, 0.25 × the outcome's SD)`. The "starts near zero" is a ridge prior, so a pair moves away from zero only as co-occurrences pile up. Logistic for binary outcomes, Gaussian otherwise. numpy is allowed (ADR-004 §3).
- **Reported** with estimate, 80% interval, co-occurrence count and tier C. Benjamini–Hochberg at q = 0.10 across all pair claims at each monthly check; a filtered pair is shown, labelled "may be chance" (ADR-004 §4).
- **A learned harmful pair** becomes a food warning (`residual`, `food_learned`) only after it has been `holding` (§7) at two monthly checks in a row. It is labelled "learned from your entries", never as classical.
- **Severity pairs** (`severity_note: true`) stay cautions whatever is learned. They are never trial arms and never on a menu (ADR-005 §6).
- Taste clashes keep `starting_weight` 0 in the checks. Here they are ordinary candidates with the same zero-centred prior.

### 5. Exposures: what he did, from a set or not, at what dose, in what context

One function gives each item's **exposure** per day: the record every effect model reads. It is recomputed from entries, never stored, so edits to the past flow through (hard rule 4).

- **Dose.**
  - A measure logged done is 1.
  - A paced step is its share from `habituation.current_step`, so a quarter step done is 0.25 and counts as done (#114).
  - A food is its portion weight.
  - A `not_done` log is a known 0. No log is unknown, never 0 (ADR-003).
- **Source.** `offered_set` with the set's id, or `self_started`.
- **Partly followed sets.**
  - Each member is its own exposure. The other members done that day are covariates, so a compensator's effect isn't credited to the main measure (design doc: "data on single items").
  - Skips are not random (#113). The state frozen on the offered set (`residual.Skip.state`) and the phase estimate at the time are adjustment covariates.
  - When the stage-4 bandit logs offer probabilities, they are the instrument for tier-B estimates (ADR-004 §1, §4). Until then these estimates are tier C.
- **Habit.** `habituation.habit` level per item enters as an effect modifier. The prior direction is that habit weakens the acute effect and leaves the long-run cost unchanged (Ca. Vi. 1.18, 1.22). Its size is `acute_relief` (§3).
- **Context** (ADR-007): the season, whether the day is in a ṛtusandhi, and whether he is away from his home land. Each one is unknown where it can't be read, never assumed.
- **Medicines.** Doses and the profile curve are covariates wherever relevant (hard rule 5). No model's output has a medicine change as its action.

**The distributed-lag regression** of ADR-004's roster (stage 5) reads exposures at lags 0 to 3 days, plus context, phase and medicine curves.

- Effect priors (ADR-005 §7): where a measure's catalogue entry states a doṣa effect from a text, the prior mean is 0.25 × the sign target's SD in the stated direction, with SD 0.5 × the target's SD (ours). Otherwise the prior is neutral: mean 0, same SD.
- A study never sets the prior.

### 6. Washout from learned fade times

When he sets up a comparison, the engine **proposes** a washout. The proposal is `min(72, ⌈3τ⌉)` hours, where τ is the longest *learned* τ among the arm measures (`basis: "learned"`, §3). Three τ leaves about 5% of an effect (ours). With only priors, ADR-004 §2's defaults stand, so a prior still never sets a washout (ADR-005 §5). He can change the proposal. The carry-over check stays the judge. This amends ADR-005 §5's washout paragraph.

### 7. The falsification ledger

**Claims.** Each testable classical rule is a claim. A claim states the outcome it is judged on and the direction the text implies; that mapping is ours and labelled.

| Rule | Judged by |
| --- | --- |
| `taste_dosha`, `vipaka_dosha`, `virya_dosha` (each property as a whole) | Whether its single-property ledger variant beats `ledger_quality` (§2) |
| A measure's text doṣa effect (catalogue) | The regression's effect on that doṣa's sign target (§5) |
| A `pair` rule | Its interaction term (§4) |
| An incompatibility kind the engine can evaluate | Sittings in `conflict` against `clear`, on the sitting's after-meal rating and the next day's sign targets |
| A season rule (`do` or `avoid`) | The measure's effect in the named seasons against outside them |

**Registration.** A claim is written to `registrations` (subject `claim`) when its rule first enters the engine: at the first run for existing rules, and when the file changes for new ones (§8).

- Evidence from data that existed before registration is **retrospective** and is labelled so.
- Prospective evidence accumulates separately. A claim's state rests on prospective evidence once it has at least 20 known units; until then it rests on retrospective evidence, with the label.

**States** (these replace ADR-004 §4's `supported` and `refuted`):

| State | When |
| --- | --- |
| `open` | Fewer than 20 known units |
| `holding` | The 80% interval lies on the side the text implies |
| `reversed` | The 80% interval lies on the other side |
| `weakening` | It was `holding` at an earlier monthly check; now the interval includes zero and the estimate has fallen by half or more |
| `inconclusive` | Otherwise |

**Monthly.** At the first `analysis.run` after the 1st of each month (local time), priority 5:

- recompute every claim as a new version;
- apply Benjamini–Hochberg at q = 0.10 across exploratory claims (everything but tier-A primary outcomes);
- record which property predicts best (§2).

**What a state changes.**

- Nothing about gates: a learned benefit never lifts a gate, and nothing learned can propose a G3 action.
- A `reversed` rule is not deleted. Its prior stays as written in the data file. Its state shows beside every suggestion that leans on it, and the learned estimate enters the menu's benefit score by its ordinary weight.
- Shown with source, tier, n, estimate and state in words. Never as established (hard rule 6).

### 8. New knowledge re-scores stored entries

- `knowledge_versions` records each reference data file's name, `version`, SHA-256 and the time it was first seen.
- At engine start, a file whose hash changed marks everything derived from it as stale from the beginning: ledger readings, sitting results, exposures, fits and claims. `analysis.run` recomputes them at priority 1.
- Entries are never touched, and he never re-enters anything. Forecasts, offered sets, comparison schedules and offer probabilities are never rewritten (hard rule 4). New forecasts use the new rules, and the forecast ledger shows whether they help.
- **A new rule** registers its claim at the time it was first seen. Past entries give it retrospective evidence (§7).
- **A corrected rule** (a verse, an effect) writes a new claim version, and the old one keeps its history.

### 9. Storage (schema version 9)

New append-only tables, each with no-update and no-delete triggers:

| Table | Columns (besides `row_id`) |
| --- | --- |
| `parameter_fits` | `name`, `scope` (`global`, or an item id), `value`, `low80`, `high80`, `n`, `basis` (`prior`, `learned`), `prior` JSON, `input_report` JSON, `engine_version`, `computed_at` |
| `claims` | `claim_id`, `version`, `spec` JSON (rule id, outcome, direction, tier, registration id), `state`, `evidence` JSON (n prospective, n retrospective, estimate, interval, BH-filtered), `engine_version`, `computed_at`; unique (`claim_id`, `version`) |
| `knowledge_versions` | `file`, `version`, `sha256`, `first_seen_at`; unique (`file`, `sha256`) |

The newest row per key is current. Exposures are not stored.

### 10. Compute

- Grid fits run nightly within ADR-004 §5's budget, in chunks of one parameter sweep each, so they can stop and resume.
- The measurement models and the per-sitting plates are cached for a run, not across runs.
- Pair and regression models use numpy, imported lazily (ADR-001 §3).
- Nothing leaves the phone (hard rule 1).

## Consequences

- One schema step (v9), five target definitions, six methods and one monthly job.
- Issues filed with this ADR (all Sonnet):
  1. schema v9 and store methods (M): #162;
  2. sign targets (M): #163;
  3. the ledger method family and its measurement model (M), after 2: #164;
  4. parameter fits, with the ledger reading them once `ledger_fitted` is active (M), after 1–3: #165;
  5. exposures (M): #169;
  6. the distributed-lag regression (M), after 5 and the ADR-007 season and place issues: #170;
  7. learned pairs (M), after 1, 5 and 8: #172;
  8. the claim registry and its states (M), after 1: #171;
  9. claim evidence from the methods, the regression and the pairs, with the monthly job (M), after 3, 6, 7 and 8: #173;
  10. knowledge versions and re-scoring (M), after 1: #174;
  11. the washout proposal (S), after 4: #175;
  12. running the sitting checks in the analysis runner, and the habituation attenuator (S), from #139's leftovers: #176.
- ADR-004 §4's claim states are renamed as §7 says. ADR-005 §5's washout paragraph gains §6's proposal.

## Rejected

- **Fitting the loads to themselves** (smoothness, or agreement with the classical sign reading alone). With nothing observed on the other side, any parameter fits.
- **One big joint model of everything.** Too many free parameters for one person's data. The family of §2 and the release order of §3 keep each fit inside the ADR-004 §4 guard.
- **Letting fitted parameters drive the screen as soon as they're fitted.** In-sample fit rewards overfitting. Only prospective scores count (ADR-004 "Rejected").
- **Deleting reversed classical rules.** They remain the stated prior. The data overrides them through weights, and the record stays visible.
- **Learned pairs as warnings at once.** One good month of chance co-occurrences would become a standing warning. Two monthly checks in a row are required.

## Sources

- Caraka Saṃhitā, Sūtrasthāna 26.72 (override order), Vimānasthāna 1.18, 1.22 (habit lowers the acute harm, not the long-run one), as already cited in ADR-005 and `habituation`.
- Design doc, Engine plan tab, "How it learns and gets revised" and "What the texts say the engine must weigh".
- Gneiting T., Raftery A.E. (2007), Strictly proper scoring rules, prediction and estimation, JASA 102:359–378.
- Benjamini Y., Hochberg Y. (1995), Controlling the false discovery rate, JRSS B 57:289–300.
