# Decisions for product review

**For the product director (ChatGPT) and Gaurav.** 24 December 2026, branch `claude/project-thread-jkahg9` (PR 430). Nothing here blocks the current release. The app already behaves as each "Now" line says.

| # | Question | Now | Recommendation | Trade-off |
|---|---|---|---|---|
| 1 | Should an entry be storable with no known day at all (v16, changes hard rule 4)? | Refused. A meal can be saved on a day without a time (v15). | **Not yet.** Wait until real use shows entries that can't even be put on a day. | A few memories have to go in a note. In return every reader keeps a day to work with, and no migration is needed. |
| 2 | Should "felt different, maybe because of one of these meals" be stored as uncertain links (v16)? | The observation is saved as a note. A definite link needs one chosen meal. | **Not yet.** Decide with question 1, since both need v16. | Possible causes stay in his words and can't be counted. That avoids treating a guess as evidence. |
| 3 | Should the quality ledger stop giving default amounts? A fan logged at one moment counts as 15 minutes, a fan "in the evening" as the whole evening, and fresh air without minutes as 30 minutes. | The defaults still apply. A fan marked "on and off" and an exercise without effort are reported as unknown amounts. | **Yes, stop.** Report them as unknown amounts, as for the on-and-off fan. | Pulse values change for past days and more inputs show as missing. The numbers left are ones he gave. |
| 4 | May one walk also count as doing a practice? | The two are logged separately. | **Yes**, through an optional reference on the practice log. The walk stays one entry, and removing the practice leaves the walk. | One more reader rule, so a walk isn't counted twice in exposure analysis. |
| 5 | Should Guna keep what a watch sends after he corrected that sleep? | Ignored, so his correction stands. The version he corrected stays in history. | **Keep ignoring** for this release. | He can't compare a later watch revision with his correction. Keeping them needs new storage. |
| 6 | Should "eating out with people" count as breaking a rule of eating? This mapping is ours, not the text's. | It counts as a conflict. | **Drop it** or show it only as an untested idea. | One warning fewer. The text speaks of manner of eating, not of company or place. |
| 7 | Is recording from the lock screen or a notification wanted? | Not built. Launcher shortcuts open a form after unlocking. | **After the first device tests**, starting with the synthetic trial in the [plan](lock-screen-recording-plan.md). | Slower capture until then. No private names on public surfaces. |

## Choices made without asking

These follow the approved plans and are easy to change.

- **Short entries.** Mood or energy alone, gas alone, an attempt, exercise without effort, fresh air without a source and a stay on unnamed land can be saved. Watch drafts still ask for effort. A stay on unnamed land is no longer read as home.
- **Extra optional fields left out.** The UX plan lists more detail for E1 to E5, such as workout sets and rests, or a substance's strength and route. No reader uses them yet, so they stay in a note until one is wanted.
- **Rating links.** A restedness rating stays its own entry and names the sleep. Nothing is copied and no calculation uses the link ([ADR-015](adr/015-sleep-links-splits-and-joins.md)).
- **Split.** The first part keeps the rating and the source. A count of awakenings becomes unknown on both parts unless it was zero.
- **Join.** Refused when he can't say he was awake in between, when the sleeps overlap, or when both have a rating.
- **Private kinds** appear in the picker only when typed in full or shown on request.

## Before calling the app complete

Device checks remain, and have not been requested: TalkBack, large text at 360 dp, keyboard insets, cold start and process death, live watch sync, the widget, encrypted backup and restore, and upgrading the personal database from v14 to v15.
