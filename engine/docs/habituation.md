# Habituation and pace

`guna_engine.habituation` (#114).

| Function | Gives |
| --- | --- |
| `habit(view, item_id, now, window_days=28)` | Count, days, last use, level, whether established; the acute-penalty factor and the (always 1) long-run factor |
| `taste_habit(view, now)` | Habitual tastes and the Ca. Vi. 1.20 grade |
| `start_change(store, item_id, on)` | Begins a paced change (measures and foods only) |
| `current_step(view, item_id, now, tz)` | Day and share to offer (Ca. Sū. 7.37) |
| `touch_use(view, item_id, now)`, `set_touch_ceiling` | Frequency of oiling, massage, bathing and warmth against a ceiling |

A quarter step logged as done counts as done. Ours: the 28-day window, "established" at
half the days, relief of at most half the acute penalty, and the ceiling, which is unset
until chosen or fitted.

Not built: the place and season counters. No entry records where he lives, and the engine
has no calendar of seasons. Fitting the window and the ceiling is stage 5. Nothing in the
ledger reads the acute factor yet, as it has no acute-reaction penalty.
