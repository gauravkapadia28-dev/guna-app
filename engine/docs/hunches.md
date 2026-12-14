# Hunches (#339, ADR-010 §4)

A `hunch` is a dated guess: `target` (`phase_turn_down`, `phase_turn_up`, `other_sign`), `confidence` (0 to
100), `check_by` (a date 1 to 60 days after the day he logged it) and optional `text`. A `hunch_outcome`
(`hunch` naming a `hunch` entry, and `happened`) is how he tells the engine how an `other_sign` hunch
turned out. `hunches.score_hunches(view, now, tz)` reads the entries as they now stand and returns each
hunch's outcome and score. Nothing is stored and nothing notifies him when `check_by` arrives (hard rule 3).

## Window and outcome (ours)

The window runs from the hunch's occurred start to the end of its `check_by` local day. The zone is `tz` if
given, else the zone the hunch was logged in.

- `phase_turn_down` **happened** at the first moment a `phase_rating` in the window is at least 1 below the
  last rating before the hunch, or when `change_points(view, t, "phase")` lists a change dated inside the
  window that goes down. `phase_turn_up` mirrors this.
- A change point's direction is the sign of the mean rating from its day to `t` minus the mean of the ratings
  in the 14 days before it. With ratings missing on either side it is not counted. Its time is that of the
  first rating on or after the change day.
- **Didn't happen**: the window has ended, at least one rating lies in it, and neither rule found a turn.
- Otherwise the outcome is unknown and the hunch is unscored: `pending` while the window is open, `unknown`
  after it. It is never counted as "didn't happen" (ADR-003).
- **Choice:** with no rating before the hunch the rating rule has no reference, so only a change point can
  make it happen and "didn't happen" is not concluded (`unknown`).
- `other_sign`: scored from the latest live `hunch_outcome` naming it, at that outcome's occurred time.
  Without one it is `awaiting_outcome` and unscored.

## Which version scores

The hunch's latest version with `logged_at` before the outcome time. For "didn't happen" that is the end of
the window. Later edits are kept but never rescore it. The window and the outcome depend on the version, so
the engine starts from the latest version and steps back to the version logged before the outcome time of the
one under test until the two agree. A hunch logged only after its outcome is `logged_after_outcome`, with no
score.

## Scores

`p = confidence / 100`. Brier `(p - y)²`; log score `ln(p)` if it happened, else `ln(1 - p)`, with `p`
clamped to [0.01, 0.99] for the log.

## References (phase hunches)

- `climatology`: the share of past windows of the same length, in consecutive blocks of days ending where the
  hunch's day starts (the latest 20 within 365 days), in which the same rule found a turn, using only data
  before the hunch. A window the rule cannot judge is left out. Fewer than 5 judged windows: `null`.
- `ensemble`: the chance the `phase.next_day` ensemble gave a turn in the window. Its prospective forecasts
  are one day ahead, so each day uses its own earliest stored forecast; the chance of at least one turn is
  `1 - Π(1 - pᵢ)` over the days (ours; days treated as independent), where `pᵢ` is the probability of a
  rating at least 1 beyond the last rating before the hunch. `null` unless forecasts cover the whole window.

## Results

Per hunch: `entry_id`, `target`, `confidence`, `check_by`, `status` (`scored`, `pending`, `unknown`,
`awaiting_outcome`, `logged_after_outcome`), `outcome` (`happened`, `did_not_happen`, `null`), `outcome_at`,
`version` (the scoring version), `brier`, `log`, `climatology`, `ensemble`.

`last_10` (the latest 10 scored by outcome time) and `all`: `n`, `brier` (his mean), and for `climatology`
and `ensemble` the number of hunches it exists for, its mean Brier and his mean on those same hunches
(`him_on_same`). `calibration`: five bands (0-20, 20-40, 40-60, 60-80, 80-100; 100 in the last) with `n`,
`mean_confidence` and `share_happened` (`null` for an empty band).

`input_report` lists the ratings (and outcomes) used and the unrated days of unresolved windows as missing.
