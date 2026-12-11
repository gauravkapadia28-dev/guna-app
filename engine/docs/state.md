# Current state reading

`state_now(view, now)` (bridge op `state.now`) gives menus one reading of the current state.
**The rule is ours, not classical.** Only the two-lows reading it calls for a low rests on a
classical prior under test (`two_lows.py`).

## Rule

1. **Daily values.** Confirmed, non-retracted `phase_rating` entries (-4 to +4) from the 7
   local days ending today. Each entry's own zone says which day it fell on. The rating that
   occurred last on a day is that day's value. Back-filled rows are left out: back-filled
   history trains state models only (ADR-001 §6). Ratings dated after `now` are ignored.
2. **Latest.** The most recent day's value, only if that day is today or one of the two days
   before. Otherwise the reading is `unknown`.
3. **Slope.** Latest minus the mean of up to 3 earlier known daily values in the window. With
   none it is `null` and counts as 0.
4. **Band and state.**

| Latest | Slope | Band | State |
| --- | --- | --- | --- |
| -4 to -1 | any | `low` | two-lows `depletion` → `low_depletion`, `obstruction` → `low_obstruction`, else `null` |
| 0 or +1 | ≥ +1 | `rising` | `rising` |
| 0 or +1 | ≤ -1 | `sliding` | `sliding` |
| 0 or +1 | between | `steady` | `null` |
| +2 to +4 | > -1 | `high` | `high` |
| +2 to +4 | ≤ -1 | `sliding` | `sliding` |
| none | | `unknown` | `null` |

`state: null` is never an error. It means "offer only what suits every state": missing data
narrows what is offered and never loosens a gate (ADR-003).

## Output

`{state, band, latest_phase, latest_day, slope, low_kind, text, input_report}`. `low_kind` is
the two-lows label when the band is low, otherwise `null`. `text` is one plain sentence.

## Input report

- `phase_rating` is listed as used when there is a latest value, and as missing
  (`not_logged`, 24 hours per day without a rating) unless all 7 days have one.
- When the band is low, the two-lows report is merged in.
- `basis` is `data` with a latest value, otherwise `prior`.
- `confidence` is the number of days with a rating ÷ 7.
