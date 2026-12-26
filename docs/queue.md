# The build queue

The queue is this repo's GitHub Issues. Three scheduled runs work it: the Haiku lane every hour, the Sonnet lane every 2 hours and the Opus lane every 3 hours. A run checks GitHub for its lane's work first and does at most one item. A run that finds nothing to do stops at once, without cloning, reading files or writing anything.

## Labels

| Label | Meaning |
| --- | --- |
| `lane:opus`, `lane:sonnet`, `lane:haiku` | Which lane does it |
| `status:ready` | Can be picked up once its dependencies are closed |
| `status:claimed` | A run is working on it |
| `status:review` | A PR waits for Opus |
| `status:blocked` | Stuck; the issue says why |
| `needs:gaurav` | Only Gaurav can unblock it; the issue asks one plain question |
| `type:plan`, `type:build`, `type:data`, `type:test`, `type:docs`, `type:fix` | Kind of work |
| `stage:0` to `stage:5` | Build stage (below) |
| `audited` | On a merged PR Opus has checked |

## Stages (from the design's build path)

0. Foundations: repo, CI, engine and app skeletons, reference data.
1. Private logger: entries with both clocks and edit history, Health Connect and phone collectors, drafts, encrypted storage, export, personal-pack import.
2. Classical reading: quality ledger, kriyākāla signs, two-lows classifier, medicine curves.
3. State estimation: phase model, change points, regularity scores.
4. Option sets: measure library with gates, interaction cascades, safety layer, uptake model, menus varied among near-ties.
5. Effect learning: monthly recalibration, falsification ledger.

## What an issue contains

Use the template in `.github/ISSUE_TEMPLATE/task.md`. Every issue states:

- **Goal.**
- **Spec**, in enough detail for its lane.
- **Acceptance criteria**, as a testable checklist.
- **Files** it may touch.
- **Depends on**, as `Depends on: #3, #7` or `Depends on: none`.
- **Size**: S or M. An L task gets split.
- For collectors, estimators, menus and learning: how it meets [ADR-003](adr/003-missing-data.md) (works with any signal missing, reads gaps as unknown, returns an input report).

What each lane's issues must contain:

- **Haiku:** every value the work needs (tables, rules, wording). A Haiku run never reads the design doc.
- **Sonnet:** the relevant spec excerpt.
- **Opus:** may simply point at sections of the design doc.

## A run, step by step

`R=repos/gauravkapadia28-dev/guna-app` below. GitHub only through `gh api` (REST).

1. **Gate and cap: paused.** The Notion Usage gate, the daily caps and Task runs logging are paused (since 6 Dec 2026). Skip this step until this file says otherwise.
2. **Find work.** Do this before cloning or reading anything; if there's nothing, stop.
   - List your lane's ready issues: `gh api "$R/issues?state=open&labels=lane:<lane>,status:ready&per_page=100"`. Drop items that have a `pull_request` key.
   - Skip any issue whose `Depends on` issues are still open.
   - Take the lowest stage, then the lowest number.
   - A `status:claimed` issue of your lane whose newest comment is over 3 hours old also counts as ready. Comment "Reclaimed a stale claim" when you take it.
3. **Claim.** Add `status:claimed` (`gh api -X POST $R/issues/N/labels -f "labels[]=status:claimed"`) and remove `status:ready` (`gh api -X DELETE $R/issues/N/labels/status:ready`). Then comment `Claimed by <lane> lane, <UTC time>` (`gh api $R/issues/N/comments -f body='...'`).
4. **Work** on a branch `<lane>/<N>-<short-slug>` cut from the latest `main`. Stay inside the issue's files unless the issue says otherwise.
5. **Check.** Engine tests pass locally (`pytest -q engine`).
6. **Open the PR.**
   - Command: `gh api $R/pulls -f title='#N: <summary>' -f head='<branch>' -f base=main -f body='Closes #N ...'`.
   - The body says what changed, how it was checked, and what's left.
7. **Wait for CI**, unless the PR changes only Markdown files.
   - Run `tools/wait-for-ci.sh <pr>`. CI starts only once the PR exists. The script polls every 30 seconds for up to 25 minutes and prints `green`, `red: <jobs>` or `not finished`.
   - On red, read the log comment CI posts on the PR, fix, push, and run the script again. Make at most three attempts per run; after that, treat it as partial.
   - Never merge while CI is still running: a local pass doesn't cover CI's Python version or the Android build.
8. **Merge, or hand over.**
   - Squash-merge your own PR (`gh api -X PUT $R/pulls/<pr>/merge -f merge_method=squash`) when CI is green (or the PR is Markdown-only), the acceptance criteria are met and the PR stays in scope.
   - Hand it to Opus instead (`status:review` on the PR and on the issue) in these cases:
     - it changes the event-store schema, the architecture, the safety rules or CI;
     - it touches the hard rules in `CLAUDE.md`;
     - you're unsure.
   - If `main` moved and the PR conflicts, rebase once and retry. If that fails, treat it as partial.
9. **Close the loop.**
   - A merged PR closes its issue.
   - **Partial:** push the branch, comment what's done and what's left, set `status:ready`.
   - **Blocked:** set `status:blocked` and comment why and what would unblock it. If only Gaurav can unblock it, also add `needs:gaurav` and write one plain question.
   - **Beyond your lane:** comment why, move the lane label one step up, set `status:ready`.

## Debug signing

- CI fails if the debug APK's signing certificate SHA-256 digest is not `92667e1acd99f8623821d2bbba47ab22d2b4715b52dcf7e1da48dace95c68f69`. Never change the expected value in `ci.yml` without Gaurav's yes: an APK signed with another key won't install over the app on his phone, and uninstalling erases its data.
- CI also fails if the APK requests `android.permission.INTERNET` (hard rule 1).
- The APK upload doesn't decide the result: if the artifact store is full, the run stays green without an APK. Before telling Gaurav an APK is ready, check that it exists (`gh api "$R/actions/artifacts?per_page=5"`). PR APKs are kept 2 days, `main`'s 14 days.

## Escalation

- After two partial runs on an issue, a lane hands it one step up: Haiku to Sonnet, Sonnet to Opus. Comment what was tried and where it failed, move the lane label, set `status:ready`.
- Opus reads the earlier comments and CI logs before trying again, and may split the issue or change the approach.
- If it still fails after two Opus runs, Opus adds `needs:gaurav` and `status:blocked` with one plain question about what would unblock it, and stops retrying.

## Lanes

- **Opus.** Each run takes the first of these that exists:
  1. A PR or issue in `status:review`: review it, then merge or request changes. Reviews come first because they unblock the other lanes.
  2. A ready `lane:opus` issue (dependencies closed), or a stale `lane:opus` claim.
  3. Planning, when Sonnet or Haiku has fewer than 3 ready issues. Read the design doc and write the next issues: sized, self-contained, no personal data.
  4. An audit of merged PRs not yet labelled `audited`: read the diffs, check that CI ended green (`tools/wait-for-ci.sh <pr> 0`), file `type:fix` issues where needed, then add `audited`.

  Opus also keeps this file and `CLAUDE.md` current. It is the only lane that messages Gaurav, and only when an issue gets `needs:gaurav` or a stage ends with an installable APK.
- **Sonnet:** engine modules, Kotlin features, CI, harder tests.
- **Haiku:** fully specified work. That means data files from tables given in the issue, tests with listed cases, docs, small exact refactors, and reading CI failures to file `type:fix` issues. If an issue lacks something it needs, Haiku doesn't guess: it hands the issue up to Sonnet.

## Where the design lives

The design is a Claude Doc, which Opus reads through the Claude Docs connector:

- container: `{"kind":"project","id":"e63c8fc7-fe73-46c9-a8fc-7b22cff09d6d"}`
- tab bodies (read with engine `prose`): main `d8f5299f-e07e`, Food `532d33a3-9978`, Measures `dfaca4eb-e366`, Engine plan `2bf38a29-abf8`

Read an outline first, then only the sections you need. The doc contains Gaurav's personal details: they stay out of everything written to GitHub.

- Habit-tracking redesign spec (approved 19 Dec 2026): [`docs/habit-tracking-spec.md`](habit-tracking-spec.md) — covers Release 1 (`Today` check-in, calmer Home with reveal gate, `rollover_hour`, `measure_log` `"skipped"`, habits/if–then, Glance widget, bug fixes), 2-week dogfooding, Releases 2–3, and `needs:gaurav` issues for direct felt-guṇa input (ADR-012) and the quiet evening prompt (hard rule 3).

## Budget

Paused since 6 Dec 2026: no Usage gate check, no daily caps, no Task runs rows. Lanes keep cost down by checking GitHub for work first and stopping cheaply when idle. When the gate returns, each lane's daily cap will again be in its line on the Notion Usage gate page, which Gaurav edits.

## Later, not yet planned

- Medicines: look up what a medicine does from research when needed. The app has no internet permission (hard rule 1), so this needs an owner privacy decision first.
- Favourites and menus.
- A much more detailed persistent notification that shows only on the lock screen, with buttons that open further menus through groups.
- Other related improvements to quick recording.

