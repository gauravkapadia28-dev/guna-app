# Health Connect check (debug screen)

Purpose: prove on the real phone what the app can ask for and read in Health Connect, before
and while the collector runs. It reads whatever any app or band wrote to Health Connect; it
does not depend on a brand. It is **read-only**: records are held in memory for this screen
only. Nothing new is stored by the check and nothing leaves the phone. The only local
readout it adds is a count of rows already stored by the collector.

## Steps

1. Install the latest debug APK from the newest green CI run (sideloaded, over the existing app).
2. Open the app. On the home screen, tap **More** → **Health Connect check** (or the link under More).
3. Read the first lines:
   - `Health Connect: available`: go on.
   - `Health Connect: needs to be installed or updated`: install or update Health Connect, then reopen the app.
   - `Health Connect: not supported on this phone`: stop and report this.
   - `Background read: ...` says whether background access is supported and granted.
4. Tap **Allow access** and allow the types you want. The check asks only the non-sensitive
   core signals together (sleep, exercise, steps, heart rate, HRV, skin temperature, blood
   oxygen). Sexual activity stays separate and optional; it is never bundled with the rest.
5. Tap **Read last 7 days**. Each of the eight signals is read on its own and reported on
   its own line(s).

## What each line means

The first line is the SDK availability; the second is background-read support/grant;
the third is the read window and read time. Then one block per signal:

| Part | Meaning |
| --- | --- |
| `records found` | A read succeeded and at least one record was inside the 7-day window. |
| `no permission granted` | That type was refused; the others still read. |
| `not supported on this Health Connect version` | Feature check failed before asking (for example skin temperature on an older provider, or background read). |
| `no records found` | Access and support worked; nothing was written in the window. A normal result, not a zero. |
| `stale: no recent records` | Records exist in the window but the newest sample is older than 48 hours. |
| `could not read (...)` | The read threw; the other types are unaffected. |
| `Health Connect unavailable` | The SDK is not available, so no signal was read. |
| `N record(s), M sample(s)` | Counts found. Heart-rate samples/stages/thermals count as samples. |
| `most recent ...` | Timestamp of the newest sample in the window. |
| `origins ...` | Package names that wrote the records (for example `com.sec.android.app.shealth`). |
| `coverage K/7 day(s)` | Distinct local days with at least one record; missing days are never zero. |
| `X dropped/invalid` | Records rejected locally as unusable (negative steps, out-of-range BPM/SpO2, end before start). |
| `last read ...` | When this check last read that type successfully. |
| `persisted N` | Rows already stored locally by the collector in the same window (count only). |
| `used: ...` | What the engine actually consumes the signal for, or `stored only`. |

## When Samsung Health is the source

- Sleep sessions should show `com.sec.android.app.shealth`, usually with sleep stages.
- Samsung's published list of what Samsung Health writes to Health Connect has no heart rate
  variability, so `Heart rate variability: no records found` is likely and not a fault.
- Heart rate reaches the phone in batches to save battery, so the last few hours can be
  missing. Read again later before reporting a gap.
- Samsung Health must be allowed to write to Health Connect: in Samsung Health,
  Settings > Health Connect.
- Check **Pulse** and **Drafts** after a sync to confirm what was stored and how it reads.

## What to report back

- The availability, background and window lines.
- How many permissions were granted.
- For each of the eight signals: state, record/sample counts, origins and coverage.
- Anything that looked wrong (a crash, a missing button, a permission dialog that did not open).

Do not paste health values or personal text into GitHub issues; counts and package names
are enough. Keep diagnostics local.
