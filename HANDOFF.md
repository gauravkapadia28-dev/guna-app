Continue the attended guna-app build session (gauravkapadia28-dev/guna-app). The previous session's machine ran out; this picks it up. Read CLAUDE.md and docs/queue.md first; the hard rules apply throughout.

## First steps in this session
1. Restore the harness: `git fetch origin claude/harness && git worktree add /home/claude/harness origin/claude/harness` (or check it out there and copy). It is the build loop: orc.py (OpenRouter calls), build.py (build/adopt/panel/fix/merge/resume/spend), queue.sh, fuzzy.py, sonnet_brief.md, mine/ (notes for issues written outside the builder; `mine/<n>.picks` = commit(s) to cherry-pick onto main), runs/ (per-issue summaries), ledger.json (spend), HANDOFF.md (this file).
2. Check `OPENROUTER_API_KEY` is set and openrouter.ai reachable; if not, stop and tell Gaurav which. Never print, log or commit the key. `python3 build.py spend` shows spend.
3. Fetch the Sonnet branches so the picks exist: `git fetch origin claude/build-339 claude/build-340 claude/build-341 claude/build-342`.
4. Schedule a message into this session for 3:40 am (after Gaurav's Claude limit resets) with send_later; confirm his time zone if not known.

## Budget and rules (unchanged)
- Hard stop at $10 total OpenRouter spend (build + final review). Spent so far: about $2.95 over 195 calls. Check after every run.
- Models: builder deepseek/deepseek-v4.1-flash-1214 (switched 14 Dec at Gaurav's request); builder_pro deepseek/deepseek-v4-pro; reviewer_a z-ai/glm-5.3-flash; reviewer_b anthropic/claude-haiku-5.5; judge deepseek/deepseek-v4-pro. ZDR was dropped by Gaurav; exclude 4-bit quantised providers; cap max_price.
- Send models only code, docs and synthetic data; never personal/ or *.personal.*, no real user, health or watch data. Nothing personal in the repo, issues, PRs or commits.
- Never touch signing, release workflows or tags. GitHub is REST only (`gh api`). Push with `git -c push.negotiate=true push -u origin <branch>`. Commit messages `#<issue>: <summary>` plus the attribution lines the session gives. GitHub comments end with the Claude Code footer.
- When continuing a cherry-pick or rebase, use `GIT_EDITOR=true git -c core.commentChar=';' ... --continue`, or git strips the `#<issue>:` subject line as a comment.

## Process (approved by Gaurav)
- Small issues: the cheap OpenRouter builder via `./queue.sh <issues...>` (one at a time: branch claude/build-<n>, local ruff+pytest, PR, CI, panel of two reviewers + judge, merge on pass).
- Medium issues: Claude Code sub-agents on Sonnet (Agent tool, model sonnet, background), each in its own worktree /home/claude/s<n> on branch claude/sonnet-<n>, following sonnet_brief.md; Opus reviews the diff, then writes `mine/<n>` (adopt note) and `mine/<n>.picks` (its commit hash) and pushes a backup to claude/build-<n>. The queue cherry-picks the picks onto main and runs the panel.
- Escalate to Opus when: a check fails twice, reviewers disagree, the judge rejects, or the change touches storage, backups, export, permissions, the manifest, network, the watch link, Samsung SDKs, CI workflows or a hard rule. Opus checks each panel point, fixes real ones (with tests), comments on the PR saying which points it accepted or rejected and why, then merges on green CI (`python3 build.py merge <n>`). Judge rejections have been mostly real bugs; reviewer B (Haiku) sometimes raises false blockers.
- CI flake: Robolectric `MavenArtifactFetcher` IOException in the android job is a download flake; re-run with `gh api -X POST repos/gauravkapadia28-dev/guna-app/actions/runs/<run_id>/rerun-failed-jobs` (build.py's wait_ci now does this itself up to twice).
- Revisions to the process: run them by Gaurav once first. Final decisions/recommendations: run them by him first.
- Report one line every few merges, with spend.

## State at handoff
- Merged this session through #332 (PR #397): #321, #322, #323, #324, #325, #326, #327, #328, #329, #330, #331, #332, and #386.
- #333 (written by Opus): was being adopted when the machine died. If `origin/claude/build-333` still ends at "#333: Wrap the field-type set" (48be64e) and no PR exists for it, redo the rebase onto origin/main. All conflicts are additive, so keep both sides: data/schemas/entry_kinds.schema.json (type enum gains both "interval_list" and "date"; keep max_items plus ref_kinds/min_days_after/max_days_after), engine/docs/store.md (both sections), engine/src/guna_engine/kinds.py (both function groups), store/store.py (imports union; call both check_intervals and check_dates on record and edit); engine/tests/test_entry_kinds.py FIELD_TYPES adds "date" after "interval_list"; skip the redundant "Wrap" commit. Then ruff format, full pytest (about 3600 pass), push, and run `./queue.sh 333 334 ...`. If a PR exists, check its CI and panel instead.
- Next in batch 1:
  - #334: builder (small).
  - #335, #336, #337: medium, need #334 merged first; launch Sonnet for each once it is.
  - #338: medium, after #337.
  - #339, #340, #341, #342: written by Sonnet and reviewed by Opus; picks are in mine/ (f1bac56, 9affdf3 on top of 339, 73897bf, 36d5162 on top of 341). If a pick conflicts, resolve it (usually an import line), make the resolved commit the new picks hash, and rerun the queue.
  - #343, #344: builder.
  - mine/335–338 are placeholders: the queue stops at 335 with "no branch" until Sonnet's work is adopted there.
- Batch 2 (plans #361/#362/#364):
  - Mine, already pushed: #365 (claude/build-365), #372 (claude/build-372), #380 (claude/build-380).
  - Small, for the builder: #366, #367, #371, #373, #378, #381, #384, #385.
  - Medium, for Sonnet: #368, #369, #370, #374, #375, #376, #377, #382, #383.
  - Each issue's "Depends on" line gives the order.
- Skip #271, #291, #294, #295 (they wait on Gaurav or the watch).
- Small leftovers:
  - #322: "End earlier" before a span's start gives a misleading message; fix it in a small follow-up.
  - Remind Gaurav at the end to make the repo private again; it is temporarily public.
- When everything is merged: ask Gaurav for the review spec and run the review with what is left of the $10.

## State at pause (15 Dec, ~02:45 UTC)
- Merged: batch 1 (#333–#344) and batch 2 #365, #366, #367, #372, #373, #380, #381.
- #368: merged (PR 417) after Opus fixed the panel points.
- Adopted, waiting for the queue, in order: #369, #370 (stacked on #368), #374, #375 (stacked on #374). Run `./queue.sh 369 370 374 375`; the picks carry only each issue's own commit. Expect pick conflicts in engine/tests/missing_data.py and bridge.py/bridge.md (#368 and #374 both add a reading); keep both sides.
- Next: Sonnet for #382 (after 368, 373, 380, 381), #376 and #377 (after 375); builder for #371 (after 368) and #378 (after 375); then #383, #384, #385.
- Follow-ups to open: the instants that `to_json` writes (two_lows, agni, gunas) end in +00:00, not the bridge's Z. #322 "End earlier" before a span's start gives a misleading message.
- Spend: $5.79 by key_delta (sum_cost $3.69); outside use of the key inflates key_delta.

## Process change approved by Gaurav (15 Dec), to save Claude usage
- Cap raised to $15 (orc.HARD_STOP). Spend counts the build's own calls only (ledger sum_cost), Gaurav's choice on 15 Dec; key_delta is still printed but other use of the key doesn't count.
- Medium issues: no Sonnet sub-agents. `build.py run` builds them with Kimi K3.1 Pro (`builder_pro`, fp8/bf16 providers only, about $2/$10.5 per M), GPT-6.2 Sol (`builder_sol`) after two failed attempts and for the last CI fix. Small issues: Flash builder, Kimi for the last try.
- Judge: Gemini 4 Hydrogen (high), told to verify each point against the code and drop disproved ones. Reviewers unchanged (GLM 5.3 Flash, Haiku 5.5).
- Escalations: `queue.sh` runs `build.py consult <n>` once when an issue is escalated for anything but a sensitive path. The consultant (GPT-6.2 Sol, high) accepts or rejects each panel point against the code, fixes the accepted ones with tests, runs local checks, pushes, posts a PR comment, then CI and the panel run again. Non-sensitive: merges if the panel passes. Sensitive paths still stop for Claude's sign-off: read runs/<n>/summary.json (consult.notes_for_claude) and the diff, then `python3 build.py merge <n>`.
- Backup: Qwen4-Max (`backup`) is tried once when a builder, consultant or judge call fails outright.
- Claude's own work: start queues, read summaries and consultant notes, sign off sensitive changes, resolve pick conflicts. Keep Claude's reading short.
- In a new session, update the Claude-Session link in build.py (commit()) and sonnet_brief.md.

## State at pause (15 Dec, second session)
- Merged this session: #382 (PR 418), #369 (419), #370 (420), #374 (421, Claude signed off: counts fields not pieces, per the judge), #375.
- #376 was building when Gaurav asked to pause; the queue loop was stopped after it. Check runs/376/summary.json: if merged, carry on; if waiting for Claude, sign off or resume.
- Next: `./queue.sh 376 377 371 378 383 384 385` (skip any already merged).
- A fresh container needs `pip install --break-system-packages -e "engine[dev]"` before any run, or every attempt fails on missing ruff (cost $0.66 once).
- Picks rewritten after conflict resolution: mine/370.picks c5dd751, 374 aacb974, 375 d3af615 (all merged now).
- Spend counts sum_cost only (Gaurav, 15 Dec). key_delta keeps rising from outside use.
- #377: all 4 builder attempts failed engine/tests/test_gunas_methods.py (wrong expected values/basis, runner stored nothing). Needs a Claude fix or a fresh build; #383-#385 may depend on it. runs/377/summary.json has the failures.
