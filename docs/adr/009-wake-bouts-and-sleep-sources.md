# ADR-009: Wake bouts in sleep from phone signals, three sleep sources side by side, heart rate tagged by sleep

- Status: accepted
- Date: 2026-12-14
- Issue: #310
- Amends: ADR-003 §2 (sleep stages), ADR-001 §5 (one more passive kind)

## Context

Short breaks in sleep matter to him, and consumer sleep trackers tend to smooth them away. The phone already records screen sessions (`screen_session`). Unlocking the phone is stronger evidence still. Health Connect sleep sessions from a watch or band may carry awake stages, which today are reduced to an `awakenings` count. Gaurav declined Google Play services' Sleep API (13 Dec 2026): set rules plus the watch's sleep data are enough. No Play services dependency is added for sleep.

## Decisions

### 1. Signals

- `screen_session` (already collected): intervals with the screen on.
- **New passive kind `unlock`**: one instant per `UsageEvents` `KEYGUARD_HIDDEN` event (API 28 and later). It needs no new permission, because it uses the same usage-access permission as screen sessions. It is collected by the existing phone collector job and stored with precision `exact` and an empty payload. Earlier Android versions simply have no `unlock` rows. The collector's heartbeat reports the signal as `no_source` there (ADR-003 §3).
- **Not added:** plug and unplug events (the manifest can't receive them since Android 8 without a running component), and motion or orientation readings (they would need a listener running while the phone sleeps, which ADR-004 §5 rules out). Both can return through a new ADR if a way appears that keeps to ADR-004 §5.

### 2. Rules: phone activity proves awake, never asleep

- An **awake signal** inside a sleep interval is either the part of a screen session that lies inside it, or an unlock instant inside it.
- A **bout** runs from its first awake signal's start to its last awake signal's end, plus a **margin** at the end only. An unlock counts as a zero-length signal.
- **Merging:** two awake signals belong to the same bout when the gap from the end of one to the start of the next is at most **N** minutes. The gap is measured between the signals, before the margin is added.
- A bout is clipped to the sleep interval.
- Defaults: N = 5 minutes, margin = 2 minutes. Both can be set in the app's settings (N from 1 to 30, margin from 0 to 10) and are passed with each call.
- A still, dark, idle phone is **unknown**, never asleep. The phone result has one of three statuses:
  - `bouts`: at least one bout;
  - `no_phone_data` with reason `no_events`: the collector ran over the whole interval and the source was on, but there were no awake signals;
  - `no_phone_data` with a coverage reason (`app_not_running`, `source_off`, `no_data`): coverage of `screen_session` was not fully known over the interval (ADR-003 §3). Partial coverage gives `bouts` or `no_phone_data` for the covered part, plus `unknown_minutes` for the rest.

  Awakenings from the phone are a count only under `bouts`. Under `no_phone_data` they are `null`, never 0.
- Worked examples, which are the acceptance tests:
  - a 23:30–07:00 sleep with the screen on 03:12–03:16 gives one bout, 03:12–03:18;
  - unlocks at 02:00 and 02:03 give one bout, 02:00–02:05;
  - unlocks at 02:00 and 02:20 give two bouts, 02:00–02:02 and 02:20–02:22;
  - no events, with full coverage, gives `no_phone_data` / `no_events` and awakenings `null`.

### 3. Storage: a `wake_bouts` field on `sleep`

- A new field type, `interval_list`: a list of at most 40 objects `{"start", "end", "from"}`. `start` and `end` are ISO-8601 UTC datetimes with `start < end`. `from` is `phone`, `health_connect` or `manual`. The list is sorted by `start` and has no overlaps.
- `sleep` gains an optional field, `wake_bouts: interval_list`. The store also refuses bouts outside the entry's own occurred range.
- So bouts are part of a sleep **version**. Editing them makes a new version, both clocks apply (hard rule 4), and an edit to the sleep's times that leaves bouts outside the new range is refused until he fixes them.
- `awakenings` stays as it is and stays editable. When a sleep has `wake_bouts` and no `awakenings`, readers derive awakenings as the number of bouts. When both are present, his `awakenings` wins.
- Bouts the phone detects are **not written** until he confirms them. They are derived on demand from stored passive rows (§2), and shown as an unconfirmed proposal that counts for nothing (hard rule 3). Confirming a sleep can confirm its proposed bouts in the same step (one new version with `wake_bouts`). He can also edit or drop each bout first.
- The Health Connect collector writes awake stages into the sleep draft's `wake_bouts` with `from: "health_connect"`: each run of awake stages with sleep on both sides, as `awakenings` counts today. They stay in the draft, so they also count for nothing until he confirms the draft. A session without stages gets no `wake_bouts` field, not an empty list (ADR-003 §2).

### 4. Three sources, reconciled, never picked or averaged

Engine op `sleep.night {entry_id, merge_minutes?, margin_minutes?}` returns, for one sleep entry:

- `entry`: his confirmed entry's interval, `awakenings` and `wake_bouts`;
- `phone`: the derived phone result from §2;
- `health_connect`: the overlapping Health Connect sleep draft or confirmed record, if any, with its interval, `awakenings` and `wake_bouts`;
- `agreement`: for each pair of sources that both have bouts, the bout counts, total wake minutes, and `overlap_share` (minutes inside both ÷ minutes inside either). `disagree` is true when the counts differ by more than one or `overlap_share` < 0.5;
- an `input_report` (ADR-003 §4) listing which sources were used and which lacked.

The app shows the sources side by side, and flags `disagree` plainly. Nothing is resolved silently. No derived sleep result averages the sources. Each result states which source it used, in this order of preference: his confirmed bouts, then confirmed Health Connect bouts, then nothing. Phone bouts enter results only once he confirms them.

### 5. Heart rate tagged by sleep

New pure function `hr_tags(view, start, end)`. It tags each `heart_rate` 15-minute bucket:

- `asleep`: inside a confirmed, non-retracted sleep interval and overlapping none of its confirmed `wake_bouts`;
- `awake_in_sleep`: inside a confirmed sleep and overlapping one of its confirmed bouts by any amount. This is cautious, so night heart rate reads only clean buckets;
- `awake`: outside every confirmed sleep, and overlapping a screen session or containing an unlock. Phone activity proves awake;
- untagged (`null`): everything else, including buckets outside any confirmed sleep with no phone activity, and buckets that straddle a sleep's start or end. Unknown, never assumed awake or asleep.

`state.night_hr` (#288) keeps its own rule (whole buckets inside the main sleep). A follow-up issue switches it to `asleep` buckets once this lands, and its docs say so.

## Consequences

Build issues:

1. app: collect `unlock` from `KEYGUARD_HIDDEN`; the engine's `PASSIVE_KINDS` gains `unlock`;
2. engine: the `interval_list` field type and `sleep.wake_bouts`, with the store's range check;
3. engine: `sleep_bouts.py`, phone bouts by rule (§2), with the four worked examples as tests;
4. engine: `hr_tags.py` (§5);
5. engine: the `sleep.night` bridge op (§4);
6. app: the Health Connect collector writes awake stages as `wake_bouts`;
7. app: a sleep detail view with the sources side by side, bouts confirmed in one step, and settings for N and the margin;
8. engine: `state.night_hr` reads `asleep` buckets (after #288 and issue 4).

## Rejected

- **A separate `wake_bout` kind.** A bout means nothing apart from its sleep, and a field ties it to the sleep's version.
- **Writing every detected bout as a draft row.** Bouts derive from stored passive rows, so storing them twice adds drafts to retract whenever the rules change.
- **The Sleep API** (declined by Gaurav, 13 Dec 2026).
