# The agni estimate

`agni.agni_estimate(view, at)` (ADR-011 §1-3, §6; bridge op `state.agni`) reads the signs of
digestion logged in the 7 days before `at` and returns one of `sama`, `tikshna`, `manda`,
`vishama`, `mixed` or `unknown`. It is a reading, not a diagnosis, and never a verdict.

## Sources

The four states and their doṣa links are classical (A.H. Sū. 1.8: viṣama with vāta, tīkṣṇa
with pitta, manda with kapha; Ca. Vi. 6.12 for how each behaves). Which logged field stands
for which sign, the weights, the window and every threshold are ours (`mapping: ours`):
priors to test. All numbers are in `data/classical/agni.json`.

## Window

Confirmed, non-retracted, non-`day_span`, non-back-filled entries whose `occurred_start`
lies in `[at - 7 days, at)`.

## Signs

Each known sign gives evidence from 0 to 1. A sign with fewer entries than its
`min_entries` is unknown (`known: false`, no evidence), never zero.

| Sign | Value | Evidence |
| --- | --- | --- |
| `hunger_high` | mean `food.hunger_before` | tikshna: mean - 2 |
| `hunger_low` | the same mean | manda: 1 - mean |
| `hunger_swings` | population SD of `hunger_before` | vishama: SD / 1.5 |
| `not_digested` | share `not_yet` among `yes` / `not_yet` of `previous_digested` | manda |
| `quick_hunger` | share of meals with `since_last_meal` `under_1h` or `1h_to_3h` and `hunger_before` >= 2, among meals with both | tikshna |
| `heavy_after` | share of `food_after` ratings with `heavy` or `sleepy` | manda |
| `bloated_after` | share of `food_after` ratings with `bloated` | vishama |
| `hard_or_gas` | share of bowel entries with Bristol <= 2, `strain` or `gas` | vishama |
| `loose` | share of bowel entries with Bristol >= 6 | tikshna |
| `appetite` | mean `body_signs.appetite` | tikshna: mean - 2; manda: 1 - mean |
| `bloating` | mean `body_signs.bloating` | vishama: mean / 3 |

## Scores, label, strength

- A deviant state's score is the weighted mean of the evidence from its known signs, or
  `null` when none of its signs is known.
- His usual state from the personal pack (`pack.baseline_agni`), if not `sama`, adds evidence
  1.0 at weight 0.5 to that state's mean. It never counts toward the known-sign minimum and
  never gives a score to a state with no known sign (a stored belief does not stand in for
  data). It is reported as `baseline`.
- Label: fewer than 3 known signs: `unknown`. Else the top score, if at least 0.4 and ahead of
  the next by at least 0.15 (a `null` counts as 0 for the margin), names its state. Else every
  score below 0.2: `sama`. Else `mixed`.
- `strong` is `true` for sama and tikshna, `false` for manda and vishama, `null` for mixed and
  unknown (ours: Ca. Sū. 26.106 speaks of strong digestion without naming the states).

## Input report (ADR-003)

`used` lists each kind (`food`, `food_after`, `bowel`, `body_signs`) that gave a known sign.
`missing` lists each unknown sign as `<kind>.<field>` with reason `not_logged`; signs read
from one field share its entry. `confidence` is known signs divided by 11. `basis` is `data`
when the label is not `unknown`, else `prior`.

## Forecasts

Method `agni` (`guna_engine.analysis.methods.agni`, #370; ADR-004 §3, ADR-011 §5) scores the reading by its forecasts. It forecasts `meal_after.heavy.next_day` and `bowel.next_day` and starts in shadow like any new method.

1. Climatology's forecast is the base. When that is the prior (fewer than 3 known days), it is returned as is, under the name `agni`, basis `prior`.
2. `agni_estimate(view, origin)` is read. A label of `unknown` or `mixed` gives climatology's forecast with basis `prior`: no direction, no shift.
3. Otherwise `mu` moves by `forecast_shift[target][label]` and is clipped to the target's range; `sigma` is multiplied by `forecast_shift.sd_scale[target][label]` when one is set (today: `bowel.next_day`, vishama, 1.3). Basis `data`. The shifts are ours, priors to test.
4. The input report merges climatology's with the reading's (used and missing side by side; confidence is the lower of the two).

The runner, rotation and ledger treat it like every other method; nothing there changed.
