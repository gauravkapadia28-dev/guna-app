"""The one contract between the app and the engine (ADR-001 §2).

``handle(request: str) -> str`` takes a JSON request and returns a JSON response.
It never raises. Later issues add ops with the ``op`` decorator; dispatch needs no edits.

Standard library only: neither this module nor anything it imports at module level
may import numpy (ADR-001 §3). ``engine.info`` imports it lazily.
"""

from __future__ import annotations

import json
import platform
import traceback
from collections.abc import Callable
from datetime import UTC, date, datetime, timedelta
from importlib import resources
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from . import (
    __version__,
    agni,
    backup,
    baselines,
    calendar_view,
    comparisons,
    comparisons_analysis,
    diary_search,
    export,
    food,
    food_variations,
    guide,
    gunas,
    habits,
    hunches,
    hypothesis,
    intake,
    intake_commit,
    knowledge,
    kshaya,
    measures,
    menu,
    night_hr,
    pack,
    regularity,
    residual,
    settings,
    similar,
    sleep_bouts,
    sleep_sessions,
    sleep_time,
    state_now,
)
from .analysis import changepoint, claims, rotation, runner
from .analysis import ledger as analysis_ledger
from .comparisons import SpecError
from .kinds import PayloadError
from .pack import PackError
from .store import (
    SCHEMA_VERSION,
    Comparison,
    ConflictError,
    DiaryConflictError,
    Entry,
    Heartbeat,
    NotFoundError,
    SchemaTooNewError,
    SpanError,
    Store,
)

BRIDGE_VERSIONS = [1]

Args = dict[str, Any]
Handler = Callable[[Args], Any]


class BridgeError(Exception):
    """An error with a bridge code, raised by ops and turned into ``ok: false``."""

    def __init__(self, code: str, message: str, detail: dict[str, Any] | None = None) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.detail = detail


class _Engine:
    """Module-level engine state: the open store and the debug flag."""

    def __init__(self) -> None:
        self.store: Store | None = None
        self.path: str | None = None
        self.debug = False


_engine = _Engine()
_REGISTRY: dict[str, Handler] = {}
# backup.snapshot with a source, and backup.inspect, work on files that are not open.
_NO_STORE_NEEDED = {
    "engine.info",
    "engine.open",
    "kinds.list",
    "guide.list",
    "guide.search",
    "intake.schema",
    "intake.hints",
    "intake.validate",
    "measures.list",
    "backup.snapshot",
    "backup.inspect",
}


def op(name: str) -> Callable[[Handler], Handler]:
    """Register ``fn`` as the handler of bridge op ``name`` (``<area>.<verb>``)."""

    def register(fn: Handler) -> Handler:
        _REGISTRY[name] = fn
        return fn

    return register


# -- argument helpers ----------------------------------------------------------


def _bad(message: str, field: str | None = None) -> BridgeError:
    return BridgeError("invalid_args", message, {"field": field} if field else None)


def _need(args: Args, key: str, kind: type | tuple[type, ...], label: str) -> Any:
    if key not in args:
        raise _bad(f"{key} is required", key)
    value = args[key]
    if isinstance(value, bool) and kind is not bool:
        raise _bad(f"{key} must be {label}", key)
    if not isinstance(value, kind):
        raise _bad(f"{key} must be {label}", key)
    return value


def _opt(args: Args, key: str, kind: type | tuple[type, ...], label: str) -> Any:
    if args.get(key) is None:
        return None
    return _need(args, key, kind, label)


def _instant(value: Any, field: str) -> datetime:
    if not isinstance(value, str):
        raise _bad(f"{field} must be an ISO-8601 UTC instant ending in Z", field)
    try:
        moment = datetime.fromisoformat(value)
    except ValueError:
        raise _bad(f"{field} is not an ISO-8601 instant", field) from None
    if moment.tzinfo is None or moment.utcoffset() is None:
        raise _bad(f"{field} needs a UTC offset (use Z)", field)
    return moment.astimezone(UTC)


def _iso(moment: datetime) -> str:
    return moment.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%S.%f") + "Z"


def _occurred(raw: Any, field: str) -> tuple[tuple[datetime, datetime], str | None, str | None]:
    """Parse ``{start, end, precision?, tz?}`` into ((start, end), precision, tz)."""
    if not isinstance(raw, dict):
        raise _bad(f"{field} must be an object {{start, end, precision, tz}}", field)
    start = _instant(raw.get("start"), f"{field}.start")
    end = _instant(raw.get("end"), f"{field}.end")
    precision = raw.get("precision")
    tz = raw.get("tz")
    if precision is not None and not isinstance(precision, str):
        raise _bad("precision must be a string", f"{field}.precision")
    if tz is not None and not isinstance(tz, str):
        raise _bad("tz must be a string", f"{field}.tz")
    return (start, end), precision, tz


def entry_json(entry: Entry) -> dict[str, Any]:
    """Serialise one entry version to plain JSON (instants as UTC text ending in Z)."""
    local_date = entry.local_date
    # A date-only meal's occurred range is a lookup envelope; local_date is what he chose.
    dated = {} if local_date is None else {"local_date": local_date.isoformat()}
    return {
        **dated,
        "entry_id": entry.entry_id,
        "version": entry.version,
        "kind": entry.kind,
        "payload": entry.payload,
        "occurred": {
            "start": _iso(entry.occurred_start),
            "end": _iso(entry.occurred_end),
            "precision": entry.precision,
            "tz": entry.tz,
        },
        "logged_at": _iso(entry.logged_at),
        "supersedes": entry.supersedes,
        "retracted": entry.retracted,
        "source": entry.source,
        "confirmed": entry.confirmed,
        "backfilled": entry.backfilled,
        "external_ref": entry.external_ref,
        "source_origin": entry.source_origin,
        "draft_incomplete": entry.draft_incomplete,
        "time_shape": entry.time_shape,
        "time_meta": entry.time_meta,
    }


def _store() -> Store:
    if _engine.store is None:
        raise BridgeError("not_open", "engine.open has not been called")
    return _engine.store


# -- engine ops -----------------------------------------------------------------


@op("engine.info")
def _info(args: Args) -> Any:
    try:
        import numpy

        numpy_version: str | None = str(numpy.__version__)
    except Exception:  # noqa: BLE001 - any import failure means "not available"
        numpy_version = None
    info: dict[str, Any] = {
        "engine": __version__,
        "bridge_versions": BRIDGE_VERSIONS,
        "schema_version": SCHEMA_VERSION,
        "python": platform.python_version(),
        "numpy": numpy_version,
    }
    if _engine.store is not None:
        info["db_id"] = _engine.store.db_id
    return info


@op("engine.open")
def _open(args: Args) -> Any:
    path = _need(args, "path", str, "a path string")
    if not path:
        raise _bad("path must not be empty", "path")
    debug = _opt(args, "debug", bool, "a boolean")
    _engine.debug = bool(debug)
    if _engine.store is not None and _engine.path == path:
        return {"schema_version": SCHEMA_VERSION, "path": path}
    if _engine.store is not None:
        _engine.store.close()
        _engine.store = None
        _engine.path = None
    _engine.store = Store(path)
    _engine.path = path
    knowledge.record_versions(_engine.store)  # ADR-006 section 8: the runner reads what changed
    return {"schema_version": SCHEMA_VERSION, "path": path}


# -- kinds ops ------------------------------------------------------------------


@op("kinds.list")
def _kinds_list(args: Args) -> Any:
    source = resources.files("guna_engine.data").joinpath("entry_kinds.json")
    catalogue = json.loads(source.read_text(encoding="utf-8"))
    return {"version": catalogue["version"], "kinds": catalogue["kinds"]}


# -- store ops ------------------------------------------------------------------


@op("store.record")
def _record(args: Args) -> Any:
    kind = _need(args, "kind", str, "a string")
    payload = _need(args, "payload", dict, "an object")
    source = _need(args, "source", str, "a string")
    (start, end), precision, tz = _occurred(args.get("occurred"), "occurred")
    if precision is None:
        raise _bad("precision is required", "occurred.precision")
    if tz is None:
        raise _bad("tz is required", "occurred.tz")
    external_ref = _opt(args, "external_ref", str, "a string")
    backfilled = _opt(args, "backfilled", bool, "a boolean") or False
    entry = _store().record(
        kind,
        payload,
        (start, end),
        precision,
        source,
        tz,
        external_ref=external_ref,
        backfilled=backfilled,
    )
    return entry_json(entry)


@op("store.edit")
def _edit(args: Args) -> Any:
    entry_id = _need(args, "entry_id", str, "a string")
    raw = _need(args, "changes", dict, "an object")
    changes: dict[str, Any] = {}
    if "payload" in raw:
        changes["payload"] = _need(raw, "payload", dict, "an object")
    if "occurred" in raw:
        rng, precision, tz = _occurred(raw["occurred"], "changes.occurred")
        changes["occurred"] = rng
        if precision is not None:
            changes["precision"] = precision
        if tz is not None:
            changes["tz"] = tz
    if "precision" in raw:
        changes["precision"] = _need(raw, "precision", str, "a string")
    if "tz" in raw:
        changes["tz"] = _need(raw, "tz", str, "a string")
    if "clear_variations" in raw:
        changes["clear_variations"] = _need(raw, "clear_variations", bool, "a boolean")
    unknown = set(raw) - {"payload", "occurred", "precision", "tz", "clear_variations"}
    if unknown:
        raise _bad(f"cannot edit {sorted(unknown)}", "changes")
    expected_version = _opt(args, "expected_version", int, "an integer")
    return entry_json(_store().edit(entry_id, changes, expected_version=expected_version))


@op("store.retract")
def _retract(args: Args) -> Any:
    entry_id = _need(args, "entry_id", str, "a string")
    expected_version = _opt(args, "expected_version", int, "an integer")
    return entry_json(_store().retract(entry_id, expected_version=expected_version))


@op("store.confirm_draft")
def _confirm(args: Args) -> Any:
    entry_id = _need(args, "entry_id", str, "a string")
    payload = _opt(args, "payload", dict, "an object")
    expected_version = _opt(args, "expected_version", int, "an integer")
    occurred: tuple[datetime, datetime] | None = None
    precision: str | None = None
    tz: str | None = None
    if args.get("occurred") is not None:
        occurred, precision, tz = _occurred(args["occurred"], "occurred")
    if args.get("precision") is not None:
        precision = _need(args, "precision", str, "a string")
    if args.get("tz") is not None:
        tz = _need(args, "tz", str, "a string")
    return entry_json(
        _store().confirm_draft(
            entry_id,
            payload,
            expected_version=expected_version,
            occurred=occurred,
            precision=precision,
            tz=tz,
        )
    )


@op("store.restore_version")
def _restore_version(args: Args) -> Any:
    entry_id = _need(args, "entry_id", str, "a string")
    to_version = _need(args, "to_version", int, "an integer")
    expected_version = _need(args, "expected_version", int, "an integer")
    return entry_json(_store().restore_version(entry_id, to_version, expected_version))


@op("store.current")
def _current(args: Args) -> Any:
    kind = _opt(args, "kind", str, "a string")
    start = args.get("start")
    end = args.get("end")
    exclude_passive = _opt(args, "exclude_passive", bool, "a boolean")
    include_spans = _opt(args, "include_spans", bool, "a boolean") or False
    include_date_only = _opt(args, "include_date_only", bool, "a boolean") or False
    entries = _store().current(
        kind,
        None if start is None else _instant(start, "start"),
        None if end is None else _instant(end, "end"),
        include_spans=include_spans,
        include_date_only=include_date_only,
    )
    if exclude_passive:
        entries = [e for e in entries if e.source != "passive"]
    return {"entries": [entry_json(e) for e in entries]}


@op("store.history")
def _history(args: Args) -> Any:
    versions = _store().history(_need(args, "entry_id", str, "a string"))
    return {"versions": [entry_json(e) for e in versions]}


@op("store.drafts")
def _drafts(args: Args) -> Any:
    return {"entries": [entry_json(e) for e in _store().drafts()]}


@op("store.record_passive")
def _record_passive(args: Args) -> Any:
    kind = _need(args, "kind", str, "a string")
    payload = _need(args, "payload", dict, "an object")
    external_ref = _need(args, "external_ref", str, "a string")
    source = _opt(args, "source", str, "a string") or "passive"
    origin = _opt(args, "origin", str, "a string")
    incomplete = _opt(args, "incomplete", bool, "a boolean") or False
    (start, end), _, tz = _occurred(args.get("occurred"), "occurred")
    if tz is None:
        raise _bad("tz is required", "occurred.tz")
    status, entry = _store().record_passive(
        kind,
        payload,
        (start, end),
        external_ref,
        _instant(args.get("modified_at"), "modified_at"),
        tz,
        source=source,
        origin=origin,
        incomplete=incomplete,
    )
    return {
        "status": status,
        "entry_id": entry.entry_id,
        "version": entry.version,
        "retracted": entry.retracted,
    }


@op("store.retract_external")
def _retract_external(args: Args) -> Any:
    external_ref = _need(args, "external_ref", str, "a string")
    keep = _opt(args, "keep", list, "a list of strings") or []
    if not all(isinstance(k, str) for k in keep):
        raise _bad("keep must be a list of strings", "keep")
    return {"retracted": _store().retract_external(external_ref, tuple(keep))}


@op("store.draft_duplicates")
def _draft_duplicates(args: Args) -> Any:
    found = _store().draft_duplicates()
    return {"duplicates": {k: [entry_json(e) for e in v] for k, v in found.items()}}


@op("store.merge_draft")
def _merge_draft(args: Args) -> Any:
    draft_id = _need(args, "draft_id", str, "a string")
    entry_id = _need(args, "entry_id", str, "a string")
    expected_draft_version = _opt(args, "expected_draft_version", int, "an integer")
    expected_entry_version = _opt(args, "expected_entry_version", int, "an integer")
    if expected_draft_version is not None and expected_draft_version < 1:
        raise _bad("expected_draft_version must be >= 1", "expected_draft_version")
    if expected_entry_version is not None and expected_entry_version < 1:
        raise _bad("expected_entry_version must be >= 1", "expected_entry_version")
    return entry_json(
        _store().merge_draft(
            draft_id,
            entry_id,
            expected_draft_version=expected_draft_version,
            expected_entry_version=expected_entry_version,
        )
    )


# -- diary ops (ADR-014 Option 2, Phase 1) --------------------------------------


def _sleep_instance(args: Args) -> None:
    """Refuse an action reviewed against another database, such as one before a restore."""
    if _need(args, "instance", str, "a string") != _store().db_id:
        raise BridgeError(
            "conflict",
            "the database was replaced since this was reviewed",
            {"reason": "stale_instance"},
        )


def _sleep_action_json(action: sleep_sessions.SleepAction) -> Any:
    return {
        "entries": [entry_json(e) for e in action.entries],
        "changes": [c.to_json() for c in action.changes],
    }


@op("sleep.link_rating")
def _sleep_link_rating(args: Args) -> Any:
    _sleep_instance(args)
    return _sleep_action_json(
        sleep_sessions.link_rating(
            _store(),
            _need(args, "rating_id", str, "a string"),
            _need(args, "rating_version", int, "an integer"),
            _need(args, "session_id", str, "a string"),
            _need(args, "session_version", int, "an integer"),
            confirm=_opt(args, "confirm", bool, "a boolean") or False,
        )
    )


@op("sleep.unlink_rating")
def _sleep_unlink_rating(args: Args) -> Any:
    _sleep_instance(args)
    return _sleep_action_json(
        sleep_sessions.unlink_rating(
            _store(),
            _need(args, "rating_id", str, "a string"),
            _need(args, "rating_version", int, "an integer"),
        )
    )


@op("sleep.split")
def _sleep_split(args: Args) -> Any:
    _sleep_instance(args)
    return _sleep_action_json(
        sleep_sessions.split(
            _store(),
            _need(args, "entry_id", str, "a string"),
            _need(args, "version", int, "an integer"),
            _instant(args.get("first_end"), "first_end"),
            _instant(args.get("second_start"), "second_start"),
        )
    )


@op("sleep.join")
def _sleep_join(args: Args) -> Any:
    _sleep_instance(args)
    return _sleep_action_json(
        sleep_sessions.join(
            _store(),
            _need(args, "first_id", str, "a string"),
            _need(args, "first_version", int, "an integer"),
            _need(args, "second_id", str, "a string"),
            _need(args, "second_version", int, "an integer"),
            awake_between=_opt(args, "awake_between", bool, "a boolean") or False,
        )
    )


@op("sleep.undo")
def _sleep_undo(args: Args) -> Any:
    _sleep_instance(args)
    changes: list[sleep_sessions.Change] = []
    for item in _need(args, "changes", list, "a list"):
        if not isinstance(item, dict):
            raise _bad("changes must be a list of objects", "changes")
        changes.append(
            sleep_sessions.Change(
                _need(item, "entry_id", str, "a string"),
                _opt(item, "before", int, "an integer"),
                _need(item, "after", int, "an integer"),
            )
        )
    return {"entries": [entry_json(e) for e in sleep_sessions.undo(_store(), changes)]}


@op("diary.save_meal")
def _diary_save_meal(args: Args) -> Any:
    instance = _need(args, "instance", str, "a string")
    action_id = _need(args, "action_id", str, "a string")
    intent = _need(args, "intent", str, "a string")
    payload = _need(args, "payload", dict, "an object")
    entry_id = _opt(args, "entry_id", str, "a string")
    expected_version = _opt(args, "expected_version", int, "an integer")
    clear_variations = _opt(args, "clear_variations", bool, "a boolean") or False
    backfilled = _opt(args, "backfilled", bool, "a boolean") or False
    raw_time = args.get("time")
    date_only: dict[str, Any] | None = None
    if raw_time is not None:
        if not isinstance(raw_time, dict):
            raise _bad("time must be an object", "time")
        shape = raw_time.get("shape")
        if not isinstance(shape, str):
            raise _bad("time.shape must be a string", "time.shape")
        if shape == "date_only":
            date_only = {k: v for k, v in raw_time.items() if k != "shape"}
        elif shape != "instant":
            raise PayloadError("time_shape", f"time_shape {shape!r} is not supported")
    occurred: tuple[datetime, datetime] | None = None
    precision: str | None = None
    tz: str | None = None
    if args.get("occurred") is not None:
        occurred, precision, tz = _occurred(args["occurred"], "occurred")
    if args.get("precision") is not None:
        precision = _need(args, "precision", str, "a string")
    if args.get("tz") is not None:
        tz = _need(args, "tz", str, "a string")
    return _store().save_manual_meal(
        instance=instance,
        action_id=action_id,
        intent=intent,
        payload=payload,
        entry_id=entry_id,
        expected_version=expected_version,
        occurred=occurred,
        precision=precision,
        tz=tz,
        date_only=date_only,
        clear_variations=clear_variations,
        backfilled=backfilled,
    )


@op("diary.retract_meal")
def _diary_retract_meal(args: Args) -> Any:
    instance = _need(args, "instance", str, "a string")
    action_id = _need(args, "action_id", str, "a string")
    entry_id = _need(args, "entry_id", str, "a string")
    expected_version = _need(args, "expected_version", int, "an integer")
    return _store().retract_meal(
        instance=instance,
        action_id=action_id,
        entry_id=entry_id,
        expected_version=expected_version,
    )


def _opt_str_list(args: Args, key: str) -> list[str] | None:
    values = _opt(args, key, list, "a list of strings")
    if values is None:
        return None
    if not all(isinstance(v, str) for v in values):
        raise _bad(f"{key} must be a list of strings", key)
    return values


@op("diary.search")
def _diary_search(args: Args) -> Any:
    query = _opt(args, "query", str, "a string")
    query = "" if query is None else query
    kinds = _opt_str_list(args, "kinds")
    exclude_kinds = _opt_str_list(args, "exclude_kinds")
    start_raw = args.get("start")
    end_raw = args.get("end")
    start = None if start_raw is None else _instant(start_raw, "start")
    end = None if end_raw is None else _instant(end_raw, "end")
    half_open = _opt(args, "half_open", bool, "a boolean") or False
    day_raw = args.get("day")
    day: date | None = None
    if day_raw is not None:
        if not isinstance(day_raw, str) or len(day_raw) != 10:
            raise _bad("day must be a YYYY-MM-DD date", "day")
        try:
            day = date.fromisoformat(day_raw)
        except ValueError:
            raise _bad("day must be a YYYY-MM-DD date", "day") from None
        if start is not None or end is not None:
            raise _bad("cannot combine day with start or end", "day")
    rollover_raw = _opt(args, "rollover_hour", int, "a whole number from 0 to 5")
    rollover_hour = diary_search.DEFAULT_ROLLOVER_HOUR if rollover_raw is None else rollover_raw
    if not 0 <= rollover_hour <= 5:
        raise _bad("rollover_hour must be a whole number from 0 to 5", "rollover_hour")
    include_drafts = _opt(args, "include_drafts", bool, "a boolean") or False
    include_passive = _opt(args, "include_passive", bool, "a boolean") or False
    include_retracted = _opt(args, "include_retracted", bool, "a boolean") or False
    private_mode = _opt(args, "private_mode", bool, "a boolean") or False
    sort = _opt(args, "sort", str, "a string") or "occurred"
    if sort not in ("occurred", "logged_at", "recently_changed"):
        raise _bad("sort must be 'occurred', 'logged_at', or 'recently_changed'", "sort")
    limit = _opt(args, "limit", int, "a whole number")
    limit = diary_search.DEFAULT_LIMIT if limit is None else limit
    if not diary_search.MIN_LIMIT <= limit <= diary_search.MAX_LIMIT:
        raise _bad(
            f"limit must be a whole number from {diary_search.MIN_LIMIT} to {diary_search.MAX_LIMIT}",
            "limit",
        )
    tz = _opt_zone(args)
    return diary_search.search(
        _store(),
        query,
        kinds=kinds,
        start=start,
        end=end,
        half_open=half_open,
        day=day,
        rollover_hour=rollover_hour,
        include_drafts=include_drafts,
        include_passive=include_passive,
        include_retracted=include_retracted,
        private_mode=private_mode,
        exclude_kinds=exclude_kinds,
        sort=sort,
        limit=limit,
        tz=tz,
    )


# -- heartbeat ops ---------------------------------------------------------------


def _heartbeat_json(beat: Heartbeat) -> dict[str, Any]:
    out: dict[str, Any] = {"what": beat.what, "at": _iso(beat.at)}
    if beat.signals is not None:
        out["signals"] = beat.signals
    return out


@op("store.heartbeat")
def _heartbeat(args: Args) -> Any:
    what = _need(args, "what", str, "a string")
    at = _instant(args.get("at"), "at")
    signals = _opt(args, "signals", dict, "an object")
    return _heartbeat_json(_store().heartbeat(what, at, signals))


@op("store.heartbeats")
def _heartbeats(args: Args) -> Any:
    beats = _store().heartbeats(
        _instant(args.get("start"), "start"), _instant(args.get("end"), "end")
    )
    return {"heartbeats": [_heartbeat_json(b) for b in beats]}


# -- food ops -------------------------------------------------------------------


@op("food.recent_items")
def _food_recent_items(args: Args) -> Any:
    return {"items": food.recent_items(_store().current("food", include_date_only=True))}


@op("food.recent_meals")
def _food_recent_meals(args: Args) -> Any:
    return {"meals": food.recent_meals(_store().current("food"))}


@op("food.variation_summary")
def _food_variation_summary(args: Args) -> Any:
    dish = _opt(args, "dish", str, "a string")
    return food_variations.variation_summary(_store(), dish)


# -- offline guide ops -------------------------------------------------------------


@op("guide.list")
def _guide_list(args: Args) -> Any:
    doc = guide.load_guide()
    return {
        "guide_version": doc["guide_version"],
        "map_version": doc["map_version"],
        "catalogue_version": doc["catalogue_version"],
        "intents": doc["intents"],
        "pages": doc["pages"],
    }


@op("guide.search")
def _guide_search(args: Args) -> Any:
    query = _need(args, "query", str, "a string")
    doc = guide.load_guide()
    return {
        "guide_version": doc["guide_version"],
        "query": query,
        "pages": guide.search_pages(doc, query),
    }


# -- local AI intake (W5): contract, preview validation and explicit local commit ------


def _intake_now(args: Args) -> datetime:
    return datetime.now(UTC) if args.get("now") is None else _instant(args.get("now"), "now")


def _intake_rollover(args: Args) -> int:
    hour = _opt(args, "rollover_hour", int, "a whole number from 0 to 5")
    if hour is None:
        return 3
    if isinstance(hour, bool) or not 0 <= hour <= 5:
        raise _bad("rollover_hour must be a whole number from 0 to 5", "rollover_hour")
    return hour


@op("intake.schema")
def _intake_schema(args: Args) -> Any:
    return intake_commit.load_public_schema()


@op("intake.hints")
def _intake_hints(args: Args) -> Any:
    text = _need(args, "text", str, "a string")
    return {"hints": list(intake.detect_sensitive_hints(text))}


@op("intake.validate")
def _intake_validate(args: Args) -> Any:
    source_text = _need(args, "source_text", str, "a string")
    raw_response = _need(args, "raw_response", str, "a string")
    tz = _opt(args, "tz", str, "a time zone name") or "UTC"
    try:
        ZoneInfo(tz)
    except (ZoneInfoNotFoundError, ValueError):
        raise _bad(f"unknown time zone {tz!r}", "tz") from None
    schema = intake_commit.load_public_schema()
    try:
        extraction = intake.validate_extraction(
            raw_response,
            source_text,
            schema,
            now=_intake_now(args),
            tz=tz,
            rollover_hour=_intake_rollover(args),
        )
    except intake.IntakeValidationError as err:
        raise BridgeError("intake_rejected", err.message, {"code": err.code}) from None
    result = intake.serialize_extraction(extraction)
    if _engine.store is not None:
        result["db_id"] = _engine.store.db_id
    return result


@op("intake.commit")
def _intake_commit(args: Args) -> Any:
    action_id = _need(args, "action_id", str, "a string")
    source_text = _need(args, "source_text", str, "a string")
    raw_response = _need(args, "raw_response", str, "a string")
    selected = _need(args, "selected_temp_ids", list, "a list of strings")
    reviewed_db_id = _opt(args, "reviewed_db_id", str, "a string")
    tz = _opt(args, "tz", str, "a time zone name") or "UTC"
    try:
        ZoneInfo(tz)
    except (ZoneInfoNotFoundError, ValueError):
        raise _bad(f"unknown time zone {tz!r}", "tz") from None
    try:
        return intake_commit.commit_extraction(
            _store(),
            action_id=action_id,
            source_text=source_text,
            raw_response=raw_response,
            selected_temp_ids=selected,
            now=_intake_now(args),
            tz=tz,
            rollover_hour=_intake_rollover(args),
            reviewed_db_id=reviewed_db_id,
        )
    except intake.IntakeValidationError as err:
        raise BridgeError("intake_rejected", err.message, {"code": err.code}) from None


# -- pack ops -------------------------------------------------------------------


@op("pack.import")
def _pack_import(args: Args) -> Any:
    data = _need(args, "pack", dict, "an object")
    try:
        return pack.import_pack(_store(), data)
    except PackError as err:
        raise _bad(err.message, err.path) from None


@op("pack.medicines")
def _pack_medicines(args: Args) -> Any:
    return {"items": _store().profile_items("medicines")}


@op("medicine.save")
def _medicine_save(args: Args) -> Any:
    data = _need(args, "medicine", dict, "an object")
    try:
        return pack.save_medicine(_store(), data)
    except PackError as err:
        raise _bad(err.message, err.path) from None


@op("medicine.stop")
def _medicine_stop(args: Args) -> Any:
    medicine_id = _need(args, "id", str, "a medicine id")
    ended = _need(args, "ended", str, "a date (YYYY-MM-DD)")
    try:
        return pack.stop_medicine(_store(), medicine_id, ended)
    except PackError as err:
        raise _bad(err.message, err.path) from None


@op("pack.dishes")
def _pack_dishes(args: Args) -> Any:
    return {"items": _store().profile_items("dishes")}


# -- comparison ops (ADR-004 §2) ------------------------------------------------


def _comparison_json(comparison: Comparison) -> dict[str, Any]:
    # The seed is an unsigned 64-bit number, which a signed Long can't hold.
    return {
        "comparison_id": comparison.comparison_id,
        "version": comparison.version,
        "status": comparison.status,
        "spec": {**comparison.spec, "seed": str(comparison.spec["seed"])},
    }


@op("comparison.register")
def _comparison_register(args: Args) -> Any:
    spec = _need(args, "spec", dict, "an object")
    try:
        return {"comparison_id": comparisons.register(_store(), spec, comparisons.catalogue())}
    except SpecError as err:
        raise _bad(err.message, err.field) from None


@op("comparison.propose_washout")
def _comparison_propose_washout(args: Args) -> Any:
    try:
        arms, unit = comparisons.check_washout_request(
            args.get("arms"), args.get("unit"), comparisons.catalogue()
        )
    except SpecError as err:
        raise _bad(err.message, err.field) from None
    return comparisons.proposed_washout(_store(), arms, unit)


@op("comparison.extend")
def _comparison_extend(args: Args) -> Any:
    comparison_id = _need(args, "comparison_id", str, "a string")
    extra = _need(args, "extra_blocks", int, "a whole number")
    try:
        version = comparisons.extend(_store(), comparison_id, extra)
    except SpecError as err:
        raise _bad(err.message, err.field) from None
    return {"comparison_id": comparison_id, "version": version}


@op("comparison.stop")
def _comparison_stop(args: Args) -> Any:
    comparison_id = _need(args, "comparison_id", str, "a string")
    return {"comparison_id": comparison_id, "version": comparisons.stop(_store(), comparison_id)}


@op("comparison.get")
def _comparison_get(args: Args) -> Any:
    comparison = _store().comparison(_need(args, "comparison_id", str, "a string"))
    units = [
        {
            "unit_index": u.unit_index,
            "block_index": u.block_index,
            "start": _iso(u.unit_start),
            "end": _iso(u.unit_end),
            "arm": u.arm,
            "drawn_at": _iso(u.drawn_at),
        }
        for u in _store().comparison_units(comparison.comparison_id)
    ]
    return {**_comparison_json(comparison), "units": units}


@op("comparison.list")
def _comparison_list(args: Args) -> Any:
    status = _opt(args, "status", str, "a string")
    if status not in (None, "active", "stopped", "completed"):
        raise _bad("status is active, stopped or completed", "status")
    return {"comparisons": [_comparison_json(c) for c in _store().comparisons(status)]}


@op("comparison.today")
def _comparison_today(args: Args) -> Any:
    comparison_id = _need(args, "comparison_id", str, "a string")
    now = args.get("now")
    moment = datetime.now(UTC) if now is None else _instant(now, "now")
    unit = comparisons.today(_store(), comparison_id, moment)
    if unit is not None:
        unit = {**unit, "start": _iso(unit["start"]), "end": _iso(unit["end"])}
    return {"unit": unit}


def _outcome_label(outcome: dict[str, Any]) -> str:
    if outcome.get("field"):
        return str(outcome["field"]).replace("_", " ")
    return f"{outcome['kind'].replace('_', ' ')} ({outcome.get('agg')})"


@op("comparison.result")
def _comparison_result(args: Args) -> Any:
    comparison_id = _need(args, "comparison_id", str, "a string")
    now = args.get("now")
    moment = datetime.now(UTC) if now is None else _instant(now, "now")
    result = comparisons_analysis.analyse(_store(), comparison_id, moment)
    words = [
        comparisons_analysis.plain_words(result, _outcome_label(outcome.outcome), index)
        for index, outcome in enumerate(result.outcomes)
    ]
    return {"result": result.to_json(), "plain_words": words}


# -- analysis ops -----------------------------------------------------------------


def _now_arg(args: Args) -> datetime:
    now = args.get("now")
    return datetime.now(UTC) if now is None else _instant(now, "now")


@op("analysis.ledger")
def _analysis_ledger(args: Args) -> Any:
    return {"methods": rotation.summary(_store(), _now_arg(args))}


@op("analysis.run")
def _analysis_run(args: Args) -> Any:
    budget = _need(args, "budget_ms", int, "a whole number of milliseconds")
    if isinstance(budget, bool) or not 1 <= budget <= 600_000:
        raise _bad("budget_ms is a whole number from 1 to 600000", "budget_ms")
    heavy = _opt(args, "allow_heavy", bool, "true or false") or False
    level = _opt(args, "max_priority", int, "a whole number from 1 to 5")
    if level is not None and (isinstance(level, bool) or not 1 <= level <= 5):
        raise _bad("max_priority is a whole number from 1 to 5", "max_priority")
    report = runner.run(_store(), _now_arg(args), budget, allow_heavy=heavy, max_priority=level)
    return report.to_json()


@op("analysis.forecast_today")
def _analysis_forecast_today(args: Args) -> Any:
    found = analysis_ledger.ensemble_today(_store(), _now_arg(args))
    return {
        "forecasts": [
            {
                **f,
                "origin": _iso(f["origin"]),
                "window_start": _iso(f["window_start"]),
                "window_end": _iso(f["window_end"]),
            }
            for f in found
        ]
    }


@op("state.change_points")
def _state_change_points(args: Args) -> Any:
    series = _need(args, "series", str, "a series name")
    try:
        return changepoint.change_points(_store(), _now_arg(args), series)
    except ValueError as error:
        raise _bad(str(error), "series") from None


@op("hunches.results")
def _hunches_results(args: Args) -> Any:
    tz = _opt(args, "tz", str, "a time zone name")
    try:
        return hunches.score_hunches(_store(), _now_arg(args), tz).to_json()
    except ValueError as error:
        raise _bad(str(error), "tz") from None


@op("claims.list")
def _claims_list(args: Args) -> Any:
    state = _opt(args, "state", str, "a claim state")
    try:
        return {"claims": claims.list_claims(_store(), state)}
    except ValueError as error:
        raise _bad(str(error), "state") from None


# -- calendar ops -----------------------------------------------------------------


def _zone_arg(args: Args) -> str:
    tz = _need(args, "tz", str, "an IANA time zone name")
    try:
        ZoneInfo(tz)
    except (ZoneInfoNotFoundError, ValueError):
        raise _bad(f"unknown time zone {tz!r}", "tz") from None
    return tz


@op("calendar.month")
def _calendar_month(args: Args) -> Any:
    year = _need(args, "year", int, "a whole number")
    if not 1 <= year <= 9999:
        raise _bad("year must be from 1 to 9999", "year")
    month = _need(args, "month", int, "a whole number")
    if not 1 <= month <= 12:
        raise _bad("month must be from 1 to 12", "month")
    store = _store()
    return calendar_view.month(store, year, month, _zone_arg(args), settings.rollover_hour(store))


@op("calendar.day")
def _calendar_day(args: Args) -> Any:
    text = _need(args, "date", str, "a YYYY-MM-DD date")
    try:
        day = date.fromisoformat(text)
    except ValueError:
        raise _bad("date must be a YYYY-MM-DD date", "date") from None
    if len(text) != 10:
        raise _bad("date must be a YYYY-MM-DD date", "date")
    store = _store()
    return calendar_view.day_view(store, day, _zone_arg(args), settings.rollover_hour(store))


# -- settings ops -----------------------------------------------------------------


@op("settings.get")
def _settings_get(args: Args) -> Any:
    store = _store()
    return {
        "source_preference": settings.source_preference(store),
        "source_preference_options": [
            {"value": value, "label": label} for value, label in settings.SOURCE_PREFERENCES.items()
        ],
        "source_preference_help": settings.SOURCE_PREFERENCE_HELP,
        "home_land": settings.home_land(store),
        "home_land_options": [
            {"value": value, "label": label} for value, label in settings.LAND_TYPES.items()
        ],
        "home_land_help": settings.HOME_LAND_HELP,
        "rollover_hour": settings.rollover_hour(store),
        "rollover_hour_help": settings.ROLLOVER_HOUR_HELP,
        "home_tiles": settings.home_tiles(store),
    }


@op("settings.set")
def _settings_set(args: Args) -> Any:
    allowed = {"source_preference", "home_land", "rollover_hour", "home_tiles"}
    if not any(k in args for k in allowed):
        raise _bad("give source_preference, home_land, rollover_hour or home_tiles")
    preference = (
        _need(args, "source_preference", str, "a string") if "source_preference" in args else None
    )
    land = _need(args, "home_land", str, "a string") if "home_land" in args else None
    hour = _need(args, "rollover_hour", int, "a whole number") if "rollover_hour" in args else None
    tiles_raw = _need(args, "home_tiles", dict, "an object") if "home_tiles" in args else None
    # Check everything before saving anything, so a bad value saves nothing.
    if preference is not None and preference not in settings.SOURCE_PREFERENCES:
        raise _bad(
            "source_preference must be one of " + ", ".join(settings.SOURCE_PREFERENCES),
            "source_preference",
        )
    if land is not None and land not in settings.LAND_TYPES:
        raise _bad("home_land must be one of " + ", ".join(settings.LAND_TYPES), "home_land")
    if hour is not None:
        settings.validate_rollover_hour(hour)
    pinned: list[str] | None = None
    hidden: list[str] | None = None
    order: list[str] | None = None
    if tiles_raw is not None:
        pinned = _need(tiles_raw, "pinned", list, "a list of strings")
        hidden = _need(tiles_raw, "hidden", list, "a list of strings")
        if not all(isinstance(k, str) and k.strip() for k in pinned):
            raise _bad("home_tiles.pinned must be a list of strings", "home_tiles")
        if not all(isinstance(k, str) and k.strip() for k in hidden):
            raise _bad("home_tiles.hidden must be a list of strings", "home_tiles")
        if "order" in tiles_raw:
            order = _need(tiles_raw, "order", list, "a list of strings")
            if not all(isinstance(k, str) and k.strip() for k in order):
                raise _bad("home_tiles.order must be a list of strings", "home_tiles")
    store = _store()
    if preference is not None:
        settings.set_source_preference(store, preference)
    if land is not None:
        settings.set_home_land(store, land)
    if hour is not None:
        settings.set_rollover_hour(store, hour)
    if pinned is not None and hidden is not None:
        settings.set_home_tiles(store, pinned, hidden, order=order)
    return _settings_get({})


# -- habits ops (Release 1) -------------------------------------------------------


def _opt_zone(args: Args) -> str:
    tz = _opt(args, "tz", str, "an IANA time zone name") or "UTC"
    try:
        ZoneInfo(tz)
    except (ZoneInfoNotFoundError, ValueError):
        raise _bad(f"unknown time zone {tz!r}", "tz") from None
    return tz


@op("habits.list")
def _habits_list(args: Args) -> Any:
    include_archived = _opt(args, "include_archived", bool, "a boolean") or False
    days = _opt(args, "days", int, "a whole number") or habits.DEFAULT_SUMMARY_DAYS
    tz = _opt_zone(args)
    store = _store()
    return habits.habits_payload(
        store,
        _now_arg(args),
        tz,
        settings.rollover_hour(store),
        include_archived=include_archived,
        days=days,
    )


@op("habits.save")
def _habits_save(args: Args) -> Any:
    label = _need(args, "label", str, "a string")
    habit = habits.save_habit(
        _store(),
        label=label,
        habit_id=_opt(args, "habit_id", str, "a string"),
        measure_id=_opt(args, "measure_id", str, "a string"),
        status=_opt(args, "status", str, "a string") or habits.ACTIVE,
        cadence=_opt(args, "cadence", str, "a string") or "daily",
        target_per_week=_opt(args, "target_per_week", int, "a whole number"),
        preferred_days=_opt(args, "preferred_days", list, "a list of weekdays"),
        skip_reserves_per_week=_opt(args, "skip_reserves_per_week", int, "a whole number") or 0,
        cue=_opt(args, "cue", str, "a string"),
        first_action=_opt(args, "first_action", str, "a string"),
        obstacle_plan=_opt(args, "obstacle_plan", str, "a string"),
        now=_now_arg(args),
    )
    return habit.to_json()


@op("habits.archive")
def _habits_archive(args: Args) -> Any:
    return habits.archive_habit(_store(), _need(args, "habit_id", str, "a string")).to_json()


# -- baselines & hypothesis ops (Release 3) ---------------------------------------


@op("baselines.series")
def _baselines_series(args: Args) -> Any:
    window = _opt(args, "window_days", int, "a whole number") or 14
    span = _opt(args, "span_days", int, "a whole number") or 28
    tz = _opt_zone(args)
    store = _store()
    return baselines.baselines_series(
        store,
        _now_arg(args),
        tz=tz,
        rollover_hour=settings.rollover_hour(store),
        window_days=window,
        span_days=span,
    )


@op("biometric_flags.list")
def _biometric_flags_list(args: Args) -> Any:
    return {"flags": baselines.list_biometric_flags(_store())}


@op("biometric_flags.set")
def _biometric_flags_set(args: Args) -> Any:
    text = _need(args, "date", str, "a YYYY-MM-DD date")
    try:
        day = date.fromisoformat(text)
    except ValueError:
        raise _bad("date must be a YYYY-MM-DD date", "date") from None
    excluded = _need(args, "excluded", bool, "a boolean")
    reason = _opt(args, "reason", str, "a string") or "other"
    return baselines.set_biometric_flag(_store(), day, excluded, reason)


@op("hypothesis.compare")
def _hypothesis_compare(args: Args) -> Any:
    tz = _opt_zone(args)
    store = _store()
    return hypothesis.compare_hypothesis(
        store,
        trigger_measure_id=_need(args, "trigger_measure_id", str, "a string"),
        outcome_kind=_need(args, "outcome_kind", str, "a string"),
        outcome_field=_need(args, "outcome_field", str, "a string"),
        now=_now_arg(args),
        tz=tz,
        rollover_hour=settings.rollover_hour(store),
        lag_days=_opt(args, "lag_days", int, "a whole number") or 0,
        lookback_days=_opt(args, "lookback_days", int, "a whole number") or 120,
    )


# -- menu ops ---------------------------------------------------------------------


@op("state.now")
def _state_now(args: Args) -> Any:
    return state_now.state_now(_store(), _now_arg(args)).to_json()


@op("state.agni")
def _state_agni(args: Args) -> Any:
    at = args.get("at")
    moment = datetime.now(UTC) if at is None else _instant(at, "at")
    return agni.agni_estimate(_store(), moment).to_json()


@op("state.kshaya")
def _state_kshaya(args: Args) -> Any:
    at = args.get("at")
    moment = datetime.now(UTC) if at is None else _instant(at, "at")
    return kshaya.kshaya_reading(_store(), moment).to_json()


@op("state.gunas")
def _state_gunas(args: Args) -> Any:
    at = args.get("at")
    moment = datetime.now(UTC) if at is None else _instant(at, "at")
    return gunas.guna_reading(_store(), moment).to_json()


@op("menu.today")
def _menu_today(args: Args) -> Any:
    return menu.menu_today(_store(), _now_arg(args))


@op("state.regularity")
def _state_regularity(args: Args) -> Any:
    days = _opt(args, "days", int, "a whole number of days")
    if days is None:
        days = regularity.DEFAULT_DAYS
    if not regularity.MIN_DAYS <= days <= regularity.MAX_DAYS:
        raise _bad(
            f"days is a whole number from {regularity.MIN_DAYS} to {regularity.MAX_DAYS}", "days"
        )
    return regularity.regularity(_store(), _now_arg(args), days).to_json()


@op("state.night_hr")
def _state_night_hr(args: Args) -> Any:
    days = _opt(args, "days", int, "a whole number of days")
    if days is None:
        days = night_hr.DEFAULT_DAYS
    if not night_hr.MIN_DAYS <= days <= night_hr.MAX_DAYS:
        raise _bad(
            f"days is a whole number from {night_hr.MIN_DAYS} to {night_hr.MAX_DAYS}", "days"
        )
    tz = _opt_zone(args)
    store = _store()
    return night_hr.night_heart_rate(
        store,
        _now_arg(args),
        days,
        tz=tz,
        rollover_hour=settings.rollover_hour(store),
    ).to_json()


@op("sleep.night")
def _sleep_night(args: Args) -> Any:
    entry_id = _need(args, "entry_id", str, "a string")
    merge = _opt(args, "merge_minutes", int, "a whole number of minutes")
    margin = _opt(args, "margin_minutes", int, "a whole number of minutes")
    merge = 5 if merge is None else merge
    margin = 2 if margin is None else margin
    if not 1 <= merge <= 30:
        raise _bad("merge_minutes is a whole number from 1 to 30", "merge_minutes")
    if not 0 <= margin <= 10:
        raise _bad("margin_minutes is a whole number from 0 to 10", "margin_minutes")
    store = _store()
    history = store.history(entry_id)  # NotFoundError -> not_found
    entry = history[-1]
    if entry.kind != "sleep" or entry.retracted:
        raise NotFoundError(entry_id)
    if sleep_time.has_precise_sleep_interval(entry):
        pad = timedelta(hours=1)
        beats = store.heartbeats(entry.occurred_start - pad, entry.occurred_end)
    else:
        beats = []
    return sleep_bouts.sleep_night(store, entry_id, beats, merge, margin)


@op("exposures.similar")
def _exposures_similar(args: Args) -> Any:
    entry_id = _need(args, "entry_id", str, "a string")
    limit = _opt(args, "limit", int, "a whole number")
    limit = similar.DEFAULT_LIMIT if limit is None else limit
    if not similar.MIN_LIMIT <= limit <= similar.MAX_LIMIT:
        raise _bad(
            f"limit is a whole number from {similar.MIN_LIMIT} to {similar.MAX_LIMIT}", "limit"
        )
    try:
        return similar.similar_exposures(_store(), entry_id, limit)
    except ValueError as error:
        raise _bad(str(error), "entry_id") from None


@op("menu.warnings")
def _menu_warnings(args: Args) -> Any:
    return residual.check(_store(), _now_arg(args)).to_json()


# Gates the app may list. G3 is never listed (hard rule 5), so it is not an accepted value.
_LISTABLE_GATES = ("G0", "G1", "G2")


def _measure_json(measure: measures.Measure) -> dict[str, Any]:
    return {
        "id": measure.id,
        "english": measure.english,
        "gate": measure.gate,
        "mechanism": measure.data["mechanism"],
        "offered_in": sorted(measure.offered_in),
        "watch_days": measure.data.get("watch_days"),
        "note": measure.data.get("note"),
        "sources": measure.item["sources"],
    }


@op("measures.list")
def _measures_list(args: Args) -> Any:
    gate = _opt(args, "gate", str, "a string")
    if gate is not None and gate not in _LISTABLE_GATES:
        raise _bad("gate must be G0, G1 or G2", "gate")
    state = _opt(args, "state", str, "a string")
    if state is not None and state not in measures.STATES:
        raise _bad("state must be one of " + ", ".join(measures.STATES), "state")
    wanted = (gate,) if gate is not None else ("G0", "G1")
    catalogue = measures.load_measures()
    return {
        "measures": [
            _measure_json(measure)
            for measure in catalogue.measures
            if measure.gate in wanted and (state is None or state in measure.offered_in)
        ]
    }


# -- export ops -----------------------------------------------------------------


@op("export.dump")
def _export_dump(args: Args) -> Any:
    return export.dump(_store(), _info({}))


# -- backup ops -----------------------------------------------------------------


@op("backup.snapshot")
def _backup_snapshot(args: Args) -> Any:
    path = _need(args, "path", str, "a path string")
    source = _opt(args, "source", str, "a path string")
    return backup.snapshot(path, None if source is not None else _store(), source)


@op("backup.inspect")
def _backup_inspect(args: Args) -> Any:
    return backup.inspect(_need(args, "path", str, "a path string"))


@op("backup.restore")
def _backup_restore(args: Args) -> Any:
    return backup.restore(_store(), _need(args, "path", str, "a path string"))


# -- envelope -------------------------------------------------------------------


def _fail(
    rid: Any, code: str, message: str, detail: dict[str, Any] | None = None
) -> dict[str, Any]:
    return {
        "v": 1,
        "id": rid,
        "ok": False,
        "error": {"code": code, "message": message, "detail": detail},
    }


def _reject_constant(name: str) -> Any:
    raise ValueError(f"{name} is not valid JSON")


def _dispatch(request: Any) -> dict[str, Any]:
    if not isinstance(request, str):
        return _fail(None, "bad_request", "request must be a JSON string")
    try:
        # Strict JSON only: NaN/Infinity would be stored for good and break the app's parser.
        env = json.loads(request, parse_constant=_reject_constant)
    except (ValueError, RecursionError):
        return _fail(None, "bad_request", "request is not valid JSON")
    if not isinstance(env, dict):
        return _fail(None, "bad_request", "request must be a JSON object")
    rid = env.get("id")
    if rid is not None and not isinstance(rid, str):
        return _fail(None, "bad_request", "id must be a string or null")
    version = env.get("v")
    if isinstance(version, bool) or not isinstance(version, int):
        return _fail(rid, "bad_request", "v must be an integer")
    if version not in BRIDGE_VERSIONS:
        return _fail(
            rid,
            "unsupported_version",
            f"bridge version {version} is not supported",
            {"bridge_versions": BRIDGE_VERSIONS},
        )
    name = env.get("op")
    if not isinstance(name, str):
        return _fail(rid, "bad_request", "op must be a string")
    args = env.get("args", {})
    if args is None:
        args = {}
    if not isinstance(args, dict):
        return _fail(rid, "bad_request", "args must be an object")
    handler = _REGISTRY.get(name)
    if handler is None:
        return _fail(rid, "unknown_op", f"unknown op {name!r}")
    try:
        if name not in _NO_STORE_NEEDED:
            _store()
        result = handler(args)
    except BridgeError as err:
        return _fail(rid, err.code, err.message, err.detail)
    except NotFoundError as err:
        return _fail(rid, "not_found", f"not found: {err}")
    except DiaryConflictError as err:
        return _fail(rid, "conflict", str(err), err.detail)
    except ConflictError as err:
        return _fail(rid, "conflict", str(err))
    except SpanError as err:
        return _fail(rid, "invalid_args", err.message, {"field": err.field})
    except PayloadError as err:
        return _fail(rid, "invalid_payload", err.message, {"field": err.field})
    except ValueError as err:
        return _fail(rid, "invalid_args", str(err))
    except SchemaTooNewError as err:
        return _fail(rid, "internal", str(err))
    except Exception as err:  # noqa: BLE001 - handle never raises
        detail = {"traceback": traceback.format_exc(limit=8)} if _engine.debug else None
        return _fail(rid, "internal", f"{type(err).__name__}: {err}", detail)
    return {"v": 1, "id": rid, "ok": True, "result": result}


def handle(request: str) -> str:
    """Run one bridge request and return the JSON response. Never raises."""
    try:
        return json.dumps(_dispatch(request), separators=(",", ":"), allow_nan=False)
    except Exception:  # noqa: BLE001 - last resort, e.g. an unserialisable result
        fallback = _fail(None, "internal", "response could not be built")
        return json.dumps(fallback, separators=(",", ":"), allow_nan=False)
