# ADR-008: Spans of days: stretches, period summaries and the calendar

- Status: accepted
- Date: 2026-12-14
- Issues: #312 (stretches), #307 (period summaries), #313 (calendar)
- Amends: hard rule 4 in `CLAUDE.md` (a fourth precision, approved by Gaurav on 13 Dec 2026 in #307), ADR-001 §1 (store schema), ADR-003 §3 (coverage)

## Context

Every entry today is one event: a time with the precision `exact`, `within_30min` or `part_of_day`. Two things he asked for don't fit:

- **Stretches** (#312): "this held over these days", such as a few weeks with the AC on at night, or a context note such as guests staying. He shouldn't have to log each day.
- **Period summaries** (#307): back-fill as people remember it: "over these days, about 20 to 30 minutes of walking a day, a couple of days off".

The two are one idea with two modes, and they need one representation (#312 asks for that). A multi-day `stay` is different: it is already an interval kind with a real start and end, and it needs no new precision. Its build issue goes first and doesn't wait for the rest.

## Decisions

### 1. A fourth precision: `day_span`

- `precision = "day_span"`: the entry covers whole local days in its `tz`. `occurred_start` is local midnight at the start of the first day; `occurred_end` is local midnight at the start of the day after the last day. The span is half-open, `[start, end)`. Both are stored in UTC like every other time.
- The store refuses a `day_span` entry when:
  - either end is not local midnight in `tz`;
  - it covers fewer than 1 day or more than 92 days (a longer one is entered as several);
  - its kind doesn't allow spans (§3);
  - its payload has no valid `span` object (§2).
- `logged_at` is set as always and never edited. Edits make new versions: to end a span early, to extend it, or to drop one day (hard rule 4). Spans can be added for any past dates at any time.
- **Every span has an end date.** Nothing is open-ended. After its end it lapses: the following days are unknown, as any unlogged day is (ADR-003). Nothing prompts him to extend it (hard rule 3).
- How far ahead the end may be: a `holds` span may end up to 30 days after today (he's in a stretch now and says how long it will last). A `typical` span is back-fill, so it may not end after today. Estimators read nothing from future days. A day becomes readable only when it arrives.

### 2. The `span` object: one representation, two modes

A `day_span` entry is an entry of an existing kind. Its payload holds that kind's usual fields (validated as usual) plus a reserved `span` object:

| Field | Type | Meaning |
| --- | --- | --- |
| `mode` | `holds` or `typical` | `holds`: the payload's fields held on each day of the span (a stretch). `typical`: on a day that wasn't off, the amount was about `low`–`high` (a summary). |
| `low`, `high` | number ≥ 0, `low` ≤ `high` | Only for `typical`: the per-day amount range, in the unit of the kind's amount field (§3). Both or neither. Neither means "it happened, amount unknown". |
| `days_off` | int ≥ 0 | Only for `typical`, optional: how many days of the span it didn't happen. Missing is unknown, never 0. |
| `except_days` | list of `YYYY-MM-DD` | Optional: days inside the span that the span does not speak for ("not this day"). Unique, sorted and inside the span. |
| `confidence` | `sure` or `rough` | Optional, as he states it. |

- `span` is allowed only when the precision is `day_span`, and `day_span` requires it. The store checks both ways.
- A span is what he **stated**. It is never turned into a set of exact events, and it never forward-fills into the days after it (ADR-003 §3).

### 3. Which kinds can be spanned

Declared in the kinds catalogue by a new key, `span_modes`, with `span_amount_field` naming the field that `low`/`high` measure:

| Kind | `span_modes` | `span_amount_field` |
| --- | --- | --- |
| `ac_fan` | `holds` | none |
| `note` | `holds` | none (a context note across days: travel, guests, illness, exams) |
| `fresh_air` | `typical` | `minutes` |
| `exercise` | `typical` | `minutes` |
| `food` | `typical` | none (an item he had on most days, amount unknown) |
| `substance` | `typical` | `amount` (with the payload's `unit`) |
| `measure_log` | `typical` | `amount` |

Never spannable, because a safety gate or the phase model reads them, or because they are momentary signs: `medicine_dose`, `sleep`, `phase_rating`, `mood_moment`, `low_signs`, `body_signs`, `cravings`, `mind`, `libido`, `bowel`, `food_after`, `season_mark`, `laughing`, `sexual_activity`. This list is the guard in #312's spec: a span is never inferred for medicine doses or for anything a safety gate reads as known. `stay` keeps its own interval path (§7). Adding a kind here needs an ADR amendment.

### 4. Single entries override a span for their day

- On a day inside a span, any confirmed single entry of the same kind replaces the span for that whole day. For a `typical` span, the day's value is the single entries' total. For a `holds` span, the day takes the single entry's fields. A date-only meal ([ADR-014](014-sparse-meals-and-time-shapes.md)) overrides a span on its chosen local date.
- A day in `except_days` is a day the span says nothing about. It is unknown unless single entries cover it.
- When two spans of the same kind overlap on a day, the one with the newest `occurred_start` speaks for that day, as stays already work (`habituation.place`). The calendar shows the overlap (§8).

### 5. How estimators read a span

`StoreView.current()` leaves out `day_span` entries unless it is called with `include_spans=True`, so no existing reader ever sees a span as an event. A new standard-library module, `guna_engine.spans`, is the only general reader (with coverage and the calendar). It returns **day values**, never events:

- `holds` day: `{"date", "kind", "fields": {...}, "basis": "span", "entry_id", "version"}`.
- `typical` day: `{"date", "kind", "p_on", "low", "high", "basis": "span", ...}`. `p_on` is `1 - days_off / n_days` when `days_off` is known, else unknown (`null`). `low`/`high` are null when not given.
- Days a single entry overrides come back with `basis: "entries"` and are computed from those entries.

Rules for everything that consumes them:

- **Day-scale consumers** (daily totals, day-level habituation, weekly regularity, monthly learning) may use span days. They list them in the input report as `{"signal": kind, "sources": ["span"], ...}`. The method's `confidence` treats a span day as at most half as informative as a day of single entries: weight `SPAN_WEIGHT = 0.5`, a fixed constant that changes only by ADR.
- **Anything that needs a time of day ignores span days.** That covers fade curves and fade-time fits (ADR-005 §5), lags under a day, sitting and incompatibility checks, randomised comparison analysis (ADR-004 §2) and night or morning windows. It lists them in `missing` with reason `span_no_time`.
- **Safety gates never read spans** (ADR-003 §5). No spannable kind is one a gate reads (§3). If one ever became so, the gate would still treat span days as unknown.
- **Learning (ADR-006):** exposures from span days enter only day-scale models, at `SPAN_WEIGHT`, with `from_span: true` on the exposure. They never count toward an exposure's dose-response or fade fitting. A claim whose only evidence for a period comes from spans reports `basis: "span"` for it in its evidence.
- **Coverage (ADR-003 §3):** a day covered by a span is `known` with `precision: "day_span"`. `covered_fraction` counts it, and the input report shows the source as `span`. A day in `except_days` is `not_logged`.

### 6. Storage: schema version 10

- SQLite can't change a `CHECK` in place. Migration 10 rebuilds `entry_versions` inside one transaction:
  1. create `entry_versions_v10` with the same columns, with `'day_span'` added to the `precision` check;
  2. copy every row, keeping `row_id`;
  3. drop the old table, rename the new one;
  4. recreate the three indexes and the no-update and no-delete triggers exactly as before.
- No existing row changes meaning. A test runs migration 10 on a v9 database with synthetic rows of every precision and source. It checks that each row is unchanged and that the append-only triggers still fire.
- Backups and exports carry `precision` as text already. Their readers (`backup.py`, `export.py`, `tools/decrypt_*.py`) must accept `day_span`, which a test checks. The backup format version doesn't change.

### 7. Multi-day `stay` (first build, no new precision)

`stay` is an interval kind. A multi-day stay is entered as a start date and an end date, each with an optional part of day: arrival and departure. It is stored with precision `part_of_day`, from the start of the arrival part (or local midnight) to the end of the departure part (or the next local midnight). The engine already accepts this: `part_of_day` with an explicit range has no length limit, and `habituation.place` reads any range. The end date may be up to 30 days ahead (§1). The start may not be in the future. This is app-only work.

### 8. The calendar (#313)

- **Engine op `calendar.month {year, month, tz}`.** For each local day of the month it returns:
  - `entries`: counts by kind, split by provenance: `manual`, `confirmed_draft` (a draft or passive record he confirmed), `passive`, `import`;
  - `drafts`: the count of unconfirmed drafts, kept separate because they count for nothing;
  - `spans`: each span covering the day, with `entry_id`, `kind`, `mode`, first and last date, and whether this day is in `except_days` or overridden;
  - `stays`: each stay covering the day;
  - `state`: `logged` when there is at least one confirmed entry or span day, else `unknown`. Never "none" and never 0 (ADR-003).

  Passive measurement kinds (heart rate, steps, screen sessions, ...) are summarised as one `passive_signals` count, so they don't flood the day.
- **Engine op `calendar.day {date, tz}`.** Lists that day's entries (latest live versions, with provenance and whether they're confirmed) and the spans and stays covering it.
- **App: a Calendar screen.** A month grid. Spans and stays show as bars across their days, single entries as marks, and an unknown day as plainly empty with no "0". Tapping a day opens it:
  - add an entry for that day;
  - open an entry to edit it;
  - end or shorten a span (a new version with an earlier end);
  - mark "not this day" (a new version that adds the date to `except_days`).
- Read and edit only. No reminders, no streaks, no "you missed a day" (hard rule 3).

## Consequences

- `CLAUDE.md` hard rule 4 names the fourth precision.
- Build issues, in order:
  1. app: multi-day `stay` dates (§7), no dependencies;
  2. engine: schema v10 and `day_span` in the store, kinds catalogue `span_modes`, `span` validation, bridge (§1–3, §6);
  3. engine: `spans.py` day values and coverage (§4–5);
  4. engine: learning and exposures read span days at `SPAN_WEIGHT` and skip them for timed work (§5);
  5. app: enter and edit a span for the kinds in §3;
  6. engine: `calendar.month` and `calendar.day` (§8);
  7. app: the Calendar screen (§8).
- Issues 2 and 4 touch the store and learning, so they get Opus review.

## Rejected

- **Expanding a span into one event per day.** It invents exact events and times, and the learning would count a remembered week as seven observed days.
- **A separate span table.** It would split the two-clocks and versioning path. A span is an entry with a coarser time.
- **Open-ended stretches ("until further notice").** They would forward-fill silently (ADR-003). Every span ends, and he extends it by an edit.
- **Spans for gate-read kinds** (sleep, medicine, phase, mood). A remembered "slept fine that week" must never make the G1 watch read short sleep as ruled out.
