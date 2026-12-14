# Heart-rate buckets tagged by sleep

`hr_tags(view, start, end)` ([ADR-009](../../docs/adr/009-wake-bouts-and-sleep-sources.md) §5).

Tags every `heart_rate` passive row in `[start, end)` as `asleep`, `awake_in_sleep`,
`awake` or untagged (`null`). Phone activity proves awake, never asleep; a gap is unknown,
never assumed (ADR-003).

## Rules, in order

1. A bucket wholly inside a confirmed, non-retracted `sleep` is `awake_in_sleep` when it
   overlaps any of that sleep's `wake_bouts` by any amount, else `asleep`.
2. A bucket that straddles a sleep's start or end is untagged (`null`).
3. A bucket outside every confirmed sleep is `awake` when it overlaps a `screen_session`
   row or contains an `unlock` instant, else untagged (`null`).
4. Unconfirmed sleep drafts count for nothing: they are treated as absent, so their buckets
   follow rule 3.

## Output

`HrTags` with `tags` (one `{start, end, bpm_avg, tag}` per bucket, UTC ISO with `Z`) and an
`input_report` (ADR-003 §4) naming `heart_rate` and `sleep` as used or missing. `to_json()`
gives the bridge shape.

`state.night_hr` reads only the `asleep` buckets inside the main sleep (ADR-009 §5), with
`covered` measured against the sleep length minus its confirmed wake bouts.
