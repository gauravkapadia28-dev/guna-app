# Health Connect check (debug screen)

Purpose: prove on the real phone that the app can ask for and read Health Connect data, before the full collector (#26) is built. It reads whatever any band or app wrote to Health Connect; it does not depend on a brand. It is read-only: nothing is stored and nothing leaves the phone.

## Steps

1. Install the latest debug APK from the newest green CI run (sideloaded, over the existing app).
2. Open the app. On the home screen, scroll to the bottom and tap **Health Connect check**.
3. Read the first line:
   - *available*: go on.
   - *needs to be installed or updated*: install or update Health Connect from the Play Store (or Android settings), then reopen the app.
   - *not supported*: stop and report this.
4. Tap **Allow access** and allow the four types (sleep, heart rate, heart rate variability, blood oxygen). Refusing some is fine; the screen then says which were granted.
5. Tap **Read last 7 days**.

## What the results mean

| Line | Meaning |
| --- | --- |
| `Sleep: no sleep sessions found` | Access works, but no app wrote sleep in the last 7 days. A normal result. |
| `Sleep: N session(s)` and one line each | Start, end, length, the app that wrote it, and whether sleep-stage data is present (`no sleep-stage data` or `K sleep stages`). |
| `<type>: N record(s)` | Count of records found. Heart rate counts individual samples. |
| `Blood oxygen: N record(s)` | Readings of blood oxygen. Many watches only record it overnight, and only when that option is on in their app. |
| `<type>: no permission granted` | That type was refused; the other types are still read. |
| `<type>: could not read (...)` | Reading that type failed; the others are unaffected. |

## When Samsung Health is the source

- Sleep sessions should show the package `com.sec.android.app.shealth`, usually with sleep stages.
- Samsung's published list of what Samsung Health writes to Health Connect has no heart rate variability, so `Heart rate variability: 0 record(s)` is likely and not a fault. If records do appear, report it: newer Samsung Health versions may have added it.
- Continuous heart rate from the watch reaches the phone in batches to save battery, so the last few hours can be missing. Read again later before reporting a gap.
- Samsung Health must be allowed to write to Health Connect: in Samsung Health, Settings > Health Connect.

## What to report back

- The first line (availability).
- How many permissions were granted.
- The sleep lines: whether sessions appear, which app wrote them (package name only), and whether stages are present.
- The three counts.
- Anything that looked wrong (a crash, a missing button, a permission dialog that did not open).

Do not paste health values into GitHub issues; the counts and the app package names are enough.
