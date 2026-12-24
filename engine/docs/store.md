# Event store

Module `guna_engine.store` (standard library only; ADR-001 §1, §5). Implements hard rule 4: two clocks and an editable past.

## Table `entry_versions`

One row per version of an entry. Rows are never updated or deleted: triggers abort any `UPDATE` or `DELETE`, and the engine code issues only `INSERT` and `SELECT`.

| Column | Meaning |
| --- | --- |
| `entry_id` | Stable id of the entry (hex uuid), shared by all its versions |
| `version` | 1, 2, 3 ... per entry; `(entry_id, version)` is unique |
| `kind` | Entry kind, for example `food` or `mood` |
| `payload` | JSON object |
| `occurred_start`, `occurred_end` | When it happened, as a UTC range (equal for `exact`). For a `date_only` row this is only the half-open lookup envelope `[day start, next day start)`, never a time |
| `time_shape` | `instant` (default; timed), `date_only` (ADR-014 Phase 2, v15) or `unknown_time` (reserved, not writable yet) |
| `time_meta` | Null for `instant`; for `date_only`, canonical JSON `{basis, local_date, rollover_hour (logical_day only), tz}` |
| `precision` | `exact`, `within_30min` (span at most 30 minutes), `part_of_day` or `day_span` (a stretch or period summary of whole local days, ADR-008) |
| `tz` | IANA zone the phone was in when logged |
| `logged_at` | UTC time the store wrote this version (from the injected clock; never edited) |
| `supersedes` | Version number this one replaces, or null for version 1 |
| `retracted` | 1 on a retraction version |
| `source` | `manual`, `passive`, `draft` or `import` |
| `confirmed` | 0 for an unconfirmed draft; drafts count for nothing until confirmed |
| `backfilled` | 1 for imported history (trains the state model only) |
| `external_ref` | Nullable, for example `hc:sleep:<id>`; at most one live entry per ref |
| `source_modified_at` | (schema 3) The source record's last-modified time, set only on versions a collector wrote; null once he edits, confirms or retracts |

Instants are stored as `YYYY-MM-DDTHH:MM:SS.ffffffZ` so text order is time order. The database runs in WAL mode; the schema version is `PRAGMA user_version`, with forward-only migrations in `store/schema.py`. A database from a newer engine is refused.

## Table `profile_items` (schema 2)

Personal-pack items (ADR-001 §6). Append-only like `entry_versions`, with the same triggers. Columns: `section` (`medicines`, `phase_history`, `dishes`), `item_id`, `version` (1, 2, 3 ... per section and id), `data` (the item as JSON), `logged_at` (shares the monotonic clock with entries), `retracted` (always 0 for now). Medicines are profile data only: nothing changes, skips or retimes a medicine (G3).

Import (`guna_engine.pack`) validates the whole pack against `personal_pack.schema.json`, also refusing repeated ids in a section and a phase row that ends before it starts, then writes in one transaction. Identical data is unchanged; different data is a new version; items missing from a later pack stay.

Each phase-history row is also an entry: kind `phase_rating`, `source=import`, `backfilled=1`, `external_ref=pack:phase:<id>`, precision `part_of_day`. Pack dates have no zone, so they are read as UTC calendar days (`tz=Etc/UTC`), from 00:00 on `start` to the last microsecond of `end` (or of `start` if `end` is absent). The entry gets a new version only when a re-import changes the row's `phase`, `start` or `end`, so a note-only change doesn't overwrite a correction made in the app. `confidence` and `note` live in the profile item.

## Table `heartbeats` (schema 4)

Signs of life from the app, so coverage can tell "app not running" and "source off" from "no data" (ADR-003 §3). Not entries. Append-only, with the same triggers. Columns: `what` (`collector` or `app_open`), `at` (the phone's time of the beat), `signals` (JSON `{<signal>: "ok"|"no_permission"|"no_sensor"|"no_source"|"error"}` for a collector run, else null). Signal names are the entry kinds they feed.

## API (`Store`)

- `heartbeat(what, at, signals=None)`, `heartbeats(start, end)`: append and list heartbeats.
- `transaction()`, `put_profile_item(section, item_id, data)`: profile writes; see above.
- `profile_items(section)`, `profile_history(section, item_id)`: profile reads, on `Store` and on `as_of` views.
- `record(kind, payload, occurred, precision, source, tz, external_ref=None, backfilled=False)`: version 1. `occurred` is a datetime (a point for `exact`, centred +/- 15 minutes for `within_30min`) or a `(start, end)` tuple (required for `part_of_day`). A `draft` source starts unconfirmed.
- `edit(entry_id, changes)`: new version; `changes` may hold `payload` (replaces it), `occurred`, `precision`, `tz`.
- `current(..., include_date_only=False)`: latest confirmed, non-retracted versions. Date-only meals are included only when `include_date_only` is true (ADR-014 Phase 2); timed readers keep the default. Phase 2 details are in ADR-014 under "Phase 2 as built".

### Day spans (ADR-008, schema v10)

A `day_span` entry is a stretch (`holds`: something that held every day, such as a fan at night) or a period summary (`typical`: a typical day, with an optional `low`–`high` amount and `days_off`). Its range runs from local midnight to local midnight in its `tz` and covers 1 to 92 days. Only kinds with `span_modes` in the catalogue take one (`ac_fan` and `note` hold; `fresh_air`, `exercise`, `food`, `substance` and `measure_log` are typical). The payload carries the kind's own fields plus a reserved `span` object: `{mode, low?, high?, days_off?, except_days?, confidence?}` (`kinds.validate_span`). A `holds` span may end up to 30 days after the day it is logged; a `typical` span may not end after it. A span on any other precision is refused. Refusals raise `SpanError` with `field` `occurred`, `precision` or `span`.

`current()` leaves `day_span` entries out unless it is called with `include_spans=True`, so no reader takes a span for an event. Edits make new versions, as for any entry (hard rule 4). Schema v10 rebuilt `entry_versions` to allow the new precision; every row, index and append-only trigger is unchanged.
- `retract(entry_id)`: new version with `retracted=1`. A retracted entry cannot be edited, so its `external_ref` can be reused.
- `confirm_draft(entry_id)`: new version with `confirmed=1` (source stays `draft`).
- `current(kind=None, start=None, end=None, *, include_spans=False)`: latest non-retracted, confirmed version of each entry whose occurred range overlaps `[start, end]`, ordered by occurred start then id. `day_span` entries only with `include_spans=True`.
- `drafts()`: latest unconfirmed, non-retracted drafts.
- `history(entry_id)`: all versions, oldest first.
- `live_by_external_ref(ref)`: the latest version of the live entry with that ref (drafts included), or `None`. Collectors use it to version or retract an entry when its source record changes or disappears.
- `record_passive(kind, payload, occurred, external_ref, modified_at, tz, source="passive")`: mirrors one source record. `added` for a ref never seen; `updated` (new version) if the record is newer and its payload or time differs; otherwise `unchanged`, including any ref he edited, confirmed or dismissed. Precision is `exact`, and for `passive` and `draft` entries an exact time may be a range (a sensed interval). Passive kinds (`kinds.PASSIVE_KINDS`): `steps` {count}, `heart_rate` {bpm_min, bpm_avg, bpm_max}, `hrv` {rmssd_ms}, `skin_temp_delta` {celsius}, `spo2` {percent}, and the phone signals `screen_session` {seconds}, `app_use_day` {total_minutes, by_category, covered_minutes}, `media_minutes_day` {minutes, covered_minutes}, `barometer` {hpa}, `calendar_day` {events, busy_minutes, covered_minutes}, `calls_day` {calls, minutes, covered_minutes}. A day total covers one local calendar day (midnight to midnight, as UTC instants), has ref `phone:<kind>:<yyyy-mm-dd>` and carries `covered_minutes`, so a partly seen day is never read as a full one. A missing signal writes nothing.
- `retract_external(external_ref, keep=())`: retracts the ref and its `<ref>:<part>` entries (a record split into 15-minute buckets). Confirmed drafts stay.
- `draft_duplicates()`, `merge_draft(draft_id, entry_id)`: ADR-003 §7.
- `as_of(logged_before)`: a read-only `StoreView` with the same `current`, `drafts`, `history`, `live_by_external_ref`, `profile_items` and `profile_history`, seeing only versions with `logged_at <= logged_before`. Used for frozen decision records.
- `earliest_change_since(logged_after)`: the earliest occurred time touched by any confirmed version logged after that moment, counting both a version's own start and the start of the version it replaced (so moving an entry marks its old time too). Medicine profile versions logged after the moment count too: each touches 00:00 UTC of its `started` date (the earlier of the new and replaced version's), or, if either existing version has none (it may have applied to all time), the earliest `occurred_start` of any entry in the store. `phase_history` and `dishes` profile changes don't count (phase rows arrive as `phase_rating` entries; dishes are lookup data). Returns `None` if nothing changed. It drives recomputation.

`record` and `edit` check the payload against `data/kinds/entry_kinds.json` (`guna_engine.kinds`) and raise `PayloadError(field, message)`, a `ValueError`; an `entry_ref` must name an existing entry. `source="passive"` and kinds in `kinds.PASSIVE_KINDS` are not checked. A kind's `manual` entry in the catalogue (`optional`, `min_fields`) lists what a `manual` entry of his may leave out when he doesn't know it, such as the effort of a walk; drafts, imports and merges stay strict. Readers treat what is left out as unknown (ADR-003), so an exercise without effort and a fan that ran on and off are reported as missing amounts, not given one.

Errors: `NotFoundError`, `ConflictError` (both `StoreError`), and `ValueError` for bad arguments. The bridge (#17) maps them to `not_found`, `conflict` and `invalid_args`.

The clock is injected: `Store(path, clock=callable)` where the callable returns an aware datetime. `logged_at` never goes backwards: if the clock reads at or before the last `logged_at` written (a phone clock set back), the store uses that last value plus one microsecond.

### Wake bouts (ADR-009 §3)

`sleep` has an optional `wake_bouts` field of type `interval_list`: up to 40 items (the
field's `max_items`) of exactly `{start, end, from}`. `start` and `end` are ISO-8601 UTC
times ending in `Z`, `start < end`, `from` is `phone`, `health_connect` or `manual`, and the
items are sorted by `start` without overlap (touching is fine). An empty list means the bouts
were looked for and none were found. `kinds.validate` checks the shape. `record` and `edit`
also refuse a bout outside the entry's `[occurred_start, occurred_end]`, including after an
edit that only moves the sleep (`PayloadError`, field `wake_bouts`; the bridge returns
`invalid_args` with `detail.field`). No schema change: the bouts live in the version's
payload, so each edit keeps the bouts it had.

`sleep_bouts.sleep_awakenings(entry)` gives `awakenings` if he entered it, else the number of
bouts, else `None` (unknown). `awakenings` itself is unchanged.

### Dates and entry_ref kinds (ADR-010 §1, §4)

- Field type `date`: exactly `YYYY-MM-DD`, a real calendar date (`kinds.parse_date`).
  Optional spec keys `min_days_after` and `max_days_after` (ints) bound it against the
  entry's local occurred date in its own `tz`. The store checks them on `record` and on every
  `edit`, including one that only moves the entry. `validate()` checks only the shape.
- `entry_ref` fields can carry `ref_kinds`, a list of kind ids. The store then also refuses a
  target of another kind, or one whose latest version is retracted. Without `ref_kinds`, any
  existing entry is accepted, as before.
- `kinds.field_spec(kind, name)` returns a field's catalogue spec, or `None`.

Both refusals are `PayloadError`s naming the field; the bridge returns `invalid_args` with
`detail.field`.
