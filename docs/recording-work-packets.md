# Recording implementation packets

[Resume and status](recording-handoff.md) · [PRD](recording-prd.md) · [Case IDs and runnable evidence](recording-evidence.md)

Use the [review order](recording-design-review.md#1-readiness-and-review-order) before changing calculation eligibility, bridge contracts, stored data or privacy. [Screen behavior](recording-ux.md) and the [report decisions](recording-research-decisions.md) supply acceptance requirements for later packet expansion. Keep H01 limited to pairing. The later sleep policy is outside its scope.

**One packet per session.** Start with H01. Read the PRD sections named in the packet. Reproduce the failure before editing production code. Save a short checkpoint after the first failing test and again after verification. Only touch the named files, their matching tests and the handoff for that packet. If a necessary contract lies elsewhere, describe the smallest additional change at the checkpoint. Keep unrelated changes out of the patch.

Paths below use `E/` for [engine/src/guna_engine/](../engine/src/guna_engine/), `T/` for [engine/tests/](../engine/tests/), `K/` for [app/src/main/kotlin/app/guna/tracker/](../app/src/main/kotlin/app/guna/tracker/) and `J/` for the matching [Android test tree](../app/src/test/kotlin/app/guna/tracker/). Use real in-memory or temporary stores and fixed aware clocks. No external services or personal files.

## H01 · Keep the selected sleep's own rating and wakes

**Ready · Small · Depends on no other packet.** Read PRD §§2 and 3.2. Change [test_baselines.py](../engine/tests/test_baselines.py) and [baselines.py](../engine/src/guna_engine/baselines.py) only, plus the checkpoint. Read [sleep_awakenings](../engine/src/guna_engine/sleep_bouts.py) and [StoreView.current](../engine/src/guna_engine/store/store.py) for their contracts. No Kotlin, new bridge keys, eligibility policy, new file, schema or data change.

**Why this fails.** In `_sleep_durations_and_quality`, quality is assigned on every rated row. A longer replacement lacking awakenings leaves the prior count in the map. The winning entry is already retained. Use it.

1. Run `python -m pytest -q engine/tests/test_baselines.py`. The baseline has two passing tests unrelated to sleep. Preserve both.
2. In the same test file, use `Store(":memory:", clock=lambda: now)`, `try/finally` or a fixture that closes it, UTC midnight on 2026-03-08 as day zero, and 18:00 UTC as now. Call `store.record("sleep", payload, occurred, precision, "manual", "UTC")` for each row. Use a tuple for intervals and a datetime for a point. Avoid the existing noon constant for afternoon cases.
3. Call `baselines_series(store, now, tz="UTC", rollover_hour=3, span_days=7)`. Check the date on both the last `series.sleep_hours` point and the last `felt` row. Assert the point's `value`, the row's `sleep_quality` and `awakenings`. Compare missing values to `None` and explicit zero to 0. Assert the independent records remain in `store.current("sleep")`.
4. Run these tests on unchanged code first. Record the failing assertions, then make the narrow fix. Import and reuse `sleep_awakenings` on the winning entry. Derive the paired fields after selection. Preserve existing numeric checks. Keep the existing day-only rating behavior **when no duration is selected** in this packet. H02 handles that presentation separately. Preserve existing longest selection, rolling statistics, unrelated fields and return shape.
5. Repeat the focused tests and run `python -m pytest -q engine/tests/test_baselines.py engine/tests/test_sleep_night.py engine/tests/test_interval_entry.py`, then the lint commands in the handoff. Review the diff. Report what still fails in S1, S4 and S8. Do not implement H02 here.

| Fixture | Expected hours, quality, wakes | Regression to prevent |
|---|---|---|
| S5 and S6 separately | 8, 4, null | Later rough point or exact nap supplies 1 |
| S7 | 7, null, null | Shorter entry lends either value |
| S10 | 8, null, null | A different rating fills the missing one |
| S12 | 1, null, 0 | Empty confirmed list confused with missing |
| 23:00–07:00 with one valid manual wake bout from 02:00 to 02:05 | 8, null, 1 | Derived count omitted |
| Same bout plus explicit `awakenings=0` | 8, null, 0 | Truthiness check loses explicit zero |
| 04:00–06:00 rated 2, 08:00–10:00 rated 5, insert later one first | 2, 2, null | Equal duration flips with insertion order |
| S4 only | null, 2, null in H01 | Standalone report silently lost |
| S9 plus longer draft or retracted interval | 8, 4, null | Bypassing confirmed latest-version filtering |

Use the existing bout format `{"start":"2026-03-08T02:00:00Z","end":"2026-03-08T02:05:00Z","from":"manual"}`. For a retraction call `store.retract(entry.entry_id, expected_version=entry.version)`. For the draft use source `"draft"`. Verify an edit from a rated interval to an unrated payload drops the old quality without changing the ID. H01 is complete when these pass, the prior tests stay green and no unrelated behavior changed.

## H02 · Classify time and keep separate reports visible

**After H01 · Read PRD §3.1.** Two small sessions. H02a is a predicate with tests. Review A is between H02a and H02b. H02b uses the predicate in Pulse. Do not touch the database.

**H02a.** Add `E/sleep_time.py` and `T/test_sleep_time.py`. Use a pure predicate on `Entry` answering whether this sleep has precise positive bounds. Inspect kind, precision and UTC order. Do not infer from payload, source, ID, width alone, or logged time. Keep confirmation and nap selection in callers because a detail preview can show an unconfirmed source. Test S1–S4, S8, S9, a 1-minute exact interval, 29/30/31-minute approximate tuples, an imported window, equal endpoints and wrong kind. Verify the stored bounds survive a payload-only edit. Preserve `T/test_interval_entry.py` and its approximate forecast test.

**H02b.** Change `E/baselines.py`, `T/test_baselines.py` and relevant `T/test_bridge*.py`. Main hours require H02a and no explicit nap. Select once as in H01. Count sources and coverage from eligible selected intervals. A day with only S1, S4 or S11 supplies no hours, no baseline sample and no main-session quality or wakes. Keep its report accessible. Retain ordered series lengths and all existing keys. Use the bridge's configured zone and rollover.

Proposed additive `baselines.series` contract, subject to bridge review before wiring Kotlin. Add `sleep_entry_id` (nullable) and `other_sleep_reports` (list) to each `felt` day. Include every other visible current sleep with a rating or reported wakes and any approximate interval or nap needing separate display. Use a minimal summary with entry ID, bounds, precision, zone, nullable quality, nullable awakenings and nullable nap flag. No free text. Preserve absent fields as unknown. Example for S5, omitting unchanged fields

```json
{
  "date": "2026-03-08",
  "sleep_entry_id": "night-id",
  "sleep_quality": 4,
  "awakenings": null,
  "other_sleep_reports": [
    {
      "entry_id": "impression-id",
      "start": "2026-03-08T12:45:00Z",
      "end": "2026-03-08T13:15:00Z",
      "precision": "within_30min",
      "tz": "UTC",
      "quality": 1,
      "awakenings": null,
      "nap": null
    }
  ]
}
```

Use chronological order with stable ID tie-break. Keep the existing end-day grouping for Pulse. A rating is not a precise wake. Update H01's standalone S4 test to require 2 on its separate report and null on the main session. Verify two independent impressions remain distinct, exclusions still work, a nonselected source never inflates coverage, and the selected ID never occurs in its own list. Pair with H05a before release. If bridge review requires a different shape, record it in this file before starting H05a.

## H03 · Restrict calculations to eligible intervals

**After H02a.** H03d is characterization only. H03a–c depend on review A. Each line is a separate small change. Use the same predicate, existing public functions and matching test files. Keep reading through `view.current`. No global filtering in the store.

| Packet | Files and behavior | Required checks |
|---|---|---|
| H03a | `E/regularity.py`, `T/test_regularity.py`, `engine/docs/regularity.md`. Filter before known days, pairs, grid and spreads. Keep valid naps for epochs. Exclude explicit naps from main timing spreads. | S1, S3, S4, S8 alone give zero known days and no sleep coverage. S2 stays valid. Repeat a point over 7 days and verify no synthetic regularity. Preserve civil-day, real wake and gap tests. |
| H03b | `E/hr_tags.py`, `T/test_hr_tags.py`, `engine/docs/hr_tags.md`. Filter before tag selection and input reporting. | S1 and S4 with HR only give null tags, with unlock give awake. S2 or S11 still permits asleep, confirmed overlapping bout gives awake_in_sleep. Check straddling buckets, overlapping real sleep plus broad rating, retraction and drafts. |
| H03c | After H03b. `E/night_hr.py`, `T/test_night_hr.py`, `engine/docs/night_hr.md`. Filter before main selection and coverage. Ignore explicit naps. | S1, S3, S4, S8, S11 yield no candidates. An eligible short sleep still yields a candidate even if BPM is null. A longer broad window cannot suppress a real night. Preserve deduplication, wake subtraction and weighted/equal mean labels. |
| H03d | `T/test_interval_entry.py`, `T/test_forecast_ledger.py`, `T/test_two_lows.py`. Characterize existing target and longest-night rules. Inspect `E/analysis/targets.py` and `E/two_lows.py`. | Assert the last two columns in the evidence, including S7. Preserve rating-only quality where supported. No change to statistical targets. |

## H04 · Stop comparing a time window to phone activity

**After H02a and review A · Engine then Android.** Read [ADR-009](adr/009-wake-bouts-and-sleep-sources.md) first. The entry screen currently calls the operation for every live sleep. The bridge reads heartbeats before `sleep_night` starts. Guard both. Keep valid exact draft previews inspectable and uncounted.

- **H04a.** In `E/bridge.py` and `E/sleep_bouts.py`, keep request validation, history lookup and existing not-found cases. For ineligible bounds skip heartbeat, screen/unlock, phone-bout and Health Connect overlap work. Also filter ineligible *other* records from `_hc_record`. Preserve reported fields. Proposed additive response keeps existing entry bounds for display only and adds `interval_available=false`, returns `phone.status="no_phone_data"`, `phone.reason="interval_unknown"`, null awakenings and unknown minutes, empty phone bouts and agreement, null Health Connect. Explain missing interval in input reporting without inventing hours or blaming permission loss. Do not fabricate a zero-length interval. Document the approved wire behavior in `engine/docs/sleep_bouts.md`.
- Add `T/test_sleep_night.py` direct and bridge tests. Make accidental signal queries fail using test doubles on the ineligible path. A synthetic matching source and unlock inside S4 must yield no comparison. Preserve valid exact sleep, explicit counts, zero, agreement and existing invalid-argument cases.
- **H04b.** In `K/sleep/SleepNight.kt`, `SleepNightViewModel.kt`, `SleepNightSection.kt` and `J/sleep/SleepNightTest.kt`, parse the additive flag. Show the saved-report explanation, no range representing continuous sleep and no “Use these wake times” action when unavailable. Guard the action itself. Handle responses without the new field compatibly. Verify S2 still works. Keep this path read-only for ineligible times.

## H05 · Show the distinctions and verify the boundaries

**H05a after H02b.** Change `K/pulse/PulseViewModel.kt`, `PulseScreen.kt`, `J/pulse/PulseViewModelTest.kt` and the existing navigation binding in `K/ui/AppScreen.kt` if needed. Parse nullable fields, default missing lists to empty and tolerate an older response. Show the selected night and other reports separately with links to their respective IDs. Preserve the subjective reveal and privacy settings. Use the existing detail route. Check S3–S6, S10 and two independent reports. A gap stays hollow even when a separate rating exists.

**H05b after H04b.** Inspect `K/entry/When.kt`, `EntryVersion.kt`, `FormViewModel.kt`, `K/ui/DetailScreen.kt` and `J/entry/WhenTest.kt`. Limit display changes to sleep where other kinds have different time semantics. Verify around-point, night-part, approximate interval and exact interval text in detail and edits. For the supported long manual convention label the calculation as an estimate. Preserve unclassified imports' bounds without estimating from ambiguous data. Never rewrite bounds on a payload-only edit.

**H05c after H03–H05b.** Add targeted regressions in the affected test files. End at 02:59 versus 03:00 with rollover 3, then repeat with rollover 0. In `America/New_York`, 2026-03-08 01:30–03:30 is 1 elapsed hour. On 2026-11-01 00:30–02:30 it is 3. Compare a UTC view and a different display zone without changing stored instants. Edit an exact interval to a window with a later fixed clock, compare `store.as_of` before the edit with current results, then retract. Inspect both source IDs, input reports and the two clocks. Run the full verification list. Record Calendar continuation as C1 and Morning attachment as D1, without claiming those have shipped.

## M and later · Prepare the next decision

**M00 · Documentation only.** After H01 this inventory can start independently. Use PRD §4. Create `docs/recording-consumers.md`. Search for `portion`, `items`, `item_keys`, `variations`, `food_after`, `meal`, `entry_ref` and `recent_meals` across engine, Kotlin, catalogue, map, generated copies and tests. For each consumer give the symbol, assumptions, safe subset, omissions, migration risk and required test. Include both food loops and the live reference guard. Name the unresolved cases that would block sparse writes. Keep nonfood risks in a separate table.

**M01 · Design only.** After M00 draft the next available ADR in `docs/adr/`. Use PRD §5.1 and all M1–M9 examples. Show v13 before/after JSON for a minimal and a full meal, how retries and stale edits behave, and actual compatibility tests to add. Document the chosen projection, restore/downgrade plan and review status. Do not mark accepted or implement schema changes without the repository review.

After review, turn each row below into a bounded work packet with exact files and test commands for the chosen representation. Update the PRD before building if the decision changes any visible behavior.

| Order | Scope and starting files | Acceptance |
|---|---|---|
| M02 | Store, validation, bridge, backup, restore, catalogue and recording map. Split storage, bridge and migration tests. | M1, M8 and M9 at engine level. No extra typed meal or automatic extraction changes. |
| M03 | Today, Food, existing scratch store, Recent and minimal Calendar row. | M1, M2 and M8 in the UI. Save, kill, reopen, return to selected date. |
| M04 | `K/entry/Food.kt`, `FormViewModel.kt`, `RecapViewModel.kt`, `J/entry/FoodTest.kt`. Reuse existing stable keys and undo logic. | M3–M6. Shared parser and pending text, then serving operations, then repeat. |
| M05 | Meal detail, later observation and link validation. | M7 and M9 in both directions. Check retracted, draft, wrong-kind and span targets. |
| C1 then C2 | `E/calendar_view.py`, `T/test_calendar_view.py`, Android Calendar and navigation, then private local search. | PRD §6 and S9. Include drafts at rollover, end exactly at boundary and visibility after restore. |
| D1 then D2 | `K/today/TodayViewModel.kt`, `J/today/TodayViewModelTest.kt`, Morning UI, then source revisions and cross-links. | PRD §7. Test no device, single source, two sources, stale confirmation, pending scratch after restart and Undo. |

H is independently verifiable. A missing decision in M or D does not block H01.
