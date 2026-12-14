# The monthly claim check

`analysis.monthly.monthly_check(store, now)` gives every registered claim its evidence and
writes one new version of each (ADR-006 §7, #173). The background run (`analysis.runner`,
step 5) calls it at the first run in a new local calendar month (`schedule.monthly_due`), and
again whenever reference data changed (ADR-006 §8). A check left out by the time budget is
done at the next run. Nothing here prompts or notifies (hard rule 3).

## Evidence

Every claim has a prospective part (units at or after its registration) and a retrospective
part (units before). The state rests on the prospective part once it has 20 known units, else
on the retrospective part, else the claim stays `open` (`claims.decide_state`, ADR-003).

| Claim | Unit | Estimate |
| --- | --- | --- |
| `property:<rasa, vipaka or virya>` | a prospective forecast of a sign target, scored for both methods | mean log-score difference of `ledger_<property>` minus `ledger_quality` (`rotation.paired_test`, 80% t interval) |
| `measure:<id>:<doṣa>` | a day in the regression's 90 trailing days | the measure's summed lag effect on that doṣa's sign target (`dlr.fit_dlr`) |
| `pair:*` | a sitting | the pair's interaction (`pairs.md`) |
| `kind:<id>` | a sitting whose verdict for the kind is `conflict` or `clear` | next day's sign level after `conflict` minus after `clear` (`claims.contrast_part`, Welch); the after-meal rating is a second outcome under `after_meal` |
| `season:<measure>:<do or avoid>` | a day in the regression's 90 trailing days | the measure's effect outside its seasons minus inside them, from one fit with the dose split in two |

The sign level of a day is the mean of the doṣa sign targets known that day. A day with none
is unknown, never zero. For a season claim a positive estimate means the measure lowers the
sign level more in its seasons, so `do` holds when the estimate is above zero and `avoid`
when it is below. A day of unknown season is unknown on both sides of the split.

Every part has `n`, `estimate`, `low80`, `high80` and a two-sided `p`. Too few units give
`null` statistics.

## The BH step

The p-values of the parts the claims rest on go through Benjamini–Hochberg at q = 0.10
(`claims.bh_filtered`). Tier-A primary outcomes are exempt. Each version stores
`bh_filtered`: `true` (may be chance), `false` (survives) or `null` (no p-value). A filtered
claim keeps its state and is listed with the label "may be chance" (`claims.list`), never
hidden.

## Best property

Each check appends a `best_property` parameter fit (scope `global`). `prior.ranked` is the
property claims ranked by estimate (`claims.rank_properties`), `prior.best` the top one, and
`prior.weights` each of `ledger_quality`, `ledger_rasa`, `ledger_vipaka` and `ledger_virya`'s
current weight per sign target. `value` is the top estimate, and `basis` is `prior` (value 0)
until a property has one.

## Learned pair warnings

A learned food pair (`pair:<food>+<food>`, rule `learned`) whose check is `holding` with a
positive estimate (it worsens the after-meal outcome), and whose previous check was the same,
gets `learned_warning: true` in that version (`claims.learned_pair_warning_due`). The
registration version is not a check. `residual` then warns `food_learned`, labelled "learned
from your entries", when both foods are in a recent sitting.

All thresholds, the sign level and the season contrast are ours, not classical (hard rule 6).
