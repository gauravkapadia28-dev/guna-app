# Night heart rate

`night_heart_rate(view, now, days=14)` (bridge op `state.night_hr`) reads a nightly heart
rate from the heart-rate buckets tagged `asleep` inside a confirmed sleep, over the last
`days` local days (3 to 60), ending today. Some sources (Samsung Health among them) write heart
rate and sleep to Health Connect but no HRV and no resting heart rate, so this gives the
engine a night body signal from them. The lowest heart rate of the night is a standard
resting-heart-rate proxy. The rule is ours, not classical; nothing consumes it yet.

## Input

- Confirmed, non-retracted `sleep` entries of any source (manual, passive, confirmed drafts)
  with exact, positive UTC intervals (`has_precise_sleep_interval`) and without `nap: true`.
  Approximate windows, `part_of_day` rows, zero-length points, and explicit naps are excluded
  before main-sleep selection and coverage reporting; a missing `nap` flag stays unspecified
  and eligible.
- `heart_rate` passive rows whose payload holds `bpm_min`, `bpm_avg` and `bpm_max`, each
  covering 15 minutes.

When `tz` is supplied (as on bridge op `state.night_hr`, which defaults `tz` to `"UTC"` and
passes the store's configured `rollover_hour`), local days follow that zone and rollover,
matching `baselines.series`. Direct calls omitting `tz` use the zone of the latest sleep
entry (UTC if none).

## Nights

Per local day, the main sleep is the longest eligible (exact, positive-length, non-nap) sleep
ending that day; explicit naps (`nap: true`) and imprecise entries cannot suppress it. The
heart-rate buckets for a night are those `hr_tags` tagged `asleep` inside that main sleep
([ADR-009 §5](../../docs/adr/009-wake-bouts-and-sleep-sources.md)): a bucket that overlaps a
confirmed `wake_bouts` item is `awake_in_sleep` and is left out, and a bucket that only
partly overlaps the sleep is untagged and left out too.

## Per night

- `bpm_low`: the lowest `bpm_avg` among the night's asleep buckets.
- `bpm_mean`: the mean of their `bpm_avg`.
- `covered`: `(asleep bucket count x 15 min) / (sleep length - confirmed wake-bout
  minutes)`, capped at 1.

When `covered < 0.5`, `bpm_low` and `bpm_mean` are `null`: too little of the night is
covered to read a value, and a gap is unknown, never zero (ADR-003). A night with enough
coverage but no usable `bpm_avg` is `null` too.

## Output and input report

`{days, nights: [{date, bpm_low, bpm_mean, covered}], nights_known, text, input_report}`,
with `nights` oldest first and one entry per local day with a main sleep. `nights_known`
counts the nights with values. `sleep` is used when any night is known; `heart_rate` is
used when any bucket exists. Missing hours for `heart_rate` are the uncovered share of each
known night. `confidence` is `nights_known / days`; `basis` is `data` when there are both
main sleeps and heart-rate rows, otherwise `prior`. `text` is one plain sentence and says
what is missing when nothing is known.
