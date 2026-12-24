# Wake bouts inside a sleep

`guna_engine.sleep_bouts` ([ADR-009](../../docs/adr/009-wake-bouts-and-sleep-sources.md) §2–3).

`sleep_awakenings(entry)` gives `awakenings` if he entered it, else the number of `wake_bouts`, else `None`.

## `phone_bouts`

`phone_bouts(view, start, end, heartbeats, merge_minutes=5, margin_minutes=2)` derives wake bouts inside the sleep `[start, end)` by set rules. Phone activity proves awake, never asleep.

1. Awake signals: each `screen_session` row clipped to `[start, end)` (empty clips dropped), and each `unlock` row with `start <= t < end` as a zero-length signal.
2. Sort by start. A signal joins the current bout when its start minus the latest end so far in the bout is at most `merge_minutes`; otherwise it starts a new bout.
3. A bout ends at its latest signal end plus `margin_minutes`, clipped to `end`.
4. Coverage of `screen_session` over the interval gives `unknown_minutes` (ADR-003).
   - With bouts: status `bouts`, `awakenings` is the count.
   - Without: status `no_phone_data`. Reason `no_events` when nothing is unknown, or when every gap is `no_data` and the heartbeats in the window report `screen_session` as `ok` (the collector ran and saw nothing; coverage alone can't tell this apart from missing data, since only time inside an entry counts as known). Otherwise the reason of the longest unknown interval (`app_not_running`, `source_off`, `no_data`). `awakenings` is `None`, never 0.
5. `merge_minutes` must be 1–30 and `margin_minutes` 0–10, else `ValueError`.

The result is a `PhoneBouts` with `to_json()`: `status`, `reason`, `bouts` (`{start, end, from: "phone"}`, UTC ISO with `Z`), `awakenings`, `unknown_minutes`, `input_report`.
Bouts are derived on demand and count for nothing until he confirms them.

## `sleep_night`

`sleep_night(view, entry_id, heartbeats, merge_minutes=5, margin_minutes=2)` shows three sources of one night side by side (ADR-009 §4). They are never averaged or merged.

- `entry`: the latest version of his sleep: `entry_id`, `version`, `start`, `end`, `awakenings` (`sleep_awakenings`), `wake_bouts` (`[]` when none), `confirmed`, `source`. Returning the displayed `version` lets clients guard wake-time edits and draft confirmation against stale proposals. A retracted entry or a kind other than `sleep` raises `NotFoundError`.
- `interval_available`: `true` when `has_precise_sleep_interval(entry)` holds (`kind == "sleep"`, `precision == "exact"`, positive UTC bounds), otherwise `false`.
- `phone`: `phone_bouts` over the entry's interval, without its own report (the night's `input_report` carries it).
- `health_connect`: the live `sleep` entry (draft or confirmed) whose `external_ref` starts with `hc:sleep:`, passes `has_precise_sleep_interval`, and overlaps this entry most (more than 0 minutes; this entry never matches itself), else `null`, listed as missing in the report. Imprecise overlapping Health Connect records are ignored.
- `agreement`: for each pair of `entry`, `phone`, `health_connect` (in that order) where both have at least one bout: `counts`, `wake_minutes`, `overlap_share` (minutes in both over minutes in either, rounded to 2 places; `null` when both sources have only zero-length bouts, so there is no time to share) and `disagree` (counts differ by more than 1, or the unrounded share is under 0.5; a `null` share decides nothing).
- `input_report`: the phone's report plus the sleep entry and Health Connect record, or Health Connect as missing.

When `has_precise_sleep_interval(entry)` is `false` (for example `within_30min`, `part_of_day`, or a zero-length `exact` point):

- Request validation (`merge_minutes`, `margin_minutes`), `history` lookup, and `kind != "sleep"` / retracted `NotFoundError` checks still run.
- Both `bridge.py` (`sleep.night`) and `sleep_night` short-circuit before reading `heartbeats`, `screen_session`, `unlock`, coverage, entry counts, or Health Connect records.
- `entry` keeps its display fields (including `version`, bounds for display only, `awakenings`, `wake_bouts`, `confirmed`, `source`).
- `interval_available` is `false`.
- `phone` is `{"status": "no_phone_data", "reason": "interval_unknown", "bouts": [], "awakenings": null, "unknown_minutes": null}` (without its own `input_report`, matching the eligible shape). Phone permission loss is never blamed.
- `health_connect` is `null` and `agreement` is `[]`.
- `input_report` uses `used=[{"signal": "sleep", "sources": [entry.source], "coverage": 0.0}]`, `missing=[{"signal": "sleep_interval", "reason": "interval_unknown", "unknown_hours": 0.0}]`, `confidence=0.0`, and `basis="data"`. Zero `unknown_hours` avoids fabricating an elapsed sleep gap when no interval was evaluated; clients must never render this as observed zero wake time.
