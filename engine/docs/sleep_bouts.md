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
