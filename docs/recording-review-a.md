# Review A · Sleep Time & Association Decision Package

> **Status: ACCEPTED WITH INDEPENDENT REVIEW REVISIONS (23 December 2026).**
> Owner explicitly accepted the revised Review A recommendations from [recording-independent-review.md](recording-independent-review.md) on 23 December 2026. Proceed sequentially one packet at a time: **H02b** (+ H05a before release), **H03a–c**, **H04a** (+ H04b before release), **H05b**, **H05c**. **Review B, schema changes, automatic learning from watch errors, D1b/D2b and other owner decisions remain separate and gated.**

Companion specs: [recording-design-review.md](recording-design-review.md) (§1–2) · [recording-work-packets.md](recording-work-packets.md) (H02b, H03a–c, H04a–b, H05a–c) · [recording-prd.md](recording-prd.md) (§3) · [recording-evidence.md](recording-evidence.md) · [ADR-003](adr/003-missing-data.md) · [ADR-009](adr/009-wake-bouts-and-sleep-sources.md)

**Verified workspace baseline:** working tree on `main` at `23f5a94fa7014d0f58cb30374095ffcccaaa7b9c` (schema 13), with uncommitted H01 ([baselines.py](../engine/src/guna_engine/baselines.py), [test_baselines.py](../engine/tests/test_baselines.py)), H02a ([sleep_time.py](../engine/src/guna_engine/sleep_time.py), [test_sleep_time.py](../engine/tests/test_sleep_time.py)), and H03d ([test_forecast_ledger.py](../engine/tests/test_forecast_ledger.py), [test_two_lows.py](../engine/tests/test_two_lows.py)). All probes use synthetic data only.

---

## 1. Summary of Scope & Current Code State

H01 fixed **winner pairing** in [`_sleep_durations_and_quality`](../engine/src/guna_engine/baselines.py#L133-L171) (so S5, S6, S7, S10, and S12 no longer borrow `quality` or `awakenings` from a non-winning sleep). H02a added the pure predicate [`has_precise_sleep_interval`](../engine/src/guna_engine/sleep_time.py#L19-L38), which returns `True` iff:

- `entry.kind == "sleep"`
- `entry.precision == "exact"`
- UTC-converted `entry.occurred_end > entry.occurred_start`

It does **not** inspect `payload` (including `nap`), `source`, `entry_id`, `logged_at`, or interval width alone. No caller imports `has_precise_sleep_interval` yet.

Review A governs **switching callers** to that predicate, excluding explicit naps from main-night calculations, defining additive bridge contracts for Pulse (`baselines.series`) and Sleep Night (`sleep.night`), aligning mixed-version Android clients, and deciding what to do about unrelated audit findings outside H's core readers.

---

## 2. S1–S12 Consumer-by-Consumer Before / After Table

### Fixtures (all synthetic, UTC, day = `2026-03-08`, `now = 2026-03-08T18:00:00Z`, `rollover_hour = 3`)

Offsets are hours from `2026-03-08T00:00:00Z` (negative = `2026-03-07`). Each case has one 15-minute `heart_rate` bucket (`bpm_avg=60`) and one `unlock` at `13:00Z` (or `01:00Z` for S3, S4, S9), with empty `heartbeats=[]` passed to `sleep_night`.

| ID | Input sleep records (creation order) | Notes |
|---|---|---|
| **S1** | `within_30min` `[12:45, 13:15]`, `quality=1` | Manual "around 13:00" |
| **S2** | `exact` `[13:00, 13:30]`, `quality=3` | Same 30 min width as S1, exact bounds |
| **S3** | `within_30min` `[Mar 7 23:00, Mar 8 07:00]`, `quality=4` | Long approximate interval (8 h) |
| **S4** | `part_of_day` `[Mar 7 21:00, Mar 8 05:00]`, `quality=2` | Night part of day |
| **S5** | `exact` `[Mar 7 23:00, Mar 8 07:00]`, `quality=4`; then S1 | Exact night + later rough point |
| **S6** | `exact` `[Mar 7 23:00, Mar 8 07:00]`, `quality=4`; then `exact` `[13:00, 14:00]`, `quality=1`, `nap=True` | Exact night + explicit nap |
| **S7** | `exact` `[03:00, 04:00]`, `quality=1`, `awakenings=2`; then `exact` `[05:00, 12:00]`, `{}` | Shorter rated + longer unrated |
| **S8** | `exact` `[13:00, 13:00]`, `quality=5` | Zero-length exact point |
| **S9** | `exact` `[Mar 7 23:00, Mar 8 07:00]`, `quality=4` | Overnight control (also Calendar check) |
| **S10** | `exact` `[Mar 7 23:00, Mar 8 07:00]`, `{}`; then S1 | Unrated exact night + later rough point |
| **S11** | `exact` `[13:00, 14:00]`, `quality=3`, `nap=True` | Explicit nap only |
| **S12** | `exact` `[13:00, 14:00]`, `wake_bouts=[]` | Explicit empty confirmed bout list |

### 2.1 Numeric & Structural Comparison (Verified Post-H01 vs Proposed Post-H02b/H03a–c/H04)

`hours / q / awk` = last day of `baselines.series(span_days=7)`. `other` = proposed `felt[-1].other_sleep_reports` entries. `sleep_src / cov` = `input_report.used` entry for `"sleep"` in `baselines.series` (span = 7 days, so 1 eligible day = `1/7 ≈ 0.143`). `gridDays` = `regularity.days_known`. `cands` = `len(night_heart_rate.nights)`. `tag` = `hr_tags` tag on the single HR bucket. `phone` = `sleep_night(last_entry).phone` status / reason. `fc / 2low` = `targets.value_in("sleep_hours.night")` / `two_lows._night` (unchanged, verified in H03d).

| ID | Post-H01 **hours / q / awk** | Proposed **hours / q / awk / `sleep_entry_id` / `other`** | Post-H01 **sleep_src / cov** | Proposed **sleep_src / cov** | Post-H01 **gridDays / cands / tag** | Proposed **gridDays / cands / tag** | Post-H01 **`phone` (status / reason)** | Proposed **`phone` (status / reason, `interval_available`)** | `fc / 2low` (both) |
|---|---|---|---|---|---|---|---|---|---|
| **S1** | `0.5 / 1.0 / null` | `null / null / null / null / [S1(q=1, within_30min)]` | `["manual"] / 1/7` | absent (`missing: not_logged 168h`) | `1 / 1 / asleep` | `0 / 0 / awake` *(unlock proves awake)* | `bouts / null` | `no_phone_data / interval_unknown`, `false` | `null / null` |
| **S2** | `0.5 / 3.0 / null` | `0.5 / 3.0 / null / id(S2) / []` | `["manual"] / 1/7` | `["manual"] / 1/7` | `1 / 1 / asleep` | `1 / 1 / asleep` | `bouts / null` | `bouts / null`, `true` | `0.5 / 0.5` |
| **S3** | `8.0 / 4.0 / null` | `null / null / null / null / [S3(q=4, within_30min)]` | `["manual"] / 1/7` | absent (`missing: not_logged 168h`) | `2 / 1 / asleep` | `0 / 0 / awake` | `bouts / null` | `no_phone_data / interval_unknown`, `false` | `null / null` |
| **S4** | `null / 2.0 / null` | `null / null / null / null / [S4(q=2, part_of_day)]` | `[]` *(not in `used`; `missing: not_logged 168h`)* | absent (`missing: not_logged 168h`) | `0 / 1 / asleep` | `0 / 0 / awake` | `bouts / null` | `no_phone_data / interval_unknown`, `false` | `null / null` |
| **S5** | `8.0 / 4.0 / null` | `8.0 / 4.0 / null / id(night) / [S1(q=1, within_30min)]` | `["manual"] / 1/7` | `["manual"] / 1/7` *(winner source only)* | `2 / 1 / asleep` | `2 / 1 / asleep` | `bouts / null` *(last = S1!)* | `no_phone_data / interval_unknown`, `false` *(last = S1)* | `8.0 / 8.0` |
| **S6** | `8.0 / 4.0 / null` | `8.0 / 4.0 / null / id(night) / [nap(q=1, nap=true)]` | `["manual"] / 1/7` | `["manual"] / 1/7` *(winner source only)* | `2 / 1 / asleep` | `2 / 1 / asleep` *(nap still valid for grid & HR tags)* | `bouts / null` *(last = nap)* | `bouts / null`, `true` *(nap is exact)* | `8.0 / 8.0` |
| **S7** | `7.0 / null / null` | `7.0 / null / null / id(7h) / [1h(q=1, awk=2)]` | `["manual"] / 1/7` | `["manual"] / 1/7` *(winner source only)* | `1 / 1 / awake` | `1 / 1 / awake` | `no_phone_data / app_not_running` | `no_phone_data / app_not_running`, `true` *(last = 7h exact)* | `8.0 / 7.0` |
| **S8** | `null / 5.0 / null` | `null / null / null / null / [S8(q=5, exact pt)]` | absent | absent (`missing: not_logged 168h`) | `0 / 1 / awake` | `0 / 0 / awake` | `no_phone_data / no_events` *(coverage=1.0!)* | `no_phone_data / interval_unknown`, `false` | `null / null` |
| **S9** | `8.0 / 4.0 / null` | `8.0 / 4.0 / null / id(S9) / []` | `["manual"] / 1/7` | `["manual"] / 1/7` | `2 / 1 / asleep` | `2 / 1 / asleep` | `bouts / null` | `bouts / null`, `true` | `8.0 / 8.0` |
| **S10** | `8.0 / null / null` | `8.0 / null / null / id(night) / [S1(q=1, within_30min)]` | `["manual"] / 1/7` | `["manual"] / 1/7` *(winner source only)* | `2 / 1 / asleep` | `2 / 1 / asleep` | `bouts / null` *(last = S1!)* | `no_phone_data / interval_unknown`, `false` *(last = S1)* | `8.0 / 8.0` |
| **S11** | `1.0 / 3.0 / null` | `null / null / null / null / [S11(q=3, nap=true)]` | `["manual"] / 1/7` | absent (`missing: not_logged 168h`) | `1 / 1 / asleep` | `1 / 0 / asleep` *(nap kept in grid & tags, excluded from main spreads & night HR)* | `bouts / null` | `bouts / null`, `true` *(nap is exact)* | `null / null` |
| **S12** | `1.0 / null / 0` | `1.0 / null / 0 / id(S12) / []` | `["manual"] / 1/7` | `["manual"] / 1/7` | `1 / 1 / asleep` | `1 / 1 / asleep` | `bouts / null` | `bouts / null`, `true` | `1.0 / 1.0` |

> **Note on `regularity` input report & `spreads` for S11:** In S11, the nap stays eligible for `gridDays` (epochs), so `days_known = 1`, `coverage = 1/14`, while `_spreads` must exclude `nap=True` so `mains = 0`.
> **Note on `S7` `phone` reason:** The synthetic unlock is at `13:00Z`, outside S7's `[05:00Z, 12:00Z]` interval, and `heartbeats=[]`, so `phone.reason` is `app_not_running`.
> **Note on `S8` `sleep_night` (verified live):** Current code returns `phone.status = "no_phone_data"`, `phone.reason = "no_events"`, `unknown_minutes = 0.0`, and `input_report.used = [{"signal": "sleep", "sources": ["manual"], "coverage": 1.0}]`! Android renders `no_events` as *"No phone data: the phone was watched all night and showed no use. That does not show you slept."* ([SleepNight.kt:163-164](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNight.kt#L163-L164)).
> **Note on `Calendar` for S9:** Unchanged in H (`day_view` returns S9 on `2026-03-07` only, via [`calendar_view.py:_by_day`](../engine/src/guna_engine/calendar_view.py#L129-L136)). Cross-day continuation is packet **C1**.
> **Note on `hr_tags` `input_report`:** Under proposed H03b, S1/S3/S4/S8 omit the ineligible sleep from `used` and list `sleep` in `missing` (`reason="not_logged"`, full range hours), while keeping `heart_rate` in `used`. Under current code, all four list `sleep` in `used` with `coverage=1.0`.

### 2.2 Display Text Before / After (Pulse, Sleep Sources, Detail)

| ID | Pulse `Felt state side by side` (current [PulseScreen.kt:161-167](../app/src/main/kotlin/app/guna/tracker/pulse/PulseScreen.kt#L161-L167)) | Pulse proposed (H05a) | Detail `Happened:` ([EntryVersion.kt:68-92](../app/src/main/kotlin/app/guna/tracker/entry/EntryVersion.kt#L68-L92)) & Sleep Sources ([SleepNightSection.kt:58-115](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNightSection.kt#L58-L115)) |
|---|---|---|---|
| **S1** | `2026-03-08: rested 1/5 · mood — · energy —` *(plus solid 0.5h dot!)* | Hollow gap on hours chart. Separate report row: `Separate report · 1/5 · around 2026-03-08 13:00` (links to S1 ID). | Detail: `around 2026-03-08 13:00`. H04b Phone card: *"Sleep times unknown. Your report is saved."* No wake-time proposal or *"Use these wake times"* button. |
| **S2** | `2026-03-08: rested 3/5 · mood — · energy —` *(solid 0.5h dot)* | Solid 0.5h dot. Main night: `Rested 3/5` (links to S2 ID). No separate reports. | Detail: `2026-03-08 13:00 to 13:30`. Sleep sources unchanged (bouts + confirm action available). |
| **S3** | `2026-03-08: rested 4/5 · mood — · energy —` *(solid 8.0h dot!)* | Hollow gap on hours chart. Separate report row: `around 2026-03-07 23:00 to 07:00` *(proposed label in H05b: "about 8 h" only if supported manual from–to; bounds only if writer unresolved)*. | Detail currently: `around 2026-03-07 23:00 to 07:00` (no elapsed label). H04b Phone card: unavailable / saved-report text. |
| **S4** | `2026-03-08: rested 2/5 · mood — · energy —` *(hollow gap)* | Hollow gap on hours chart. Separate report row: `Night · rested 2/5` (links to S4 ID). | Detail currently: `2026-03-07 21:00 to 05:00` *(misleadingly looks like an exact interval — H05b must qualify `part_of_day` for sleep!)*. H04b Phone card: unavailable / saved-report text. |
| **S5** | `2026-03-08: rested 4/5 · mood — · energy —` *(8.0h dot)* | 8.0h dot. Main night: `Rested 4/5` (night ID). Separate report: `Separate report · 1/5` (S1 ID). | S1 detail: H04b unavailable. Night detail: S5 exact interval + phone/watch comparison. |
| **S6** | `2026-03-08: rested 4/5 · mood — · energy —` *(8.0h dot)* | 8.0h dot. Main night: `Rested 4/5` (night ID). Separate report: nap `1/5` (nap ID). | Both exact intervals retain sleep-sources comparison on their own detail pages. |
| **S7** | `2026-03-08: rested — · mood — · energy —` *(7.0h dot)* | 7.0h dot. Main night: `Restedness unreported` (7h ID). Separate report: 1h entry `1/5 · awk 2` (1h ID). | Both retain exact sleep-sources comparison independently. |
| **S8** | `2026-03-08: rested 5/5 · mood — · energy —` *(hollow gap)* | Hollow gap. Separate report: `Separate report · 5/5` at `2026-03-08 13:00`. | H04b Phone card replaces misleading *"watched all night and showed no use"* with unavailable / saved-report text. |
| **S9** | `2026-03-08: rested 4/5 · mood — · energy —` *(8.0h dot)* | 8.0h dot. Main night: `Rested 4/5` (S9 ID). | Unchanged. |
| **S10** | `2026-03-08: rested — · mood — · energy —` *(8.0h dot)* | 8.0h dot. Main night: `Restedness unreported` (night ID). Separate report: `Separate report · 1/5` (S1 ID). | Night detail unchanged; S1 detail becomes unavailable in H04b. |
| **S11** | `2026-03-08: rested 3/5 · mood — · energy —` *(1.0h dot!)* | Hollow gap on hours chart. Separate report: nap `3/5` (S11 ID). | Nap detail retains exact sleep-sources comparison. |
| **S12** | `2026-03-08: rested — · awk 0 · mood — · energy —` *(1.0h dot)* | 1.0h dot. Main night: `Restedness unreported · awk 0` (S12 ID). | Unchanged. |

---

## 3. Exact Review A Decision Checklist

Reviewers should return **acceptable**, **revise**, or **unverified** for each question below (from [recording-design-review.md §2](recording-design-review.md#2-review-a--time-and-association)).

### Decision A1 · Pairing & Standalone Day-Only Fallback Transition (H01 → H02b)
- **Question:** May Pulse drop the H01 day-only `quality` fallback on the main session row once H02b adds `sleep_entry_id` and `other_sleep_reports`?
- **Current code:** In [`baselines.py:147-170`](../engine/src/guna_engine/baselines.py#L147-L170), `sources.add(e.source)` runs for **every** sleep entry on day `d` (including non-winning and non-interval entries), and `quality[d] = float(q)` runs on every rated entry as the fallback when `by_day_longest` has no entry for `d`.
- **Proposed disposition:** Yes — in H02b, main hours, `sleep_entry_id`, `sleep_quality`, `awakenings`, and `sleep` coverage/sources come **exclusively** from the winning eligible (`has_precise_sleep_interval` and `payload.get("nap") is not True`) entry. Any day-only report (S4, S1, S3, S8, S11) or non-winning rated/wakes/nap/approximate entry (S5's S1, S6's nap, S7's 1h, S10's S1) moves into `felt[i].other_sleep_reports`, sorted chronologically with stable `entry_id` tie-break, without free text.
- **Adversarial check:** On S4 alone, `felt[-1].sleep_quality` becomes `null` while `other_sleep_reports` carries `quality=2`. On S7, replacing or retracting the 1h row removes its entry from `other_sleep_reports` and leaves the 7h winner unchanged (`null`/`null`).
- **Decision required:** Approve `other_sleep_reports` summary schema (`entry_id`, `start`, `end`, `precision`, `tz`, `quality`, `awakenings`, `nap`) and verify it does not violate ADR-003 (report preserved, not silently dropped).

### Decision A2 · Approximate Intervals (`within_30min` > 30 min vs ≤ 30 min vs imported)
- **Question:** Store v13 has no original UI-intent field (`_range` only stores `start`, `end`, `precision`, `tz`). Should all `within_30min` entries be excluded from precise sleep calculations, while allowing an estimate label only for supported manual from–to intervals?
- **Current code:**
  - [`When.kt:93-104`](../app/src/main/kotlin/app/guna/tracker/entry/When.kt#L93-L104) rejects manual approximate intervals `<= 30 min`, and [`When.kt:118-120`](../app/src/main/kotlin/app/guna/tracker/entry/When.kt#L118-L120) encodes `Around` as `±15 min` (`within_30min`).
  - [`EntryVersion.kt:73-80`](../app/src/main/kotlin/app/guna/tracker/entry/EntryVersion.kt#L73-L80) already uses `Duration > 30 min` to render `"around <start> to <end>"` vs `"around <midpoint>"`, and [`FormViewModel.kt:493-498`](../app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt#L493-L498) uses the same rule for editing.
  - Neither `baselines.py`, `regularity.py`, `hr_tags.py`, `night_hr.py`, nor `sleep_bouts.py` distinguishes `within_30min` from `exact`.
- **Proposed disposition:** Keep **all** `within_30min` rows out of precise sleep calculations (hours series, regularity grid/spreads, HR tags, night HR, phone comparison). In H05b diary detail, retain both approximate ends: for `source == "manual"` with `within_30min` and duration `> 30 min`, show an explicitly labeled estimate (e.g., *"about 8 h"*); for `source != "manual"` (e.g. `import` or `draft`) or `<= 30 min`, show bounds or midpoint only with **no** elapsed-duration claim. No backfill or precision upgrade.
- **Adversarial check:** A 30-minute `within_30min` imported tuple is **not** treated as 0.5 h; an `exact` 30-minute range (S2) remains fully valid.
- **Decision required:** Confirm whether `source == "manual" && duration > 30 min` is sufficient evidence for the *"about N h"* display convention, or whether even manual `within_30min` intervals should show bounds only.

### Decision A3 · Nap-Only Days & Naps Longer Than Night
- **Question:** How should explicit `nap=True` entries and missing `nap` flags behave across every reader?
- **Current code:** Only [`two_lows.py:117-122`](../engine/src/guna_engine/two_lows.py#L117-L122) and [`analysis/targets.py:84,94,230-231`](../engine/src/guna_engine/analysis/targets.py#L84-L94) exclude `nap=True`. `baselines.py`, `regularity.py`, and `night_hr.py` treat a nap identically to a main night.
- **Proposed disposition:**
  - Confirmed exact `nap=True` **stays** in the diary, `regularity` SRI grid epochs (`gridDays`), `hr_tags` (`asleep`/`awake_in_sleep`), and `sleep.night` detail comparison.
  - Confirmed exact `nap=True` is **excluded** from Pulse main-night hours/quality/wakes/coverage (shown in `other_sleep_reports`), `regularity._spreads` (bed/wake/mid SD), and `night_hr._main_sleeps`.
  - Missing `nap` flag (`None`) stays unspecified — **never** inferred from clock time, and stays eligible as a main sleep when exact and positive.
- **Adversarial check:** A 9h exact entry with `nap=True` alongside a 6h main night with no `nap` flag must **never** become the main night in Pulse, `regularity._spreads`, or `night_hr`. On S11 (nap only), Pulse shows a hollow gap and `other_sleep_reports=[nap]`, `night_hr.nights=[]`, while `regularity.days_known=1` and `hr_tags` may tag enclosed HR as `asleep`.
- **Decision required:** Approve this split (grid/tags include confirmed exact naps; main-night metrics exclude explicit naps; no clock-based classifier).

### Decision A4 · Missing-Interval `sleep.night` Wire Shape (H04a)
- **Question:** Confirm the additive response shape and short-circuit boundary when `has_precise_sleep_interval(entry)` is `False`.
- **Current code:** [`bridge.py:1054-1059`](../engine/src/guna_engine/bridge.py#L1054-L1059) calls `store.heartbeats(history[-1].occurred_start - pad, history[-1].occurred_end)` **before** calling `sleep_bouts.sleep_night`, and [`sleep_bouts.py:259-280`](../engine/src/guna_engine/sleep_bouts.py#L259-L280) always runs `phone_bouts` (`_signals` + `coverage` + `entry_count`) and `_hc_record`.
- **Proposed disposition:** Guard **both** `bridge.py` and `sleep_bouts.sleep_night`:
  - Keep request validation (`merge_minutes`, `margin_minutes`), `store.history(entry_id)`, `kind != "sleep"`, and `retracted` `NotFoundError` behavior.
  - If `not has_precise_sleep_interval(entry)`, **skip** `store.heartbeats`, `_signals` (`screen_session`, `unlock`), `coverage`, `entry_count`, and `_hc_record`.
  - Return existing `entry` fields (bounds for display only, plus `awakenings`, `wake_bouts`, `confirmed`, `source`), plus additive `"interval_available": false`, `"phone": {"status": "no_phone_data", "reason": "interval_unknown", "bouts": [], "awakenings": null, "unknown_minutes": null}`, `"health_connect": null`, `"agreement": []`, and an `input_report` recording `sleep` as used (without claiming `coverage: 1.0` over elapsed hours — **open point: `coverage: 0.0`**) and **not** blaming phone permission loss or inventing an 8-hour gap for S4.
  - Also in [`_hc_record`](../engine/src/guna_engine/sleep_bouts.py#L230-L244), skip any *other* sleep record failing `has_precise_sleep_interval(other)`.
  - For eligible entries, add `"interval_available": true` and keep existing fields unchanged.
- **Open point for reviewer:** Should `input_report.used` for the ineligible branch carry `coverage: 0.0` for `sleep` (matching ADR-003 §4 point readings in `coverage.py:293-295`), and should `missing` carry `[{"signal": "sleep_interval", "reason": "interval_unknown", "unknown_hours": 0.0}]` or omit `unknown_hours`?
- **Decision required:** Approve `interval_available`, `phone.reason = "interval_unknown"`, `unknown_minutes = null`, `input_report` shape, and skipping `_hc_record` / non-precise *other* HC records.

### Decision A5 · Mixed-Version Client Compatibility
- **Question:** Are the proposed additive changes safe across mismatched engine/Android builds, and must packets ship paired?
- **Current code:**
  - [`PulseViewModel.kt:99-109`](../app/src/main/kotlin/app/guna/tracker/pulse/PulseViewModel.kt#L99-L109) ignores unknown keys on `felt[]`, so an old Android client talking to an H02b engine would **silently drop** `other_sleep_reports` and display `rested —` for S4/S1/S3/S11!
  - [`SleepNight.kt:160-170`](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNight.kt#L160-L170) maps unknown `phone.reason` values to `"No phone data"` and ignores unknown top-level keys (`interval_available`). Because `phone.status` is `"no_phone_data"`, an old client will **not** crash or enable `"Use these wake times"`, **but** it will show `"No phone data"` (blaming the phone) and render `describeInterval(start, end)` as a continuous range.
  - An old `baselines.series` response without `sleep_entry_id` or `other_sleep_reports` parses safely in H05a if both default to `null` / `emptyList()`.
- **Proposed disposition:** Ship **H02b + H05a together** (mandatory — releasing H02b without H05a hides standalone reports on Pulse). Ship **H04a + H04b together** (strongly recommended to avoid blaming phone permissions for `interval_unknown` and rendering S4/S1 bounds as continuous sleep). In both H05a and H04b, tolerate missing additive keys, null fields, and unknown statuses by defaulting safely to read-only presentation.
- **Decision required:** Confirm paired-release requirement (no versioned op name needed if H02b+H05a and H04a+H04b ship together, OR request `baselines.series.v2` / `sleep.night.v2` if independent deployment is possible).

### Decision A6 · Logical-Day Grouping Inconsistency (`baselines.series` vs `state.night_hr` at 02:59, rollover 3)
- **Question:** Should `bridge.py` pass configured `tz` and `rollover_hour` to `state.night_hr` (and should `state.regularity` stay on civil days)?
- **Verified code discrepancy (critical!):**
  - [`bridge.py:934-947`](../engine/src/guna_engine/bridge.py#L934-L947) (`baselines.series`) calls:
    ```python
    baselines.baselines_series(
        store, _now_arg(args), tz=tz, rollover_hour=settings.rollover_hour(store),
        window_days=window, span_days=span,
    )
    ```
  - [`bridge.py:1030-1039`](../engine/src/guna_engine/bridge.py#L1030-L1039) (`state.night_hr`) calls:
    ```python
    night_hr.night_heart_rate(_store(), _now_arg(args), days).to_json()
    ```
    It passes **neither `tz` nor `rollover_hour`**! So `night_hr.night_heart_rate` defaults to `tz=None` (uses latest sleep's `entry.tz`, falling back to `UTC`) and `rollover_hour=0` (midnight civil day instead of configured rollover 3).
  - [`bridge.py:1018-1027`](../engine/src/guna_engine/bridge.py#L1018-L1027) (`state.regularity`) also passes only `(_store(), _now_arg(args), days)`.
  - [`baselines.py:197-203`](../engine/src/guna_engine/baselines.py#L197-L203) *does* pass `tz=tz, rollover_hour=rollover_hour` to `night_heart_rate`, so Pulse's internal `night_hr_low` agrees with `sleep_hours`, **but** standalone bridge op `state.night_hr` disagrees with `baselines.series`!
- **Verified live probe (2026-03-07 20:00Z – 2026-03-08 02:59Z, `rollover_hour=3`, `tz="UTC"`):**
  - `baselines.series` sleep date: `['2026-03-07']`
  - `state.night_hr` bridge call (`night_heart_rate(store, now, 14)`): `['2026-03-08']`
  - `night_heart_rate(store, now, 14, tz="UTC", rollover_hour=3)`: `['2026-03-07']`
- **Additional nuance in `night_hr.py`:** [`night_hr.py:276-286`](../engine/src/guna_engine/night_hr.py#L276-L286) checks `if rollover_hour > 0:` with `tz_name = getattr(zone, "key", None) or "UTC"`; if `tz` is unreadable it silently falls back to `UTC`. And [`night_hr.py:285`](../engine/src/guna_engine/night_hr.py#L285) uses `start = _midnight(window[0], zone)` then queries `start - _DAY`, which covers rollover cleanly for `0..5`.
- **Proposed disposition:** Keep explicit configured rollover in `baselines.series` and Calendar (`calendar.month`/`day` at [`bridge.py:782-804`](../engine/src/guna_engine/bridge.py#L782-L804) already pass `_zone_arg(args)` and `settings.rollover_hour(store)`). Keep civil-day epochs in `regularity.py` (do not silently change SRI windowing). **Decide** whether `bridge.py` `state.night_hr` should accept optional `tz` and pass `settings.rollover_hour(store)` (breaking change for any caller expecting civil days from `state.night_hr`), and ensure views label their day grouping.
- **Decision required:** Align `bridge.py` `_state_night_hr` with `baselines.series` (`tz=_opt_zone(args)`, `rollover_hour=settings.rollover_hour(store)`), OR keep `state.night_hr` civil-day and document the difference explicitly.

---

## 4. Additional Audit Findings (Outside H02b–H04 Core Scope)

These were verified directly in code and probes. They should **not** be silently changed inside H02b/H03a–c/H04; each needs its own decision and fixtures.

| Location | Finding | Verified counterexample | Impact / Recommended disposition |
|---|---|---|---|
| [`quality_ledger.py:224-237`](../engine/src/guna_engine/quality_ledger.py#L224-L237) & [`input_qualities.json:13`](../engine/src/guna_engine/data/input_qualities.json#L13) | `_hours_awake_after` uses `entry.occurred_start` as bedtime for `late_night_awake` (`when: nap != true`), with no precision check. | An `exact` point at `23:30Z` (`quality=3`) yields `late_night_awake` `weight_now=1.156` at `12:00Z`. A `within_30min` point around `23:00Z` (`[22:45, 23:15]`) yields `weight_now=0.575`. *(Note: S4 `[21:00, 05:00]` yields `[]` only because `21:00 < 22:00`, clamping to `0.0`.)* | Separate rule decision: should non-interval sleep entries (`exact` point, `within_30min`, `part_of_day`) trigger `late_night_awake`? |
| [`quality_ledger.py:240-254`](../engine/src/guna_engine/quality_ledger.py#L240-L254), [`599, 610-612, 668-670`](../engine/src/guna_engine/quality_ledger.py#L599-L670) | Whenever `_amount(...)` returns `None`, `quality_reading` unconditionally sets `tz_unreadable = True`, appends `MissingInput("sleep", "tz_unreadable", 0.0)`, and halves `confidence` (`* 0.5`). | Verified: unreadable tz `Mars/Olympus` on S4 or on an `exact` point at `13:00Z` emits `tz_unreadable` and drops confidence from `0.5` to `0.25`. If a future change makes `_amount` return `None` for *absent timing* (e.g., `part_of_day` or `within_30min`), it will **falsely** report `tz_unreadable`! | Must split return reason / sentinel before filtering precision in `_amount` so absent timing is never relabeled as a broken time zone. |
| [`quality_ledger.py:245-247`](../engine/src/guna_engine/quality_ledger.py#L245-L247) & [`input_qualities.json:12`](../engine/src/guna_engine/data/input_qualities.json#L12) | `day_sleep` (`nap == true`) uses `amount.type == "hours"`, which computes `max(occurred_end - occurred_start, MIN_HOURS=0.25)` with no precision check. | Verified at `18:00Z`: `nap=True` `within_30min` around `13:00` → `day_sleep` `weight_now=0.337`; `nap=True` `exact` point at `13:00` → `0.165` (invented 0.25h); `nap=True` `part_of_day` `[12:00, 16:00]` → `3.386` (invented 4h). | Track alongside `_hours_awake_after` in a separate `quality_ledger` decision packet. |
| [`gunas.py:134, 146, 159-164, 212-217`](../engine/src/guna_engine/gunas.py#L134-L217) | `gunas.py` reads `sleep_awakenings(e)` from all non-span, non-backfilled sleeps starting in `[start, end)`, regardless of precision. | Verified: S4 (`part_of_day`, `quality=2`, `awakenings=2`) produces `vata.awakenings = 1.0` (`known=True`). | **Preserve** per PRD & design review: reported awakening counts stay valid even when precise bounds are unknown. Do not gate `gunas.py` on `has_precise_sleep_interval`. |
| [`coverage.py:109-113`](../engine/src/guna_engine/coverage.py#L109-L113) | `coverage()` treats **every** `view.current(signal, start, end)` row as a known continuous interval `[max(occurred_start, start), min(occurred_end, end)]`, ignoring `precision`. | Verified: S1 (`within_30min`) reports `[12:45, 13:15]` as `known` sleep; S4 (`part_of_day`) reports all 8h `[21:00, 05:00]` as `known` sleep. | Do **not** filter globally inside `coverage.py` (other kinds like `ac_fan` or `stay` rely on existing semantics), but callers computing sleep-specific interval coverage (`sleep_bouts`, `baselines`, `hr_tags`, `night_hr`, `regularity`) must not treat non-exact sleep bounds as continuous known intervals. |
| [`regularity.py:107-112`](../engine/src/guna_engine/regularity.py#L107-L112) | `_known_days` comment claims *"The end is exclusive: a sleep that ends at midnight does not touch the new day"*, but line 112 unconditionally executes `known.add(ended)` where `ended = e.occurred_end.astimezone(zone).date()`. | A sleep `2026-03-07 23:00–2026-03-08 00:00` sets `last = 2026-03-07` yet still adds `2026-03-08` to `known` via `known.add(ended)`. | Review whether to remove `known.add(ended)` in H03a (or record as a separate fix if existing tests depend on it). |
| [`hypothesis.py:34, 90-101`](../engine/src/guna_engine/hypothesis.py#L90-L101) | `_daily_outcome` averages `sleep.quality` across **all** non-`day_span` sleep entries (including naps and points), grouped by `logical_day(e.occurred_end, tz, rollover_hour)`. | A `nap=True` rated `1` and a night rated `4` ending on the same logical day average to `2.5` for `("sleep", "quality")` in Hypothesis Lab. | Outside H02b–H04; note for Hypothesis Lab review (do not silently alter here). |
| [`similar.py:206-211`](../engine/src/guna_engine/similar.py#L206-L211) | `_after` selects the first sleep with `start <= e.occurred_start <= start + 24h` without checking `precision` or `nap`. | A `within_30min` point or `part_of_day` night starting inside the window becomes `"sleep"` in `after_48h` (with its precision preserved in `occurred`). | Outside H02b–H04; note for M00/E5 review. |
| [`calendar_view.py:129-136`](../engine/src/guna_engine/calendar_view.py#L129-L136) | `_by_day` groups non-stay singles strictly by `occurred_start`. | S9 (`Mar 7 23:00 – Mar 8 07:00`) appears on `2026-03-07` only (`2026-03-08`: `False`). | Tracked as packet **C1** (outside H). |
| [`SleepNight.kt:163-164`](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNight.kt#L163-L164) & [`DetailScreen.kt:114`](../app/src/main/kotlin/app/guna/tracker/ui/DetailScreen.kt#L114) | `DetailScreen` renders `sleepSources()` for every non-retracted sleep. For S8 (zero-length exact point), `sleep_bouts` returns `reason="no_events"` which UI turns into *"the phone was watched all night and showed no use"*. | Verified in S8 probe (`phone.reason='no_events'`, `coverage=1.0`). | Fixed by H04a + H04b. |

---

## 5. Adversarial Counterexample & Resolving Test per Affected Reader

| Reader / Surface | Adversarial Counterexample | Resolving Test |
|---|---|---|
| `baselines.baselines_series` (H02b) | S11 (1h exact `nap=True` rated 3) alone, or a 9h `nap=True` paired with a 6h unrated exact main night. Currently the nap becomes the day's main sleep hours and quality, inflating `sleep` coverage to `1/7`. | Assert `sleep_hours[-1].value is None`, `felt[-1].sleep_quality is None`, `felt[-1].sleep_entry_id is None`, `len(felt[-1].other_sleep_reports) == 1`, `sleep` absent from `input_report.used`; with 6h main + 9h nap, main is 6h with `sleep_entry_id == main.entry_id` and nap is in `other_sleep_reports`. |
| `regularity.regularity` (H03a) | Repeat S1 (`within_30min`, `quality=1`) at `13:00` across 7 consecutive days. Currently produces `days_known=7`, `pairs_n=6`, and synthetic SRI/spreads from the `±15 min` window. | Assert `days_known == 0`, `pairs_n == 0`, `sri is None`, `wake_sd_min is None`, `bed_sd_min is None`, `mid_sd_min is None`, `sleep` absent from `input_report.used`. Also test S11 (nap only): `days_known == 1` while `wake_sd_min is None`. |
| `hr_tags.hr_tags` (H03b) | S4 (`part_of_day` `[21:00, 05:00]`) with a 15-min HR bucket at `01:00` and an `unlock` at `01:00`. Currently tags the bucket `asleep` (masking the unlock!) because `sleep` encloses it. | Assert tag is `awake` (from the `unlock`), or `None` when no unlock/screen session is present, and `sleep` is in `input_report.missing`. Keep S2/S11 returning `asleep` (or `awake_in_sleep` if overlapping a confirmed wake bout). |
| `night_hr.night_heart_rate` (H03c) | A 10h `within_30min` `[22:00, 08:00]` alongside a real 6h `exact` `[23:00, 05:00]`. Currently the longer `within_30min` window beats the exact night in `_main_sleeps` and suppresses the real night's BPM. | Assert `_main_sleeps` selects the 6h `exact` entry, ignoring the 10h `within_30min` entry and any `nap=True` entry. Also assert S1, S3, S4, S8, S11 yield `nights == []`. |
| `bridge.py` `state.night_hr` (A6) | Exact sleep ending at `2026-03-08T02:59:00Z` with `rollover_hour=3`, `tz="UTC"`. Currently `baselines.series` puts it on `2026-03-07`, while `state.night_hr` puts it on `2026-03-08`. | Bridge test with `settings.set_rollover_hour(store, 3)`: compare `baselines.series` date and `state.night_hr` date for an end at `02:59` vs `03:00` (and repeat with `rollover_hour=0`). |
| `sleep_bouts.sleep_night` & `bridge.py` `_sleep_night` (H04a) | S4 (`part_of_day` `[21:00, 05:00]`) with a matching `hc:sleep:` draft overlapping `[22:00, 04:00]` and an `unlock` at `01:00`. Currently queries heartbeats, emits `phone.status="bouts"`, and returns the HC draft. | Direct + bridge test with test doubles that **fail** if `heartbeats`, `screen_session`, `unlock`, or `coverage` are queried. Assert `interval_available is False`, `phone.status == "no_phone_data"`, `phone.reason == "interval_unknown"`, `phone.awakenings is None`, `phone.unknown_minutes is None`, `phone.bouts == []`, `health_connect is None`, `agreement == []`. Also test an eligible exact entry whose overlapping *other* HC sleep is `within_30min` (must be ignored by `_hc_record`). |
| `SleepNight.kt` / `SleepNightViewModel.kt` / `SleepNightSection.kt` (H04b) | Engine returns `interval_available: false` (or an older response omits it while returning `reason: "interval_unknown"`). Currently `SleepNightSection` renders `describeInterval` as a continuous range and unknown reasons as `"No phone data"`. | JVM unit test verifying `parseSleepNight` parses `interval_available` (defaulting safely when absent), `phoneReasonText` returns saved-report wording rather than permission wording, no `"Use these wake times"` button is offered, and calling `useWakeTimes()` directly is a no-op guard. |
| `PulseViewModel.kt` / `PulseScreen.kt` (H05a) | Old engine response omits `sleep_entry_id` and `other_sleep_reports`; new H02b response for S5 has both `sleep_entry_id="night"` and `other_sleep_reports=[S1]`. Currently `PulseViewModel` drops both fields and cannot link to either entry. | JVM parser tests covering: (a) old response without new keys (no crash, defaults to `null`/`emptyList()`), (b) S3/S4/S11 hollow gap with separate report retained, (c) S5/S6/S10 showing main night and separate report with distinct entry IDs, (d) two independent impressions on the same day. |
| `EntryVersion.kt` / `When.kt` / `FormViewModel.kt` (H05b) | S4 (`part_of_day` `[21:00, 05:00]`) and an imported `within_30min` 8h sleep. Currently [`EntryVersion.kt:81`](../app/src/main/kotlin/app/guna/tracker/entry/EntryVersion.kt#L81) prints `2026-03-07 21:00 to 05:00` (looks like exact times) and payload-only edits must not alter stored bounds. | `WhenTest` cases for sleep: `exact` point, `exact` 30-min interval, `within_30min` ≤ 30 min (midpoint), manual `within_30min` > 30 min (explicit estimate), imported `within_30min` > 30 min (bounds only, no estimate), and `part_of_day` (part label, no continuous range). Verify payload-only edit leaves `occurred` unchanged. |
| `quality_ledger.py` (audit only, §4) | Change `_amount` to return `None` for non-exact sleep without changing the caller flag. Currently labels the entry `tz_unreadable` and halves overall `confidence`. | Separate test fixture once rule is decided: distinguish `timing_unknown` (or skipped) from `tz_unreadable`, verifying valid `tz` never triggers `tz_unreadable`. |

---

## 6. Already Mispaired Historical Writes

[`TodayViewModel.kt:262-270, 558-568`](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt#L262-L270) selects an overlapping unconfirmed Health Connect sleep draft and attaches the morning `quality` rating via `store.edit` + `store.confirm_draft`. Because stored versions carry no intent flag distinguishing a deliberate rating of that session from an auto-attached morning impression:

- **Readers cannot reliably detect or split already mispaired historical ratings.**
- Do **not** automatically split, relabel, migrate, or transfer historical `quality` values.
- Offer explicit user correction via the existing versioned `Edit` path.
- Preventing future mispairing belongs to packet **D1** (Morning attachment write-path review), outside Review A / H.

---

## 7. Implementation Readiness Summary (Once Review A Is Accepted)

| Packet | Exact Files | Minimal Edits After Sign-Off | Dependencies / Pairing |
|---|---|---|---|
| **H02b** | `engine/src/guna_engine/baselines.py`, `engine/tests/test_baselines.py`, `engine/tests/test_bridge*.py` | Import `has_precise_sleep_interval`. In `_sleep_durations_and_quality`, gate `by_day_longest` on `has_precise_sleep_interval(e) and e.payload.get("nap") is not True`; stop adding non-winner/ineligible `e.source` to `sleep_sources` and drop the day-only `quality` fallback; build `other_sleep_reports` (chronological, `entry_id` tie-break, no free text) and `sleep_entry_id` per `felt` day. Update H01's standalone S4 test to assert `sleep_quality=None` + S4 in `other_sleep_reports`. | Requires A1–A3, A5. **Ship paired with H05a.** |
| **H03a** | `engine/src/guna_engine/regularity.py`, `engine/tests/test_regularity.py`, `engine/docs/regularity.md` | Replace `_placed` check with `has_precise_sleep_interval(e)` (keep exact naps for epochs). In `_spreads`, exclude `e.payload.get("nap") is True`. Resolve `known.add(ended)` at line 112 per reviewer verdict. | Requires A2–A3. |
| **H03b** | `engine/src/guna_engine/hr_tags.py`, `engine/tests/test_hr_tags.py`, `engine/docs/hr_tags.md` | Filter `sleeps = [e for e in view.current(SLEEP_KIND, start, end) if has_precise_sleep_interval(e)]` before `_tag` and `_report` (exact naps remain eligible). | Requires A2–A3. |
| **H03c** | `engine/src/guna_engine/night_hr.py`, `engine/tests/test_night_hr.py`, `engine/docs/night_hr.md` *(+ `bridge.py` lines 1030–1039 if A6 aligns `state.night_hr`)* | Filter `sleeps` with `has_precise_sleep_interval(e) and e.payload.get("nap") is not True` before `_main_sleeps` and `_report`. Apply A6 decision to `bridge.py:_state_night_hr` if approved. | After H03b. Requires A2–A3, A6. |
| **H04a** | `engine/src/guna_engine/bridge.py`, `engine/src/guna_engine/sleep_bouts.py`, `engine/tests/test_sleep_night.py`, `engine/docs/sleep_bouts.md` | In `bridge.py:_sleep_night`, skip `store.heartbeats(...)` when `not has_precise_sleep_interval(history[-1])`. In `sleep_bouts.sleep_night`, return the A4 unavailable shape (`interval_available=False`, `phone.reason="interval_unknown"`, skipping `_signals`, `coverage`, `entry_count`, `_hc_record`); add `interval_available=True` on eligible path. Filter ineligible *other* records in `_hc_record`. | Requires A4–A5. **Ship paired with H04b.** |
| **H04b** | `app/src/main/kotlin/app/guna/tracker/sleep/SleepNight.kt`, `SleepNightViewModel.kt`, `SleepNightSection.kt`, `app/src/test/kotlin/app/guna/tracker/sleep/SleepNightTest.kt` | Parse additive `interval_available` (defaulting safely when absent/malformed). Show saved-report explanation instead of continuous interval and permission text when unavailable; hide and guard `"Use these wake times"`. | Requires A4–A5 and H04a. |
| **H05a** | `app/src/main/kotlin/app/guna/tracker/pulse/PulseViewModel.kt`, `PulseScreen.kt`, `app/src/test/kotlin/app/guna/tracker/pulse/PulseViewModelTest.kt`, `app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt` | Parse nullable `sleep_entry_id` and `other_sleep_reports` (default empty). Render main night and separate reports with links via `Screen.Detail(entryId)`. Preserve privacy pause, subjective labels, and hollow chart gaps. | Requires A1, A5 and H02b. |
| **H05b** | `app/src/main/kotlin/app/guna/tracker/entry/EntryVersion.kt`, `When.kt`, `FormViewModel.kt`, `app/src/main/kotlin/app/guna/tracker/ui/DetailScreen.kt`, `app/src/test/kotlin/app/guna/tracker/entry/WhenTest.kt` | Scope sleep-specific time labels (`part_of_day`, `within_30min` midpoint vs supported manual estimate vs unresolved imported bounds, `exact` point vs interval). Keep payload-only edits from rewriting bounds. | Requires A2 and H04b. |
| **H05c** | Affected engine & Android test files | Add `02:59` vs `03:00` (rollover 3 and 0), DST (`America/New_York` 2026-03-08 01:30–03:30 = 1h; 2026-11-01 00:30–02:30 = 3h), UTC vs display zone, `store.as_of` before edit + retract, source IDs & input reports. Run full verification commands. | After H03–H05b. |

---

## 8. Accepted Review A Verdicts (23 December 2026)

Accepted per owner direction adopting the revised recommendations in [recording-independent-review.md](recording-independent-review.md):

1. **A1 · Pulse — Accepted with paired UI (H02b + H05a).** One winner per end logical day; drop H01's day-only `quality` fallback on the main row; emit `felt[].sleep_entry_id` (nullable) and ordered `felt[].other_sleep_reports` with stable IDs and no free text; count `sleep` sources and coverage only from eligible selected intervals. On days with only a saved non-interval report (e.g., S4 alone), distinguish the saved report from missing interval coverage instead of reporting 7 full days of `not_logged` (e.g., `sleep: not_logged` for truly empty days plus `sleep_interval: interval_unknown` with `unknown_hours=0.0`, and `sleep_main: nap_only` with `unknown_hours=0.0` for nap-only days). Verify S5 and S10 with different sources, after edit, retraction, and historical `as_of` replay.
2. **A2 · Approximate times — Revised and accepted.** All `within_30min` entries stay out of precise sleep calculations. In v13, `source == "manual"` plus width `> 30 min` does **not** prove writer intent: show approximate endpoints for unresolved long tuples, and reserve elapsed-duration estimates strictly for a known from–to choice. Keep `exact` 30-minute intervals valid (S2).
3. **A3 · Naps — Accepted.** Keep confirmed exact `nap=True` entries in `regularity` grid epochs, `hr_tags`, and `sleep.night` detail comparison; exclude explicit naps from Pulse main-night metrics/coverage, `regularity._spreads`, and `night_hr._main_sleeps`. Leave missing `nap` flags unspecified (no clock-based classifier).
4. **A4 · Missing interval & version-safe wake confirmation — Revised and accepted.** Guard both `bridge.py:_sleep_night` and `sleep_bouts.sleep_night` to skip heartbeat, screen/unlock, phone-bout, and Health Connect lookups when `not has_precise_sleep_interval(entry)`. Filter ineligible *other* records in `_hc_record`. Return `interval_available=false`, `phone.status="no_phone_data"`, `phone.reason="interval_unknown"`, null phone counts and minutes, empty bouts/agreement, `health_connect=null`, `coverage=0.0` for the reported sleep point, and numeric `unknown_hours=0.0` for the separate missing `sleep_interval` reason (never render as observed zero wake time). **Also return the displayed entry `version` and use a single version-guarded edit or `confirm_draft` with merged payload** so `"Use these wake times"` can never confirm a replaced/stale proposal; keep missing-version or missing-eligibility responses read-only.
5. **A5 · Compatibility — Accepted for bundled releases.** Ship **H02b + H05a** together and **H04a + H04b** together. Test missing keys, malformed responses, and unknown statuses defaulting safely to read-only presentation.
6. **A6 · Day grouping — Accepted (align Night HR with Pulse).** Update `bridge.py:_state_night_hr` to pass validated `tz` and `settings.rollover_hour(store)` matching `baselines.series`. Retain civil-day epochs for `regularity.py`.
7. **H03 boundary fixes — Accepted.** In `regularity.py:111-112`, remove the unconditional `known.add(ended)` and use half-open overlap for `_touches` (keeping end-day assignment for timing spreads separate); repeat-point S1 over 7 days must yield 0 known days and no score. In `hr_tags.py:128`, check positive overlap as well as precision before reporting `sleep` in `used`/`sources`.
8. **Separate follow-ups (still gated outside H):** `quality_ledger._hours_awake_after` / `day_sleep` / `tz_unreadable` sentinel separation, `hypothesis.py` nap/point averaging, `similar.py` sleep selection, Calendar continuation (**C1**), Morning standalone default (**D1a**), watch session corrections (**D2a**), **Review B** / schema changes, and automatic learning from watch errors.
