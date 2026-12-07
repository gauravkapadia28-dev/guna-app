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
| `occurred_start`, `occurred_end` | When it happened, as a UTC range (equal for `exact`) |
| `precision` | `exact`, `within_30min` (span at most 30 minutes) or `part_of_day` |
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

## API (`Store`)

- `transaction()`, `put_profile_item(section, item_id, data)`, `profile_items(section)`, `profile_history(section, item_id)`: profile storage; see above.
- `record(kind, payload, occurred, precision, source, tz, external_ref=None, backfilled=False)`: version 1. `occurred` is a datetime (a point for `exact`, centred +/- 15 minutes for `within_30min`) or a `(start, end)` tuple (required for `part_of_day`). A `draft` source starts unconfirmed.
- `edit(entry_id, changes)`: new version; `changes` may hold `payload` (replaces it), `occurred`, `precision`, `tz`.
- `retract(entry_id)`: new version with `retracted=1`. A retracted entry cannot be edited, so its `external_ref` can be reused.
- `confirm_draft(entry_id)`: new version with `confirmed=1` (source stays `draft`).
- `current(kind=None, start=None, end=None)`: latest non-retracted, confirmed version of each entry whose occurred range overlaps `[start, end]`, ordered by occurred start then id.
- `drafts()`: latest unconfirmed, non-retracted drafts.
- `history(entry_id)`: all versions, oldest first.
- `live_by_external_ref(ref)`: the latest version of the live entry with that ref (drafts included), or `None`. Collectors use it to version or retract an entry when its source record changes or disappears.
- `record_passive(kind, payload, occurred, external_ref, modified_at, tz, source="passive")`: mirrors one source record. `added` for a ref never seen; `updated` (new version) if the record is newer and its payload or time differs; otherwise `unchanged`, including any ref he edited, confirmed or dismissed. Precision is `exact`, and for `passive` and `draft` entries an exact time may be a range (a sensed interval). Passive kinds (`kinds.PASSIVE_KINDS`): `steps` {count}, `heart_rate` {bpm_min, bpm_avg, bpm_max}, `hrv` {rmssd_ms}, `skin_temp_delta` {celsius}.
- `retract_external(external_ref, keep=())`: retracts the ref and its `<ref>:<part>` entries (a record split into 15-minute buckets). Confirmed drafts stay.
- `draft_duplicates()`, `merge_draft(draft_id, entry_id)`: ADR-003 §7.
- `as_of(logged_before)`: a read-only `StoreView` with the same `current`, `drafts` and `history`, seeing only versions with `logged_at <= logged_before`. Used for frozen decision records.
- `earliest_change_since(logged_after)`: the earliest occurred time touched by any confirmed version logged after that moment, counting both a version's own start and the start of the version it replaced (so moving an entry marks its old time too). Returns `None` if nothing changed. It drives recomputation.

`record` and `edit` check the payload against `data/kinds/entry_kinds.json` (`guna_engine.kinds`) and raise `PayloadError(field, message)`, a `ValueError`; an `entry_ref` must name an existing entry. `source="passive"` and kinds in `kinds.PASSIVE_KINDS` are not checked.

Errors: `NotFoundError`, `ConflictError` (both `StoreError`), and `ValueError` for bad arguments. The bridge (#17) maps them to `not_found`, `conflict` and `invalid_args`.

The clock is injected: `Store(path, clock=callable)` where the callable returns an aware datetime. `logged_at` never goes backwards: if the clock reads at or before the last `logged_at` written (a phone clock set back), the store uses that last value plus one microsecond.
