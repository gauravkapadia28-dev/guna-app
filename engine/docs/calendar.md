# Calendar views

Module `guna_engine.calendar_view` (standard library only). It answers `calendar.month` and `calendar.day` (`bridge.md`) for the calendar screen (ADR-008 §8, #313). It only reads the store.

## A day

Days are local days in the `tz` the app passes.

- **Single entries** (`entries`): confirmed, non-retracted entries that are not `day_span`, counted on the local day they start (for a date-only meal, its `local_date`, ADR-014 Phase 2), by kind and provenance:
  - `manual`: `source == "manual"`;
  - `confirmed_draft`: `source` is `draft` or `passive`, confirmed, and the kind is in the entry-kinds catalogue (a Health Connect sleep he confirmed);
  - `import`: `source == "import"`;
  - `passive`: anything else.

  Kinds in `kinds.PASSIVE_KINDS` (heart-rate buckets, steps, phone signals) are left out of `entries` and counted together as `passive_signals`. Stays are left out too: they show as bars.
- **Continuations** (`continuations`): confirmed, non-retracted, non-stay, non-passive `instant` entries (a date-only meal is never a continuation) with `precision == "exact"` and `occurred_end > occurred_start` that start on an earlier logical day and overlap the day (half-open `[occurred_start, occurred_end)` under the configured `rollover_hour`). Each item includes `continued_from` (the start logical day) and `occurred.tz`, sorted by `(occurred_start, entry_id)`. Imprecise intervals (`within_30min`, `part_of_day`), zero-length points, `day_span` entries, passive kinds, and unconfirmed drafts never create continuations. Continuations do not increment `entries` counts.
- **Drafts** (`drafts`): unconfirmed drafts that start on that logical day (using the configured `rollover_hour`). In `calendar.month` a count; in `calendar.day` the entries.
- **Spans** (`spans`): every `day_span` entry covering the day, with its `mode`, `first` and `last` day (in the span's own zone), `excepted` (the day is in `except_days`) and `overridden` (a single entry of the same kind starts that day).
- **Stays** (`stays`): every `stay` covering any part of the logical day (using the configured `rollover_hour`), with `land`, `first` and `last`. A stay ending at the day rollover boundary ends the day before.

## State

`logged` when a single entry, a stay or a span day that is not excepted covers the day; otherwise `unknown`. Drafts, passive signals, and continuations alone leave a day `unknown`: drafts and passive signals count for nothing until confirmed (hard rule 3), and continuations avoid double-counting an occurrence in coverage. Nothing counts missing days or streaks, and an unknown day is never "none" or 0 (ADR-003).

## Input report

The month's report lists `entries` as used (with the provenances seen and the share of logged days) and the unknown days as `not_logged` hours; a month with nothing logged has basis `prior`.
