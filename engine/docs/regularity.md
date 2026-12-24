# Sleep regularity

`regularity(view, now, days=14)` (bridge op `state.regularity`) describes how regular the
timing of his logged sleep was over the last `days` local days (7 to 60), ending today.
It is a description, not a claim about what regularity does for him. Sources: Phillips et al.
2017, Sci Rep 7:3216 (the Sleep Regularity Index); Windred et al. 2024, Sleep 47(1)
(<https://pmc.ncbi.nlm.nih.gov/articles/PMC10782501>).

## Input

Confirmed, non-retracted `sleep` entries of any source (manual, passive, confirmed drafts;
naps included) with `exact` precision and positive duration (`has_precise_sleep_interval`).
Approximate (`within_30min`), `part_of_day`, and zero-length entries cannot be placed on a
5-minute grid and are left out before known days, pairs, spreads, and input reporting. The
local zone is the zone of his latest sleep entry (UTC if none).

## Known days

A local civil day is **known** only if an eligible sleep interval `[start, end)` overlaps it
(the end is exclusive, so a sleep ending at midnight does not touch the new day). Epochs of
unknown days are unknown, never awake (ADR-003). Within known days, an
epoch is awake only if it lies between two logged sleeps at most 24 h apart (`MAX_WAKE_H`); the
waking hours before the first logged sleep, after the last one, or beside an unlogged night are
unknown. This keeps the score of a regular schedule unchanged across a gap in logging. Epochs
after `now` are unknown too.

## Sleep Regularity Index

A 5-minute grid (288 epochs a day, absolute time so DST days have more or fewer). An epoch is
asleep inside any sleep interval. Over epoch pairs 24 h apart where both are known:

`SRI = 200 x (share of pairs that agree) - 100`

100 is identical days, 0 is chance. It needs at least 5 consecutive-day pairs with both days
known (`pairs_n`), else `null`.

## Timing spread

Per known day, the main sleep is the longest eligible non-nap sleep ending that day (entries
with `nap=True` are excluded; a missing `nap` flag stays eligible). Wake time, bedtime and
mid-sleep are taken as minutes after 12:00 local, so a night does not wrap at midnight, and
the population standard deviation is reported in minutes. Each needs 5 main sleeps, else
`null`.

## Output and input report

`{days, days_known, pairs_n, sri, wake_sd_min, bed_sd_min, mid_sd_min, text, input_report}`.
`sleep` is used when any eligible entry's half-open `[start, end)` overlaps the window; missing
(`not_logged`, 24 h per unknown day) unless every day is known. `confidence` is `days_known / days`;
`basis` is `data` or `prior`. `text` is one plain sentence and names what is missing when a value
is `null`.
