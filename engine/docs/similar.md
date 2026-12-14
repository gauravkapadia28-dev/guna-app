# Past exposures

`similar_exposures(view, entry_id, limit=20)` in `guna_engine.similar` (bridge op
`exposures.similar`, #337, [ADR-010 §3](../../docs/adr/010-effect-checks-past-exposures-and-hunches.md))
answers "this used to work differently": the earlier exposures to the same item and what
followed each. It is read-only. It gives no menu, score or recommendation, and nothing is
stored, so an edit to the past changes the answer (hard rule 4).

## Same item

| Kind | Same item when |
| --- | --- |
| `substance` | same `substance`; for `other`, also the same `unit` (case-folded) |
| `food` | an entry in `items` in common (case-folded, trimmed) |
| `measure_log` | same `measure_id` and status `done` |
| `exercise` | same `type` |

Other kinds, and spans of days, are refused. Only confirmed, non-retracted entries
starting before the exposure count.

## Amount

Alcohol is grams of ethanol (`volume_ml x abv_percent / 100 x 0.789`); an exercise is its
`minutes`; a substance or measure log is `amount` with its `unit`. A food's `amount` is his
own words, so a food has no comparable amount. `amount_match` is `similar` within +/-25% of
the current amount (edges included), `different` outside it, and `unknown` when either
amount is missing or the units differ (case-folded). An unknown row is listed, never
dropped and never counted as a match. Rows go similar, unknown, different, newest first
within each, up to `limit`.

## Per row

`stomach` is the logged value, else read from food in the 3 hours before
(`exposures.stomach_reading`), else `unknown`. `phase` is the nearest `phase_rating` at or
before it within 3 days. `medicine_levels` come from `medicine.medicine_state` at that
time (inputs only, G3). `days_since_previous` counts from the previous live exposure of
the same item, `null` for the first. `effect_checks` are those that reference it.
`after_48h` holds `body_signs`, `mood_moment` and `low_signs` entries starting within 48
hours and the first `sleep` starting within 24 hours (or `null`). Each row has an
`input_report` listing what was unknown (ADR-003); `current` has the same shape.
