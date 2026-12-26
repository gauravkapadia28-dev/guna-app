"""Recording map completeness, drift, and public-schema safety tests (plan §0)."""

from __future__ import annotations

import copy
from pathlib import Path

from guna_engine import recording_map

REPO_ROOT = Path(__file__).resolve().parents[2]
MAP_PATH = REPO_ROOT / "data" / "kinds" / "recording_map.json"
OUT_DIR = REPO_ROOT / "data" / "generated" / "recording"


def test_recording_map_matches_catalogue_and_paths_exist() -> None:
    catalogue = recording_map.load_catalogue()
    mapping = recording_map.load_recording_map(MAP_PATH)
    errors = recording_map.validate_recording_map(
        catalogue, mapping, check_paths=True, repo_root=REPO_ROOT
    )
    assert errors == []


def test_generated_views_are_up_to_date_and_public_schema_is_minimal() -> None:
    catalogue = recording_map.load_catalogue()
    mapping = recording_map.load_recording_map(MAP_PATH)
    views = recording_map.build_views(catalogue, mapping)
    for name in ("editor_metadata", "public_extraction_schema", "guide_checklist"):
        out_path = OUT_DIR / f"{name}.json"
        assert out_path.is_file(), f"Missing generated view {out_path}"
        assert out_path.read_text(encoding="utf-8") == recording_map.render_json(views[name])

    public_kinds = {k["id"]: k for k in views["public_extraction_schema"]["kinds"]}
    assert "sexual_activity" not in public_kinds
    assert "libido" not in public_kinds
    assert "note" not in public_kinds
    assert public_kinds["medicine_dose"]["requires_local_confirmation"] is True
    assert public_kinds["medicine_dose"]["manual_default"] is True


def test_missing_kind_enum_or_required_field_is_flagged() -> None:
    catalogue = recording_map.load_catalogue()
    mapping = recording_map.load_recording_map(MAP_PATH)

    cat_new_kind = copy.deepcopy(catalogue)
    cat_new_kind["kinds"].append(
        {"id": "synthetic_new", "label": "Synthetic", "min_fields": 0, "fields": []}
    )
    errs = recording_map.validate_recording_map(cat_new_kind, mapping)
    assert any("synthetic_new" in e for e in errs)

    cat_new_enum = copy.deepcopy(catalogue)
    exercise = next(k for k in cat_new_enum["kinds"] if k["id"] == "exercise")
    intensity = next(f for f in exercise["fields"] if f["name"] == "intensity")
    intensity["values"].append("extreme")
    errs = recording_map.validate_recording_map(cat_new_enum, mapping)
    assert any("enum_values" in e for e in errs)

    cat_new_req = copy.deepcopy(catalogue)
    note = next(k for k in cat_new_req["kinds"] if k["id"] == "note")
    note["fields"].append({"name": "topic", "type": "string", "required": True})
    errs = recording_map.validate_recording_map(cat_new_req, mapping)
    assert any("note" in e and "topic" in e for e in errs)


def test_unknown_version_defaults_to_manual_review() -> None:
    catalogue = recording_map.load_catalogue()
    mapping = recording_map.load_recording_map(MAP_PATH)
    unknown_cat = {**catalogue, "version": 99}
    views = recording_map.build_views(unknown_cat, mapping)
    for view in views.values():
        assert view["mode"] == "manual_review"
        assert view["kinds"] == []
    assert recording_map.validate_recording_map(unknown_cat, mapping)
