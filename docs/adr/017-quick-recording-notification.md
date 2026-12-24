# ADR-017: One quiet notification that keeps a time

**Status:** accepted for a first stage (Gaurav, 24 December 2026). He approved the direction and privacy by default, and later that day asked for it to be built before the device checks. No schema change.

## Context

Hard rule 3 says entries start with him and bans notifications that ask for input. A control he switches on himself, and that never asks for anything, keeps to that rule. The code guard was stricter: it banned every notification API. The [plan](../lock-screen-recording-plan.md) asks for a narrow, recorded exception first, and for evidence from a trial before any larger menu.

## Decision

1. **One notification, off by default.** He turns it on in Settings. It is silent, stays on the phone, and says only fixed words: that it is ready, that a time was kept, or that something failed. It never shows a count, a time, a name or anything from an entry.
2. **Mark keeps a time and nothing else.** A mark holds the moment of the tap, the time zone, whether the phone was locked and whether it is a test. It says nothing about what happened. It is not an entry, and no calculation reads it.
3. **Unlocking is required unless he allows otherwise.** "Allow marking while locked" is a separate switch with its own explanation. The lock state is checked again when a tap arrives. At most ten unsorted locked marks are kept. A locked tap can never remove a mark made while unlocked. Before Android 12 a button can't require unlocking, so with the switch off only Open is shown.
4. **Old buttons do nothing.** Each redraw has a new token, so a double tap or a stale button can't act twice.
5. **He says later what it was.** "Kept times" opens the ordinary form with that exact time filled in, and he can change it. The mark goes away only after the entry is saved, or when he discards it.
6. **Marks live in a private file, outside the engine.** ADR-001 gives diary data to the engine. A mark is not diary data yet, and a tap has to work without starting the engine. The cost is that marks are not in backups or exports. Settings says so.
7. **It appears only after something he does:** turning it on, a tap on it, Show again, or opening the app. If he swipes it away it stays away until he asks for it. There is no reminder, schedule, service, start on reboot or alarm.
8. **The guard is narrowed, not removed.** `NoPromptApiTest` allows notification APIs only in the `quick/` package, still bans alarms everywhere, and bans louder notification settings.

## Not in this stage

Favourites, categories, nested menus, writing in the notification, direct confirmed entries from the lock screen, and coming back after a reboot. Each waits for the result of the [trial](../lock-screen-trial.md). A capture inbox inside the database would need a schema change and its own approval.
