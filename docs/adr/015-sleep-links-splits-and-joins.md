# ADR-015: Linking a rating to a sleep, splitting and joining sleeps

**Status:** accepted for the approved roadmap items D1b and D2b (Gaurav, 24 December 2026). No schema change.

## Context

A morning restedness rating is its own entry (D1a). A watch can record one night as two sleeps, or two sleeps as one. Until now a rating could not say which sleep it was about, and the only way to repair a wrong split was to edit one record and dismiss the other, in several steps with no common undo.

## Decision

1. **Three optional references on `sleep`**, all kept on the phone and left out of the AI intake schema: `session` (on a rating: the sleep it is about), `split_from` and `joined_into`. A reference stays valid on later edits even if what it names has since been removed.
2. **Linking copies nothing.** The rating keeps its own entry, time and value. The sleep does not change, except that an unconfirmed draft can be confirmed in the same step when he says so. Several ratings may name one sleep.
3. **Splitting** keeps the first part on the original entry, with its source, its ratings and its sleep-aid answer. The second part is a new entry of his. Wake times go to the part they lie in. A wake time that crosses a new edge is refused, never trimmed. A count of awakenings can't be shared out, so it becomes unknown on both parts, except zero, which stays zero.
4. **Joining** keeps the earlier entry and removes the later one, whose history says where it went. Time between them is recorded as awake only after he says he was awake; a gap he can't account for is refused. Overlapping sleeps, two different restedness ratings and anything over 24 hours are refused with the reason. Ratings linked to the removed sleep follow to the joined one.
5. **One transaction and one undo.** Every action checks the versions he was looking at and the database they came from. It returns the list of changed entries. Undo restores all of them, or none if any has changed since. Undo is the only way a removed entry comes back.
6. **Later syncs** never overwrite a corrected sleep or bring back a removed one. After an undo, a draft follows its source again.

## Consequences

- Calculations read the entries as before. No score, target or Pulse total has a new rule; each sleep still counts once.
- A partly known night stays partly known: joining a sleep without a count to one with a count reports the known count plus the gap.
- Newer versions a source sends after he corrected a sleep are still ignored, not kept for comparison. Keeping them would need new storage and a separate decision.
