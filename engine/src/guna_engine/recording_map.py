"""Versioned recording map, validation, and view generation (recording-and-intake-plan §0).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
from collections.abc import Mapping
from importlib import resources
from pathlib import Path
from typing import Any

from . import kinds

MAP_VERSION = 1
SUPPORTED_CATALOGUE_VERSIONS = (1,)

SENSITIVITIES = frozenset({"standard", "sensitive"})
REUSE_POLICIES = frozenset(
    {"none", "items_and_portion_only", "activity_type_only", "category_only"}
)
READER_CLASSES = frozenset({"history_only", "searchable_comparable", "used_in_calculation"})
# Fields/keys that must never appear in the minimal public extraction schema.
FORBIDDEN_PUBLIC_KEYS = frozenset(
    {
        "store",
        "bridge",
        "pack",
        "history",
        "readers",
        "reader_class",
        "file",
        "test",
        "settings",
        "backup",
        "export",
        "passive_kinds",
        "exclusions",
        "guide",
    }
)
#: Kinds whose from-to is entered on the phone only, so the reviewed intake schema stays as it was.
LOCAL_INTERVALS = frozenset({"ac_fan"})

DEFAULT_EXCLUDED_FROM_PUBLIC = frozenset({"sexual_activity", "libido", "note"})
MANUAL_CONFIRM_KINDS = frozenset({"medicine_dose"})


def load_catalogue(path: Path | None = None) -> dict[str, Any]:
    """Load the entry-kinds catalogue JSON (packaged copy by default)."""
    if path is None:
        source = resources.files("guna_engine.data").joinpath("entry_kinds.json")
        return json.loads(source.read_text(encoding="utf-8"))
    return json.loads(path.read_text(encoding="utf-8"))


def load_recording_map(path: Path) -> dict[str, Any]:
    """Load the reviewed companion recording map JSON."""
    return json.loads(path.read_text(encoding="utf-8"))


def manual_review_fallback(reason: str, version: Any = None) -> dict[str, Any]:
    """Default safe output when a catalogue or map version is unknown."""
    return {
        "mode": "manual_review",
        "reason": reason,
        "version": version,
        "kinds": [],
    }


def _check_reader_entry(
    label: str, entry: Any, check_paths: bool, repo_root: Path | None
) -> list[str]:
    errors: list[str] = []
    if not isinstance(entry, Mapping):
        return [f"{label}: reader entry must be an object"]
    file_path = entry.get("file")
    test_path = entry.get("test")
    if not isinstance(file_path, str) or not file_path:
        errors.append(f"{label}: reader.file is required")
    if not isinstance(test_path, str) or not test_path:
        errors.append(f"{label}: reader.test is required")
    if check_paths and repo_root is not None:
        if isinstance(file_path, str) and file_path and not (repo_root / file_path).is_file():
            errors.append(f"{label}: reader.file does not exist: {file_path}")
        if isinstance(test_path, str) and test_path and not (repo_root / test_path).is_file():
            errors.append(f"{label}: reader.test does not exist: {test_path}")
    return errors


def validate_recording_map(
    catalogue: Mapping[str, Any],
    mapping: Mapping[str, Any],
    *,
    check_paths: bool = False,
    repo_root: Path | None = None,
) -> list[str]:
    """Return validation errors between ``catalogue`` and companion ``mapping``."""
    errors: list[str] = []
    cat_version = catalogue.get("version")
    map_version = mapping.get("map_version")
    if cat_version not in SUPPORTED_CATALOGUE_VERSIONS:
        return [f"unsupported catalogue version: {cat_version!r}"]
    if map_version != MAP_VERSION:
        return [f"unsupported recording map version: {map_version!r}"]
    if mapping.get("catalogue_version") != cat_version:
        errors.append(
            f"catalogue_version mismatch: map={mapping.get('catalogue_version')!r} "
            f"catalogue={cat_version!r}"
        )

    cat_kinds = {k["id"]: k for k in catalogue.get("kinds", [])}
    map_kinds = mapping.get("kinds")
    if not isinstance(map_kinds, Mapping):
        return ["mapping.kinds must be an object"]

    missing_kinds = sorted(set(cat_kinds) - set(map_kinds))
    extra_kinds = sorted(set(map_kinds) - set(cat_kinds))
    if missing_kinds:
        errors.append(f"kinds missing from recording_map: {missing_kinds}")
    if extra_kinds:
        errors.append(f"extra kinds in recording_map not in catalogue: {extra_kinds}")

    for kind_id, cat_kind in sorted(cat_kinds.items()):
        mk = map_kinds.get(kind_id)
        if not isinstance(mk, Mapping):
            continue
        for req_key in (
            "plain_language",
            "minimum_answers",
            "time_options",
            "span_options",
            "local_reference_resolution",
            "sensitivity",
            "reuse_policy",
            "correction_path",
            "examples",
            "fields",
        ):
            if req_key not in mk:
                errors.append(f"{kind_id}: missing key {req_key!r}")
        if mk.get("sensitivity") not in SENSITIVITIES:
            errors.append(f"{kind_id}: invalid sensitivity {mk.get('sensitivity')!r}")
        if mk.get("reuse_policy") not in REUSE_POLICIES:
            errors.append(f"{kind_id}: invalid reuse_policy {mk.get('reuse_policy')!r}")
        if mk.get("min_fields") != cat_kind.get("min_fields"):
            errors.append(
                f"{kind_id}: min_fields mismatch map={mk.get('min_fields')!r} "
                f"catalogue={cat_kind.get('min_fields')!r}"
            )
        examples = mk.get("examples")
        if not isinstance(examples, list) or not examples:
            errors.append(f"{kind_id}: examples must be a non-empty list")
        else:
            for idx, ex in enumerate(examples):
                if not isinstance(ex, Mapping) or "payload" not in ex:
                    errors.append(f"{kind_id}: example[{idx}] must have a payload")
                    continue
                if "entry_ref" in {f["type"] for f in cat_kind["fields"]}:
                    # Synthetic refs still pass syntactic validation in kinds.validate.
                    pass
                try:
                    kinds.validate(kind_id, dict(ex["payload"]))
                except kinds.PayloadError as err:
                    errors.append(f"{kind_id}: example[{idx}] invalid payload: {err}")

        cat_fields = {f["name"]: f for f in cat_kind.get("fields", [])}
        map_fields = mk.get("fields")
        if not isinstance(map_fields, Mapping):
            errors.append(f"{kind_id}: fields must be an object")
            continue
        missing_fields = sorted(set(cat_fields) - set(map_fields))
        extra_fields = sorted(set(map_fields) - set(cat_fields))
        if missing_fields:
            errors.append(f"{kind_id}: fields missing from recording_map: {missing_fields}")
        if extra_fields:
            errors.append(f"{kind_id}: extra fields not in catalogue: {extra_fields}")

        for field_name, cat_field in sorted(cat_fields.items()):
            mf = map_fields.get(field_name)
            if not isinstance(mf, Mapping):
                continue
            label = f"{kind_id}.{field_name}"
            if mf.get("type") != cat_field.get("type"):
                errors.append(
                    f"{label}: type mismatch map={mf.get('type')!r} "
                    f"catalogue={cat_field.get('type')!r}"
                )
            if mf.get("required") != cat_field.get("required"):
                errors.append(
                    f"{label}: required mismatch map={mf.get('required')!r} "
                    f"catalogue={cat_field.get('required')!r}"
                )
            if cat_field.get("type") in ("enum", "enum_list"):
                cat_vals = list(cat_field.get("values", []))
                map_vals = mf.get("enum_values")
                if map_vals != cat_vals:
                    errors.append(
                        f"{label}: enum_values mismatch map={map_vals!r} catalogue={cat_vals!r}"
                    )
            rclass = mf.get("reader_class")
            if rclass not in READER_CLASSES:
                errors.append(f"{label}: invalid reader_class {rclass!r}")
            readers = mf.get("readers", [])
            if not isinstance(readers, list):
                errors.append(f"{label}: readers must be a list")
            elif rclass != "history_only" and not readers:
                errors.append(f"{label}: reader_class {rclass!r} requires at least one reader")
            else:
                for idx, entry in enumerate(readers):
                    errors.extend(
                        _check_reader_entry(
                            f"{label}.readers[{idx}]", entry, check_paths, repo_root
                        )
                    )
            for meta_key in ("plain_language", "unit", "aliases", "dependencies"):
                if meta_key not in mf:
                    errors.append(f"{label}: missing key {meta_key!r}")

    exclusions = mapping.get("exclusions")
    if not isinstance(exclusions, Mapping):
        errors.append("mapping.exclusions must be an object")
    else:
        passive_listed = set(exclusions.get("passive_kinds", []))
        missing_passive = sorted(kinds.PASSIVE_KINDS - passive_listed)
        extra_passive = sorted(passive_listed - kinds.PASSIVE_KINDS)
        if missing_passive:
            errors.append(f"PASSIVE_KINDS missing from exclusions: {missing_passive}")
        if extra_passive:
            errors.append(f"extra passive_kinds not in PASSIVE_KINDS: {extra_passive}")
    if not isinstance(mapping.get("non_form_flows"), list) or not mapping["non_form_flows"]:
        errors.append("mapping.non_form_flows must be a non-empty list")
    return errors


def _assert_no_forbidden_keys(obj: Any, path: str = "$") -> None:
    if isinstance(obj, Mapping):
        for key, value in obj.items():
            if key in FORBIDDEN_PUBLIC_KEYS:
                raise ValueError(f"forbidden key {key!r} leaked into public schema at {path}")
            _assert_no_forbidden_keys(value, f"{path}.{key}")
    elif isinstance(obj, list):
        for idx, item in enumerate(obj):
            _assert_no_forbidden_keys(item, f"{path}[{idx}]")


def _variation_meta(cat_field: Mapping[str, Any]) -> dict[str, Any]:
    """Allowed dimensions, values, scopes and bound of a ``variations`` field."""
    if cat_field.get("type") != "variations":
        return {}
    keys = ("dimensions", "comparisons", "absolutes", "scopes", "max_items")
    return {key: cat_field[key] for key in keys if key in cat_field}


def build_views(catalogue: Mapping[str, Any], mapping: Mapping[str, Any]) -> dict[str, Any]:
    """Build local editor metadata, minimal public extraction schema, and guide checklist."""
    cat_version = catalogue.get("version")
    map_version = mapping.get("map_version")
    if cat_version not in SUPPORTED_CATALOGUE_VERSIONS or map_version != MAP_VERSION:
        fallback = manual_review_fallback(
            "unknown catalogue or recording map version",
            {"catalogue_version": cat_version, "map_version": map_version},
        )
        return {
            "editor_metadata": fallback,
            "public_extraction_schema": fallback,
            "guide_checklist": fallback,
        }

    editor_kinds: list[dict[str, Any]] = []
    public_kinds: list[dict[str, Any]] = []
    guide_kinds: list[dict[str, Any]] = []

    for cat_kind in catalogue["kinds"]:
        kind_id = cat_kind["id"]
        mk = mapping["kinds"][kind_id]
        editor_fields: list[dict[str, Any]] = []
        public_fields: list[dict[str, Any]] = []
        guide_fields: list[dict[str, Any]] = []

        for cat_field in cat_kind["fields"]:
            fname = cat_field["name"]
            mf = mk["fields"][fname]
            editor_fields.append(
                {
                    "name": fname,
                    "type": cat_field["type"],
                    "required": cat_field["required"],
                    "min": cat_field.get("min"),
                    "max": cat_field.get("max"),
                    "values": cat_field.get("values"),
                    "ref_kinds": cat_field.get("ref_kinds"),
                    "help": cat_field.get("help"),
                    "local_only": cat_field.get("local_only", False),
                    "plain_language": mf["plain_language"],
                    "unit": mf["unit"],
                    "aliases": mf["aliases"],
                    "dependencies": mf["dependencies"],
                    "reader_class": mf["reader_class"],
                    "readers": mf["readers"],
                    **_variation_meta(cat_field),
                }
            )
            pub_field: dict[str, Any] = {
                "name": fname,
                "type": cat_field["type"],
                "required": cat_field["required"],
                "plain_language": mf["plain_language"],
                "unit": mf["unit"],
                "aliases": mf["aliases"],
                "dependencies": mf["dependencies"],
            }
            for opt_key in (
                "min",
                "max",
                "values",
                "ref_kinds",
                "min_days_after",
                "max_days_after",
            ):
                if opt_key in cat_field:
                    pub_field[opt_key] = cat_field[opt_key]
            if cat_field["type"] == "string":
                pub_field["max_length"] = kinds.MAX_STRING
            pub_field.update(_variation_meta(cat_field))
            if not cat_field.get("local_only"):
                public_fields.append(pub_field)
            guide_fields.append(
                {
                    "name": fname,
                    "required": cat_field["required"],
                    "type": cat_field["type"],
                    "reader_class": mf["reader_class"],
                    "unit": mf["unit"],
                }
            )

        editor_kinds.append(
            {
                "id": kind_id,
                "label": cat_kind["label"],
                "plain_language": mk["plain_language"],
                "min_fields": cat_kind["min_fields"],
                "interval": cat_kind.get("interval", False),
                "span_modes": cat_kind.get("span_modes", []),
                "span_amount_field": cat_kind.get("span_amount_field"),
                "drafts_from": cat_kind.get("drafts_from", []),
                "minimum_answers": mk["minimum_answers"],
                "time_options": mk["time_options"],
                "span_options": mk["span_options"],
                "local_reference_resolution": mk["local_reference_resolution"],
                "sensitivity": mk["sensitivity"],
                "reuse_policy": mk["reuse_policy"],
                "correction_path": mk["correction_path"],
                "fields": editor_fields,
            }
        )

        if kind_id not in DEFAULT_EXCLUDED_FROM_PUBLIC and mk["sensitivity"] != "sensitive":
            public_kinds.append(
                {
                    "id": kind_id,
                    "plain_name": cat_kind["label"],
                    "min_fields": cat_kind["min_fields"],
                    "interval": cat_kind.get("interval", False) and kind_id not in LOCAL_INTERVALS,
                    "span_modes": cat_kind.get("span_modes", []),
                    "requires_local_confirmation": kind_id in MANUAL_CONFIRM_KINDS,
                    "manual_default": kind_id in MANUAL_CONFIRM_KINDS,
                    "fields": public_fields,
                }
            )

        guide_kinds.append(
            {
                "id": kind_id,
                "label": cat_kind["label"],
                "plain_language": mk["plain_language"],
                "minimum_answers": mk["minimum_answers"],
                "time_options": mk["time_options"],
                "span_options": mk["span_options"],
                "sensitivity": mk["sensitivity"],
                "reuse_policy": mk["reuse_policy"],
                "correction_path": mk["correction_path"],
                "examples": mk["examples"],
                "fields": guide_fields,
            }
        )

    public_schema: dict[str, Any] = {
        "schema_version": 1,
        "map_version": map_version,
        "catalogue_version": cat_version,
        "mode": "proposal_only",
        # Evidence spans use Unicode code point offsets into source_text (Python len),
        # never UTF-16 code units or UTF-8 bytes (C2-1).
        "evidence_offset_convention": "unicode_code_point",
        "excluded_by_default": sorted(DEFAULT_EXCLUDED_FROM_PUBLIC),
        "kinds": public_kinds,
    }
    _assert_no_forbidden_keys(public_schema)

    return {
        "editor_metadata": {
            "map_version": map_version,
            "catalogue_version": cat_version,
            "kinds": editor_kinds,
            "non_form_flows": mapping["non_form_flows"],
            "exclusions": mapping["exclusions"],
        },
        "public_extraction_schema": public_schema,
        "guide_checklist": {
            "map_version": map_version,
            "catalogue_version": cat_version,
            "kinds": guide_kinds,
            "non_form_flows": mapping["non_form_flows"],
            "excluded_areas": sorted(mapping["exclusions"].keys()),
        },
    }


def render_json(data: Mapping[str, Any]) -> str:
    """Deterministic JSON encoding for checked-in generated views."""
    return json.dumps(data, indent=2, sort_keys=True, ensure_ascii=False) + "\n"
