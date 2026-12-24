"""Habituation (sātmya) per item, and the pace of changing a habit (#114).

Everything is counted from the entries as they now stand, so an edit to the past changes
the answer (hard rule 4). The kinds counted here:

- habit by repeated use (okasātmya), per item ``id``;
- taste habit (Caraka, Vimānasthāna 1.20: all six tastes is superior, two to five medium,
  one inferior);
- the touch measures that Caraka, Sūtrasthāna 11.37 counts as too much when frequent;
- place: the kind of land he is in, and for how many of the window's days (ADR-007 §3, #168).

Habituation lowers the penalty for an item's acute reaction and leaves its long-run cost
unchanged (Ca. Vi. 1.18, 1.22). The window, the threshold for an established habit, the
size of the relief and the ceiling are **ours**, not the texts'.

The pace is Caraka, Sūtrasthāna 7.37: a quarter on day 1, half on days 2-3, three-quarters
on days 4-6, the whole from day 7. It is for measures and foods, never medicines (G3).

Gaps are unknown (ADR-003): no entry is no evidence that he doesn't do something, so an
unknown habit is paced. Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .coverage import InputReport, MissingInput, UsedInput
from .items import Item, load_items
from .measures import OFFERABLE_GATES, load_measures
from .quality_ledger import eaten_food_ids
from .settings import SECTION as SETTINGS
from .settings import home_land
from .store import Entry, Store, StoreView

#: Rolling window in days (ours; the texts give no span for forming a habit).
DEFAULT_WINDOW_DAYS = 28
#: A habit is established once it is done on this share of the window's days (ours).
ESTABLISHED_SHARE = 0.5
#: The most habituation takes off the acute-reaction penalty (ours).
ACUTE_RELIEF = 0.5
PACE_SOURCE = "Caraka, Sūtrasthāna 7.37"
#: Day of the change -> the share of the whole to aim for; from day 7 the whole.
PACE = {1: 0.25, 2: 0.5, 3: 0.5, 4: 0.75, 5: 0.75, 6: 0.75}
CHANGES = "paced_changes"


@dataclass(frozen=True)
class Habit:
    """How accustomed he is to one item, over one window."""

    item_id: str
    window_days: int
    count: int
    days: int
    last: datetime | None
    #: Share of the window's days with it, or None when nothing was logged either way.
    level: float | None
    #: True, False (only on logged "not done") or None for unknown.
    established: bool | None
    acute_penalty_factor: float
    #: Always 1: habit doesn't lower the long-run cost.
    long_run_cost_factor: float
    input_report: InputReport


@dataclass(frozen=True)
class TasteHabit:
    """The tastes he is used to, and Caraka's grade of that range."""

    tastes: tuple[str, ...]
    #: "superior", "medium", "inferior", or None when no taste is known to be habitual.
    grade: str | None
    input_report: InputReport


@dataclass(frozen=True)
class Step:
    """Where a paced change stands on one day."""

    item_id: str
    day: int
    fraction: float
    paced: bool
    source: str = PACE_SOURCE


@dataclass(frozen=True)
class TouchUse:
    """How often a touch measure was done, against the ceiling if one is set (ours)."""

    item_id: str
    count: int
    ceiling: int | None
    over: bool | None


def _day(entry: Entry) -> date:
    try:
        return entry.occurred_start.astimezone(ZoneInfo(entry.tz)).date()
    except (ZoneInfoNotFoundError, ValueError, OSError):
        return entry.occurred_start.date()


def _window(view: StoreView, kind: str, now: datetime, days: int) -> list[Entry]:
    if days < 1:
        raise ValueError("the window is at least one day")
    start = now - timedelta(days=days)
    return [e for e in view.current(kind, start, now) if start < e.occurred_start <= now]


def _foods(entry: Entry, dishes: Sequence[dict]) -> set[str]:
    return {
        food_id
        for name in entry.payload.get("items", ())
        for food_id in eaten_food_ids(name, dishes)
    }


def counts_as_done(entry: Entry) -> bool:
    """A ``measure_log`` marked done counts, whatever its amount: a quarter step is done."""
    return entry.payload.get("status") == "done"


def habit(
    view: StoreView, item_id: str, now: datetime, window_days: int = DEFAULT_WINDOW_DAYS
) -> Habit:
    """Habituation to one measure or catalogue food over the window ending at ``now``.

    Key signals: ``measure_log`` and ``food``. ``confidence`` is the share of the window's
    days on which the item was logged as done or not done.
    """
    logs = [
        e
        for e in _window(view, "measure_log", now, window_days)
        if e.payload.get("measure_id") == item_id
    ]
    dishes = view.profile_items("dishes")
    meals = [e for e in _window(view, "food", now, window_days) if item_id in _foods(e, dishes)]
    used = [e for e in logs if counts_as_done(e)] + meals
    done_days = {_day(e) for e in used}
    # Explicit "skipped" (rest/travel/reserve) is unknown, never "not_done" (ADR-003).
    skip_days = {_day(e) for e in logs if e.payload.get("status") == "not_done"} - done_days
    known = bool(used or skip_days)
    level = min(len(done_days) / window_days, 1.0) if known else None
    established: bool | None = None
    if level is not None and level >= ESTABLISHED_SHARE:
        established = True
    elif len(skip_days) / window_days > 1 - ESTABLISHED_SHARE:
        established = False

    inputs = []
    for kind, found in (("measure_log", logs), ("food", meals)):
        if found:
            inputs.append(UsedInput(kind, sorted({e.source for e in found}), 0.0))
    missing = [] if known else [MissingInput(item_id, "not_logged", 24.0 * window_days)]
    confidence = min(len(done_days | skip_days) / window_days, 1.0)
    return Habit(
        item_id=item_id,
        window_days=window_days,
        count=len(used),
        days=len(done_days),
        last=max((e.occurred_start for e in used), default=None),
        level=level,
        established=established,
        acute_penalty_factor=1.0 - ACUTE_RELIEF * (level or 0.0),
        long_run_cost_factor=1.0,
        input_report=InputReport(inputs, missing, confidence, "data" if known else "prior"),
    )


def taste_habit(
    view: StoreView,
    now: datetime,
    window_days: int = DEFAULT_WINDOW_DAYS,
    items: Sequence[Item] | None = None,
) -> TasteHabit:
    """Which tastes are habitual, graded by Caraka, Vimānasthāna 1.20.

    A taste is habitual when logged on at least the established share of the window's
    days. Foods outside the catalogue have unknown taste, so the range is a lower bound.
    """
    catalogue = {i.id: i for i in (items or load_items("items_ca_su_27"))}
    meals = [
        m
        for m in _window(view, "food", now, window_days)
        if isinstance(m.payload.get("items"), list)
        and m.payload["items"]
        and all(isinstance(x, str) and x.strip() for x in m.payload["items"])
    ]
    dishes = view.profile_items("dishes")
    days: dict[str, set[date]] = {}
    unknown = 0
    for meal in meals:
        found = [catalogue[i] for i in _foods(meal, dishes) if i in catalogue]
        tasted = [t["taste"] for f in found for t in f.properties.get("rasa", {}).get("tastes", ())]
        unknown += not tasted
        for taste in tasted:
            days.setdefault(taste, set()).add(_day(meal))
    habitual = tuple(
        sorted(t for t, seen in days.items() if len(seen) / window_days >= ESTABLISHED_SHARE)
    )
    grade = None
    if habitual:
        grade = "superior" if len(habitual) == 6 else "inferior" if len(habitual) == 1 else "medium"
    inputs, missing = [], []
    if meals:
        inputs.append(UsedInput("food", sorted({e.source for e in meals}), 0.0))
    else:
        missing.append(MissingInput("food", "not_logged", 24.0 * window_days))
    if unknown:
        missing.append(MissingInput("item_rasa", "no_data", 0.0))
    confidence = 1 - unknown / len(meals) if meals else 0.0
    report = InputReport(inputs, missing, confidence, "data" if meals else "prior")
    return TasteHabit(habitual, grade, report)


def _check_paceable(item_id: str) -> None:
    for measure in load_measures().measures:
        if measure.id == item_id:
            if measure.gate not in OFFERABLE_GATES:
                raise ValueError(f"{item_id} is never offered, so it has no pace")
            return
    if item_id not in {i.id for i in load_items("items_ca_su_27")}:
        raise ValueError(f"only catalogue measures and foods are paced, not {item_id!r}")


def start_change(store: Store, item_id: str, on: date) -> None:
    """Note that a change of this habit begins on ``on``. Medicines are refused."""
    _check_paceable(item_id)
    store.put_profile_item(CHANGES, item_id, {"started": on.isoformat()})


def current_step(
    view: StoreView,
    item_id: str,
    now: datetime,
    tz: str = "UTC",
    window_days: int = DEFAULT_WINDOW_DAYS,
) -> Step | None:
    """The step of a paced change that a menu should offer at ``now``.

    None if no change is under way (or it starts later). The change is paced unless the
    entries show, as they stood going into its first day, that this was not a habit.
    """
    history = view.profile_history(CHANGES, item_id)
    if not history:
        return None
    zone = ZoneInfo(tz)
    started = date.fromisoformat(history[-1]["started"])
    day = (now.astimezone(zone).date() - started).days + 1
    if day < 1:
        return None
    before = datetime(started.year, started.month, started.day, tzinfo=zone)
    paced = habit(view, item_id, before, window_days).established is not False
    return Step(item_id, day, PACE.get(day, 1.0) if paced else 1.0, paced)


def _ceiling_key(item_id: str) -> str:
    measure = load_measures().by_id(item_id)
    if not measure.data.get("touch_ceiling"):
        raise ValueError(f"{item_id} has no touch ceiling")
    return f"touch_ceiling:{item_id}"


def set_touch_ceiling(store: Store, item_id: str, per_window: int) -> None:
    """Set how many times a window is too many for a touch measure (ours)."""
    if per_window < 1:
        raise ValueError("the ceiling is at least 1")
    store.put_profile_item(SETTINGS, _ceiling_key(item_id), {"per_window": per_window})


def touch_use(
    view: StoreView, item_id: str, now: datetime, window_days: int = DEFAULT_WINDOW_DAYS
) -> TouchUse:
    """The count for a touch measure (Ca. Sū. 11.37 names no number).

    With no ceiling set, ``over`` is None: unknown, not within bounds.
    """
    history = view.profile_history(SETTINGS, _ceiling_key(item_id))
    ceiling = history[-1]["per_window"] if history else None
    count = sum(
        1
        for e in _window(view, "measure_log", now, window_days)
        if e.payload.get("measure_id") == item_id and counts_as_done(e)
    )
    return TouchUse(item_id, count, ceiling, None if ceiling is None else count > ceiling)


#: Where the land came from.
PLACE_STAY = "stay"
PLACE_HOME = "home_land"
#: The moment of a local day that decides which land he was in that day (ours).
_PLACE_HOUR = 12


@dataclass(frozen=True)
class Place:
    """The kind of land he is in at one moment (ADR-007 §3). Never an address."""

    #: ``dry``, ``marshy`` or ``mixed``; None when neither a stay nor ``home_land`` says.
    land: str | None
    #: ``stay``, ``home_land`` or None.
    source: str | None
    #: True on a stay in a land other than ``home_land``; False at home; None if unknown.
    away: bool | None
    #: Days of the window spent in ``land``, or None when ``land`` is unknown.
    days_in_land: int | None
    window_days: int
    #: True, False or None (unknown) once ``days_in_land`` reaches half the window.
    established: bool | None
    input_report: InputReport


def _stay_covering(stays: Sequence[Entry], at: datetime) -> Entry | None:
    """The stay covering ``at``; the newest occurred start wins (``stays`` are in that order)."""
    covering = [e for e in stays if e.occurred_start <= at <= e.occurred_end]
    return covering[-1] if covering else None


def place(
    view: StoreView,
    now: datetime,
    tz: str = "UTC",
    window_days: int = DEFAULT_WINDOW_DAYS,
) -> Place:
    """The land type he is in at ``now``, and how long he has been in that kind of land.

    From a ``stay`` covering ``now`` (several: the newest occurred start wins), else the
    ``home_land`` setting, else unknown. Unset land is unknown and never assumed to be home
    (ADR-003). A day of the window counts for a land by the stay covering its local noon (ours),
    else by ``home_land``; days with no answer don't count. Entries are read as they now
    stand, so an edit to a stay changes the answer (hard rule 4).

    Key signals: ``stay`` entries and the ``home_land`` setting. ``confidence`` is the share of
    the window's days whose land is known.
    """
    if window_days < 1:
        raise ValueError("the window is at least one day")
    zone = ZoneInfo(tz)
    today = now.astimezone(zone).date()
    first = today - timedelta(days=window_days - 1)
    start = datetime(first.year, first.month, first.day, tzinfo=zone)
    stays = view.current("stay", start, now)
    home = home_land(view)

    def land_on(day: date) -> str | None:
        at = min(datetime(day.year, day.month, day.day, _PLACE_HOUR, tzinfo=zone), now)
        found = _stay_covering(stays, at)
        # Away on land he didn't name: unknown, never the land at home.
        return home if found is None else found.payload.get("land")

    lands = [land_on(first + timedelta(days=n)) for n in range(window_days)]
    now_stay = _stay_covering(stays, now)
    if now_stay is not None and now_stay.payload.get("land"):
        land, source = now_stay.payload["land"], PLACE_STAY
    elif home and now_stay is None:
        land, source = home, PLACE_HOME
    else:
        land, source = None, None
    known = sum(1 for found in lands if found is not None)
    days = sum(1 for found in lands if found == land) if land else None
    away = None if land is None or home is None else land != home
    established = None if days is None else days / window_days >= ESTABLISHED_SHARE
    share = known / window_days
    inputs = []
    if stays:
        inputs.append(UsedInput("stay", sorted({e.source for e in stays}), share))
    if home:
        inputs.append(UsedInput(PLACE_HOME, [SETTINGS], share))
    missing = []
    if home is None:
        missing.append(MissingInput(PLACE_HOME, "not_logged", 0.0))
    if known < window_days:
        missing.append(MissingInput("stay", "not_logged", 24.0 * (window_days - known)))
    report = InputReport(inputs, missing, share, "data" if inputs else "prior")
    return Place(land, source, away, days, window_days, established, report)
