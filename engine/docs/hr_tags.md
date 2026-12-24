# Heart-rate buckets tagged by sleep

`hr_tags(view, start, end)` ([ADR-009](../../docs/adr/009-wake-bouts-and-sleep-sources.md) §5).

Tags every `heart_rate` passive row in `[start, end)` as `asleep`, `awake_in_sleep`,
`awake` or untagged (`null`). Phone activity proves awake, never asleep; a gap is unknown,
never assumed (ADR-003).

## Rules, in order

1. Only confirmed, non-retracted `sleep` rows with an exact positive interval
   (`has_precise_sleep_interval`) and positive overlap with `[start, end)` (compared as UTC
   instants) are eligible for tagging and `input_report` reporting. Exact naps remain
   eligible; approximate windows, `part_of_day` rows, zero-length points, and boundary-only
   sleeps ending at `start` or starting at `end` count for nothing.
2. A bucket wholly inside an eligible `sleep` is `awake_in_sleep` when it overlaps any of
   that sleep's `wake_bouts` by any amount, else `asleep`.
3. A bucket that straddles an eligible sleep's start or end is untagged (`null`).
4. A bucket outside every eligible sleep is `awake` when it overlaps a `screen_session`
   row or contains an `unlock` instant, else untagged (`null`).
5. Unconfirmed sleep drafts count for nothing: they are treated as absent, so their buckets
   follow rule 4.

## Output

`HrTags` with `tags` (one `{start, end, bpm_avg, tag}` per bucket, UTC ISO with `Z`) and an
`input_report` (ADR-003 §4) naming `heart_rate` and `sleep` as used or missing. `to_json()`
gives the bridge shape.

`state.night_hr` reads only the `asleep` buckets inside the main sleep (ADR-009 §5), with
`covered` measured against the sleep length minus its confirmed wake bouts.
