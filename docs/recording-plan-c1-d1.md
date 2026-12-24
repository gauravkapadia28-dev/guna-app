# Recording Plan · C1 (Calendar overnight continuation) & D1 (Morning standalone default + link-by-choice)

> **Status: PROPOSED — planning mode only; no production or test edits.**
> This document creates a reviewable plan for packets **C1** and **D1**. No edits were made to `docs/recording-handoff.md`, `engine/`, `app/`, or any existing file, and no commits or pushes were performed. Never mark proposals approved here; owner/reviewer sign-off is required where indicated.

**Verified checkout baseline:** `main` at `23f5a94fa7014d0f58cb30374095ffcccaaa7b9c`, schema 13 (with pre-existing uncommitted working-tree work for H01, H02a, H03d, `docs/recording-consumers.md`, and `docs/recording-review-a.md` left untouched). All payloads, IDs, dates, and records below are **synthetic**.

Companion specs: [recording-handoff.md](recording-handoff.md) · [recording-prd.md](recording-prd.md) (§§2, 3.1, 3.2, 6, 7) · [recording-ux.md](recording-ux.md) (UX1, UX2, UX4, UX6–UX8) · [recording-research-decisions.md](recording-research-decisions.md) · [recording-design-review.md](recording-design-review.md) (§§1, 2, 5, 6) · [recording-evidence.md](recording-evidence.md) (S1–S12) · [recording-work-packets.md](recording-work-packets.md) · [recording-review-a.md](recording-review-a.md).

---

## C1 · Calendar overnight continuation

### C1.1 · Goal, prerequisites, affected report IDs, existing behavior, and exclusions

- **One goal:** Make Calendar (`calendar.month`, `calendar.day`, and Android `CalendarScreen`) surface true overnight intervals (starting on logical day $D$ and having positive elapsed overlap into logical day $D+1$ or later under the configured zone and `rollover_hour`) on **every** touched logical day using the **same `entry_id`**, marked as continuations separate from occurrence counts so an overnight sleep like **S9** is counted **once** and discoverable from both days — while fixing draft rollover filtering and keeping exact boundary ends (e.g., `03:00` with rollover 3) from spilling onto the next day.
- **Prerequisites:**
  - **H02a** (`has_precise_sleep_interval` in [engine/src/guna_engine/sleep_time.py](../engine/src/guna_engine/sleep_time.py#L19-L38)) is already present (uncommitted) if C1 gates sleep continuation on exact positive bounds.
  - **Review A** ([docs/recording-review-a.md](recording-review-a.md)) should settle whether approximate (`within_30min`) or `part_of_day` multi-day intervals (e.g., S3, S4) show as continuations or stay on their start day (see C1.6 decision).
  - **Existing `calendar.month` / `calendar.day` bridge contract** already passes `settings.rollover_hour(store)` ([engine/src/guna_engine/bridge.py](../engine/src/guna_engine/bridge.py#L791-L804)).
- **Affected research report IDs** (from [recording-research-decisions.md](recording-research-decisions.md)):
  - **T01b** (route `C1`): Separate still ongoing, end unknown, segments, repeats, and summaries. A missing stop never runs a timer to today.
  - **T05a** (route `C1`): Day list first. Two simultaneous events remain selectable. A minimum touch target gives a point no elapsed time.
  - **T05b** (route `C2`, adjacent boundary): Week and month distinguish blank, filtered, explicitly absent, and partially described. Show continuation separately from counts (`UX4`).
  - **T06** (route `C2`, adjacent boundary): Original occurrence order, history, and repair after restart (same `entry_id` opens the same version history from both days).
  - **S9** (evidence case): Exact `2026-03-07T23:00Z` to `2026-03-08T07:00Z`, `quality=4`, rollover 3.
  - **S2 / S3 / S4** (time-precision controls): Exact vs approximate vs `part_of_day` boundaries.
- **Verified existing behavior (current facts):**
  1. [`_by_day`](../engine/src/guna_engine/calendar_view.py#L130-L136) groups every non-stay, non-passive entry strictly by `_local_date(entry.occurred_start, zone, rollover_hour)`. S9 (`2026-03-07T23:00Z`–`2026-03-08T07:00Z`, rollover 3) appears on `2026-03-07` only (`2026-03-08` has `entries: []`, `state: "unknown"`).
  2. [`_read`](../engine/src/guna_engine/calendar_view.py#L73-L82) line 81 filters drafts via `first <= _local_date(d.occurred_start, zone) <= last` **without passing `rollover_hour`**, even though [`month`](../engine/src/guna_engine/calendar_view.py#L196) subsequently calls `_by_day(reads.drafts, zone, rollover_hour)`. A draft at `2026-03-08T01:30Z` (logical day `2026-03-07` under rollover 3) leaks into `day_view(2026-03-08)` and is silently dropped from `day_view(2026-03-07)` and from `month()` counts for `2026-03-07` when querying a range ending on `2026-03-07`.
  3. [`_last_day`](../engine/src/guna_engine/calendar_view.py#L46-L51) does not accept `rollover_hour` and only adjusts for `time(0)` (midnight), used solely by [`_stays_on`](../engine/src/guna_engine/calendar_view.py#L106-L119).
  4. [`_entry_item`](../engine/src/guna_engine/calendar_view.py#L205-L216) returns `entry_id`, `kind`, `source`, `confirmed`, `occurred.start`, `occurred.end`, `precision` — no `tz`, no `continued_from`, no `payload`/snippet.
  5. [`day_view`](../engine/src/guna_engine/calendar_view.py#L219-L238) line 230 passes `{}` as `drafts` into `_day_item`, keeping `state` independent of drafts (good — drafts stay uncounted).
  6. [`day_view`](../engine/src/guna_engine/calendar_view.py#L234) returns `drafts` as a list of `_entry_item(d)`, whereas [`Calendar.kt`](../app/src/main/kotlin/app/guna/tracker/calendar/Calendar.kt#L61-L85) parses `drafts` only as an `Int?` count and [`CalendarScreen.kt`](../app/src/main/kotlin/app/guna/tracker/calendar/CalendarScreen.kt#L179) renders `"Drafts to confirm: $it"` with no tap targets.
  7. [`Calendar.kt`](../app/src/main/kotlin/app/guna/tracker/calendar/Calendar.kt#L51-L58) `DayEntry` does not parse `occurred` (so the sheet cannot display time bounds or `"Continued from ..."`).
  8. [`CalendarScreen.kt`](../app/src/main/kotlin/app/guna/tracker/calendar/CalendarScreen.kt#L207) checks `sheet.entries.isEmpty() && sheet.spans.isEmpty() && sheet.stays.isEmpty()` for `"Nothing logged for this day"`.
  9. [`CalendarViewModel.kt`](../app/src/main/kotlin/app/guna/tracker/calendar/CalendarViewModel.kt#L40) defaults `today: LocalDate = LocalDate.now()` (civil date rather than logical day; minor note, not required to fix in C1 unless desired).
  10. Only [`bridge.py`](../engine/src/guna_engine/bridge.py#L791-L804) calls `calendar_view` inside `engine/src/guna_engine/`. Only [`CalendarViewModel.kt`](../app/src/main/kotlin/app/guna/tracker/calendar/CalendarViewModel.kt#L80-L109) calls `calendar.month` / `calendar.day` inside `app/src/main/kotlin/app/guna/tracker/`.
- **Explicit exclusions:**
  - Local diary search, aliases, `"Recently changed"` sort, privacy-mode filtering across search/recents (**C2**).
  - Changing Pulse `baselines.series` end-day grouping, Regularity civil-day epochs, or Night HR (**H02b–H03c / Review A**).
  - Modifying `Store` schema or adding a `date_only` / `unknown_time` precision (**M01 / Review B**).
  - Turning `stay` or `day_span` bars into counted single entries (preserve ADR-008 §7–8).
  - Showing whole payloads or private text snippets in `calendar.day` / `calendar.month` (avoid exposing sensitive wording in list cells; `PRD §6`).
  - Week view comparison layout or multi-meal count compaction (`"Meals ×6"`) beyond keeping continuation separate from counts (separate follow-up after C1 day continuation lands).
  - Redesigning `AddForDay` picker scrolling or `FormViewModel` defaults (unless scoped to a separate UX1 packet).

---

### C1.2 · Exact files and symbols to inspect or edit

| File | Symbols | Role / Planned C1 change |
|---|---|---|
| [engine/src/guna_engine/calendar_view.py](../engine/src/guna_engine/calendar_view.py) | `_local_date` (L40–43), `_last_day` (L46–51), `_span_days` (L54–59), `provenance` (L62–69), `_read` (L73–82), `_spans_on` (L85–103), `_stays_on` (L106–119), `_is_single` (L125–127), `_by_day` (L130–136), `_day_item` (L139–168), `_report` (L171–180), `month` (L183–202), `_entry_item` (L205–216), `day_view` (L219–238) | **Edit:** Pass `rollover_hour` into `_read` for draft filtering; add helper (e.g., `_continuation_days(entry, zone, rollover_hour)`) using half-open `[start, end)` overlap against logical-day bounds from [`logical_day.py`](../engine/src/guna_engine/logical_day.py#L48-L60); emit additive `continuations` in `month()` day items and `day_view()` without incrementing `entries` counts on continuation days; include `tz` (and `continued_from` on continuation items) in `_entry_item` / continuation item. |
| [engine/src/guna_engine/logical_day.py](../engine/src/guna_engine/logical_day.py) | `logical_day` (L33–45), `logical_day_bounds` (L48–60) | **Inspect / reuse (no edit):** Use `logical_day_bounds` for exact half-open `[start, end)` boundary checks (including DST spring-forward/fall-back in `ZoneInfo`). |
| [engine/src/guna_engine/sleep_time.py](../engine/src/guna_engine/sleep_time.py) | `has_precise_sleep_interval` (L19–38) | **Inspect / decide reuse:** Reused if C1 limits sleep continuations to exact positive intervals (see C1.6). |
| [engine/src/guna_engine/bridge.py](../engine/src/guna_engine/bridge.py) | `_calendar_month` (L782–791), `_calendar_day` (L794–804) | **Inspect (no arg change needed):** Already passes `_zone_arg(args)` and `settings.rollover_hour(store)`. Confirm doc/schema parity if any new optional field is added. |
| [engine/tests/test_calendar_view.py](../engine/tests/test_calendar_view.py) | Existing 10 tests (L54–172) | **Edit:** Add S9 overnight continuation, `03:00` exact boundary (no continuation), `02:59` vs `03:01` with rollover 3, draft crossing rollover in `_read`, rollover 0 control, DST transition (`America/New_York`), multi-day sleep spanning 3 logical days, `within_30min` / `part_of_day` / point controls, month single-count assertion, retracted/draft exclusion from `entries`, and bridge round-trip. |
| [app/src/main/kotlin/app/guna/tracker/calendar/Calendar.kt](../app/src/main/kotlin/app/guna/tracker/calendar/Calendar.kt) | `CalendarDay` (L38–48), `DayEntry` (L51–58), `DaySheet` (L61–67), `parseDay` (L114–133), `parseMonth` (L136–139), `parseDaySheet` (L142–159), `cellMarks` (L178–181), `cellBars` (L190–192), `sheetLines` (L195–208) | **Edit:** Parse optional additive `continuations` on `CalendarDay` and `DaySheet` (defaulting to `emptyList()` for older engines); optionally parse `occurred` / `tz` on `DayEntry` and `DayContinuation`; include continuation lines in `sheetLines` labeled `"Continued from YYYY-MM-DD"` without counting them as new entries. |
| [app/src/main/kotlin/app/guna/tracker/calendar/CalendarViewModel.kt](../app/src/main/kotlin/app/guna/tracker/calendar/CalendarViewModel.kt) | `CalendarState` (L23–31), `CalendarViewModel` (L37–145), `refresh` (L54–67), `readMonth` (L74–87), `open` (L94–99), `readDay` (L102–113), `editSpan` (L124–144) | **Inspect / minimal edit if needed:** Ensure `refresh()` updates both month grid and open day sheet after returning from `Screen.Detail(entryId)` when an overnight entry is edited or retracted (already called on `ON_RESUME` in `CalendarScreen.kt:62-66`). |
| [app/src/main/kotlin/app/guna/tracker/calendar/CalendarScreen.kt](../app/src/main/kotlin/app/guna/tracker/calendar/CalendarScreen.kt) | `CalendarScreen` (L55–91), `MonthGrid` (L94–116), `DayCell` (L119–156), `DaySheetView` (L160–216) | **Edit:** Render subtle continuation indicator in `DayCell` separate from `cellMarks(day)` (and never showing `"0"` or `"none"`); render continuation cards in `DaySheetView` with `"Continued from YYYY-MM-DD"` that call `openEntry(cont.entryId)`; update the L207 empty-state guard to include `sheet.continuations.isEmpty()`. |
| [app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt) | `Screen.Calendar` (L128, L579–588), `Screen.AddForDay` (L130, L589–595), `onOpenCalendar` (L303) | **Inspect (no edit expected):** Confirm `openEntry = { id -> nav.open(Screen.Detail(id)) }` returns to the same `Calendar` screen and keeps the open `DaySheet` state alive across detail navigation. |
| [app/src/test/kotlin/app/guna/tracker/calendar/CalendarViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/calendar/CalendarViewModelTest.kt) | Existing tests (L27–272) | **Edit:** Add tests for parsing `continuations`, defaulting cleanly when `continuations` is absent (old engine), S9 count-once across two days, sheet line wording, empty-sheet check with continuation only, and no `"0"` / `"streak"` / `"missed"` wording regression. |

**Direct readers/writers audit:** No writer changes. Only direct readers are `bridge._calendar_month` / `_calendar_day` and `CalendarViewModel`. Generated recording map (`data/kinds/recording_map.json`) is unaffected because no kind or field changes.

---

### C1.3 · User-visible states and exact example copy (`UX1`, `UX2`, `UX4`)

| State | Screen behavior & exact example copy |
|---|---|
| **Entry point** | `Today` top bar `"Calendar"` or Fresh Start `"Earlier"` (`AppScreen.kt:303`), opening `Screen.Calendar` at current month. |
| **Untouched state** | Blank day cell shows only day number (e.g., `1`), zero marks, zero continuation badges (never `"0"` or `"none"`). Day sheet on an empty day: `"Nothing logged for this day"` + `"Add an entry for this day"`. |
| **Day cell with overnight continuation (S9)** | `2026-03-07` cell shows day `7` and mark `"Sleep"` (counted once). `2026-03-08` cell shows day `8` and a separate subtle continuation marker (e.g., `"↳ Sleep"` or `"cont. Sleep"`, content description `"Sleep continued from 2026-03-07"`), **not** merged into `"Sleep"` occurrence count. |
| **Action (open day)** | Tap `2026-03-08` cell → `DaySheetView` opens modal bottom sheet titled `"2026-03-08"`. |
| **Continuation row in day sheet** | Card titled `"Sleep · you · Continued from 2026-03-07"` (or for confirmed Health Connect draft: `"Sleep · confirmed from Health Connect · Continued from 2026-03-07"`), subline showing bounds in entry/view zone, e.g., `"2026-03-07 23:00 to 2026-03-08 07:00"`. Tap opens `Screen.Detail("s9-id")`. |
| **Boundary-end day (`03:00` end, rollover 3)** | `2026-03-08` shows **no** continuation row and **no** continuation badge for an entry ending at `2026-03-08T03:00:00Z`. |
| **Drafts on day sheet** | Existing `"Drafts to confirm: 1"` (now correctly bucketed by `rollover_hour`). Drafts never flip `state` to `"logged"`. *(Clickable draft rows remain a separate follow-up unless scoped in.)* |
| **Saving (span edit only)** | C1 adds no new save action; existing `"End earlier"` / `"Not this day"` span edits continue to call `store.edit`. |
| **Success (return from editing S9)** | On return (`ON_RESUME`), `CalendarViewModel.refresh()` reloads both month grid and open day sheet without clearing the grid. If S9's end was shortened to `2026-03-08T03:00:00Z`, the continuation disappears from `2026-03-08` while staying on `2026-03-07`. If S9 was retracted, it disappears from both days. |
| **Partial failure / error** | Month error displays `state.error` above the grid; day sheet error displays `state.sheetError` inside the sheet without erasing existing loaded cells. Copy: existing error message (e.g., `"The day could not be read"`). |
| **Stale retry** | Re-opening or resuming after a background edit/sync triggers `refresh()`, updating `days` and `sheet` from the engine. Span edits already re-read `store.history` before `store.edit`. |
| **Back** | From `Detail(s9-id)`, Back returns to `Calendar` with the same month and open `DaySheet` (`2026-03-08`). Dismissing `DaySheet` clears `sheet` and returns to `MonthGrid`. Back from `Calendar` returns to `Today`. |
| **Interruption & return** | Calendar is read-only (no scratch state to lose). Process death returns to `Today` / `Calendar` current month; S9 remains reachable from both `2026-03-07` and `2026-03-08`. |

---

### C1.4 · Synthetic before/after payloads, IDs, time semantics, privacy, compatibility, and restore

#### Case A — S9 overnight exact sleep (`tz="UTC"`, `rollover_hour=3`)
- Entry ID: `"sleep-s9"`
- Stored entry: `kind="sleep"`, `source="manual"`, `confirmed=true`, `precision="exact"`, `occurred={"start":"2026-03-07T23:00:00Z","end":"2026-03-08T07:00:00Z","tz":"UTC"}`, `payload={"quality":4}`.

**Before (`calendar.month` for `2026-03`):**
- `2026-03-07`: `{"date":"2026-03-07","entries":{"sleep":{"manual":1,"confirmed_draft":0,"passive":0,"import":0}},"passive_signals":0,"drafts":0,"spans":[],"stays":[],"state":"logged"}`
- `2026-03-08`: `{"date":"2026-03-08","entries":{},"passive_signals":0,"drafts":0,"spans":[],"stays":[],"state":"unknown"}`

**After (proposed additive contract, `calendar.month` for `2026-03`):**
- `2026-03-07`:
  ```json
  {
    "date": "2026-03-07",
    "entries": {"sleep": {"manual": 1, "confirmed_draft": 0, "passive": 0, "import": 0}},
    "continuations": [],
    "passive_signals": 0,
    "drafts": 0,
    "spans": [],
    "stays": [],
    "state": "logged"
  }
  ```
- `2026-03-08`:
  ```json
  {
    "date": "2026-03-08",
    "entries": {},
    "continuations": [
      {
        "entry_id": "sleep-s9",
        "kind": "sleep",
        "source": "manual",
        "confirmed": true,
        "continued_from": "2026-03-07",
        "occurred": {"start": "2026-03-07T23:00:00Z", "end": "2026-03-08T07:00:00Z", "tz": "UTC"},
        "precision": "exact"
      }
    ],
    "passive_signals": 0,
    "drafts": 0,
    "spans": [],
    "stays": [],
    "state": "unknown"
  }
  ```
  > **Proposed `state` question (see C1.6):** Should a continuation-only day keep `state: "unknown"` (so `_report()` does **not** double-count S9 as 2 logged days out of 31!) or have a separate `"continued"` marker? Recommended: keep `state: "unknown"` for occurrence-based `_report()` coverage, while the UI checks `day.continuations.isNotEmpty()` so the cell is visibly discoverable and the day sheet does **not** show `"Nothing logged for this day"`.

**After (`calendar.day` for `2026-03-08`, `tz="UTC"`):**
```json
{
  "date": "2026-03-08",
  "entries": [],
  "continuations": [
    {
      "entry_id": "sleep-s9",
      "kind": "sleep",
      "source": "manual",
      "confirmed": true,
      "continued_from": "2026-03-07",
      "occurred": {"start": "2026-03-07T23:00:00Z", "end": "2026-03-08T07:00:00Z", "tz": "UTC"},
      "precision": "exact"
    }
  ],
  "drafts": [],
  "passive_signals": 0,
  "spans": [],
  "stays": [],
  "state": "unknown",
  "input_report": {"used": [], "missing": [{"signal": "entries", "reason": "not_logged", "unknown_hours": 24.0}], "coverage": 0.0, "basis": "prior"}
}
```
> Note: `calendar.day` `input_report` on a continuation-only day is an explicit reviewer question in C1.6 (avoid contradicting `"entries"` with `"not_logged"` vs double-counting).

#### Case B — Exact boundary end at `03:00` (`tz="UTC"`, `rollover_hour=3`)
- Entry ID: `"sleep-boundary"`
- `occurred={"start":"2026-03-07T22:00:00Z","end":"2026-03-08T03:00:00Z","tz":"UTC"}`, `precision="exact"`.
- Start logical day: `2026-03-07` (`logical_day(2026-03-07T22:00Z, "UTC", 3)`).
- Half-open check for `2026-03-08`: day starts at `2026-03-08T03:00:00Z`. Since `occurred_end > day_start` is `False` (`03:00 > 03:00` is false), **no** continuation appears on `2026-03-08`!
- Contrast: ending at `2026-03-08T03:01:00Z` yields `03:01 > 03:00` → continuation **does** appear on `2026-03-08`.

#### Case C — Draft crossing rollover (`tz="UTC"`, `rollover_hour=3`)
- Entry ID: `"draft-0130"` (`source="draft"`, `confirmed=false`, `occurred={"start":"2026-03-08T01:30:00Z","end":"2026-03-08T02:30:00Z","tz":"UTC"}`).
- **Before:** `_read` checked civil date `2026-03-08`, so `day_view(2026-03-07)` missed it and `day_view(2026-03-08)` returned it.
- **After:** `_read` passes `rollover_hour=3` (with 1-day slack on each side, matching `singles`), placing `"draft-0130"` strictly under logical day `2026-03-07`.

- **Field omissions:** No `payload`, no `text`, no `notes`, no `variations`, no `external_ref` emitted in `calendar.month` or `calendar.day` (minimizes exposure).
- **Time meaning:** Half-open `[occurred_start, occurred_end)` compared in UTC against `logical_day_bounds(day, tz, rollover_hour)`. Start logical day owns the occurrence count; any later logical day strictly overlapped (`occurred_end > day_start`) gets a `continuation` pointing to `continued_from` (the start logical day). Zero-length points (`occurred_end == occurred_start`) never continue.
- **Eligibility per consumer:**
  - Confirmed non-stay, non-passive singles with positive elapsed interval: `entries` on start day, `continuations` on subsequent overlapped days.
  - `PASSIVE_KINDS` (`heart_rate`, `unlock`, etc.): excluded from `continuations` (counted only in `passive_signals` on start day).
  - `STAY_KIND` (`stay`): handled exclusively by `_stays_on` (unchanged).
  - `DAY_SPAN`: handled exclusively by `_spans_on` (unchanged).
  - Unconfirmed drafts: excluded from `entries` and `continuations` (counted in `drafts` on start logical day only — see C1.6 if overnight draft continuation is desired).
- **Privacy surfaces:** Calendar omits all free text and payload details. Private-entry filtering is deferred to C2/UX7; C1 must **not** introduce payload snippets into Calendar cells or sheets.
- **Unsupported versions / mixed clients:**
  - Old Android client reading new engine response: ignores unknown `"continuations"` key; continues rendering `entries`, `drafts`, `spans`, `stays` without crashing. (Behavior remains start-day-only until Android updates.)
  - New Android client reading old engine response (no `"continuations"` key): defaults to `emptyList()` safely.
  - Unknown future `precision`: if not in the approved continuation eligibility set, omit from `continuations` while keeping existing start-day rendering intact.
- **Restore behavior:** Pure read view; after synthetic backup restore, next `calendar.month` / `calendar.day` call reflects the restored store with zero cached continuation state.

---

### C1.5 · Tests, commands, and manual/device checks

| Test type | Fixture / Scenario | Expected values |
|---|---|---|
| **Failing regression (S9)** | `sleep` exact `2026-03-07T23:00Z`–`2026-03-08T07:00Z`, `tz="UTC"`, `rollover_hour=3` | `day_view(2026-03-07)`: `entries` has `"sleep-s9"`, `continuations == []`. `day_view(2026-03-08)`: `entries == []`, `continuations` has `"sleep-s9"` with `continued_from == "2026-03-07"`. `month(2026, 3)`: total `sleep.manual` sum across month == `1` (not `2`), `2026-03-08.state == "unknown"`. |
| **Positive control (boundary end)** | `sleep` exact `2026-03-07T22:00Z`–`2026-03-08T03:00Z`, `rollover_hour=3`; contrast with end `03:01Z` | At `03:00Z`: `2026-03-08` has `continuations == []`. At `03:01Z`: `2026-03-08` has `continuations == [entry]`. Repeat with `rollover_hour=0` (`00:00Z` vs `00:01Z`). |
| **Ambiguous / precision control** | S1 (`within_30min` `[02:45, 03:15]`), S3 (`within_30min` `[23:00, 07:00]`), S4 (`part_of_day` `[21:00, 05:00]`), S8 (`exact` point `03:00`), `draft` starting `01:30Z` | S8 never continues. `draft` at `01:30Z` appears in `day_view(2026-03-07)["drafts"]` and NOT `2026-03-08`. S1/S3/S4 assert the exact policy chosen in C1.6. |
| **Recovery / lifecycle test** | Edit S9 end to `03:00Z` (shortened) and retract S9; Android `CalendarViewModelTest` old-engine omission + `refresh()` after return | Shortening removes `2026-03-08` continuation immediately on next read; retraction removes from both days. Old response without `"continuations"` parses as `emptyList()` with no crash. Continuation-only day sheet does NOT show `"Nothing logged for this day"`. |
| **DST & multi-day check** | `America/New_York` `2026-03-08T01:30`–`03:30` (local, rollover 3) and a 3-day exact entry spanning `Mar 7–Mar 9` | `logical_day_bounds` yields accurate UTC boundaries; 3-day entry has `entries` count `1` on `Mar 7`, `continuations` with `continued_from="2026-03-07"` on `Mar 8` and `Mar 9`. |

**Exact runnable commands:**
```shell
python -X utf8 -m pytest -q engine/tests/test_calendar_view.py
python -X utf8 -m ruff check engine
python -X utf8 -m ruff format --check engine
git diff --check
# Where JDK 17 + Android SDK + Gradle 8.14.3 are installed:
gradle --no-daemon :app:testDebugUnitTest --tests "app.guna.tracker.calendar.CalendarViewModelTest"
gradle --no-daemon :app:assembleDebug
```

**Manual / device checks (mark pending until run on device):**
- 360 dp light/dark & 320 dp narrow cell with `"↳ Sleep"` + regular marks at 2× font scale: no truncation of critical distinction, ≥48 dp day tap target.
- TalkBack reads `"Sleep continued from 2026-03-07"` distinctly from a new sleep started that day.
- Open `2026-03-08` → tap continued S9 → edit or retract → press Back → confirm `Calendar` refreshes both cells and sheet without losing scroll or month.

---

### C1.6 · Decision owner, status, independence, and concrete counterexample

- **Decision owner & status:** Engine/Calendar maintainer & Product owner (status: **PROPOSED**, not approved).
- **What can proceed independently vs gated:**
  - *Independent once C1 design accepted:* Draft `rollover_hour` fix in `calendar_view._read`, `logical_day_bounds` boundary test suite, and exact-only `continuations` wiring in `calendar_view.py` + `Calendar.kt` / `CalendarScreen.kt`.
  - *Crosses Review A / C boundary:* (1) Whether `within_30min` (S1 straddling `03:00` or S3 `23:00–07:00`) and `part_of_day` (S4 `21:00–05:00`) should emit continuations or only `exact` intervals should (align with Review A2); (2) whether a continuation-only day stays `state: "unknown"` (avoiding double-count in `_report()`) or adds a distinct status; (3) whether `calendar.day` `input_report` should mention continuations; (4) whether `_last_day` for `stays` should also honor `rollover_hour` or stay civil-day per ADR-008 §7.
- **Concrete counterexample for the reviewer:**
  > Suppose a user has `rollover_hour = 3` (`tz = "UTC"`) and records **S1** (`"around 03:00"`, stored as `within_30min` `[2026-03-08T02:45:00Z, 2026-03-08T03:15:00Z]`, `quality = 1`). Under naive half-open overlap (`end > day_start`), S1 would appear on `2026-03-07` **and** as `"Sleep · Continued from 2026-03-07"` on `2026-03-08`, turning an imprecise ±15 min point estimate into an apparent overnight sleep crossing 03:00! Restricting continuations to `precision == "exact"` (or excluding `within_30min` points ≤ 30 min) prevents fabricating an overnight continuation from a point estimate. (Reviewer must also check the opposite case: if S3 `within_30min` `[23:00, 07:00]` IS suppressed from `continuations`, should it show `"around 23:00 to 07:00"` on `2026-03-08`? Decide explicitly before coding.)

---

**Review amendment pending.** See the [independent review](recording-independent-review.md) and [watch correction plan](recording-watch-corrections.md). Replace the proposed any-rated-sleep reload rule below before implementation. A rated nap must never suppress an unrelated pending morning draft. Match by saved action identity when available and retain ambiguous input for review. Resolve the target and saved state for the resumed logical day.

## D1 · Morning standalone default + link-by-choice

### D1.1 · Goal, prerequisites, affected report IDs, existing behavior, and exclusions

- **One goal:** Stop `TodayViewModel.saveMorning()` from **silently auto-attaching** a morning restedness rating to the latest unconfirmed sleep draft ending today. Make **standalone subjective report** the default save (matching `UX4` and `PRD §7`), preserve the subjective-first reveal gate, fix the verified `load()` / `draftLogicalDay` / stale-version bugs on the Morning path, and specify the post-save **"Link to sleep" / "Leave separate"** flow (splitting independent **D1a** from schema-gated **D1b**).
- **Prerequisites:**
  - **H01** (verified, uncommitted) ensures Pulse pairs a night's own rating/wakes only from the winning entry.
  - **H02b + H05a** (gated on **Review A**) are **strongly recommended before shipping D1a** so that on a day with both a Watch/exact sleep night and a standalone Morning report (the S5/S10 scenario), the standalone report remains visible in Pulse's `other_sleep_reports` instead of disappearing from the main Pulse row!
  - **Link-storage ADR (Review B / C)** is required **before D1b** (non-destructive post-save linking/unlinking of a standalone Morning report to a sleep session, because `data/kinds/entry_kinds.json:50-85` currently has **no** link/ref field on `sleep`).
- **Affected research report IDs** (from [recording-research-decisions.md](recording-research-decisions.md)):
  - **S01** (route `D1`): Restedness alone survives. Onset, rest, time in bed, waking, and getting up are separate. Unusual duration alone does not erase a report.
  - **C06a** (route `D1`): Resting awake, dozing, vigilance, sleep, and restoration can differ. One quality rating supplies no sleep interval.
  - **S02** (route `D2`, boundary checked here): Neither wake date nor last sync identifies a session. A split night can have one overall impression without copying scores.
  - **T04a / T04b** (route `D2`, boundary checked here): Separate conflicting source accounts; stale/re-synced revisions cannot silently confirm.
  - **U01b** (route `UX2`): Resume after rollover at the original date.
  - **U06** (route `UX7`): After Undo disappears, private detail still shows what was saved and how to correct it.
  - **Evidence cases:** **S4** (standalone `part_of_day` night rating), **S5 / S10** (exact night + standalone rating), **S6** (night + nap).
- **Verified existing behavior (real bugs and facts in `TodayViewModel.kt` / `TodayScreen.kt`):**
  1. **Silent auto-attach ([TodayViewModel.kt:266-270, 516-575](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt#L266-L270)):** `load()` calls `store.drafts()`, filters `kind == "sleep"` ending on `today`, and picks **`maxByOrNull { it.occurred.end }`** — a single draft, silently dropping any other draft (e.g., night + nap, or two overlapping sources). When the user taps `"Save morning"` — **even without tapping `"Reveal last night"`** — `saveMorning()` calls `store.confirm_draft` (L568) or `store.edit` (L558) to attach `quality` to that draft!
  2. **`morningSavedToday` ignores confirmed watch drafts ([TodayViewModel.kt:215, 244-253](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt#L215)):** `load()` filters `val manual = entries.filter { it.source == "manual" }`. Confirming a Watch draft via `store.confirm_draft` preserves `source = "draft"` (`store.py:809-819`). Therefore, after reload/restart, **`morningSavedToday` is `false`**, `morningDaysLogged` misses it, and the crash-recovery guard at L281–289 **fails to strip `morningQuality`** from a pending draft! *(This bug was masked in [`TodayViewModelTest.kt:277`](../app/src/test/kotlin/app/guna/tracker/today/TodayViewModelTest.kt#L277) because the test omitted `source = "draft"` and defaulted to `"manual"`.)*
  3. **Stale confirmation window ([TodayViewModel.kt:541-575](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt#L541-L575)):** `saveMorning()` re-reads `store.history` at tap time and passes **`latest.version`** (not the version captured when the draft was loaded/reviewed) as `expected_version`. If Health Connect re-synced the draft from v1 to v2 in the background before the user tapped Save, `saveMorning()` silently confirms v2 without showing the change!
  4. **`saveMorning()` ignores `draftLogicalDay` ([TodayViewModel.kt:523](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt#L523)):** Unlike `saveCheckIn()` (which uses `current.draftLogicalDay ?: current.todayLogicalDay` at L628), `saveMorning()` always computes `current.todayLogicalDay.minusDays(1)`. Resuming a pending morning draft across rollover writes it to the wrong night!
  5. **No durable action ID / retry guard on `saveMorning()`:** Clearing happens only on response (`persistActiveDraft(next)` at L619). A lost response after `store.record` leaves `morningQuality` unsaved in scratch, risking duplicate creation on retry. (Full receipt/idempotency belongs to Review B / M02; note as a known limit in D1.)
  6. **Morning UI ([TodayScreen.kt:107-191](../app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt#L107-L191)):** Displays only one `morningSleepDraft` as `"Watch sleep record: ${draft.summary}"` (L178), with `"Reveal last night"` (L187) and `"Save morning"` (L162). No list of multiple candidates, no source origin label, no confirmation state, and no `"Link to sleep"` / `"Leave separate"` action.
  7. **Closed `sleep` payload schema ([data/kinds/entry_kinds.json:50-85](../data/kinds/entry_kinds.json#L50-L85)):** `sleep` permits only `awakenings`, `quality`, `sleep_aid`, `nap`, `wake_bouts`. `store.py:_check_payload` rejects any unknown field via `validate(kind, payload)` (`store.py:504`). There is currently **no** non-destructive reference field from a standalone morning report to a sleep session.
  8. **Test discrepancy ([TodayViewModelTest.kt:387](../app/src/test/kotlin/app/guna/tracker/today/TodayViewModelTest.kt#L387)):** `undoMorningEditRestoresPriorEntryAndManualCreateRetracts` returns a `confirmed = true` entry inside `"store.drafts"`, even though real `store.drafts()` ([store.py:341-350](../engine/src/guna_engine/store/store.py#L341-L350)) only returns `confirmed = 0`.
  9. **Undo behavior ([TodayViewModel.kt:797-853](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt#L797-L853)):** `CREATED` calls `store.retract(entry_id, expected_version)`; `CONFIRMED_DRAFT` and `EDITED` call `store.restore_version(entry_id, to_version, expected_version)` (and `CONFIRMED_DRAFT` resets `watchSleepRevealed = false` at L833–836).
- **Explicit exclusions:**
  - Automatically splitting, relabeling, or transferring already mispaired historical ratings (impossible without intent metadata; see [recording-review-a.md §6](recording-review-a.md#6-already-mispaired-historical-writes)).
  - Source revision history, external deletion reconciliation, and persistent dismissal (**D2**).
  - Medicine dose linking, substance cross-links, and reverse links across midnight (**D2**).
  - Health Connect sync or permission changes.
  - Adding an unreviewed field to `data/kinds/entry_kinds.json` or inventing a `date_only` sleep time shape inside D1a (**Review B**).
  - Changing `TodayViewModel.logHabit` or evening check-in scales (`phase`, `mood`, `energy`).
  - Copying one whole-night restedness rating onto multiple split-night sessions (`UX4`).

---

### D1.2 · Exact files and symbols to inspect or edit

| File | Symbols | Role / Planned D1 change |
|---|---|---|
| [app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt) | `SleepDraftPreview` (L48–52), `SavedActionKind` (L55–59), `SavedPiece` (L62–70), `TodayState` (L72–154), `load` (L199–311), `resumeDraft` (L358–410), `revealWatchSleep` (L451), `saveMorning` (L516–620), `undoSavedPiece` (L797–853) | **D1a edit:** Add `version: Int` and `sourceOrigin: String?` / `confirmed: Boolean` to `SleepDraftPreview` and replace single `morningSleepDraft` with `morningSleepCandidates: List<SleepDraftPreview>` (all sleep drafts ending on logical day, ordered stably — keep `morningSleepDraft` only if needed for compat, or migrate callers together). Change `saveMorning()` to save **standalone** `store.record("sleep", {"quality": quality}, part_of_day night, source="manual")` by default using `targetDay = current.draftLogicalDay ?: current.todayLogicalDay` (`targetDay.minusDays(1)`). Fix `morningSavedToday` / `morningDaysLogged` to recognize confirmed sleep entries (`confirmed && payload["quality"] != null`, regardless of `source == "draft"` vs `"manual"`). **D1b (gated):** Explicit `linkMorningToSleep(morningPiece, candidate)` checking `candidate.version` (captured at review time, **not** re-read silently from `store.history`!). |
| [app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt](../app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt) | `TodaySection` (L52–510), Morning card (L106–191), `SavedPieceRow` (L513–532) | **D1a edit:** Keep subjective-first Reveal gate (`"Reveal last night"`). After reveal or save, list **all** candidates (e.g., `"Received from Health Connect · 2026-03-07 23:00 to 07:00 · Not confirmed"`), never silently choosing the latest. Show `"Link to sleep"` / `"Leave separate"` controls **only** when D1b's link contract is implemented (or show a safe `"Review sleep draft"` route opening `Screen.Detail(candidate.entryId)` in D1a so no control advertises unsupported behavior per `UX1`). |
| [app/src/test/kotlin/app/guna/tracker/today/TodayViewModelTest.kt](../app/src/test/kotlin/app/guna/tracker/today/TodayViewModelTest.kt) | `morningSaveMergesIntoDraftAtomicallyAndRevealsWatchSleep` (L87), `confirmedWatchSleepQualityIsStrippedFromPendingDraftAfterCrash` (L262), `undoMorningConfirmRestoresWatchDraftAndRefreshesMorningCard` (L322), `undoMorningEditRestoresPriorEntryAndManualCreateRetracts` (L387), `savingPhaseOrMorningPreservesOldTodayNoteAndResumingKeepsNewEdits` (L437), `staleDiscardRefusesToEraseConcurrentlyUpdatedDraft` (L469) | **Edit:** Update morning tests so default `saveMorning()` creates a standalone `manual` sleep entry (never calling `store.confirm_draft` without explicit user link choice); add tests for 0 sources, 1 pending draft, night + nap, 2 overlapping sources, stale candidate version refusal, `morningSavedToday` true on reload after confirmed draft (`source="draft", confirmed=true`), `draftLogicalDay` across rollover, pending scratch after restart, and Undo (`CREATED` retracts; `CONFIRMED_DRAFT` / `EDITED` restore prior version). |
| [engine/src/guna_engine/store/store.py](../engine/src/guna_engine/store/store.py) | `drafts` (L341–350), `_check_payload` (L489–525), `record` (L584–625), `edit` (L627–722), `retract` (L746–757), `confirm_draft` (L759–824), `restore_version` (L826–871) | **Inspect (no edit in D1a):** Existing `expected_version` guards on `confirm_draft`, `edit`, `retract`, and `restore_version` already protect atomic transitions. **D1b (gated):** Requires a reviewed ADR for non-destructive morning-to-sleep linking before any `_check_payload` or schema change. |
| [engine/src/guna_engine/bridge.py](../engine/src/guna_engine/bridge.py) | `_record` (L263–285), `_edit` (L288–311), `_retract` (L314–319), `_confirm` (L322–327), `_restore_version` (L330–335) | **Inspect (no edit in D1a).** D1b may require a reviewed atomic attach/link op (e.g., if attaching a standalone report to a draft must retract/link + confirm in one transaction). |
| [app/src/main/kotlin/app/guna/tracker/entry/DraftScratchStore.kt](../app/src/main/kotlin/app/guna/tracker/entry/DraftScratchStore.kt) | `TodayDraft` (L30–57), `UnsavedDraftStore` (L164–197), `PrefsUnsavedDraftStore` | **Inspect (no edit in D1a):** Preserves `logicalDay`, `morningQuality`, `draftId`, and `revision` in non-backed-up prefs. |
| [data/kinds/entry_kinds.json](../data/kinds/entry_kinds.json) | `sleep` definition (L50–85) | **Inspect (no edit in D1a):** Confirms closed 5-field payload; blocks unreviewed link fields in D1b. |
| [app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt](../app/src/main/kotlin/app/guna/tracker/ui/AppScreen.kt) | `TodaySection` wiring (L275–307) | **Inspect (D1a):** Already passes `onEditEntry = { entryId -> nav.open(Screen.Detail(entryId)) }`, reusable for opening any revealed sleep draft candidate directly. |

**Downstream readers to watch:** `baselines.py` (`_sleep_durations_and_quality`, L133–171) — standalone `part_of_day` sleep (`S4`) interacts with H01/H02b as noted in D1.1 prerequisites. `gunas.py` and `hypothesis.py` read `sleep.quality` (note [recording-review-a.md §4](recording-review-a.md#4-additional-audit-findings-outside-h02bh04-core-scope): Hypothesis Lab averages `sleep.quality` across entries ending on the same day). `GunaWidget.syncFromEngine` runs via `onSavedCallback`.

---

### D1.3 · User-visible states and exact example copy (`UX1`, `UX2`, `UX4`)

| State | Screen behavior & exact example copy |
|---|---|
| **Entry point** | `Today` → `"Morning restedness (last night)"` card (initially collapsed to `"Morning restedness"` + `"Rate"` when auto-collapsed, or expanded with `"Hide"`). |
| **Untouched state (before reveal)** | `"How rested do you feel?"`, 1–5 buttons initially unset (`"Not set"`). Secondary button: `"Reveal last night"` (only when `morningSleepCandidates.isNotEmpty()`). Opening or revealing writes nothing and confirms no draft. |
| **Value selected** | Selected rating highlighted (e.g., `4`), primary button `"Save morning"` enabled. Re-tapping `4` clears to `"Not set"`. |
| **Saving** | `"Saving..."`, button disabled to prevent duplicate tap. Rating and any revealed candidates remain visible. |
| **Success (D1a standalone default)** | Card header changes to `"Morning restedness recorded"`. Inline row shows `"Sleep restedness 4/5"`, time `"2026-03-07 21:00 to 05:00"` (or night label per H05b), `"Edit"`, and `"Undo"`. Message: `"Morning restedness saved (4/5). Separate from watch sleep records."` If candidates exist, list each below (e.g., `"Received from Health Connect · 2026-03-07 23:00 to 07:00 · Not confirmed"`) with `"Open"` (D1a) — and once **D1b** ships, `"Link to sleep"` / `"Leave separate"`. |
| **Revealed candidates (2+ / night + nap)** | Never auto-selects one. Each row displays: source (`"Received from Health Connect"` or origin), original local range, optional nap tag if known (`"Marked nap"`), and status (`"Not confirmed"` / `"Confirmed"`). |
| **D1b link confirmation dialog (future, gated)** | `"Attach your 4/5 restedness rating to this sleep? Nothing is copied to other sessions."` Actions: `"Link and confirm"` (if draft), `"Link"` (if confirmed), `"Leave separate"`. |
| **Partial failure / write error** | Keep selected rating in memory and private scratch. Copy: `"Couldn't confirm the save. Try again."` (or `"Could not save morning check: ..."`). No `"Morning restedness recorded"` before durable ack. |
| **Stale retry / concurrent draft change** | If a candidate changed between reveal/review and link/confirm (`conflict`): `"This sleep record changed. Review the latest version before linking."` Refresh candidates, **keep** the standalone morning rating intact (never overwrite or confirm the changed v2 silently). |
| **Back** | Leaving `Today` with an unsaved rating leaves it in private `TodayDraft` scratch (`PrefsUnsavedDraftStore`). No entry is written. |
| **Interruption & return** | On reopen after crash/process death: if unsaved rating exists and morning was NOT saved for that `logicalDay`, offer `"Unsaved draft available"` with `"Resume"` / `"Discard"` and original date (e.g., `"Draft resumed for 2026-03-07."`). If morning WAS already saved (including a confirmed watch draft with `source="draft"`), strip `morningQuality` from the pending draft while keeping any unfinished check-in note. |
| **Undo** | Standalone `CREATED`: calls `store.retract(expected_version)`. Copy: `"Undid Sleep restedness 4/5."` (Pending watch drafts stay unconfirmed and revealed state is unchanged.) D1b `CONFIRMED_DRAFT` / `EDITED`: calls `store.restore_version(to_version, expected_version)`. Copy: `"Undid morning rating. Watch sleep draft restored."` If stale: `"Cannot undo: this entry changed since it was saved."` |

---

### D1.4 · Synthetic before/after payloads, IDs, time semantics, privacy, compatibility, and restore

All scenarios below use `tz = "UTC"`, `rollover_hour = 3`, `now = 2026-03-08T08:00:00Z` (`todayLogicalDay = 2026-03-08`, target night = `2026-03-07`).

#### Scenario 1 — No source
- **Drafts:** `[]`. User picks `quality = 4`, taps `"Save morning"`.
- **Before & After (unchanged write shape):**
  ```json
  {"op":"store.record","args":{"kind":"sleep","payload":{"quality":4},"occurred":{"start":"2026-03-07T21:00:00Z","end":"2026-03-08T05:00:00Z","precision":"part_of_day","tz":"UTC"},"source":"manual","backfilled":false}}
  ```
- **Result:** `"m-sleep-1"` v1 (`source="manual"`, `confirmed=true`).

#### Scenario 2 — 1 pending draft (`"hc-sleep-1"` v1, `2026-03-07T23:00Z–2026-03-08T07:00Z`, `payload={"awakenings":1}`, `source="draft"`, `confirmed=false`)
- **Before (current code):** Silently sends `store.confirm_draft("hc-sleep-1", expected_version=1, payload={"awakenings":1,"quality":4})` — attaches rating AND confirms draft even if user never clicked Reveal! On reload, `morningSavedToday` is **`false`** because `source` is still `"draft"`.
- **After (D1a standalone default):**
  - Sends **only** `store.record` creating standalone `"m-sleep-1"` v1 (`{"quality":4}`, `part_of_day` `[2026-03-07T21:00Z, 2026-03-08T05:00Z]`, `source="manual"`).
  - `"hc-sleep-1"` **remains** v1 (`confirmed=false`, `payload={"awakenings":1}`) — untouched!
  - User can inspect `"hc-sleep-1"` independently via `"Open"`.
  - *(In future **D1b**, an explicit `"Link to sleep"` action uses the reviewed `expected_version=1` and ADR-approved link representation — never copying ratings silently.)*

#### Scenario 3 — Night + later nap (`"hc-night"` v1 `23:00–07:00`, `"hc-nap"` v1 `13:00–14:00`, `payload={"nap":true}`)
- **Before (current code):** `maxByOrNull { it.occurred.end }` picks **`"hc-nap"`** and **silently attaches** the morning restedness rating to the afternoon nap while hiding `"hc-night"`!
- **After (D1a):** Standalone `"m-sleep-1"` v1 saved by default. `morningSleepCandidates` exposes **both** `"hc-night"` and `"hc-nap"` (ordered stably, showing `"Marked nap"` on `"hc-nap"`). Neither is confirmed or rated automatically.

#### Scenario 4 — 2 overlapping sources (`"hc-a"` v1 `23:00–07:00`, `origin="app.synthetic.watchA"`; `"hc-b"` v1 `23:10–07:05`, `origin="app.synthetic.watchB"`)
- **Before (current code):** Picks `"hc-b"` solely because `07:05 > 07:00`, silently discarding `"hc-a"` and confirming `"hc-b"`.
- **After (D1a):** Standalone `"m-sleep-1"` v1 saved. Both `"hc-a"` and `"hc-b"` remain listed with origin, range, and `"Not confirmed"`. No tie-break or priority rule erases the second source (`T04a`, `S02`).

#### Scenario 5 — Stale confirmation (concurrent re-sync from v1 → v2)
- User reveals `"hc-sleep-1"` at **v1** (`23:00–07:00`, `awakenings=1`). Before tap, collector writes **v2** (`23:00–06:15`, `awakenings=3`).
- **Before (current code):** `saveMorning()` calls `store.history`, silently adopts `latest.version = 2`, and confirms v2!
- **After (D1a + D1b contract):** D1a never confirms `"hc-sleep-1"` on `"Save morning"`. When D1b adds explicit link/confirm, it **must** pass `expected_version = 1` (the version displayed to the user), causing the engine to return `ConflictError` (`code="conflict"`). UI refreshes candidates to show v2, leaves standalone `"m-sleep-1"` saved, and asks the user to review v2 before linking.

#### Scenario 6 — Pending scratch after restart (rollover crossed)
- At `2026-03-08T01:00Z` (logical day `2026-03-07`), user picks `morningQuality = 3` and writes `noteText = "Woke thirsty"`. Process dies.
- Reopens at `2026-03-08T09:00Z` (`todayLogicalDay = 2026-03-08`). User taps `"Resume"`.
- **Before (current code):** `draftLogicalDay` is set to `2026-03-07`, `saveCheckIn()` targets `2026-03-07`, **but `saveMorning()` ignores `draftLogicalDay`** and writes for `2026-03-08.minusDays(1) = 2026-03-07` — wait: if resumed on `2026-03-09`, it would wrongly write for `2026-03-08` instead of `2026-03-06`! And if `morningSaved` was true via a confirmed watch draft (`source="draft"`), `load()` failed to strip `morningQuality`.
- **After (D1a):** `saveMorning()` computes `targetDay = current.draftLogicalDay ?: current.todayLogicalDay` and writes night `targetDay.minusDays(1)`. And `load()` checks `confirmed && kind == "sleep" && payload["quality"] != null` (not just `source == "manual"`), so an already-confirmed watch draft properly sets `morningSavedToday = true` and strips `morningQuality` from pending scratch while keeping `noteText = "Woke thirsty"`.

#### Scenario 7 — Undo
- **D1a standalone (`CREATED`):** `undoSavedPiece(m-sleep-1 v1)` calls `store.retract(entry_id="m-sleep-1", expected_version=1)`. Watch drafts stay untouched (`confirmed=false`); `watchSleepRevealed` stays as the user left it.
- **D1b linked/confirmed (`CONFIRMED_DRAFT` / `EDITED`):** `undoSavedPiece` calls `store.restore_version(entry_id="hc-sleep-1", to_version=1, expected_version=2)` (re-opening the unconfirmed draft with its original wake info and `source_origin`). A repeat Undo fails cleanly with `"conflict"`.
- **Post-Undo detail recovery (`U06`):** After leaving `Today`, both entries remain accessible from `Calendar` / `Detail` history.

- **Field omissions:** Standalone `sleep` omits `awakenings`, `sleep_aid`, `nap`, and `wake_bouts` (none fabricated). No bed/wake instants implied beyond the `part_of_day` night envelope (`21:00–05:00`).
- **Time meaning:** `part_of_day` (`NIGHT`) means *"restedness reported for that night"*, **never** *"continuously asleep 21:00–05:00"*. (Aligns with `H02a` / `H04` / `H05b`.)
- **Eligibility per consumer:** Under H02b–H04, standalone `part_of_day` sleep is excluded from Pulse hours, Regularity, Night HR, HR tags, and phone wake comparisons; it remains visible in `other_sleep_reports` (H02b+H05a), diary detail, and Calendar.
- **Privacy surfaces:** `TodayDraft` scratch stays in private non-backed-up `SharedPreferences`. No watch draft details appear on public surfaces or widgets before reveal/confirmation.
- **Unsupported versions:** No new bridge op or schema version in D1a. D1b requires a reviewed ADR before adding any link field/op (old builds must not drop link metadata or misread a new version).
- **Restore behavior:** Standalone entries and drafts restore normally from SQLite backup; pending `TodayDraft` scratch is outside backup/export (documented in `UX7`).

---

### D1.5 · Tests, commands, and manual/device checks

| Test type | Fixture / Scenario | Expected values |
|---|---|---|
| **Failing regression (silent auto-attach)** | 1 pending draft `"hc-sleep-1"` (`source="draft"`, `confirmed=false`), user picks `quality=4` and calls `saveMorning()` without revealing/linking | Current code calls `store.confirm_draft`. D1a calls `store.record` (`kind="sleep"`, `payload={"quality":4}`, `source="manual"`, `precision="part_of_day"`), **zero** calls to `store.confirm_draft` or `store.edit`; `"hc-sleep-1"` remains in `morningSleepCandidates`. |
| **Positive control (no source)** | Empty `store.drafts()`, user picks `quality=4` and saves | Single `store.record` call with `payload={"quality":4}`, `morningSaved=true`, `hasCheckInToday=false`. |
| **Ambiguous cases (night + nap; 2 overlapping sources)** | `store.drafts()` returns `[hc-night (23:00–07:00), hc-nap (13:00–14:00, nap=true)]` and separately `[hc-a (23:00–07:00), hc-b (23:10–07:05)]` | Both items appear in `morningSleepCandidates` (neither dropped); `saveMorning()` saves standalone and confirms neither. |
| **Reload bug regression (`source="draft"` confirmed)** | `store.current()` contains `"hc-sleep-1"` (`source="draft"`, `confirmed=true`, `payload={"quality":4}`) + pending `TodayDraft(logicalDay="2026-03-08", morningQuality=4, noteText="Keep")` | `load()` sets `morningSaved=true`, strips `morningQuality` from pending draft, keeps `noteText="Keep"`, and prevents duplicate `store.record` on `saveMorning()`. |
| **Rollover scratch & stale draft tests** | Resume pending draft from `2026-03-06` when `today=2026-03-08`, call `saveMorning()`; separately, D1b stale-version test where candidate changed v1→v2 before link | Standalone save writes night of `2026-03-05` (`draftLogicalDay.minusDays(1)`), not `2026-03-07`. D1b link sends `expected_version=1` (reviewed version), fails on conflict, refreshes candidate to v2, and keeps standalone rating intact. |
| **Recovery / Undo tests** | Undo standalone `CREATED`; undo D1b `CONFIRMED_DRAFT` / `EDITED` | `CREATED` calls `store.retract(expected_version=1)`, leaves `watchSleepRevealed` and drafts untouched. `CONFIRMED_DRAFT` calls `store.restore_version(to_version=1, expected_version=2)`. Repeat Undo hits conflict cleanly. |

**Exact runnable commands:**
```shell
# Where JDK 17 + Android SDK + Gradle 8.14.3 are installed:
gradle --no-daemon :app:testDebugUnitTest --tests "app.guna.tracker.today.TodayViewModelTest"
gradle --no-daemon :app:assembleDebug
# Engine sanity check (confirm existing store guards & baselines):
python -X utf8 -m pytest -q engine/tests/test_baselines.py engine/tests/test_store.py
```

**Manual / device checks (mark pending until run on device):**
- Open `Today` with 1 Watch draft present: confirm the rating buttons sit above `"Reveal last night"` and saving does **not** confirm the draft in `More → Drafts`.
- Open `Today` with 2 overlapping drafts (synthetic debug store) at 360 dp & 2× text: confirm both candidates wrap cleanly, show origin and `"Not confirmed"`, and tap target ≥48 dp.
- Kill app with unsaved `morningQuality` before rollover, reopen after rollover: confirm `"Unsaved draft available"` restores the original date.
- TalkBack traversal: unset state announces `"Not set"`, Reveal announces candidate details, and Undo is reachable after save.

---

### D1.6 · Decision owner, status, independence, and concrete counterexample

- **Decision owner & status:** Product owner & Architecture reviewer (status: **PROPOSED**, not approved).
- **What can proceed independently vs gated:**
  - *Independent once D1a behavior is approved (split recommended):* **D1a** — default `saveMorning()` to standalone `manual` save, surface all `morningSleepCandidates` (with `"Open"` to `Screen.Detail`), fix `morningSavedToday` / `morningDaysLogged` for `source="draft", confirmed=true`, and fix `draftLogicalDay` in `saveMorning()`. (Wait for **H02b + H05a** before *releasing* D1a so S5/S10 standalone ratings remain visible on Pulse.)
  - *Crosses Review B / C & ADR boundary (blocked until ADR approved):* **D1b** — post-save `"Link to sleep"` / `"Leave separate"` persisted across restarts, because `sleep` has no link/ref field in `entry_kinds.json` and linking a standalone rating to an unconfirmed draft raises an atomicity/identity question (confirm+merge vs separate linked entry vs retract-on-merge). Also **durable action-ID retry** on `saveMorning()` belongs to Review B / M02.
- **Concrete counterexample for the reviewer:**
  > Suppose Health Connect delivers a **night** (`"hc-night"`, `2026-03-07T23:00Z–2026-03-08T07:00Z`, `confirmed=false`) and an **afternoon nap** (`"hc-nap"`, `2026-03-08T13:00Z–14:00Z`, `nap=true`, `confirmed=false`). Before the user taps `"Reveal last night"`, they rate `"Morning restedness"` as `4/5` and tap `"Save morning"`. In **current** [`TodayViewModel.kt:266-269, 568`](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt#L266-L269), `maxByOrNull { it.occurred.end }` picks **`"hc-nap"`**, silently attaches `4/5` to the nap, **confirms the nap**, leaves `"hc-night"` unconfirmed/unrated — and then on app restart, `load()` line 215 filters `source == "manual"` so `morningSavedToday` flips back to **`false`**, inviting the user to rate the same morning a second time! Changing `saveMorning()` to standalone default + fixing `source == "draft"` recognition eliminates both silent mispairing and the duplicate-prompt bug immediately, even before D1b's link ADR is settled.
