#!/usr/bin/env bash
# Run issues in order; stop at the first one that isn't merged.
# An issue with a file in mine/ was written by Claude on claude/build-<n>: adopt it instead of building.
cd /home/claude/harness
for n in "$@"; do
  if [ -f mine/$n ]; then
    git -C /home/user/guna-app worktree remove --force /home/claude/wt$n 2>/dev/null
    git -C /home/user/guna-app fetch -q origin main
    if [ -f mine/$n.picks ]; then  # a sub-agent's commits, built on unmerged branches: pick them onto main
      git -C /home/user/guna-app checkout -q -B claude/build-$n origin/main
      git -C /home/user/guna-app cherry-pick $(cat mine/$n.picks) >/dev/null || { git -C /home/user/guna-app cherry-pick --abort; echo "#$n: pick conflict"; exit 1; }
    else
      git -C /home/user/guna-app checkout -q claude/build-$n || { echo "#$n: no branch"; exit 1; }
      git -C /home/user/guna-app rebase -q origin/main || { git -C /home/user/guna-app rebase --abort; echo "#$n: rebase conflict"; exit 1; }
    fi
    mkdir -p runs/$n
    [ -f runs/$n/summary.json ] || python3 - "$n" <<'PY'
import json, sys
sys.path.insert(0, "/home/claude/harness")
import build
n = int(sys.argv[1])
_, issue = build.issue_text(n)
build.claim(n)
json.dump({"issue": n, "size": build.issue_size(issue), "files": [], "attempts": [], "escalate": []},
          open(f"runs/{n}/summary.json", "w"), indent=1)
PY
    python3 build.py adopt "$n" "$(cat mine/$n)" > runs/$n.log 2>&1
  else
    python3 build.py run "$n" > runs/$n.log 2>&1
  fi
  rc=$?
  out=$(python3 -c "import json;print(json.load(open('runs/$n/summary.json')).get('outcome'))" 2>/dev/null)
  # Escalated for a reason other than a sensitive path: the consultant triages once before Claude.
  if [ "$out" = "waiting for Claude" ] && [ ! -f runs/$n/consult.json ] && python3 -c "import json,sys;s=json.load(open('runs/$n/summary.json'));sys.exit(0 if any(not e.startswith('sensitive') for e in s.get('escalate',[])) and s.get('pr') else 1)"; then
    echo "#$n consulting ($(python3 build.py spend))"
    python3 build.py consult "$n" >> runs/$n.log 2>&1
    rc=$?
    out=$(python3 -c "import json;print(json.load(open('runs/$n/summary.json')).get('outcome'))" 2>/dev/null)
  fi
  echo "#$n rc=$rc outcome=$out $(python3 build.py spend)"
  if [ "$out" != "merged" ]; then tail -60 runs/$n.log; exit 1; fi
done
