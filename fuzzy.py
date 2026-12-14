"""Apply a unified diff by content: each hunk's old lines are located in the file, ignoring
line numbers and (as a fallback) whitespace differences. All or nothing per call."""

from __future__ import annotations

import re
from pathlib import Path


def _parse(diff: str) -> list[tuple[str | None, str | None, list[list[str]]]]:
    files, cur = [], None
    lines = diff.splitlines()
    i = 0
    while i < len(lines):
        l = lines[i]
        if l.startswith("--- "):
            old = l[4:].split("\t")[0].strip()
            new = lines[i + 1][4:].split("\t")[0].strip() if i + 1 < len(lines) and lines[i + 1].startswith("+++ ") else None
            strip = lambda p: None if p in (None, "/dev/null") else re.sub(r"^[ab]/", "", p)
            cur = (strip(old), strip(new), [])
            files.append(cur)
            i += 2
            continue
        if l.startswith("@@") and cur is not None:
            cur[2].append([])
        elif cur is not None and cur[2] and (l[:1] in (" ", "+", "-") or l == ""):
            cur[2][-1].append(l if l else " ")
        i += 1
    return files


def _find(src: list[str], block: list[str], start: int) -> int:
    n = len(block)
    if n == 0:
        return -1
    for norm in (lambda s: s, lambda s: s.rstrip(), lambda s: s.strip()):
        b = [norm(x) for x in block]
        hits = [j for j in range(0, len(src) - n + 1) if [norm(x) for x in src[j : j + n]] == b]
        if hits:
            after = [h for h in hits if h >= start]
            return after[0] if after else hits[0]
    return -1


def apply(diff: str, root: Path) -> tuple[bool, str]:
    files = _parse(diff)
    if not files:
        return False, "no file sections found"
    writes: dict[Path, str | None] = {}
    for old, new, hunks in files:
        if old is None and new is not None:  # new file
            body = [h[1:] for hunk in hunks for h in hunk if h.startswith("+")]
            writes[root / new] = "\n".join(body) + "\n"
            continue
        if new is None:  # deletion
            writes[root / old] = None
            continue
        path = root / old
        if not path.is_file():
            return False, f"{old}: file not found"
        text = writes.get(path) or path.read_text()
        src = text.split("\n")
        pos = 0
        for hunk in hunks:
            old_block = [h[1:] for h in hunk if h[:1] in (" ", "-")]
            new_block = [h[1:] for h in hunk if h[:1] in (" ", "+")]
            # trim trailing blank context the model may have invented
            while old_block and old_block[-1] == "" and new_block and new_block[-1] == "":
                old_block.pop()
                new_block.pop()
            j = _find(src, old_block, pos)
            if j < 0:
                return False, f"{old}: hunk not found:\n" + "\n".join(old_block[:8])
            # keep the file's own indentation for context lines matched loosely
            src[j : j + len(old_block)] = new_block
            pos = j + len(new_block)
        writes[path if new == old else root / new] = "\n".join(src)
        if new != old:
            writes[path] = None
    for p, t in writes.items():
        if t is None:
            p.unlink(missing_ok=True)
        else:
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(t)
    return True, "fuzzy"
