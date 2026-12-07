# ADR-001: Engine–app boundary, storage, bridge, Python runtime, encryption, passive data, personal pack

- Status: accepted
- Date: 2026-12-06
- Issue: #2

## Context

The app is a Kotlin/Compose shell around a Python engine (`guna_engine`) that runs on the phone through Chaquopy. Stage 1 (the private logger) needs a settled answer to who owns the data, how the two halves talk, which Python the phone runs, how data is protected at rest, how sensed data becomes entries, and how the personal setup gets onto the phone without entering this repo.

Hard rules in `CLAUDE.md` bind every choice here: no internet, no backup, entries start with him, two clocks with an editable past, safety gates, nothing personal in the repo.

## Decisions

### 1. The engine owns storage

The Python engine owns one SQLite database, opened with the standard-library `sqlite3` module. The app holds no database of its own (no Room) and reads everything through the bridge.

- Location: `<app filesDir>/engine/guna.db`, passed in by the app at startup (`engine.open`). This is credential-encrypted, app-private storage.
- Journal mode WAL; `foreign_keys=ON`; schema version in `PRAGMA user_version`. The engine runs its own migrations on `engine.open`, forward only.
- Entry tables are append-only (see #4). Later stages add their own append-only tables (frozen decision records, ledgers) in the same file.
- One engine instance per process. The app serialises every call on a single engine thread, so SQLite sees one writer.

Why not Room: two writers to one file, or schema owned in Kotlin and logic in Python, would split the two-clocks rules across two languages. Keeping the store next to the logic that recomputes from it means one place to test it (pytest, here) and one place for the hard rules.

### 2. The bridge: versioned JSON strings, errors as values

One entry point: `guna_engine.bridge.handle(request: str) -> str`. Kotlin calls it through Chaquopy with a JSON string and gets a JSON string back. No Python objects cross the boundary.

Request:

```json
{"v": 1, "id": "c0ffee01", "op": "store.record", "args": {"kind": "bowel", "payload": {"bristol": 4}, "occurred": {"start": "2026-01-02T08:10:00Z", "end": "2026-01-02T08:10:00Z", "precision": "exact", "tz": "Europe/Lisbon"}, "source": "manual"}}
```

Success:

```json
{"v": 1, "id": "c0ffee01", "ok": true, "result": {"entry_id": "...", "version": 1}}
```

Failure:

```json
{"v": 1, "id": "c0ffee01", "ok": false, "error": {"code": "invalid_payload", "message": "bristol must be 1-7", "detail": {"field": "bristol"}}}
```

Rules:

- `v` is the envelope version. The engine answers `engine.info` with `{"engine": <version>, "bridge_versions": [1], "schema_version": <n>, "python": "3.13.x", "numpy": <version or null>}`. The app refuses to start the engine on a version it doesn't know and shows the error.
- `handle` never raises. Any exception becomes `ok: false`. Codes: `bad_request` (malformed JSON or envelope), `unknown_op`, `unsupported_version`, `invalid_args`, `invalid_payload`, `not_found`, `conflict`, `not_open`, `internal` (with a short traceback in `detail` in debug builds only).
- Ops are named `<area>.<verb>`: `engine.info`, `engine.open`, `store.record`, `store.edit`, `store.retract`, `store.confirm_draft`, `store.current`, `store.history`, `store.drafts`, `store.record_passive`, `store.heartbeat`, `pack.import`, `export.dump`. Later stages add areas (`ledger.*`, `state.*`, `menu.*`).
- Instants are ISO-8601 strings in UTC with a `Z`. Each entry also carries the IANA zone the phone was in, so "part of day" can be read in local time.
- Kotlin calls the bridge off the main thread, from a single-threaded dispatcher. WorkManager jobs use the same dispatcher.

### 3. Python 3.13 on the phone; numpy optional in the core

- Chaquopy 17.x (17.2.0 current). If 17.x needs a newer Gradle or Android Gradle plugin than CI has, the app skeleton (#5) may use Chaquopy 16.1 instead or raise CI's Gradle version; either way the Python version stays 3.13.
- **Python 3.13.** Chaquopy recommends 3.13 or later for 16 KB-page devices, and its package index has a numpy build for 3.13 (1.26.2). 3.14 and 3.15 have very few Android wheels yet.
- CI's engine job and ruff's `target-version` use 3.13 (`py313`). Lanes test locally on 3.13 too. `requires-python = ">=3.13"`.
- **numpy:** the phone gets Chaquopy's `numpy==1.26.2`; desktop and CI get whatever pip resolves for 3.13 (2.x). Engine code must run on both: only use APIs common to 1.26 and 2.x, and enable ruff's `NPY` rules. Declare `numpy>=1.26` in `pyproject.toml`.
- **The core never imports numpy.** `store`, `bridge`, `pack`, `kinds`, `safety` and `export` use the standard library only, so logging keeps working if numpy fails to load. Estimation modules (stage 2 on) import numpy lazily. `engine.info` reports `numpy: null` when it isn't importable.
- Known issue: Chaquopy's numpy dependencies are not 16 KB-aligned (chaquo/chaquopy#1464). The target phone uses 4 KB pages, so this doesn't block us; revisit when official Android numpy wheels appear.

> **Amendment (Dec 2026, #92 review).** The engine also depends on `tzdata`, a data-only package that `zoneinfo` falls back to when the system has no zone files, which is the case on Android. Core modules still import only the standard library: `tzdata` is never imported directly, only read by `zoneinfo`. It is installed on the phone through Chaquopy's `pip` block, pinned like numpy.

### 4. Encryption at rest

- **Stage 1:** the database lives in credential-encrypted app storage. Android's file-based encryption protects it with a key bound to the lock screen, and other apps can't read it. Combined with no internet, `allowBackup="false"` and data extraction rules that exclude everything, nothing leaves the phone except an export he makes.
- **Exports are encrypted** in Kotlin before they're written: AES-256-GCM with a key derived from a passphrase he types at export time (PBKDF2-HMAC-SHA256, 600,000 iterations, 16-byte random salt, 12-byte random nonce; header holds format version, salt and nonce). Passphrases aren't stored.
- **Database-level encryption (SQLCipher) is a spike, not a baseline.** Stock Chaquopy `sqlite3` can't open SQLCipher files, and no Android wheel of `sqlcipher3` exists. A stage-1 spike tries to build one with Chaquopy's package tooling and a key wrapped by Android Keystore. If it works, ADR-002 adopts it and migrates the file; if not, stage 1 ships on file-based encryption.
- Rejected: encrypting payload fields one by one. It breaks queries over payloads, and the database file is already protected as a whole.

### 5. Passive data and drafts

Three sources of entries, all through the same store:

| `source` | What it is | `confirmed` | Counts? |
| --- | --- | --- | --- |
| `manual` | Something he entered | true | yes |
| `passive` | A measurement the phone or a sensor took: steps, heart rate, light, screen on/off, app-use totals, media minutes, barometer | true | yes, as a signal |
| `draft` | An event the app detected that stands for something he would log: a sleep or workout a band recorded, a delivery order, a Health Connect sexual-activity record | false until he confirms | no, until confirmed |
| `import` | A row from his personal pack, including back-filled history | true | state model only when back-filled |

- Health Connect is read by a WorkManager job (every 15 minutes or more) using the changes-token API, plus a full read of the last 30 days on first run. Each record maps to `store.record_passive` or a draft, keyed by `external_ref = "hc:<record type>:<record id>"`. A record seen again with a newer last-modified time becomes a new version of the same entry; an unchanged one is ignored. A record deleted in Health Connect is retracted.
- Drafts sit in a drafts inbox in the app. Nothing notifies him about them. Confirming makes a new version with `confirmed=true`; dismissing retracts. He can edit a draft's time or fields when he confirms it.
- **Heartbeat:** every collector run and every app open writes a heartbeat row (separate append-only table, not an entry) with the time and what ran. A gap in entries with heartbeats present means he didn't log; a gap with no heartbeats means the app wasn't running. Both are data.

### 6. Personal pack import

His medicine profile, phase history, dish seeds reach the phone in one JSON file that never enters the repo.

- File: any name, conventionally `*.personal.json` (git-ignored). He picks it with Android's file picker; the app reads it into memory, passes it to `pack.import`, and keeps no copy of the file.
- Schema: `data/schemas/personal_pack.schema.json` (committed). Example: `data/examples/personal_pack.example.json`, synthetic only ("Medicine A", "Dish 1").
- Top-level keys: `pack_version` (1), `created` (date), and optional sections `medicines`, `phase_history`, `dishes`. Every item has a stable `id` chosen by him.
- Import is idempotent: an item whose `id` was imported before becomes a new version only if it changed. Items missing from a later pack are left alone (no silent deletes); removing one is an explicit retraction in the app.
- Phase-history rows are stored with `source="import"` and `backfilled=true`. Back-filled rows train the state model only, never effect estimates, because no menus stood behind them.
- Medicines are stored as profile data for interpreting signals (timing curves, known effects). The engine never changes, skips or retimes a medicine and never suggests it (G3).
- Tests and fixtures use synthetic packs only.

## Consequences

- Issue #3 targets Python 3.13 and numpy `>=1.26`; #4 adds `tz`, `external_ref`, the `import` source and `backfilled`; #5 bundles the engine with Chaquopy on Python 3.13 and pins `numpy==1.26.2` for the phone build.
- `CLAUDE.md`'s architecture section now names Python 3.13.
- The bridge is the only contract between the halves. Changing the envelope or an op's shape needs a new bridge version and an ADR.
- Kotlin unit tests can't run Python; the bridge contract is tested on the Python side (pytest), and the app side with a fake engine.

## Sources

- Chaquopy change log (17.0: Python 3.10 default, 3.14 support, 16 KB pages; 17.1: Python 3.15; 17.2: AGP 9.5): https://chaquo.com/chaquopy/doc/current/changelog.html
- Chaquopy Gradle plugin releases: https://mvnrepository.com/artifact/com.chaquo.python/gradle
- numpy on 16 KB-page devices: https://github.com/chaquo/chaquopy/issues/1464
