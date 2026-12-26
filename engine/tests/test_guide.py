"""Bundled offline guide validation, staleness checks and local search (W4-3)."""

from __future__ import annotations

import copy
import json
from pathlib import Path

from guna_engine import bridge, guide, recording_map

REPO_ROOT = Path(__file__).resolve().parents[2]
GUIDE_PATH = REPO_ROOT / "data" / "guide" / "guide.json"
MANIFEST_PATH = REPO_ROOT / "app" / "src" / "main" / "AndroidManifest.xml"


def _inputs():
    catalogue = recording_map.load_catalogue()
    mapping = recording_map.load_recording_map(REPO_ROOT / "data" / "kinds" / "recording_map.json")
    manifest = MANIFEST_PATH.read_text(encoding="utf-8")
    return catalogue, mapping, manifest


def test_packaged_guide_matches_the_repo_copy_and_validates_against_catalogue_map_manifest():
    packaged = Path(guide.__file__).parent / "data" / "guide.json"
    assert packaged.read_bytes() == GUIDE_PATH.read_bytes()
    catalogue, mapping, manifest = _inputs()
    doc = guide.load_guide()
    assert (
        guide.validate_guide(doc, catalogue, mapping, manifest_text=manifest, repo_root=REPO_ROOT)
        == []
    )


def test_guide_covers_every_required_intent_with_real_destinations_and_examples():
    doc = guide.load_guide()
    intents = {intent for page in doc["pages"] for intent in page["intents"]}
    required = {
        "record",
        "repeat_vary",
        "unknown_zero",
        "backdate",
        "undo",
        "watch",
        "analysis",
        "intake",
        "privacy",
    }
    assert required <= intents
    for page in doc["pages"]:
        assert page["tap_path"] and page["minimum_answers"]
        assert page["gets_saved"] and page["stays_unknown"] and page["how_to_repair"]
        assert page["example"]["kind"] and page["example"]["payload"] is not None


def test_stale_names_versions_permissions_or_screenshots_fail_the_release_check():
    catalogue, mapping, manifest = _inputs()
    doc = guide.load_guide()

    wrong_version = copy.deepcopy(doc)
    wrong_version["map_version"] = 99
    assert any("map_version" in e for e in guide.validate_guide(wrong_version, catalogue, mapping))

    bad_field = copy.deepcopy(doc)
    bad_field["pages"][0]["related_fields"] = ["phase_rating.nonexistent"]
    assert any("unknown field" in e for e in guide.validate_guide(bad_field, catalogue, mapping))

    bad_destination = copy.deepcopy(doc)
    bad_destination["pages"][0]["destination"] = "Some removed screen"
    assert any(
        "destination" in e for e in guide.validate_guide(bad_destination, catalogue, mapping)
    )

    bad_example = copy.deepcopy(doc)
    bad_example["pages"][0]["example"]["payload"] = {"phase": 99}
    assert any(
        "example invalid payload" in e
        for e in guide.validate_guide(bad_example, catalogue, mapping)
    )

    bad_permission = copy.deepcopy(doc)
    bad_permission["pages"][0]["related_permissions"] = ["android.permission.NOT_IN_MANIFEST"]
    errs = guide.validate_guide(bad_permission, catalogue, mapping, manifest_text=manifest)
    assert any("permission" in e for e in errs)

    bad_shot = copy.deepcopy(doc)
    bad_shot["pages"][0]["screenshots"] = ["docs/screenshots/missing.png"]
    errs = guide.validate_guide(bad_shot, catalogue, mapping, repo_root=REPO_ROOT)
    assert any("screenshot" in e for e in errs)


def test_local_search_ranks_intent_matches_and_returns_all_on_empty_query():
    doc = guide.load_guide()
    assert len(guide.search_pages(doc, "")) == len(doc["pages"])
    spicy = guide.search_pages(doc, "spicier dish")
    assert spicy and spicy[0]["id"] == "repeat_and_vary_one_dish"
    watch = guide.search_pages(doc, "watch draft")
    assert any(page["id"] == "merge_a_watch_draft" for page in watch[:2])
    assert guide.search_pages(doc, "zzzz-no-match") == []


def test_bridge_guide_ops_work_without_a_store_and_validate_query():
    def call(op: str, args: dict) -> dict:
        return json.loads(bridge.handle(json.dumps({"v": 1, "id": "r", "op": op, "args": args})))

    listed = call("guide.list", {})
    assert listed["ok"], listed
    assert listed["result"]["guide_version"] == guide.GUIDE_VERSION
    assert listed["result"]["pages"]
    found = call("guide.search", {"query": "unknown zero"})
    assert found["ok"] and found["result"]["pages"]
    bad = call("guide.search", {"query": 5})
    assert bad["error"]["code"] == "invalid_args"


def test_manifest_permission_check_parses_xml_structurally() -> None:
    catalogue, mapping, _ = _inputs()
    doc = guide.load_guide()
    page = next(p for p in doc["pages"] if p["related_permissions"])

    comment_only = f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android">
      <!-- <uses-permission android:name="{page["related_permissions"][0]}" /> -->
    </manifest>"""
    errs = guide.validate_guide(doc, catalogue, mapping, manifest_text=comment_only)
    assert any("not in the manifest" in e for e in errs)

    prefix_only = f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android">
      <uses-permission android:name="{page["related_permissions"][0]}.extra" />
    </manifest>"""
    errs = guide.validate_guide(doc, catalogue, mapping, manifest_text=prefix_only)
    assert any("not in the manifest" in e for e in errs)

    broken = "<manifest><uses-permission"
    errs = guide.validate_guide(doc, catalogue, mapping, manifest_text=broken)
    assert any("not valid XML" in e for e in errs)


def test_nine_guide_intents_walk_to_real_app_screens() -> None:
    doc = guide.load_guide()
    intents = {intent for page in doc["pages"] for intent in page["intents"]}
    required = {
        "record",
        "repeat_vary",
        "unknown_zero",
        "backdate",
        "undo",
        "watch",
        "analysis",
        "intake",
        "privacy",
    }
    assert required <= intents
    for intent in required:
        pages = [page for page in doc["pages"] if intent in page["intents"]]
        assert pages, intent
        for page in pages:
            assert page["tap_path"] and page["destination_label"]

    # Every stated destination resolves to a real app screen source with its visible anchor.
    anchors = {
        "Today": ("TodayScreen.kt", "Check-in"),
        "Food form": ("FoodFields.kt", "Items *"),
        "When": ("WhenControl.kt", "Yesterday"),
        "Drafts": ("DraftsScreen.kt", "Drafts"),
        "Detail": ("DetailScreen.kt", "Retract"),
        "Pulse": ("PulseScreen.kt", "Pulse"),
        "Settings": ("SettingsScreen.kt", "Settings"),
        "More": ("MoreScreen.kt", "Daily & review"),
        "Health Connect permissions": ("HealthPermissionsScreen.kt", "Health Connect"),
        "Calendar": ("CalendarScreen.kt", "Calendar"),
        "Recap": ("RecapScreen.kt", "Recap meals"),
        "Guide": ("GuideScreen.kt", "Bundled offline help"),
    }
    app_sources = list((REPO_ROOT / "app" / "src" / "main" / "kotlin").rglob("*.kt"))
    for page in doc["pages"]:
        filename, anchor = anchors[page["destination"]]
        source = next(path for path in app_sources if path.name == filename)
        text = source.read_text(encoding="utf-8")
        assert anchor in text, f"{page['id']}: {anchor!r} not in {filename}"
        assert "Parse with AI" not in " ".join(page["tap_path"])
        assert "Parse with AI" not in page["gets_saved"]
