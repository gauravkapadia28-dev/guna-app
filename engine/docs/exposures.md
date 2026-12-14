# Exposures

`guna_engine.exposures` (#169, ADR-006 §5). `exposures(view, start, end, tz="UTC")` gives an
`Exposures` with `rows` (one `Exposure` per local day and item) and an `input_report`. Nothing is
stored: rows are recomputed from the entries as they now stand, so an edit or retraction changes
them (hard rule 4).

| Field | Meaning |
| --- | --- |
| `day`, `kind` | Local day; `measure` or `food` |
| `item_id`, `name` | Catalogue id; for a food not in the catalogue `item_id` is `None` and `name` is the text |
| `dose` | Measure: done 1.0, not done 0.0, or the paced share. Food: the ledger's portion weight times the item's share |
| `source`, `set_id`, `state_at_offer` | `offered_set` when done within 24 h after an offered set that holds it (newest such set), else `self_started` with no set or state |
| `others_done` | Other members of the same set done that day |
| `habit_level` | `habituation.habit(...).level` read at the start of the day, so the day's own dose isn't in it |
| `paced_share` | The step's share while a paced change runs (`habituation.current_step`), else `None` |
| `from_span` | `True` when the row came from a `day_span` entry's typical days, else `False` |
| `weight` | Usually 1.0; `0.5` for span rows ([ADR-008](docs/adr/008-spans-stretches-and-summaries.md)) |

The latest log of a measure on a day decides it. No log gives no row: unknown, never a zero dose
(ADR-003). The input report lists measures offered in the range and never logged
(`measure_log:<id>`, `not_logged`). Season and place context are added by the regression, not here.

Span entries with precision `day_span` and mode `typical` add one `Exposure` per span
day (ADR-008 §5), with `dose` = the day's `p_on`: `measure_log` rows carry the span's
`measure_id` (only a span whose `status` is `done`; a `not_done` span adds nothing), and
`food` items are read like logged food, a dish counting its ingredients. Every span row has
`from_span=True` and `weight=0.5`. A span with no `days_off` gives no rows and the input
report lists `span_p_on_unknown`.

Day-scale consumers keep span rows and use the weight (`analysis/methods/dlr.py` multiplies
each row's dose by it). Timed consumers, sitting-level pairs (`analysis/pairs.py`) and fade
fits (`analysis/fits.py`), drop them and list `{"signal": "exposures", "reason":
"span_no_time"}` in `missing`, with `unknown_hours` = 24 per span day dropped. Spans never
count toward an item's τ release uses (ADR-006 §3).
