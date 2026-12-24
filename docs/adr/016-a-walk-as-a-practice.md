# ADR-016: One walk, also a practice

**Status:** accepted (Gaurav, 24 December 2026). No schema change.

## Context

A walk is an `exercise` entry. Doing a practice is a `measure_log`. When a walk was the practice, he had two unrelated entries, and nothing said they were the same event.

## Decision

1. **One optional reference on `measure_log`**, `exercise_entry`, names the walk or other exercise that was the practice. It stays on the phone and is left out of the AI intake schema.
2. **Nothing is copied.** The practice does not take the walk's length or effort, and the walk does not take the practice's status or amount.
3. **Two counts, each from its own entry.** Practice completion (habits, the exposure rows of the analysis) reads only `measure_log`. Physical exposure (the quality ledger) reads only `exercise`. So a linked walk counts once as exposure and once as a practice done, the same as before the link. No reader follows the reference. A later reader that sums across both kinds must skip the exercise a done practice names.
4. **One walk may be several practices**, each with its own entry. A practice names one walk at most.
5. **Edits and removals stay on their own side.** Editing or removing the walk leaves the practice done. Editing, unlinking or removing the practice leaves the walk. A reference to a removed walk stays readable and survives later edits of the practice, but a new link to a removed or unconfirmed exercise is refused.
6. **He picks the link.** The app lists that day's entries and never links by itself.

## On the phone

An exercise's detail screen offers his practices that aren't logged that day, and the ones marked done without a walk. Picking one marks it done at the walk's end, or links the existing entry. A practice marked not done or skipped that day is left alone. A practice's detail screen offers that day's exercises. Both show the link, open the other entry and can unlink.
