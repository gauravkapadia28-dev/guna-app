# Start here · Guna recording

**Next packet — H01, keep the selected sleep's own rating and wakes.** Ready for Helium in Antigravity or AI Studio. No implementation has begun. The app and tests remain at the starting revision. This file is the shared checkpoint.

[PRD](recording-prd.md) · [H01 instructions and acceptance tests](recording-work-packets.md#h01--keep-the-selected-sleeps-own-rating-and-wakes) · [Runnable synthetic examples](recording-evidence.md#sleep)

**Revision 2.** [Screen behavior](recording-ux.md) · [Report decisions](recording-research-decisions.md) · [Design and review order](recording-design-review.md). These support later packets. Start H01 without rereading the research archive. It fixes pairing only. Do not change which sessions qualify, exclude naps or change the standalone fallback in H01.

## Paste into either environment

```text
Work in the current guna-app checkout. Read docs/recording-handoff.md first.
Compare HEAD, branch, git status and the latest checkpoint before changing anything.
Read CLAUDE.md and docs/queue.md for repo rules. This is an interactive handoff.
Use the current packet in docs/recording-work-packets.md and only its named
sections of docs/recording-prd.md and cases in docs/recording-evidence.md.
If the checkpoint is still the initial one, implement H01 only.
For later work, check the review order in docs/recording-design-review.md.
If a packet is still a proposal or needs review, use planning mode below.
In planning mode stop after the documentation and checkpoint. Do not code.
Reproduce the bug, write the focused failing tests, record the failure, then make
the smallest fix. Run the packet checks. Preserve all unrelated work.
Use synthetic data only. No schema, safety, signing, network or intake changes.
Do not publish, push, merge, create issues or install an app from this prompt.
If tests cannot run, say exactly why and leave them pending. Never infer a pass.
Update the checkpoint in docs/recording-handoff.md with the diff, evidence,
remaining checks and exact next action. Stop after one packet and summarize.
```

## Latest checkpoint

| Item | State |
|---|---|
| Baseline | `main` at `fdc6077dc0312a9a212c3b1668e6640b3c37bfe7`, schema 13, Python 3.13.12, Windows |
| Complete | PRD v2, screen contracts, research decision index, proposed storage and review choices, 12 synthetic sleep cases, Calendar cross-day check, compatibility helper probes and baseline verification |
| Current | H01 · ready · no pending implementation diff, no new tests written |
| First action | Run `python -X utf8 -m pytest -q engine/tests/test_baselines.py`. Then add the S6 regression in that file. Observe 1 instead of 4 on the night before changing the engine. |
| Scope | `engine/tests/test_baselines.py`, `engine/src/guna_engine/baselines.py` and this checkpoint only. No Android setup needed for H01. |
| Expected next | Finish the rest of H01's cases and checks. After H01 passes, H02a is next. H02b, H03a–d, H04a–b and H05a–c are pending. M00 can follow H01 separately. M01 is design only. |
| Still open | Proposed time policy and additive bridge fields before H02b/H04. Sparse storage ADR before M writes. Calendar continuity and Morning attachment are later packets. No Android, physical-device or personal database verification in this planning pass. |

## Switching between Antigravity and AI Studio

**Use the same revision and the same unfinished changes.** A second checkout cannot see local untracked files, unsaved editor buffers or another chat. Save work to disk first. Keep one environment editing at a time. Use the normal authorized branch workflow or transfer a reviewed patch and any new files. A plain `git diff` omits untracked files. A branch name alone does not establish that two checkouts match.

1. From the repository root, run `git branch --show-current`, `git rev-parse HEAD`, `git status --short`, `git diff --stat` and `git diff --cached --stat`. Compare with the checkpoint. Inspect the current packet files before resuming. Preserve a partial test or fix already present.
2. The v2 portable set contains seven files under `docs/` — `recording-handoff.md`, `recording-prd.md`, `recording-work-packets.md`, `recording-evidence.md`, `recording-ux.md`, `recording-research-decisions.md` and `recording-design-review.md`. Transfer these together into the matching checkout. The initial copy goes stale after the first edit. Never replace a newer checkpoint with it.
3. Leave unrelated local files alone, including `.vscode/`, research reports, prompts and planning notes. Keep sensitive content, credentials, personal databases, backups and local configuration out of handoffs. Never stage the entire working directory for this task.
4. If a quota stops the previous session mid-packet, inspect the actual diff. Rerun the last recorded command. Resume at the first unmet criterion. If the environment lacks execution tools, use the ready-to-run checks below when back in a capable checkout. Keep the packet marked “verification pending” meanwhile.
5. Update the table above and append a short entry below after a failing test, before a switch, and after verification. Record the base revision and changed paths. Include any new untracked test file. Avoid guessing a commit hash for unsaved work.

## Planning mode for Helium

Use this prompt for M00, M01 or any later journey without a ready packet. Replace the bracketed value with one journey or review identifier.

```text
Plan [packet ID] only. No production or test edits.
Read the shared checkpoint, PRD, relevant work packet, design review section,
UX section and matching rows in recording-research-decisions.md.
Trace the current path from visible action through validation, bridge, store,
readers and recovery. Cite repository paths and symbols. Separate current facts,
proposals, accepted decisions, omissions and cases needing owner review.
Draft one small packet in recording-work-packets.md. Use the checklist below.
Update the PRD first for any proposed change in meaning. Keep it marked proposed.
Record exactly what the reviewer needs to decide and one counterexample.
Update the checkpoint and stop. Never mark your own proposal approved.
```

For each new packet include the following

1. One goal, prerequisites, affected report IDs, existing behavior and explicit exclusions.
2. Exact files and symbols to inspect or edit. Name every writer, direct reader, default and generated copy affected.
3. User-visible entry point, untouched state, action, saving, success, partial failure, stale retry, Back, interruption and return. Give exact example copy.
4. Synthetic before/after payloads and IDs, field omissions, time meaning, eligibility per consumer, privacy surfaces, unsupported versions and restore behavior.
5. A failing regression, a positive control, an ambiguous case and a recovery test with expected values. Include exact runnable commands and manual checks.
6. Decision owner and status. If work crosses a review boundary, keep the blocked part proposed and identify independent work that can proceed.

**Reviewer prompt for Astra or an independent reviewer**

```text
Review the current packet and diff against docs/recording-design-review.md,
the matching PRD and UX requirements, and relevant research decision rows.
Look for one counterexample per affected reader, source, identity or surface.
Check the real code paths and actual test results. Distinguish verified behavior
from proposed behavior. Return acceptable, revise or unverified with exact
locations and a resolving test. List any owner or device decision separately.
Do not grant owner approvals or silently change scope.
```

## Checks

In a prepared Python 3.13 environment, verify `python -X utf8 -c "import guna_engine; print(guna_engine.__file__)"` points to this checkout. For a fresh environment use an isolated environment and the repo's `python -m pip install -e "engine[dev]"` when dependencies are available. No Gradle or live service is required to run engine tests. Use `-X utf8` for Python commands on Windows.

**H01 quick checks**

```shell
python -X utf8 -m pytest -q engine/tests/test_baselines.py
python -X utf8 -m pytest -q engine/tests/test_baselines.py engine/tests/test_sleep_night.py engine/tests/test_interval_entry.py
python -X utf8 -m ruff check engine
python -X utf8 -m ruff format --check engine
git diff --check
```

**Wider verification** before a PR, plus the affected tests in each packet

```shell
python -X utf8 tools/build_recording_map.py --check
python -X utf8 -m pytest -q engine
```

For Android changes, use JDK 17, the Android SDK and the repo's Gradle setup. CI uses Gradle 8.14.3. The checkout has no Gradle wrapper at the baseline. Run `gradle --no-daemon :app:assembleDebug :app:testDebugUnitTest` where available. Use `--offline` only with the necessary caches. Check the merged manifest and existing signing/permission checks. No key changes, device installation or personal restore. Mark TalkBack, real keyboard insets, large text, cold start, phone/watch sync and lock-screen behavior pending until actually tested.

## Verification log

**Planning pass · 23 December 2026 · `fdc6077`**

- Reproduced S1–S12, including S6 returning 8 h with 1/5 and S7 returning 7 h with a borrowed 1/5 and 2 wakes. S9 appeared on its start day only. See [exact inputs and output](recording-evidence.md).
- Extra H01 probes on unchanged code showed an equal-length tie returning quality 5 instead of 2 and a single wake bout returning null instead of 1. Explicit zero, draft and retraction exclusion, and removal of quality in a payload edit behaved correctly.
- H01's three-file test command passed 24 tests. A wider selection of baselines, regularity, night HR, HR tags, sleep night, sleep bouts, two lows, sign targets and Calendar passed 113 tests. These counts overlap. The tests do not yet assert the new H01 cases.
- Ruff lint passed, formatting passed for 247 files, and recording-map parity passed.
- The default Windows full run gave 4,381 passes and one `UnicodeDecodeError` in `test_kinds.py` when the platform defaulted to cp1252. Rerunning `python -X utf8 -m pytest -q engine/tests/test_kinds.py` passed all 127 tests in that file. The entire suite was not rerun in UTF-8 mode. Keep the data file unchanged.
- Documentation only. No production, test, schema, dependency or device changes.

### Copy for the next checkpoint

```text
Packet and status (in progress / verification pending / verified / blocked)
Base branch and revision
Changed files including untracked files
Reproduction and failing assertion
Behavior changed or work still in progress
Commands and actual results
Checks not run and why
Remaining decision or regression risk
Next packet or exact next action
```
