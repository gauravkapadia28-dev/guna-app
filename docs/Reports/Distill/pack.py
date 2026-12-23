"""Build the compact reading pack locally. No API calls or PDF dependencies."""
import json
import re
from pathlib import Path
from tempfile import NamedTemporaryFile

ROOT = Path(__file__).resolve().parent
CITE = re.compile(r"\[p(\d+)(?:-(\d+))?\]")
REMAP = {"C08": "C09a", "C09a": "C09b", "C09b": "C08"}


def parse(text, rid, pages):
    head, _, body = text.strip().partition("\n")
    if head.strip() not in (f"# {rid} OK", f"# {rid} CHECK"):
        raise ValueError("heading")
    if not body.strip().startswith("## Core\n") or body.count("## Reserve") != 1:
        raise ValueError("sections")
    core, extra = body.strip()[8:].split("## Reserve")
    core = core.strip()
    if not core or len(core.split()) > 120:
        raise ValueError("empty or long core")
    for line in (core + "\n" + extra).splitlines():
        if not line.strip():
            continue
        cites = CITE.findall(line)
        if not line.startswith("- ") or not cites:
            raise ValueError("use one line per bullet with [p3] or [p3-4]")
        if any(not (1 <= int(a) <= int(b or a) <= pages) for a,b in cites):
            raise ValueError("page outside report")
    return core, head.endswith("CHECK"), len(extra.split())


def write(name, body):
    with NamedTemporaryFile("w", encoding="utf-8", dir=ROOT, delete=False) as f:
        f.write(body)
    Path(f.name).replace(ROOT / name)


def main():
    reports = json.loads((ROOT / "inventory.json").read_text(encoding="utf-8"))
    by_id = {x["id"]:x for x in reports}
    sections, problems, flagged, missing = [], [], [], []
    for rid in sorted(by_id, key=lambda x: ("UTFSMEPRC".index(x[0]), x)):
        card = ROOT / "Cards" / (rid + ".md")
        if not card.is_file():
            missing.append(rid)
            continue
        try:
            core, check, reserve = parse(card.read_text(encoding="utf-8-sig"), rid, by_id[rid]["pages"])
        except ValueError as err:
            problems.append(f"{rid} ({err})")
            continue
        if check:
            flagged.append(rid)
        title = Path(by_id[rid]["file"]).stem
        if rid in REMAP:
            title += " · original prompt " + REMAP[rid]
        sections.append(f"## {title}" + (" · CHECK" if check else "") +
                        (" · reserve" if reserve else "") + "\n\n" + core)
    extra = sorted(p.name for p in (ROOT / "Cards").glob("*.md") if p.stem not in by_id)
    status = [f"{len(sections)} of {len(reports)} cards included"]
    for label, items in [("Missing",missing),("Fix",problems),("Check evidence",flagged),("Unexpected",extra)]:
        if items:
            status.append(label + " — " + ", ".join(items))
    summary = "\n\n".join(status)
    write("Astra.md", "# Guna · First pass\n\n" + summary +
          "\n\nIDs follow the files. Page references are PDF pages. CHECK means incomplete evidence. Reserve bullets stay in Cards/ID.md. These are report claims, not verified facts.\n\n" +
          "\n\n".join(sections) + "\n")
    print(summary)


if __name__ == "__main__":
    main()
