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

`{state, band, latest_phase, latest_day, slope, low_kind, text, input_report, guna,
candidate_doshas}`. `low_kind` is the two-lows label when the band is low, otherwise `null`.
`text` is one plain sentence; it does not mention the guṇa reading, which the app shows
separately.

- `guna` is `gunas.guna_reading(view, now).to_json()` (ADR-012 §3-4): rajas and tamas, the
  three body channel scores and the reading's own `candidates`. It is present in every band,
  `unknown` included.
- `candidate_doshas` lists the body doṣas the state may rest on, most likely first. It is a
  list and never one fixed doṣa:
  - band `high` or `rising`: `["vata", "pitta"]`, reordered so a channel in the guṇa reading's
    `candidates` comes first (in their order), then the rest, vāta before pitta;
  - band `low`: `["vata"]` (the two-lows reading reads vāta's lows), then any other channel in
    the guṇa `candidates`;
  - any other band: the guṇa reading's `candidates`, or `[]`.

**The link from a high or rising state to pitta is ours, not classical fact, and it competes
with vāta, which can also drive highs** (ADR-012 §5). Measures whose classical use is for
pitta carry `note_mapping: "ours"` and a `competing` note in `data/measures.json`.

## Input report

- `phase_rating` is listed as used when there is a latest value, and as missing
  (`not_logged`, 24 hours per day without a rating) unless all 7 days have one.
- When the band is low, the two-lows report is merged in.
- When a state is read (the band is not `unknown`), the guṇa reading's report is merged in
  too, once per signal. Under `unknown` the report names only the missing phase ratings.
- `basis` is `data` with a latest value, otherwise `prior`.
- `confidence` is the number of days with a rating ÷ 7.
