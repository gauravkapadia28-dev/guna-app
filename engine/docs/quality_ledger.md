# The quality ledger

`guna_engine.quality_ledger.quality_reading(view, at, axis_weights=None)` sums what was
logged before `at` on Vāgbhaṭa's ten axes and reads each doṣa's load from the sum.
It is a classical prior under test, not a diagnosis.

## Formula

`L_d(t) = Σ_i w_i · exp(−(t − t_i)/τ_i) · (q_i · s_d)`

| Symbol | Meaning |
| --- | --- |
| `q_i` | The input's profile on the ten axes |
| `s_d` | The doṣa's signature, scaled to unit length |
| `w_i` | Amount |
| `τ_i` | Fade time (`fade_hours`; 24 h for food items) |
| `t_i` | The entry's `occurred_end` |

An input counts while `t_i ≤ t` and `t − t_i ≤ 5 τ_i`. `ledger` is the sum of
`w e^{…} q` before weighting; `axis_weights` (default 1.0) multiplies it axis by axis
before the dot product with `s_d`.

## Sign convention

Axis order is that of `qualities.json`. The first pole of an axis id is positive and the
second negative: on `cold_hot`, cold is `+` and hot is `−`.

## Amounts

| Type | `w` |
| --- | --- |
| `per_entry` | 1 |
| `hours` | Length of the occurred range, at least 0.25 |
| `minutes_field` | Minutes ÷ 60, with the default when absent |
| `portion` | The portion weight (usual when absent) |
| `hours_awake_after` | Hours from the local time on the evening before to the sleep's start; 0 if it started earlier |

For `hours_awake_after`, a sleep starting before local noon belongs to the previous
date's evening. If the entry's time zone can't be read, nothing is added.

## Food resolution

Each item gets the portion weight divided by the number of items. Names are compared
stripped and case-folded, and again with diacritics removed:

1. A dish in the personal pack, split into its ingredients by `share`. Each ingredient
   is resolved by step 2.
2. A Caraka food, by `id`, `english` or `sanskrit`.

Anything else is **unprofiled**: it adds nothing, is counted in `unprofiled`, and is
never read as neutral. So is a Caraka food with no quality on the ten axes, and the part
of a dish its shares don't account for lowers confidence.

## Input report

Covers the six kinds over `[t − 24 h, t)`. Confidence is the profiled share of food
weight in that window (1.0 when there is no food weight), halved when no food was logged.

## Classical and ours

- **Classical:** the ten pairs (A.H. Sū. 1.18), the doṣa qualities (Ca. Sū. 1.59–61),
  the food descriptions (Ca. Sū. 27) and the sources named in `input_qualities.json`.
- **Ours:** every number, the profiles marked `mapping: "ours"`, 0.5 for "slightly",
  unit-length signatures, leaving out tastes, and matching today's foods to Caraka's.
