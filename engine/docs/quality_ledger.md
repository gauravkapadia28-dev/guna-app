# The quality ledger

`guna_engine.quality_ledger.quality_reading(view, at, axis_weights=None, beta=1.0)` sums what was
logged before `at` on Vāgbhaṭa's ten axes and reads each doṣa's load from the sum.
It is a classical prior under test, not a diagnosis.

## Formula

`L_d(t) = Σ_i w_i · exp(−(t − t_i)/τ_i) · (q_i · s_d) + β · A_d(t)`

The first term is the quality channel; `A_d` is the action channel (below).

| Symbol | Meaning |
| --- | --- |
| `q_i` | The input's profile on the ten axes |
| `s_d` | The doṣa's signature, scaled to unit length |
| `w_i` | Amount |
| `τ_i` | Fade time (`fade_hours`, or the modern prior below; 24 h for food items) |
| `t_i` | The entry's `occurred_end` |

An input counts while `t_i ≤ t` and `t − t_i ≤ 5 τ_i`. `ledger` is the sum of
`w e^{…} q` before weighting; `axis_weights` (default 1.0) multiplies it axis by axis
before the dot product with `s_d`.

Caffeine, alcohol and late-night waking (as sleep loss) take `τ` from the median in
`fade_priors.json` (modern, not yet learned). Each contribution reports its `fade_basis`.

## Action channel (ADR-005)

`A_d = Σ share · portion · push · exp(−(t − t_i)/τ_class)`, over the catalogue foods in
food entries. A positive push raises the doṣa, a negative one lowers it.

| Property | Read through | Starting weight | Fade class (median) |
| --- | --- | --- | --- |
| `rasa` | `taste_dosha` (Ca. Vi. 1.6) | 1.0 | taste (3 h) |
| `vipaka` | `vipaka_dosha` (Ca. Sū. 26.61–62) | 1.5 | post-digestive (48 h) |
| `virya` | `virya_dosha` (ours) | 2.0 | potency (24 h) |
| `prabhava` | direct | its strength; replaces the others | potency (24 h) |
| `dosha_action` | direct | 1.0 | effect |

Weights come from the `override_order` rule; `dominant_property` doubles one. Non-food
items fade as `effect`; no ledger input carries an action property for them yet.
`axis_weights` don't touch this channel.

**Taste exceptions** (A.H. Sū. 10.33–35½; ADR-005 §6). A `taste_exception` rule drops one
taste's push on one doṣa for the items it names; it never adds the opposite push. An item
matches by catalogue id or ingredient tag: its catalogue tags, plus the entry's tags when
the entry holds a single item that is not a dish (otherwise they can't be attributed, so
the general push stands; ours). Applied ids are in `rules_used`. The input report lists
`item_aged` (no field records age) and `item_identity` (an untagged item or ingredient
matches no catalogue food) while the entry's taste still counts.

The reading adds `action` (the sum before `β`), the ten largest `action_contributions`,
`missing_properties` (food → rasa, vipaka or virya it has no entry for) and
`missing_rules` (absent rules or fade priors). A food with no quality on the ten axes is
still `unprofiled` there, but its action properties count here.

## Sign convention

Axis order is that of `qualities.json`. The first pole of an axis id is positive and the
second negative: on `cold_hot`, cold is `+` and hot is `−`.

## Amounts

| Type | `w` |
| --- | --- |
| `per_entry` | 1 |
| `hours` | Length of an exact range, or of a from-to with approximate ends |
| `minutes_field` | Minutes ÷ 60 |
| `portion` | The portion weight |
| `hours_awake_after` | Hours from the local time on the evening before to the sleep's start; 0 if it started earlier |

**No default amounts** (Gaurav, 24 December 2026). A single moment, a part of day and a missing
number give no amount. The entry adds nothing to the ledger, is listed in `unquantified` with
its id, and its kind is reported as missing with `amount_unknown` or `bedtime_unknown`. It is
never read as zero, and an explicit 0 minutes stays 0. A rating or a rough sleep note does not
report a missing bedtime when a sleep with real times covers the same night. `per_entry` inputs
(exercise of a known effort, caffeine) count one occasion and claim no duration or dose.

This rule came with version 2 of `input_qualities.json`. Readings are worked out on demand, so
past values follow it at once. The changed file also marks every stored score for re-scoring
(ADR-006 §8). Frozen offers and forecasts are not rewritten (hard rule 4).

For `hours_awake_after`, a sleep starting before local noon belongs to the previous
date's evening. If the entry's time zone can't be read, the hours are unknown: nothing is
added and the input report says so.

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
When a counted sleep's time zone can't be read, `missing` gains `sleep` with reason
`tz_unreadable` and confidence is halved again (once, however many sleeps; ours).

## Classical and ours

- **Classical:** the ten pairs (A.H. Sū. 1.18), the doṣa qualities (Ca. Sū. 1.59–61),
  the food descriptions (Ca. Sū. 27) and the sources named in `input_qualities.json`.
- **Ours:** every number, the profiles marked `mapping: "ours"`, 0.5 for "slightly",
  unit-length signatures, leaving tastes out of the signatures, `β`, and matching today's foods to Caraka's.

## Action weights and the ledger methods (#164, ADR-006 §2)

`quality_reading(..., action_weights=...)` sets the weights of `rasa`, `vipaka`, `virya` and
`dosha_action` in the action channel. Unset keys keep the `override_order` starting weights;
a weight of 0 drops that property (nothing pushed, nothing listed as missing); `prabhava`
keeps its replace rule and takes no weight. Without it the result is unchanged.

`analysis/methods/ledger.py` registers five shadow methods over these loads: `ledger_quality`
(`beta = 0`), `ledger_rasa`, `ledger_vipaka`, `ledger_virya` (one property kept) and
`ledger_texts` (the starting weights). Each forecasts `signs.<dosha>.next_day` and
`meal_after.heavy.next_day` (kapha; our mapping) with `observed = a + b·load + c·phase`, fitted
on the trailing 90 days, `b >= 0`. With no phase rating the `c` term is dropped and
`phase_rating` is listed as missing; with fewer than 10 known pairs, or an unknown load now,
the forecast is the prior. A day with no input in the ledger has an unknown load, never zero.

## Fitted parameters and `ledger_fitted` (#165, ADR-006 §3)

`quality_reading(..., fades=...)` sets learned fade times in hours. A key is a fade class
(`taste`, `potency`, `post_digestive`, `effect`) or a catalogue item id. An item's key beats its
class's key, which beats the item's own fade prior, and an item's key reaches only its main class:
the slowest-fading class among those it has action properties in (`main_fade_class`; ours). Without
`fades` the result is unchanged.

`analysis/fits.py` fits `beta`, `w_rasa`, `w_vipaka`, `w_virya`, `w_dosha_action`, `tau.taste`,
`tau.potency`, `tau.post_digestive`, `tau.effect` and, for foods logged at least 30 times, a `tau`
per item (stored with the item id as `scope`). The objective is the measurement model's Gaussian
log-likelihood over the four ledger targets on the trailing 90 days, plus the priors of ADR-006 §3.
The search is a 25-point grid per parameter and coordinate ascent, one sweep per call. The days
counted are fixed at the starting parameters; a day the ledger knows nothing about is left out.

- **Release.** At most known sign-days ÷ 10 parameters are free, released in this order: `beta`,
  `tau.potency`, the four weights, `tau.taste`, `tau.post_digestive`, `tau.effect`, item `tau`s.
  The rest are stored with `basis: "prior"` and no interval; only released parameters reach the
  ledger. With too little data nothing is released and the prior rows are written once.
- **Order.** Grid points that break `tau.taste <= tau.potency <= tau.post_digestive` are skipped.
- **Interval.** The 80% interval comes from the normalised grid with the other parameters at their
  modes at that moment (approximate).
- **Stored.** Every parameter, every sweep, in `parameter_fits` (old rows stay). A later sweep
  starts from the latest learned values, and an edit to the past changes the next fit.
- **`ledger_fitted`** reads the learned rows that existed at the forecast's origin. With none, it
  forecasts like `ledger_texts`. It starts in shadow.
- **`ledger_parameters(store, now)`** returns the parameters the app shows and uses: the latest
  fits once `ledger_fitted` is `active` for at least one target, otherwise the starting values
  labelled "default, not yet learned" (the four modern fade priors: "modern prior, not yet
  learned"). Every row has `basis` and `n`.
- **Runner.** Priority 4 of `analysis.run`: three sweeps a local day, one per chunk, resumed
  later the same day if the budget stops them. If numpy fails to load, the fit is skipped and
  the run goes on.
