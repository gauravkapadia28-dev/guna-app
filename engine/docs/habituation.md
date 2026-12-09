# Habituation and pace

`guna_engine.habituation` (#114).

| Function | Gives |
| --- | --- |
| `habit(view, item_id, now, window_days=28)` | Count, days, last use, level, whether established; the acute-penalty factor and the (always 1) long-run factor |
| `taste_habit(view, now)` | Habitual tastes and the Ca. Vi. 1.20 grade |
| `start_change(store, item_id, on)` | Begins a paced change (measures and foods only) |
| `current_step(view, item_id, now, tz)` | Day and share to offer (Ca. Sū. 7.37) |
| `touch_use(view, item_id, now)`, `set_touch_ceiling` | Frequency of oiling, massage, bathing and warmth against a ceiling |
| `place(view, now, tz)` | The land type now (`stay` covering `now`, else `home_land`, else unknown), whether he is away from `home_land`, days in that land over the window, whether established (#168) |

A quarter step logged as done counts as done. Ours: the 28-day window, "established" at
half the days, relief of at most half the acute penalty, and the ceiling, which is unset
until chosen or fitted.

The place and season counters are decided in
[ADR-007](../../docs/adr/007-seasons-and-places.md): a season calendar he can correct with a
`season_mark` entry, ṛtusandhi pacing, and land type (not an address) for place.

`place` never stores or reads a place name. The newest occurred start wins among overlapping
stays. Ours: a day counts for the land of the stay covering its local noon, else `home_land`.
Unset land is unknown (`land`, `away`, `days_in_land` and `established` are `None`), never home.
Nothing in the menus reads it; the regression does (ADR-006 §5).

Fitting `acute_relief` is stage 5 ([ADR-006](../../docs/adr/006-learning-from-properties-pace-and-pairs.md)
§3). Nothing in the ledger reads the acute factor yet, as it has no acute-reaction penalty.
