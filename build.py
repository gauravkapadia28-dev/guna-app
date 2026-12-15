#!/usr/bin/env python3
"""Build one issue with cheap models, check it, open a PR, wait for CI, run the panel.

Usage:
  build.py run <issue>        # claim, build, check, PR, CI (with fix rounds), panel, merge or escalate
  build.py panel <issue>      # re-run the panel on the PR's current diff
  build.py consult <issue>    # escalation triage: the consultant checks panel points, fixes real ones, CI, panel
  build.py merge <issue>      # squash-merge the PR (after Claude's own pass)
  build.py spend              # print spend so far
Writes runs/<issue>/summary.json and prints a short summary only.
"""

from __future__ import annotations

import fnmatch
import json
import re
import subprocess
import sys
import time
from pathlib import Path

import orc

REPO = Path("/home/user/guna-app")
R = "repos/gauravkapadia28-dev/guna-app"
RUNS = orc.HERE / "runs"
MAX_LOCAL_RETRIES = 2
MAX_CI_FIXES = 2
FILE_CAP = 80_000
CONTEXT_CAP = 450_000

FORBIDDEN = ["personal/*", "*/personal/*", "*.personal.*", "*.keystore", "*.jks"]
SENSITIVE_PATHS = [
    "engine/src/guna_engine/store/*", "engine/src/guna_engine/backup.py", "engine/src/guna_engine/export.py",
    "engine/src/guna_engine/pack.py", "app/src/main/AndroidManifest.xml", "*/AndroidManifest.xml",
    ".github/*", "CLAUDE.md", "docs/adr/*", "docs/queue.md", "wear/*", "*build.gradle.kts",
    "settings.gradle.kts", "gradle/*", "app/src/main/kotlin/app/guna/tracker/backup/*",
    "app/src/main/kotlin/app/guna/tracker/settings/Export*", "tools/*", "*/xml/data_extraction*",
    "*/xml/backup_rules*", "app/src/test/kotlin/app/guna/tracker/ManifestPrivacyTest.kt",
]
SENSITIVE_WORDS = [
    r"android\.permission", r"\bINTERNET\b", r"HttpURLConnection", r"okhttp", r"retrofit", r"java\.net\.",
    r"\bsocket\b", r"urllib", r"requests\.", r"samsung", r"Wearable", r"MessageClient", r"DataClient",
    r"allowBackup", r"signingConfig", r"CREATE TABLE", r"ALTER TABLE", r"schema_version",
]

HARD_RULES = """Hard rules (never break):
1. On-device only: no INTERNET permission, no analytics/crash/ads/cloud/sync SDKs, no networking code or libraries. Auto-backup off.
2. No personal data: use synthetic examples only in code, tests and fixtures.
3. Entries always start with the user: no timed prompts, reminders or notifications asking for input. Detected data becomes an unconfirmed draft.
4. Two clocks: entries store occurred_at with a precision and logged_at (never edited). Edits create versions; nothing is overwritten or deleted. Frozen engine offers are never rewritten.
5. Safety gates G0-G3; never suggest medicine changes, fasting, skipped meals, alcohol/cannabis as regulator, purification procedures, or >1 night of reduced sleep.
6. Classical rules are priors with source citations; never presented as established.
Missing data (ADR-003): optional inputs; gaps are unknown, never zero; results report inputs used and lacking.
Style: Python 3.13, type hints, small pure functions, standard library only in core modules, ruff-clean (line length per pyproject), every public function tested. Kotlin: official style, UI state in ViewModels, no networking libraries."""


def sh(cmd: str, cwd: Path = REPO, timeout: int = 1800) -> tuple[int, str]:
    p = subprocess.run(cmd, shell=True, cwd=cwd, capture_output=True, text=True, timeout=timeout)
    return p.returncode, (p.stdout + p.stderr)


def gh(path: str, *args: str) -> object:
    for wait in (5, 15, 30, 0):  # a just-created PR can 404 for a few seconds
        p = subprocess.run(["gh", "api", path, *args], capture_output=True, text=True)
        if p.returncode == 0 or "404" not in p.stderr or not wait:
            break
        time.sleep(wait)
    if p.returncode != 0:
        raise RuntimeError(f"gh api {path} failed: {p.stderr[:300]}")
    return json.loads(p.stdout) if p.stdout.strip() else None


def tail(s: str, n: int = 6000) -> str:
    return s if len(s) <= n else "...\n" + s[-n:]


def forbidden(path: str) -> bool:
    return any(fnmatch.fnmatch(path, f) for f in FORBIDDEN)


def tree() -> str:
    _, out = sh("git ls-files")
    keep = [f for f in out.splitlines() if not forbidden(f) and "/res/drawable" not in f and not f.endswith((".png", ".jar", ".keystore", ".aar", ".gunaexp", ".gunabak"))]
    return "\n".join(keep)


def read_files(paths: list[str]) -> tuple[str, list[str]]:
    parts, used, total = [], [], 0
    for p in dict.fromkeys(paths):
        p = p.strip().lstrip("./")
        if not p or forbidden(p):
            continue
        f = REPO / p
        if not f.is_file():
            continue
        txt = f.read_text(errors="replace")
        if len(txt) > FILE_CAP:
            txt = txt[:FILE_CAP] + "\n...[truncated]"
        if total + len(txt) > CONTEXT_CAP:
            break
        total += len(txt)
        used.append(p)
        parts.append(f"===== FILE: {p} =====\n{txt}")
    return "\n\n".join(parts), used


def issue_text(n: int) -> tuple[str, str]:
    i = gh(f"{R}/issues/{n}")
    comments = gh(f"{R}/issues/{n}/comments?per_page=100") or []
    extra = "\n\n".join(c["body"] for c in comments if not c["body"].startswith("Claimed by"))
    return i["title"], f"# Issue #{n}: {i['title']}\n\n{i['body']}\n\n## Comments\n{extra}"


# ---------- model prompts ----------

PLAN_SCHEMA = {
    "type": "object",
    "properties": {"files": {"type": "array", "items": {"type": "string"}}, "approach": {"type": "string"}},
    "required": ["files", "approach"],
    "additionalProperties": False,
}
BUILD_SCHEMA = {
    "type": "object",
    "properties": {
        "summary": {"type": "string"},
        "edits": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {"path": {"type": "string"}, "search": {"type": "string"}, "replace": {"type": "string"}},
                "required": ["path", "search", "replace"],
                "additionalProperties": False,
            },
        },
        "notes": {"type": "string"},
    },
    "required": ["summary", "edits", "notes"],
    "additionalProperties": False,
}
REVIEW_SCHEMA = {
    "type": "object",
    "properties": {
        "verdict": {"type": "string", "enum": ["pass", "fail"]},
        "criteria_met": {"type": "boolean"},
        "problems": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "severity": {"type": "string", "enum": ["blocker", "major", "minor"]},
                    "file": {"type": "string"},
                    "problem": {"type": "string"},
                },
                "required": ["severity", "file", "problem"],
                "additionalProperties": False,
            },
        },
        "hard_rule_concerns": {"type": "array", "items": {"type": "string"}},
    },
    "required": ["verdict", "criteria_met", "problems", "hard_rule_concerns"],
    "additionalProperties": False,
}
JUDGE_SCHEMA = {
    "type": "object",
    "properties": {
        "verdict": {"type": "string", "enum": ["accept", "reject"]},
        "reasons": {"type": "array", "items": {"type": "string"}},
        "required_fixes": {"type": "array", "items": {"type": "string"}},
    },
    "required": ["verdict", "reasons", "required_fixes"],
    "additionalProperties": False,
}

BUILDER_SYS = f"""You are a careful senior engineer implementing one GitHub issue in the guna-app repo (Python engine `engine/`, Android Kotlin/Compose app `app/`).
{HARD_RULES}
Implement the issue completely, including tests and docs, as a list of search/replace edits.
Edit rules:
- Each edit is {{"path", "search", "replace"}}. "search" is a block copied EXACTLY from the file as shown (character for character, including indentation), long enough to occur exactly once in the file; it is replaced by "replace". Edits to one file apply in order, each to the result of the previous.
- To create a new file, or to rewrite a whole file, use "search": "" and put the complete file in "replace".
- Keep search blocks short (3-15 lines) but unique. Never use line numbers. Do not touch files you were not shown except to create new ones.
Keep the change minimal and in scope. Do not modify CI, signing, keystores, or release workflows.
Respond with JSON only: {{"summary": one paragraph of what changed, "edits": [...], "notes": anything a reviewer should know}}."""

PLAN_SYS = """You plan which repository files an engineer must see to implement a GitHub issue. Pick the files to change plus the closest existing tests and the modules they call (at most 18 paths, from the given tree only). Respond with JSON: {"files": [...], "approach": short plan}."""

REVIEW_SYS = f"""You review a pull request diff for the guna-app repo against its issue. Check: correctness, whether every acceptance criterion is met and tested, scope, and the hard rules.
{HARD_RULES}
Verdict "fail" only for real defects (bugs, missing acceptance criteria, missing tests, hard-rule breaks, out-of-scope changes). Style nits are "minor" and do not fail. Respond with JSON only."""

JUDGE_SYS = f"""You are the judge for a pull request in guna-app. You get the issue, the diff, the local and CI check results, and two independent reviews. Decide accept or reject. Reject only for real defects that a reviewer showed or that you find (bugs, unmet acceptance criteria, missing tests, hard-rule breaks, out-of-scope changes); list required fixes concretely. Do not reject for style.
Verify every point against the code before you rely on it: find the lines in the diff or the related files that show the defect. Reviewers are often wrong; drop a point the code disproves (for example a filter that a called function already applies, or a test that already exists under another name) and say so in your reasons. A required fix must name the file and what to change. If an earlier consultant round is shown, do not repeat a point it rejected unless you can show from the code that its reason is wrong.
{HARD_RULES}
Respond with JSON only."""


CONSULT_SCHEMA = {
    "type": "object",
    "properties": {
        "points": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "source": {"type": "string"},
                    "point": {"type": "string"},
                    "verdict": {"type": "string", "enum": ["accept", "reject"]},
                    "reason": {"type": "string"},
                },
                "required": ["source", "point", "verdict", "reason"],
                "additionalProperties": False,
            },
        },
        "edits": BUILD_SCHEMA["properties"]["edits"],
        "summary": {"type": "string"},
        "notes_for_claude": {"type": "string"},
    },
    "required": ["points", "edits", "summary", "notes_for_claude"],
    "additionalProperties": False,
}

CONSULT_SYS = f"""You are the senior consultant for a pull request in the guna-app repo that the automatic panel escalated. You get the issue (the spec), the PR diff, the current files on the PR branch, the panel's reviews and judge verdict, and any CI failure.
{HARD_RULES}
Your job:
1. Take every point the reviewers and the judge raised (and any CI failure). For each, check it against the code and the spec yourself: quote or name the lines that prove or disprove it. Verdict "accept" only for a real defect against the spec, the hard rules, the ADRs or correctness; "reject" when the code disproves it, the spec asks otherwise, or it is style or out of scope. Give a short, concrete reason a reviewer can check.
2. Fix every accepted point with search/replace edits against the CURRENT files as shown, including tests that would fail without the fix. Keep fixes minimal and in scope; follow the spec where a reviewer disagrees with it.
3. Edit rules: each edit is {{"path", "search", "replace"}}; "search" is copied EXACTLY from the file as shown and occurs once; "search": "" with the whole file in "replace" creates or rewrites a file. Never touch CI workflows, signing, keystores or release files.
4. "summary": one paragraph on what you changed. "notes_for_claude": anything the lead engineer must decide or check (spec ambiguities, a hard-rule question, a change you were unsure of); empty if none.
Respond with JSON only."""


def plan(n: int, issue: str) -> tuple[list[str], str]:
    p = orc.call("builder", PLAN_SYS, f"{issue}\n\n## Repository tree\n{tree()}", PLAN_SCHEMA, f"#{n}:plan", 20000)
    files = [f for f in p.get("files", []) if isinstance(f, str)][:18]
    # also any path named in the issue text
    files += re.findall(r"`((?:engine|app|data|docs|tools|\.github)/[^`\s]+\.\w+)`", issue)
    return files, p.get("approach", "")


def build(n: int, issue: str, files: list[str], approach: str, feedback: str, role: str) -> dict:
    ctx, used = read_files(["CLAUDE.md", "engine/pyproject.toml", *files])
    user = f"{issue}\n\n## Planned approach\n{approach}\n\n## Files\n{ctx}"
    if feedback:
        user += ("\n\n## Your previous attempt failed\nUnless the note below says otherwise, your earlier edits "
                 "were undone: produce a complete new set of edits against the files exactly as shown above.\n\n"
                 + feedback)
    return orc.call(role, BUILDER_SYS, user, BUILD_SCHEMA, f"#{n}:{role}", 64000)


# ---------- git and checks ----------

def diff_paths(diff: str) -> list[str]:
    paths = set()
    for m in re.finditer(r"^(?:\+\+\+|---) (?:[ab]/)?(\S+)", diff, re.M):
        if m.group(1) != "/dev/null":
            paths.add(m.group(1))
    return sorted(paths)


def fresh_branch(n: int) -> str:
    b = f"claude/build-{n}"
    sh("git fetch -q origin main")
    sh("git reset -q --hard && git clean -qfd -e personal")
    sh(f"git checkout -q -B {b} origin/main")
    return b


def apply_diff(diff: str, run: Path, k: int) -> tuple[bool, str]:
    if not diff.endswith("\n"):
        diff += "\n"
    pf = run / f"attempt{k}.diff"
    pf.write_text(diff)
    bad = [p for p in diff_paths(diff) if forbidden(p)]
    if bad:
        return False, f"diff touches forbidden paths: {bad}"
    rc, out = sh(f"git apply --recount --whitespace=nowarn {pf}")
    if rc == 0:
        return True, "git apply"
    rc2, out2 = sh(f"patch -p1 --fuzz=3 -F3 --no-backup-if-mismatch -r - < {pf}")
    if rc2 == 0:
        return True, "patch --fuzz"
    sh("git reset -q --hard && git clean -qfd -e personal")
    import fuzzy

    ok3, out3 = fuzzy.apply(diff, REPO)
    if ok3:
        return True, "fuzzy"
    sh("git reset -q --hard && git clean -qfd -e personal")
    return False, f"patch did not apply.\ngit apply: {tail(out, 1200)}\nby content: {tail(out3, 1200)}"


def apply_edits(edits: list, run: Path, k: int, partial: bool = False) -> tuple[bool, str]:
    """Apply search/replace edits; all or nothing, unless ``partial`` and only a few fail.

    With ``partial``, when at most a quarter of the edits (and at most 4) fail, the rest are
    written and the message starts with ``partial:`` so the caller can ask for the remainder.
    """
    (run / f"attempt{k}.edits.json").write_text(json.dumps(edits, indent=1))
    if not isinstance(edits, list) or not edits:
        return False, "no edits given"
    bad = sorted({e.get("path", "") for e in edits if forbidden(e.get("path", ""))})
    if bad:
        return False, f"edits touch forbidden paths: {bad}"
    pending: dict[str, str | None] = {}
    errors = []
    for i, e in enumerate(edits):
        path = str(e.get("path", "")).lstrip("/")
        if path.startswith(("a/", "b/")) and not (REPO / path).exists():
            path = path[2:]
        target = REPO / path
        if ".." in Path(path).parts or not path:
            errors.append(f"edit {i}: bad path {path!r}")
            continue
        if path not in pending:
            pending[path] = target.read_text() if target.exists() else None
        text, search, repl = pending[path], e.get("search", ""), e.get("replace", "")
        if search == "":
            pending[path] = repl
            continue
        if text is None:
            errors.append(f"edit {i}: {path} does not exist (use search \"\" to create it)")
            continue
        count = text.count(search)
        if count == 1:
            pending[path] = text.replace(search, repl, 1)
            continue
        # tolerate trailing-whitespace and indentation-free mismatches, if still unique
        def norm(block: str) -> list[str]:
            return [l.rstrip() for l in block.strip("\n").splitlines()]
        lines, want = text.splitlines(keepends=True), norm(search)
        hits = [j for j in range(len(lines) - len(want) + 1)
                if [l.rstrip() for l in lines[j:j + len(want)]] == want]
        if len(hits) != 1:
            hits = [j for j in range(len(lines) - len(want) + 1)
                    if [l.strip() for l in lines[j:j + len(want)]] == [w.strip() for w in want]]
        if count == 0 and len(hits) == 1:
            j = hits[0]
            end = "\n" if repl and not repl.endswith("\n") else ""
            pending[path] = "".join(lines[:j]) + repl + end + "".join(lines[j + len(want):])
            continue
        where = "occurs " + str(count) + " times" if count else "was not found"
        errors.append(f"edit {i} ({path}): search block {where}; first line: {search.strip().splitlines()[0][:120]!r}")
    if errors and partial and len(errors) <= min(4, max(1, len(edits) // 4)):
        for path, text in pending.items():
            (REPO / path).parent.mkdir(parents=True, exist_ok=True)
            (REPO / path).write_text(text or "")
        return False, f"partial: {len(edits) - len(errors)} of {len(edits)} edits applied; these failed:\n" + "\n".join(errors)
    if errors:
        return False, "edits did not apply (nothing was changed):\n" + "\n".join(errors[:12])
    for path, text in pending.items():
        (REPO / path).parent.mkdir(parents=True, exist_ok=True)
        (REPO / path).write_text(text or "")
    return True, "edits"


def local_checks(paths: list[str]) -> tuple[bool, str]:
    if not any(p.startswith("engine/") for p in paths):
        return True, "no engine files changed; engine checks skipped (app is checked in CI)"
    sh("python3 -m ruff format -q engine")
    rc, out = sh("python3 -m ruff check engine")
    if rc != 0:
        sh("python3 -m ruff check -q --fix engine")
        rc, out = sh("python3 -m ruff check engine")
        if rc != 0:
            return False, "ruff check:\n" + tail(out, 4000)
    rc, out = sh("python3 -m pytest -q -x -p no:cacheprovider engine 2>&1 | tail -60", timeout=2400)
    if "failed" in out or "error" in out.lower().split("passed")[-1] or rc != 0:
        if re.search(r"\d+ passed", out) and not re.search(r"\d+ (failed|error)", out):
            return True, tail(out, 300)
        return False, "pytest:\n" + tail(out, 5000)
    return True, tail(out, 300)


def sensitive(paths: list[str], diff: str) -> list[str]:
    hits = [p for p in paths if any(fnmatch.fnmatch(p, s) for s in SENSITIVE_PATHS)]
    added = "\n".join(l for l in diff.splitlines() if l.startswith("+") and not l.startswith("+++"))
    hits += [f"word:{w}" for w in SENSITIVE_WORDS if re.search(w, added, re.I)]
    return hits


# ---------- GitHub ----------

def claim(n: int) -> None:
    labels = [l["name"] for l in gh(f"{R}/issues/{n}")["labels"]]
    if "status:claimed" not in labels:
        gh(f"{R}/issues/{n}/labels", "-X", "POST", "-f", "labels[]=status:claimed")
        for l in ("status:ready", "status:blocked"):
            if l in labels:
                gh(f"{R}/issues/{n}/labels/{l}", "-X", "DELETE")
        t = time.strftime("%Y-%m-%d %H:%M UTC", time.gmtime())
        gh(f"{R}/issues/{n}/comments", "-f", f"body=Claimed by the attended build session, {t}.\n\n---\n_Generated by [Claude Code](https://claude.ai/code)_")


def find_pr(branch: str) -> dict | None:
    prs = gh(f"{R}/pulls?state=open&head=gauravkapadia28-dev:{branch}") or []
    return prs[0] if prs else None


def push(branch: str) -> None:
    for i in range(4):
        rc, out = sh(f"git -c push.negotiate=true push -q -f -u origin {branch}")
        if rc == 0:
            return
        time.sleep(2 ** (i + 1))
    raise RuntimeError("push failed: " + tail(out, 500))


def commit(n: int, title: str, summary: str) -> None:
    msg = f"#{n}: {title}\n\n{summary[:1500]}\n\nCo-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>\nClaude-Session: https://claude.ai/code/session_013zovQVsYgetfyDVnAKvTdH\n"
    (RUNS / "msg.txt").write_text(msg)
    sh("git add -A && git reset -q personal 2>/dev/null; true")
    if not sh("git status --porcelain")[1].strip():
        return  # already committed (a branch Claude wrote)
    rc, out = sh(f"git commit -q -F {RUNS / 'msg.txt'}")
    if rc != 0:
        raise RuntimeError("commit failed: " + tail(out, 500))


def open_pr(n: int, branch: str, title: str, summary: str, checks: str) -> int:
    pr = find_pr(branch)
    if pr:
        return pr["number"]
    body = (
        f"Closes #{n}\n\n**What changed**\n{summary}\n\n**How it was checked**\nLocal: {checks.strip()[-300:]}\n"
        "CI builds the app and runs the engine and app tests. A review panel checks the final diff.\n\n"
        "🤖 Generated with [Claude Code](https://claude.com/claude-code)\n\nhttps://claude.ai/code/session_013zovQVsYgetfyDVnAKvTdH"
    )
    pr = gh(f"{R}/pulls", "-f", f"title=#{n}: {title}", "-f", f"head={branch}", "-f", "base=main", "-f", f"body={body}")
    return pr["number"]


def wait_ci(pr: int) -> tuple[str, str]:
    sha = sh("git rev-parse HEAD")[1].strip()
    for _ in range(40):  # the PR head can lag a push; never read a stale commit's result
        if gh(f"{R}/pulls/{pr}")["head"]["sha"] == sha:
            break
        time.sleep(6)
    time.sleep(20)  # let the new check runs register
    rc, out = sh(f"tools/wait-for-ci.sh {pr} 30", timeout=2100)
    if rc == 1 and re.search(r"red: detect \(", out):  # engine and android never ran
        for c in gh(f"{R}/commits/{sha}/check-runs")["check_runs"]:
            if c["name"] == "detect":
                notes = gh(f"{R}/check-runs/{c['id']}/annotations") or []
                if any("spending limit" in (a.get("message") or "") or "payments" in (a.get("message") or "") for a in notes):
                    raise SystemExit("CI DISABLED: GitHub refuses to start jobs (billing). Stopping.")
        runs = gh(f"{R}/commits/{sha}/check-runs")["check_runs"]
        for c in runs:
            m = re.search(r"/actions/runs/(\d+)/", c.get("details_url") or "")
            if c["name"] == "detect" and m and c.get("app", {}).get("slug") == "github-actions":
                gh(f"{R}/actions/runs/{m.group(1)}/rerun-failed-jobs", "-X", "POST")
                time.sleep(30)
                rc, out = sh(f"tools/wait-for-ci.sh {pr} 30", timeout=2100)
                break
    if sha[:7] not in out:
        return "pending", out + f"\n(expected {sha[:7]})"
    state = "green" if rc == 0 else "red" if rc == 1 else "pending"
    log = ""
    if state == "red":
        cs = gh(f"{R}/issues/{pr}/comments?per_page=100") or []
        fails = [c["body"] for c in cs if c["body"].startswith("### CI failure")]
        log = fails[-1] if fails else out
        if "MavenArtifactFetcher" in log and getattr(wait_ci, "_flaky", 0) < 2:
            # Robolectric's jar download flaked on the runner: re-run, don't "fix" the code.
            wait_ci._flaky = getattr(wait_ci, "_flaky", 0) + 1
            for c in gh(f"{R}/commits/{sha}/check-runs")["check_runs"]:
                m = re.search(r"/actions/runs/(\d+)/", c.get("details_url") or "")
                if c.get("conclusion") == "failure" and m and c.get("app", {}).get("slug") == "github-actions":
                    gh(f"{R}/actions/runs/{m.group(1)}/rerun-failed-jobs", "-X", "POST")
                    time.sleep(60)
                    return wait_ci(pr)
    return state, out.strip() + ("\n" + tail(log, 7000) if log else "")


def pr_diff(pr: int) -> str:
    files = gh(f"{R}/pulls/{pr}/files?per_page=100") or []
    return "\n".join(f"--- {f['filename']} ({f['status']})\n{f.get('patch', '[binary or too large]')}" for f in files)


def panel(n: int, issue: str, diff: str, checks: str, files: list[str] | None = None) -> dict:
    ctx = ""
    if files:
        sh("git fetch -q origin main")
        parts, total = [], 0
        for f in dict.fromkeys(files):
            if forbidden(f):
                continue
            rc, txt = sh(f"git show origin/main:{f}")
            if rc != 0 or total + len(txt) > 200_000:
                continue
            total += len(txt)
            parts.append(f"===== {f} (before the change) =====\n{txt}")
        ctx = "\n\n## Related files before the change (check the diff against their contracts: keys, signatures, JSON shapes)\n" + "\n\n".join(parts)
    user = f"{issue}\n\n## Checks\n{checks}\n\n## Diff\n{diff}{ctx}"
    consulted = RUNS / str(n) / "consult.json"
    if consulted.exists():
        points = json.loads(consulted.read_text()).get("points", [])
        user += "\n\n## Earlier consultant round (points it accepted were fixed in this diff)\n" + json.dumps(points, indent=1, ensure_ascii=False)
    out = {}
    for role in ("reviewer_a", "reviewer_b"):
        try:
            out[role] = orc.call(role, REVIEW_SYS, user, REVIEW_SCHEMA, f"#{n}:{role}", 16000)
        except orc.BudgetStop:
            raise
        except Exception as e:
            out[role] = {"verdict": "error", "error": str(e)[:300]}
    jr = json.dumps({k: out[k] for k in ("reviewer_a", "reviewer_b")}, indent=1)
    try:
        out["judge"] = orc.call("judge", JUDGE_SYS, f"{user}\n\n## Reviews\n{jr}", JUDGE_SCHEMA, f"#{n}:judge", 16000)
    except orc.BudgetStop:
        raise
    except Exception as e:
        out["judge"] = {"verdict": "error", "error": str(e)[:300]}
    return out


def save(run: Path, s: dict) -> None:
    (run / "summary.json").write_text(json.dumps(s, indent=1))


def brief(s: dict) -> None:
    keys = ["issue", "outcome", "pr", "attempts", "ci", "panel_short", "consult", "escalate", "spend"]
    print(json.dumps({k: s.get(k) for k in keys if k in s}, indent=1))


def panel_short(p: dict) -> dict:
    r = {}
    for k in ("reviewer_a", "reviewer_b"):
        v = p.get(k, {})
        r[k] = v.get("verdict") + ": " + "; ".join(f"[{x['severity']}] {x['problem'][:160]}" for x in v.get("problems", []) if x.get("severity") != "minor")[:700] if v.get("verdict") != "error" else "error " + v.get("error", "")
    j = p.get("judge", {})
    r["judge"] = (j.get("verdict") or "error") + ": " + " | ".join((j.get("required_fixes") or j.get("reasons") or [j.get("error", "")]))[:900]
    return r


# ---------- main flows ----------

def issue_size(issue: str) -> str:
    """The issue's **Size:** (S, M or L); unknown reads as M."""
    m = re.search(r"\*\*Size:\*\*\s*([SML])\b", issue)
    return m.group(1) if m else "M"


def untouched(issue: str, changed: list[str]) -> list[str]:
    """Files (or folders) the issue's Files section names that the change did not touch."""
    m = re.search(r"\*\*Files\*\*\s*\n(.+?)(?:\n\s*\n\*\*|\Z)", issue, re.S)
    if not m:
        return []
    names = re.findall(r"`?((?:engine|app|data|docs|tools|\.github)/[\w./-]+)`?", m.group(1))
    missing = []
    for name in dict.fromkeys(names):
        name = name.rstrip(".,;:")
        if name.endswith("/"):
            if not any(c.startswith(name) for c in changed):
                missing.append(name)
        elif "." in name.rsplit("/", 1)[-1] and name not in changed:
            missing.append(name)
    return missing


def run_issue(n: int) -> dict:
    run = RUNS / str(n)
    run.mkdir(parents=True, exist_ok=True)
    s: dict = {"issue": n, "attempts": [], "escalate": []}
    title, issue = issue_text(n)
    for forbidden_word in ("personal/",):
        pass
    claim(n)
    files, approach = plan(n, issue)
    s["files"] = files
    feedback, ok, branch, result = "", False, "", {}
    medium = issue_size(issue) != "S"
    s["size"] = "M" if medium else "S"
    tries = MAX_LOCAL_RETRIES + (2 if medium else 1)  # V4 Pro attempts are cheap enough for one more
    repair = False
    for k in range(tries):
        (run / "progress.json").write_text(json.dumps(s["attempts"], indent=1))  # readable mid-run
        # Medium issues go to Kimi from the start, GPT-6.2 Sol after two failed attempts;
        # small ones to Flash, Kimi for the last try.
        if medium:
            role = "builder_pro" if k < 2 else "builder_sol"
        else:
            role = "builder_pro" if k == tries - 1 else "builder"
        show = files
        if repair:  # keep the applied edits; show the current files, new ones included
            _, now = sh("git status --porcelain -uall")
            show = list(dict.fromkeys(files + [l[3:].strip() for l in now.splitlines()]))
        else:
            branch = fresh_branch(n)
        repair = False
        try:
            result = build(n, issue, show, approach, feedback, role)
        except orc.BudgetStop:
            raise
        except Exception as e:
            s["attempts"].append({"k": k, "role": role, "error": str(e)[:300]})
            feedback = f"Your output could not be used: {e}"
            continue
        if "edits" in result:
            applied, how = apply_edits(result.get("edits"), run, k, partial=k < tries - 1)
        else:
            applied, how = apply_diff(result.get("diff", ""), run, k)
        if not applied:
            s["attempts"].append({"k": k, "role": role, "apply": how[:300]})
            if how.startswith("partial:"):
                repair = True
                feedback = (how + "\n\nThe files shown are the CURRENT state, with your other edits already "
                            "applied. Output only the edits still needed to finish the issue; do not repeat "
                            "edits that already applied.")
            else:
                feedback = how
            continue
        _, changed = sh("git status --porcelain -uall")
        paths = sorted({l[3:].strip() for l in changed.splitlines()})
        missing = untouched(issue, paths)
        if missing:  # an incomplete diff: send it back before spending a test run
            s["attempts"].append({"k": k, "role": role, "apply": how, "checks": f"missing {missing}"})
            feedback = ("Your diff is incomplete. The issue's Files section lists these, and your diff "
                        f"changed none of them: {missing}. Produce one complete diff covering every "
                        "change the spec asks for, including tests and docs.")
            sh("git reset -q --hard && git clean -qfd -e personal")
            continue
        good, out = local_checks(paths)
        s["attempts"].append({"k": k, "role": role, "apply": how, "checks": "pass" if good else out[-400:]})
        if good:
            ok, s["local_checks"] = True, out
            break
        feedback = out
        sh("git reset -q --hard && git clean -qfd -e personal")
    if not ok:
        s["outcome"], s["escalate"] = "local checks failed after retries", ["checks failed twice"]
        s["spend"] = round(orc.spend(), 4)
        save(run, s)
        return s
    full_diff = sh("git diff HEAD")[1] + "".join(
        sh(f"git diff --no-index /dev/null {p}")[1] for p in sh("git ls-files --others --exclude-standard")[1].split()
    )
    s["changed"] = diff_paths(full_diff)
    s["escalate"] += [f"sensitive: {h}" for h in sensitive(s["changed"], full_diff)]
    commit(n, title, result.get("summary", ""))
    push(branch)
    pr = open_pr(n, branch, title, result.get("summary", ""), s.get("local_checks", ""))
    s["pr"] = pr
    save(run, s)
    return finish(n, s, run, issue, files, approach, branch)


def finish(n: int, s: dict, run: Path, issue: str, files: list[str], approach: str, branch: str) -> dict:
    pr = s["pr"]
    sh(f"git checkout -q {branch}")
    ci_state, ci_out = wait_ci(pr)
    fixes = 0
    while ci_state == "red" and fixes < MAX_CI_FIXES:
        fixes += 1
        if s.get("size") == "M":
            role = "builder_sol" if fixes == MAX_CI_FIXES else "builder_pro"
        else:
            role = "builder_pro" if fixes == MAX_CI_FIXES else "builder"
        sh(f"git checkout -q {branch}")
        cur_files = list(dict.fromkeys(files + s["changed"]))
        fb = f"The diff was applied and pushed, and CI failed. The files you see are the CURRENT state (with your change). Produce edits against them that fix the failure.\n{ci_out}"
        try:
            res = build(n, issue, cur_files, approach, fb, role)
        except orc.BudgetStop:
            raise
        except Exception as e:
            s["attempts"].append({"ci_fix": fixes, "error": str(e)[:300]})
            continue
        applied, how = apply_edits(res.get("edits"), run, 10 + fixes) if "edits" in res else apply_diff(res.get("diff", ""), run, 10 + fixes)
        if not applied:
            s["attempts"].append({"ci_fix": fixes, "apply": how[:300]})
            continue
        _, changed = sh("git status --porcelain")
        good, out = local_checks(sorted({l[3:].strip() for l in changed.splitlines()}))
        s["attempts"].append({"ci_fix": fixes, "role": role, "checks": "pass" if good else out[-300:]})
        if not good:
            sh("git reset -q --hard && git clean -qfd -e personal")
            continue
        commit(n, f"fix CI ({fixes})", res.get("summary", ""))
        push(branch)
        ci_state, ci_out = wait_ci(pr)
    s["ci"] = ci_state
    if ci_state != "green":
        s["outcome"] = f"CI {ci_state}"
        s["escalate"].append(f"CI {ci_state} after {fixes} fix rounds")
        s["ci_log"] = tail(ci_out, 3000)
        s["spend"] = round(orc.spend(), 4)
        save(run, s)
        return s
    diff = pr_diff(pr)
    s["escalate"] = [e for e in s["escalate"] if not e.startswith("sensitive")] + [
        f"sensitive: {h}" for h in sensitive(diff_paths_from_pr(pr), "\n".join(l for l in diff.splitlines()))
    ]
    p = panel(n, issue, diff, f"local: {s.get('local_checks','')[-200:]}\nCI: green", files)
    s["panel"] = p
    s["panel_short"] = panel_short(p)
    va, vb, vj = (p.get(r, {}).get("verdict") for r in ("reviewer_a", "reviewer_b", "judge"))
    if va != vb:
        s["escalate"].append("reviewers disagree")
    if vj != "accept":
        s["escalate"].append(f"judge {vj}")
    if "error" in (va, vb):
        s["escalate"].append("reviewer error")
    if not s["escalate"]:
        merge(pr)
        s["outcome"] = "merged"
    else:
        s["outcome"] = "waiting for Claude"
    s["spend"] = round(orc.spend(), 4)
    save(run, s)
    return s


def _consult_round(n: int, issue: str, s: dict, files: list[str], extra: str) -> dict:
    ctx, _ = read_files(["CLAUDE.md", *files])
    panel_out = json.dumps(s.get("panel", {}), indent=1, ensure_ascii=False)
    user = (f"{issue}\n\n## Escalated because\n{s.get('escalate')}\n\n## Panel\n{panel_out}\n\n"
            f"## CI\n{s.get('ci', '')}\n{s.get('ci_log', '')}\n\n## PR diff\n{pr_diff(s['pr'])}\n\n"
            f"## Current files on the PR branch\n{ctx}")
    if extra:
        user += "\n\n## Your previous edits failed; they were undone. Produce a complete new set.\n" + extra
    return orc.call("consultant", CONSULT_SYS, user, CONSULT_SCHEMA, f"#{n}:consultant", 64000)


def consult(n: int) -> dict:
    """Escalation triage: the consultant checks each panel point, fixes the real ones, then CI and the panel."""
    run = RUNS / str(n)
    s = json.loads((run / "summary.json").read_text())
    _, issue = issue_text(n)
    branch = f"claude/build-{n}"
    sh("git fetch -q origin " + branch)
    sh(f"git checkout -q -B {branch} origin/{branch}")
    files = list(dict.fromkeys(s.get("files", []) + s.get("changed", []) + diff_paths_from_pr(s["pr"])))
    files = [f for f in files if not forbidden(f) and (REPO / f).exists()]
    extra, res, good = "", {}, False
    for k in range(2):
        res = _consult_round(n, issue, s, files, extra)
        if not res.get("edits"):
            good = True
            break
        ok, how = apply_edits(res["edits"], run, 30 + k)
        if not ok:
            extra = how[:3000]
            continue
        _, changed = sh("git status --porcelain -uall")
        good, out = local_checks(sorted({l[3:].strip() for l in changed.splitlines()}))
        if good:
            break
        extra = tail(out, 4000)
        sh("git reset -q --hard && git clean -qfd -e personal")
    (run / "consult.json").write_text(json.dumps(res, indent=1, ensure_ascii=False))
    if not good:
        s["outcome"] = "waiting for Claude"
        s["escalate"] = s.get("escalate", []) + ["consultant fixes failed checks"]
        s["spend"] = round(orc.spend(), 4)
        save(run, s)
        return s
    if res.get("edits"):
        commit(n, "consultant review fixes", res.get("summary", ""))
        push(branch)
    lines = [f"- **{p['verdict'].capitalize()}** ({p['source']}): {p['point']} — {p['reason']}" for p in res.get("points", [])]
    body = ("Consultant review of the escalated panel (an automatic step; Claude signs off sensitive changes).\n\n"
            + "\n".join(lines) + f"\n\n{res.get('summary', '')}\n\n---\n_Generated by [Claude Code](https://claude.ai/code)_")
    gh(f"{R}/issues/{s['pr']}/comments", "-X", "POST", "-f", f"body={body}")
    s["consult"] = {"points": len(res.get("points", [])), "accepted": sum(p["verdict"] == "accept" for p in res.get("points", [])),
                    "edits": len(res.get("edits", [])), "notes_for_claude": res.get("notes_for_claude", "")}
    s["escalate"] = [e for e in s.get("escalate", []) if e.startswith("sensitive")]
    s.pop("outcome", None)
    s["changed"] = sorted(set(s.get("changed", [])) | set(diff_paths_from_pr(s["pr"])))
    return finish(n, s, run, issue, s.get("files", []), "", branch)


def diff_paths_from_pr(pr: int) -> list[str]:
    return [f["filename"] for f in gh(f"{R}/pulls/{pr}/files?per_page=100") or []]


def merge(pr: int) -> None:
    pull = gh(f"{R}/pulls/{pr}")
    gh(f"{R}/pulls/{pr}/merge", "-X", "PUT", "-f", "merge_method=squash", "-f", f"commit_title={pull['title']} (#{pr})")


def main() -> None:
    cmd = sys.argv[1]
    if cmd == "spend":
        led = orc.load_ledger()
        print(f"spend ${orc.spend(led):.4f} over {len(led['calls'])} calls (sum_cost {led['sum_cost']:.4f}, key_delta {led['key_delta']:.4f})")
        return
    n = int(sys.argv[2])
    try:
        if cmd == "run":
            s = run_issue(n)
            brief(s)
        elif cmd == "resume":
            run = RUNS / str(n)
            s = json.loads((run / "summary.json").read_text())
            _, issue = issue_text(n)
            branch = f"claude/build-{n}"
            sh("git fetch -q origin " + branch)
            sh(f"git checkout -q -B {branch} origin/{branch}")
            s["escalate"] = [e for e in s.get("escalate", []) if e.startswith("sensitive")]
            s.pop("outcome", None)
            brief(finish(n, s, run, issue, s.get("files", []), "", branch))
        elif cmd == "fix":  # one directed builder round on the PR branch, then CI and the panel
            run = RUNS / str(n)
            s = json.loads((run / "summary.json").read_text())
            _, issue = issue_text(n)
            branch = f"claude/build-{n}"
            sh("git fetch -q origin " + branch)
            sh(f"git checkout -q -B {branch} origin/{branch}")
            fixes = s.get("panel", {}).get("judge", {}).get("required_fixes") or []
            extra = sys.argv[3] if len(sys.argv) > 3 else ""
            fb = ("Your diff was applied and pushed. The files below are the CURRENT state with your change. "
                  "A review found these required fixes; produce a diff against the current files that makes all of them:\n- "
                  + "\n- ".join(fixes) + ("\n" + extra if extra else ""))
            files = list(dict.fromkeys(s.get("files", []) + s.get("changed", [])))
            res = build(n, issue, files, "", fb, "builder")
            ok, how = apply_edits(res.get("edits"), run, 20) if "edits" in res else apply_diff(res.get("diff", ""), run, 20)
            if not ok:
                print("fix did not apply:", how[:800]); sys.exit(1)
            _, changed = sh("git status --porcelain")
            good, out = local_checks(sorted({l[3:].strip() for l in changed.splitlines()}))
            if not good:
                print("fix failed local checks:", out[-1500:]); sys.exit(1)
            commit(n, "review fixes", res.get("summary", ""))
            push(branch)
            s["escalate"] = [e for e in s.get("escalate", []) if e.startswith("sensitive")]
            s.pop("outcome", None)
            s["changed"] = sorted(set(s.get("changed", [])) | set(diff_paths_from_pr(s["pr"])))
            brief(finish(n, s, run, issue, files, "", branch))
        elif cmd == "consult":  # escalation triage by the consultant model, then CI and the panel
            brief(consult(n))
        elif cmd == "adopt":  # Claude fixed an attempt by hand on the branch: commit, PR, CI, panel
            run = RUNS / str(n)
            s = json.loads((run / "summary.json").read_text())
            title, issue = issue_text(n)
            branch = f"claude/build-{n}"
            note = sys.argv[3] if len(sys.argv) > 3 else "builder attempt fixed by Claude"
            _, changed = sh("git diff --name-only origin/main...HEAD")
            good, out = local_checks(changed.split())
            if not good:  # hand-written or sub-agent work gets the same local checks
                print("adopt: local checks failed:", out[-1500:]); sys.exit(1)
            s["local_checks"] = out
            commit(n, title, note)
            push(branch)
            s["pr"] = open_pr(n, branch, title, note, "ruff and pytest -q engine pass locally")
            s["changed"] = sorted(diff_paths_from_pr(s["pr"]))
            s["escalate"] = [e for e in s.get("escalate", []) if e.startswith("sensitive")]
            s.pop("outcome", None)
            save(run, s)
            brief(finish(n, s, run, issue, list(dict.fromkeys(s["changed"] + s.get("files", []))), "", branch))
        elif cmd == "panel":
            run = RUNS / str(n)
            s = json.loads((run / "summary.json").read_text())
            _, issue = issue_text(n)
            p = panel(n, issue, pr_diff(s["pr"]), "CI: green")
            s["panel"], s["panel_short"] = p, panel_short(p)
            s["spend"] = round(orc.spend(), 4)
            save(run, s)
            brief(s)
        elif cmd == "merge":
            s = json.loads((RUNS / str(n) / "summary.json").read_text())
            merge(s["pr"])
            print("merged", s["pr"])
    except orc.BudgetStop as e:
        print("BUDGET STOP:", e)
        sys.exit(3)


if __name__ == "__main__":
    main()
