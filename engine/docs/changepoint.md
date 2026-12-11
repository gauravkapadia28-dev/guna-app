# Change points

Bayesian online change-point detection (Adams & MacKay 2007,
<https://arxiv.org/abs/0710.3742>): the slow layer that notices when a daily series has
shifted (ADR-004 §3, stage 3). Code: `analysis/changepoint.py`.

## Model

- Inside a run, daily values are Gaussian with unknown mean and variance. Prior:
  Normal-Inverse-Gamma with `kappa0 = alpha0 = 1`, `mu0` the middle of the field's range
  and `beta0 = (range / 4)^2`.
- Each run length predicts with a Student-t (`nu = 2 alpha`, scale²
  `beta (kappa + 1) / (alpha kappa)`).
- Run length `r` means the current run began `r` days ago. Runs over 365 days share one bucket.
- A day with nothing logged is a change-point step with no likelihood: unknown, never zero.

## Series

| `series` | Daily value | Range |
| --- | --- | --- |
| `phase` | The day's last `phase_rating` that was not back-filled | -4 to 4 |
| `sleep_hours` | The `sleep_hours.night` target's value (naps excluded) | 0 to 14 |

Days are the forecasting days of `analysis/targets.py`. The reading starts at the first
known day of the last 120.

## Choices that are ours

- **Hazard 1/30:** a new run is expected about once a month.
- **Threshold 0.5:** a change is listed only when more likely than not.
- **Look-back 7 days:** day `d` is judged on what was known by `d + 7`: the probability
  that the run then current began within a day of `d`. The last 8 days can't be listed
  yet; `current_run` may still point into them. Adjacent days are one change.
- **First known day:** the series starts there, so it is never a change.
- **Fewer than 3 known days:** no run and no changes.
- **Wide variance:** at `nu <= 2` the Student-t variance is infinite; `3 × scale²` stands in.

A change that happened inside a long gap has no datable day: its probability is spread
over the gap and may stay under the threshold. `current_run` still reflects it.

## The `bocpd` method

For gaussian targets, the run-length mixture of predictives for the target's day,
moment-matched to one gaussian, over the same 28 days the baselines read. It starts in
shadow like every new method (ADR-004 §3).
