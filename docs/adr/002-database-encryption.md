# ADR-002: Database encryption at rest (SQLCipher spike)

- Status: accepted (2026-12-07, Opus review): stage 1 ships on route C; database-level encryption is deferred, not rejected
- Date: 2026-12-06
- Issue: #29
- Decides: whether the engine's SQLite file is encrypted at the database level (ADR-001 §4)

## Context

ADR-001 §4 ships stage 1 on Android file-based encryption (credential-encrypted app storage, no backup, no internet) and leaves database-level encryption with SQLCipher as a spike. Stock Chaquopy `sqlite3` cannot open SQLCipher files, and ADR-001 recorded that no Android wheel of `sqlcipher3` was known.

## What this spike did, and did not, do

This run had no Android SDK, no Maven and no NDK (see `CLAUDE.md`), and the shell reaches only package registries and GitHub. So **nothing was built or run on a device or in CI**. This ADR is a desk study; the acceptance item "CI builds the APK with the debug switch" is **not met**, and no debug switch or bridge op was added. What blocked it: an arm64 build of SQLCipher plus `sqlcipher3` needs the Android NDK and a Chaquopy-compatible build host, neither available here.

Facts checked against Chaquopy's `server/pypi` README:

- For Python 3.13 and later, native wheels are built with cibuildwheel, run locally on macOS or Linux.
- A built wheel can be used by dropping the `.whl` in a directory, adding `--find-links <dir>` in the `pip` block of `chaquopy {}`, and adding an `install` line for the package.

Not verified (no source reached, so treat as open): whether a maintained `sqlcipher3` fork already publishes Android wheels, and how SQLCipher's OpenSSL/crypto dependency would be satisfied inside a cibuildwheel Android build.

## Routes

| Route | Idea | Cost / risk |
| --- | --- | --- |
| A. Build `sqlcipher3` wheel | cibuildwheel for Android (arm64-v8a), SQLCipher amalgamation, crypto provider linked statically; wheel committed or built in CI, consumed through `--find-links` | Needs NDK, a crypto library for Android and a CI job that builds it. Python code stays `sqlite3`-style (`sqlcipher3` mirrors the API). Largest APK growth. |
| B. SQLCipher in Kotlin | Open the DB with Zetetic's `sqlcipher-android` library; engine reads and writes through the bridge | Breaks ADR-001 §1 (engine owns storage via Python `sqlite3`); two languages touch the schema. Rejected unless A fails. |
| D. SQLCipher as Chaquopy's `libsqlite3` | Build the SQLCipher amalgamation as a drop-in `libsqlite3.so` for the stock `_sqlite3` module, then `PRAGMA key` after connect | Smallest change to engine code (stock `sqlite3` API, no new Python package). Needs the same NDK build plus a way to override the library Chaquopy bundles; unverified whether Chaquopy allows that override. |
| C. Stay on file-based encryption | Keep ADR-001 stage-1 design; exports already encrypted in Kotlin | No work; protection is tied to the lock screen and app sandbox. Weaker if the phone is unlocked, rooted or imaged. |

## Key handling (for route A)

Random 256-bit database key generated on first run; wrapped with an Android Keystore AES-GCM key (non-exportable) and stored in app-private storage; unwrapped in memory and passed to `engine.open` as `args.key` (hex). Never logged, never in an export. The Keystore key is lost on device wipe, which matches hard rule 1 (the encrypted export is the only way data leaves).

## Migrating an existing plain database (for route A)

`engine.open` detects a plain file (SQLite header present), opens the plain copy, runs `ATTACH DATABASE 'guna.enc.db' AS enc KEY ...; SELECT sqlcipher_export('enc'); DETACH`, verifies row counts per table and `PRAGMA user_version`, then renames atomically and keeps the plain file until the next successful open. Needs a test with a synthetic database.

## Review note (Opus)

The spike was blocked by this session, not by the problem: GitHub Actions runners carry the Android NDK, so routes A and D can be tried in a CI job without a local machine. That attempt is not scheduled now, because stage 1 does not need it (ADR-001 §4) and its value depends on a threat model Gaurav has not stated. If he wants protection against someone holding the unlocked phone or a disk image, the next step is one timeboxed CI job that builds D (then A if D's override is impossible) for arm64-v8a and reports APK size.

## Recommendation

Do not block stage 1 on this. Ship on route C now, as ADR-001 already says. Treat A as a separate, sized build issue for Opus to approve only if Gaurav wants protection beyond the lock screen; first step there is a timeboxed attempt in a CI job (runners have the NDK) to produce an arm64 wheel and measure APK size. Reject B.

If Gaurav's threat model includes someone with the unlocked phone or a disk image, that is a decision for him: Opus can raise it as a `needs:gaurav` issue.

## Sources

- Chaquopy package-build README: https://github.com/chaquo/chaquopy/blob/master/server/pypi/README.md
- SQLCipher for Android (Kotlin route): https://github.com/sqlcipher/sqlcipher-android
- `sqlcipher3` on PyPI (desktop wheels): https://pypi.org/project/sqlcipher3
