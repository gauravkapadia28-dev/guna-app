#!/usr/bin/env python3
"""Generate the three recording-map views from entry_kinds.json and recording_map.json.

Usage:
    python tools/build_recording_map.py
    python tools/build_recording_map.py --check
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(REPO_ROOT / "engine" / "src"))

from guna_engine import recording_map  # noqa: E402

MAP_PATH = REPO_ROOT / "data" / "kinds" / "recording_map.json"
OUT_DIR = REPO_ROOT / "data" / "generated" / "recording"
OUTPUTS = {
    "editor_metadata": OUT_DIR / "editor_metadata.json",
    "public_extraction_schema": OUT_DIR / "public_extraction_schema.json",
    "guide_checklist": OUT_DIR / "guide_checklist.json",
}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Verify outputs match without writing")
    args = parser.parse_args()

    catalogue = recording_map.load_catalogue()
    mapping = recording_map.load_recording_map(MAP_PATH)
    errors = recording_map.validate_recording_map(
        catalogue, mapping, check_paths=True, repo_root=REPO_ROOT
    )
    if errors:
        for err in errors:
            print(f"ERROR: {err}", file=sys.stderr)
        return 1

    views = recording_map.build_views(catalogue, mapping)
    if args.check:
        stale = []
        for name, out_path in OUTPUTS.items():
            expected = recording_map.render_json(views[name])
            if not out_path.is_file() or out_path.read_text(encoding="utf-8") != expected:
                stale.append(str(out_path.relative_to(REPO_ROOT)))
        if stale:
            print(f"Stale generated recording-map views: {stale}", file=sys.stderr)
            return 1
        print("Recording map and generated views are up to date.")
        return 0

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    for name, out_path in OUTPUTS.items():
        out_path.write_text(recording_map.render_json(views[name]), encoding="utf-8")
    print(f"Wrote {len(OUTPUTS)} views to {OUT_DIR.relative_to(REPO_ROOT)}.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
