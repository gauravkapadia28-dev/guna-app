"""Bundled offline guide: validation and local search (recording-and-intake-plan §4, W4-3).

Standard library only: this module must not import numpy (ADR-001 §3). No external help
service, remote assets or runtime AI: the pages ship in package data.
"""

from __future__ import annotations

import json
import re
import xml.etree.ElementTree as ET
from collections.abc import Mapping
from importlib import resources
from pathlib import Path
from typing import Any

from . import kinds, recording_map

GUIDE_VERSION = 1
REQUIRED_PAGE_KEYS = (
    "id",
    "title",
    "intents",
    "destination",
    "destination_label",
    "tap_path",
    "minimum_answers",
    "example",
    "gets_saved",
    "stays_unknown",
    "how_to_repair",
    "retention",
    "privacy_notes",
    "related_fields",
    "related_permissions",
    "screenshots",
)
ALLOWED_DESTINATIONS = frozenset(
    {
        "Today",
        "Food form",
        "When",
        "Drafts",
        "Detail",
        "Pulse",
        "Settings",
        "More",
        "Health Connect permissions",
        "Calendar",
        "Recap",
        "Guide",
    }
)
_PAGE_ID_RE = re.compile(r"^[a-z][a-z0-9_]*$")
_PERMISSION_RE = re.compile(r"^android\.permission\.[A-Za-z0-9_.]+$")
_ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def _manifest_permissions(manifest_text: str) -> tuple[set[str] | None, str | None]:
    """Parse AndroidManifest XML structurally and return declared uses-permission names."""
    try:
        root = ET.fromstring(manifest_text)
    except ET.ParseError as err:
        return None, f"manifest is not valid XML: {err}"
    found: set[str] = set()
    for item in root.iter("uses-permission"):
        name = item.get(f"{_ANDROID_NS}name")
        if name:
            found.add(name)
    return found, None


def load_guide(path: Path | None = None) -> dict[str, Any]:
    """The reviewed offline guide (packaged copy by default)."""
    if path is None:
        source = resources.files("guna_engine.data").joinpath("guide.json")
        return json.loads(source.read_text(encoding="utf-8"))
    return json.loads(path.read_text(encoding="utf-8"))


def _page_text(page: Mapping[str, Any]) -> str:
    parts = [str(page.get("title", "")), " ".join(page.get("tap_path", []))]
    for key in (
        "minimum_answers",
        "gets_saved",
        "stays_unknown",
        "how_to_repair",
        "retention",
        "privacy_notes",
        "destination_label",
    ):
        parts.append(str(page.get(key, "")))
    return " ".join(parts).casefold()


def search_pages(guide: Mapping[str, Any], query: str) -> list[dict[str, Any]]:
    """Pages matching ``query`` by title, intents or body, best match first.

    An empty query returns every page in author order. Matching is local substring/token
    matching; nothing leaves the device and no model is involved.
    """
    pages = list(guide.get("pages", []))
    words = [w for w in re.split(r"\s+", (query or "").strip().casefold()) if w]
    if not words:
        return pages
    intent_words: dict[str, set[str]] = {
        i["id"]: {str(w).casefold() for w in i.get("words", [])} for i in guide.get("intents", [])
    }
    scored: list[tuple[int, int, dict[str, Any]]] = []
    for index, page in enumerate(pages):
        title = str(page.get("title", "")).casefold()
        intents = [str(i) for i in page.get("intents", [])]
        intent_terms = (
            set().union(*(intent_words.get(i, set()) for i in intents)) if intents else set()
        )
        body = _page_text(page)
        score = 0
        for word in words:
            if word in title:
                score += 6
            if any(word in term or term in word for term in intent_terms):
                score += 4
            if word in body:
                score += 1
        if score > 0:
            scored.append((-score, index, page))
    scored.sort(key=lambda item: (item[0], item[1]))
    return [page for _, _, page in scored]


def validate_guide(
    guide: Mapping[str, Any],
    catalogue: Mapping[str, Any],
    mapping: Mapping[str, Any],
    *,
    manifest_text: str | None = None,
    repo_root: Path | None = None,
) -> list[str]:
    """Return validation errors between the guide and the current catalogue/map/device rules.

    Checks version links, required page text, allowed destinations, field names, example
    payloads through the real catalogue validator, manifest permissions and screenshot
    paths so a release check fails on stale names or permissions.
    """
    errors: list[str] = []
    manifest_permissions: set[str] | None = None
    if manifest_text is not None:
        manifest_permissions, manifest_error = _manifest_permissions(manifest_text)
        if manifest_error is not None:
            errors.append(manifest_error)
    if guide.get("guide_version") != GUIDE_VERSION:
        errors.append(f"unsupported guide_version: {guide.get('guide_version')!r}")
    if guide.get("map_version") != recording_map.MAP_VERSION:
        errors.append(
            f"map_version mismatch: guide={guide.get('map_version')!r} "
            f"recording_map={recording_map.MAP_VERSION!r}"
        )
    if guide.get("catalogue_version") != catalogue.get("version"):
        errors.append(
            f"catalogue_version mismatch: guide={guide.get('catalogue_version')!r} "
            f"catalogue={catalogue.get('version')!r}"
        )
    if not isinstance(guide.get("source"), str) or not guide["source"].strip():
        errors.append("guide.source is required")
    intents = guide.get("intents")
    intent_ids: set[str] = set()
    if not isinstance(intents, list) or not intents:
        errors.append("guide.intents must be a non-empty list")
    else:
        for item in intents:
            if not isinstance(item, Mapping):
                errors.append("intent must be an object")
                continue
            ident = item.get("id")
            if not isinstance(ident, str) or not _PAGE_ID_RE.match(ident):
                errors.append(f"bad intent id {ident!r}")
                continue
            if ident in intent_ids:
                errors.append(f"duplicate intent id {ident!r}")
            intent_ids.add(ident)
            if not isinstance(item.get("words"), list) or not item["words"]:
                errors.append(f"intent {ident}: words must be non-empty")

    cat_kinds = {k["id"]: k for k in catalogue.get("kinds", [])}
    pages = guide.get("pages")
    if not isinstance(pages, list) or not pages:
        return [*errors, "guide.pages must be a non-empty list"]
    seen_ids: set[str] = set()
    for index, page in enumerate(pages):
        label = f"pages[{index}]"
        if not isinstance(page, Mapping):
            errors.append(f"{label}: must be an object")
            continue
        for key in REQUIRED_PAGE_KEYS:
            if key not in page:
                errors.append(f"{label}: missing key {key!r}")
        ident = page.get("id")
        if not isinstance(ident, str) or not _PAGE_ID_RE.match(ident):
            errors.append(f"{label}: bad id {ident!r}")
        elif ident in seen_ids:
            errors.append(f"{label}: duplicate id {ident!r}")
        else:
            seen_ids.add(ident)
        label = f"{ident or label}"
        for key in (
            "title",
            "destination_label",
            "minimum_answers",
            "gets_saved",
            "stays_unknown",
            "how_to_repair",
            "retention",
            "privacy_notes",
        ):
            value = page.get(key)
            if not isinstance(value, str) or not value.strip():
                errors.append(f"{label}: {key} must be non-empty text")
        if page.get("destination") not in ALLOWED_DESTINATIONS:
            errors.append(f"{label}: unknown destination {page.get('destination')!r}")
        tap_path = page.get("tap_path")
        if (
            not isinstance(tap_path, list)
            or not tap_path
            or not all(isinstance(step, str) and step.strip() for step in tap_path)
        ):
            errors.append(f"{label}: tap_path must be a non-empty list of steps")
        page_intents = page.get("intents")
        if not isinstance(page_intents, list) or not page_intents:
            errors.append(f"{label}: intents must be non-empty")
        else:
            for intent in page_intents:
                if intent not in intent_ids:
                    errors.append(f"{label}: unknown intent {intent!r}")
        related = page.get("related_fields")
        if not isinstance(related, list):
            errors.append(f"{label}: related_fields must be a list")
        else:
            for ref in related:
                if not isinstance(ref, str) or "." not in ref:
                    errors.append(f"{label}: bad field reference {ref!r}")
                    continue
                kind_id, field_name = ref.split(".", 1)
                spec = cat_kinds.get(kind_id)
                if spec is None or field_name not in {f["name"] for f in spec.get("fields", [])}:
                    errors.append(f"{label}: unknown field {ref!r}")
        example = page.get("example")
        if not isinstance(example, Mapping) or "kind" not in example or "payload" not in example:
            errors.append(f"{label}: example needs kind and payload")
        else:
            kind_id = example.get("kind")
            if kind_id not in cat_kinds:
                errors.append(f"{label}: example unknown kind {kind_id!r}")
            else:
                try:
                    kinds.validate(str(kind_id), dict(example["payload"]), manual=True)
                except kinds.PayloadError as err:
                    errors.append(f"{label}: example invalid payload: {err}")
        perms = page.get("related_permissions")
        if not isinstance(perms, list):
            errors.append(f"{label}: related_permissions must be a list")
        else:
            for permission in perms:
                if not isinstance(permission, str) or not _PERMISSION_RE.match(permission):
                    errors.append(f"{label}: bad permission {permission!r}")
                elif manifest_permissions is not None and permission not in manifest_permissions:
                    errors.append(f"{label}: permission {permission!r} not in the manifest")
        screenshots = page.get("screenshots")
        if not isinstance(screenshots, list):
            errors.append(f"{label}: screenshots must be a list")
        else:
            for shot in screenshots:
                if not isinstance(shot, str) or not shot.strip():
                    errors.append(f"{label}: bad screenshot path {shot!r}")
                elif repo_root is not None and not (repo_root / shot).is_file():
                    errors.append(f"{label}: screenshot {shot!r} does not exist")
    return errors
