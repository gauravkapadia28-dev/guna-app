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

The latest log of a measure on a day decides it. No log gives no row: unknown, never a zero dose
(ADR-003). The input report lists measures offered in the range and never logged
(`measure_log:<id>`, `not_logged`). Season and place context are added by the regression, not here.
