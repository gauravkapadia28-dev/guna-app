# Product decisions

Gaurav decided all seven on 24 December 2026. The principle behind them is to record what is known, preserve what is uncertain, and never manufacture precision.

**Later the same day** he asked for lock-screen recording, workout sets and a substance's strength to be built, ahead of the device checks. Row 7 and the optional fields below follow that.

## Decided and built

| # | Decision | What the app does now |
|---|---|---|
| 3 | **No default exposure amounts.** Unknown stays unknown, and the exposure itself is kept. | A moment, a part of day or a missing number gives no length. The entry adds nothing to Pulse, is listed in `unquantified` with the reason, and its kind shows as missing. Past Pulse values follow the rule, and stored scores are worked out again. Frozen offers and forecasts stay as they were. AC and fan take a from-to, so a length can be given. [ADR-003 §8](adr/003-missing-data.md) |
| 4 | **A walk can also be a practice**, through an optional reference. | The practice counts as done and the walk counts as exposure, each from its own entry. Editing or removing one leaves the other. [ADR-016](adr/016-a-walk-as-a-practice.md) |
| 5 | **His sleep correction outranks the watch.** | Unchanged. A corrected sleep ignores what the watch sends later. See the table below for when to look again. |
| 6 | **Eating out with people is not a conflict.** | The check and its warning are gone, with nothing in their place. Place and company stay on the meal. The kind from the text (Ca. Sū. 26.101) is still listed and always unknown. |
| 7 | **Recording from the lock screen**, first stage. | One quiet notification, off by default, keeps a time that he explains later. [ADR-017](adr/017-quick-recording-notification.md) |
| – | **Workout sets and a substance's strength.** | Optional fields. No calculation reads them and nothing is worked out from them. |

## Deferred, and when to look again

None of these is built, and none is a reason on its own to start v16.

| # | Deferred | Until then | Look again when |
|---|---|---|---|
| 1 | Entries with no known day (v16). Hard rule 4 stands. | Refused. A meal can be saved on a day without a time, and other things go in a note. | Real use shows entries he wanted to keep and couldn't put on any day. |
| 2 | Uncertain meal links (v16) | The uncertainty goes in a note. A definite link needs one chosen meal. | v16 is taken up for its own reasons. The design must then keep three things apart: what he observed, what he suspects, and a link he has established. |
| 5 | Keeping watch revisions that arrive after his correction | They are ignored. The version he corrected stays in history. | He needs to compare a later revision with his correction. |
| 7 | More on the lock screen: favourites, menus, writing, return after a reboot | The notification only keeps times. | The [trial with test marks](lock-screen-trial.md) shows what works on his phone. |

## Smaller choices, also approved

- **Short entries.** Mood or energy alone, gas alone, an attempt, exercise without effort, fresh air without a source and a stay on unnamed land can be saved. Watch drafts still ask for effort. A stay on unnamed land is not read as home. New fields stay optional unless an entry means nothing without them.
- **Extra optional fields left out.** The UX plan lists more detail for E1 to E5, such as workout segments, or a substance's route and purpose. No reader uses them yet, so they stay in a note until one is wanted.
- **Rating links.** A restedness rating stays its own entry and names the sleep. Nothing is copied and no calculation uses the link ([ADR-015](adr/015-sleep-links-splits-and-joins.md)).
- **Split.** The first part keeps the rating and the source. A count of awakenings becomes unknown on both parts unless it was zero.
- **Join.** Refused when he can't say he was awake in between, when the sleeps overlap, or when both have a rating.
- **Private kinds** appear in the picker only when typed in full or shown on request.
