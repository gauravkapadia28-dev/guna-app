"""Randomised comparisons: validation, drawing, freezing and bridge ops. Synthetic data only."""

import json
from collections import Counter
from datetime import UTC, datetime, timedelta
from itertools import pairwise

import pytest

from guna_engine import bridge, comparisons
from guna_engine.comparisons import MeasureRef, SpecError, draw_schedule, validate_spec
from guna_engine.store import ConflictError, NotFoundError, Store

CATALOGUE = {
    m.id: m
    for m in (
        MeasureRef("measure-a", "G0"),
        MeasureRef("measure-b", "G0"),
        MeasureRef("measure-c", "G0"),
        MeasureRef("measure-g1", "G1"),
    )
}
NOW = datetime(2030, 1, 2, 9, 0, tzinfo=UTC)
PRIMARY = {"kind": "mood_moment", "field": "energy", "better": "higher", "role": "primary"}
SECONDARY = {"kind": "steps", "agg": "sum", "better": "higher", "role": "secondary"}


def raw(**changes) -> dict:
    return {
        "arms": ["measure-a", "measure-b"],
        "unit": {"type": "day"},
        "start": "2030-01-03",
        "tz": "UTC",
        "outcomes": [PRIMARY, SECONDARY],
        "target_blocks": 5,
        **changes,
    }


@pytest.fixture(autouse=True)
def synthetic_catalogue():
    comparisons.set_catalogue(CATALOGUE)
    yield
    comparisons.set_catalogue({})


@pytest.fixture
def store():
    s = Store(":memory:", clock=lambda: NOW)
    yield s
    s.close()


def register(store: Store, **changes) -> str:
    return comparisons.register(store, raw(**changes), CATALOGUE)


def rows(store: Store, table: str) -> list[dict]:
    return store.dump_tables()[table]


# -- validation ----------------------------------------------------------------


def test_a_valid_spec_round_trips() -> None:
    spec = validate_spec(raw(), CATALOGUE)
    assert spec.washout_hours == 0
    assert validate_spec(spec.to_dict(), CATALOGUE) == spec
    block = validate_spec(raw(unit={"type": "block", "days": 3}), CATALOGUE)
    assert (block.block_days, block.washout_hours) == (3, 24)
    assert validate_spec(raw(unit={"type": "half_day"}), CATALOGUE).washout_hours == 0
    assert validate_spec(raw(arms=["measure-a", "none"]), CATALOGUE).arms[1] == "none"
    assert validate_spec(raw(washout_hours=72), CATALOGUE).washout_hours == 72


@pytest.mark.parametrize(
    ("changes", "field"),
    [
        ({"arms": ["measure-a", "measure-g1"]}, "arms"),
        ({"arms": ["measure-a", "measure-zzz"]}, "arms"),
        ({"arms": ["measure-a", "a walk after lunch"]}, "arms"),
        ({"arms": ["measure-a"]}, "arms"),
        ({"arms": ["measure-a", "measure-a"]}, "arms"),
        ({"arms": ["measure-a", "measure-b", "none"]}, "arms"),
        ({"arms": "measure-a"}, "arms"),
        ({"outcomes": [PRIMARY, {**SECONDARY, "role": "primary"}]}, "outcomes"),
        ({"outcomes": [SECONDARY]}, "outcomes"),
        ({"outcomes": [PRIMARY, PRIMARY]}, "outcomes"),
        ({"outcomes": []}, "outcomes"),
        ({"outcomes": [{**PRIMARY, "kind": "nope"}]}, "outcomes[0].kind"),
        ({"outcomes": [{**PRIMARY, "field": "nope"}]}, "outcomes[0].field"),
        ({"outcomes": [{**PRIMARY, "kind": "note", "field": "text"}]}, "outcomes[0].field"),
        ({"outcomes": [{**PRIMARY, "better": "more"}]}, "outcomes[0].better"),
        ({"outcomes": [{**PRIMARY, "role": "main"}]}, "outcomes[0].role"),
        ({"outcomes": [PRIMARY, {**SECONDARY, "agg": "max"}]}, "outcomes[1].agg"),
        ({"unit": {"type": "week"}}, "unit"),
        ({"unit": {"type": "block", "days": 8}}, "unit"),
        ({"unit": {"type": "block", "days": 1}}, "unit"),
        ({"unit": {"type": "day", "days": 2}}, "unit"),
        ({"washout_hours": -1}, "washout_hours"),
        ({"washout_hours": 73}, "washout_hours"),
        ({"washout_hours": 1.5}, "washout_hours"),
        ({"target_blocks": 1}, "target_blocks"),
        ({"target_blocks": 61}, "target_blocks"),
        ({"start": "2030-13-01"}, "start"),
        ({"start": "20300103"}, "start"),
        ({"tz": "Nowhere/Nothing"}, "tz"),
        ({"note": "free text"}, "note"),
    ],
)
def test_a_bad_spec_is_refused(changes, field) -> None:
    with pytest.raises(SpecError) as caught:
        validate_spec(raw(**changes), CATALOGUE)
    assert caught.value.field == field


def test_the_catalogue_is_replaced_and_empty_refuses_every_arm() -> None:
    assert comparisons.catalogue() == CATALOGUE
    comparisons.set_catalogue({})
    with pytest.raises(SpecError):
        validate_spec(raw(), comparisons.catalogue())


# -- drawing -------------------------------------------------------------------


def test_every_block_holds_each_arm_once_and_the_seed_fixes_the_schedule() -> None:
    arms = ["measure-a", "measure-b", "measure-c"]
    spec = validate_spec(raw(arms=arms, target_blocks=10), CATALOGUE)
    units = draw_schedule(spec, 7, 0, 10)
    assert [u.unit_index for u in units] == list(range(30))
    for block in range(10):
        assert Counter(u.arm for u in units if u.block_index == block) == Counter(arms)
    assert units == draw_schedule(spec, 7, 0, 10)
    assert units == draw_schedule(spec, 7, 0, 5) + draw_schedule(spec, 7, 5, 5)
    assert [u.arm for u in units] != [u.arm for u in draw_schedule(spec, 8, 0, 10)]


@pytest.mark.parametrize(
    ("unit", "short"),
    [({"type": "half_day"}, 11), ({"type": "day"}, 23), ({"type": "block", "days": 3}, 71)],
)
def test_units_tile_across_a_dst_change(unit, short) -> None:
    # Europe/Lisbon moves from 01:00 to 02:00 local on 2030-03-31.
    spec = validate_spec(raw(unit=unit, start="2030-03-30", tz="Europe/Lisbon"), CATALOGUE)
    units = draw_schedule(spec, 1, 0, 5)
    assert units[0].unit_start == datetime(2030, 3, 30, tzinfo=UTC)
    for before, after in pairwise(units):
        assert before.unit_end == after.unit_start
    hours = [(u.unit_end - u.unit_start) / timedelta(hours=1) for u in units]
    assert hours.count(short) == 1


# -- register, extend, stop, today ----------------------------------------------


def test_register_writes_the_registration_version_and_schedule(store) -> None:
    comparison_id = register(store)
    (registration,) = store.registrations("comparison")
    current = store.comparison(comparison_id)
    assert registration.subject_id == comparison_id
    assert registration.spec == current.spec
    assert current.spec["analysis_plan"] == "ADR-004 §2 v1"
    assert 0 <= current.spec["seed"] < 2**64
    assert (current.version, current.status) == (1, "active")
    units = store.comparison_units(comparison_id)
    assert len(units) == 10
    drawn = draw_schedule(validate_spec(raw(), CATALOGUE), current.spec["seed"], 0, 5)
    assert [u.arm for u in units] == [u.arm for u in drawn]


@pytest.mark.parametrize("changes", [{"start": "2030-01-01"}, {"arms": ["measure-a", "x"]}])
def test_a_refused_registration_writes_nothing(store, changes) -> None:
    with pytest.raises(SpecError):
        register(store, **changes)
    for table in ("registrations", "comparisons", "comparison_units"):
        assert rows(store, table) == []


def test_extend_and_stop_leave_earlier_rows_unchanged(store) -> None:
    comparison_id = register(store, target_blocks=2)
    before = json.dumps(rows(store, "comparison_units"), sort_keys=True)
    assert comparisons.extend(store, comparison_id, 3) == 2
    units = rows(store, "comparison_units")
    assert json.dumps(units[:4], sort_keys=True) == before
    assert [u["unit_index"] for u in units] == list(range(10))
    current = store.comparison(comparison_id)
    assert current.spec["target_blocks"] == 5
    drawn = draw_schedule(validate_spec(raw(), CATALOGUE), current.spec["seed"], 0, 5)
    assert [u["arm"] for u in units] == [u.arm for u in drawn]
    assert comparisons.stop(store, comparison_id) == 3
    assert store.comparison(comparison_id).status == "stopped"
    assert rows(store, "comparison_units") == units
    with pytest.raises(ValueError, match="already drawn"):
        store.add_comparison_units(comparison_id, drawn[:1])
    assert rows(store, "comparison_units") == units


def test_extend_and_stop_refusals(store) -> None:
    comparison_id = register(store)
    for extra in (0, 56, True):
        with pytest.raises(SpecError):
            comparisons.extend(store, comparison_id, extra)
    comparisons.set_catalogue({**CATALOGUE, "measure-a": MeasureRef("measure-a", "G2")})
    with pytest.raises(SpecError):
        comparisons.extend(store, comparison_id, 1)
    comparisons.set_catalogue(CATALOGUE)
    comparisons.stop(store, comparison_id)
    with pytest.raises(ConflictError):
        comparisons.extend(store, comparison_id, 1)
    with pytest.raises(ConflictError):
        comparisons.stop(store, comparison_id)
    with pytest.raises(NotFoundError):
        comparisons.stop(store, "unknown")
    assert len(store.comparison_units(comparison_id)) == 10


def test_today_is_the_unit_containing_now(store) -> None:
    comparison_id = register(store)
    start = datetime(2030, 1, 3, tzinfo=UTC)
    assert comparisons.today(store, comparison_id, start - timedelta(seconds=1)) is None
    unit = comparisons.today(store, comparison_id, start + timedelta(days=1))
    assert unit == {
        "arm": store.comparison_units(comparison_id)[1].arm,
        "withheld": None,
        "unit_index": 1,
        "start": start + timedelta(days=1),
        "end": start + timedelta(days=2),
    }
    assert comparisons.today(store, comparison_id, start + timedelta(days=10)) is None
    with pytest.raises(ValueError):
        comparisons.today(store, comparison_id, start.replace(tzinfo=None))
    comparisons.stop(store, comparison_id)
    assert comparisons.today(store, comparison_id, start) is None


def test_today_withholds_an_arm_that_is_no_longer_g0(store) -> None:
    comparison_id = register(store)
    first = store.comparison_units(comparison_id)[0]
    comparisons.set_catalogue({**CATALOGUE, first.arm: MeasureRef(first.arm, "G1")})
    unit = comparisons.today(store, comparison_id, first.unit_start)
    assert unit is not None
    assert (unit["arm"], unit["withheld"], unit["unit_index"]) == (None, "gate", 0)


def test_today_keeps_the_none_arm(store) -> None:
    comparison_id = register(store, arms=["measure-a", "none"])
    units = store.comparison_units(comparison_id)
    plain = next(u for u in units if u.arm == "none")
    unit = comparisons.today(store, comparison_id, plain.unit_start)
    assert unit is not None
    assert (unit["arm"], unit["withheld"]) == ("none", None)


def test_extend_is_refused_once_the_schedule_has_run_out() -> None:
    clock = {"now": NOW}
    s = Store(":memory:", clock=lambda: clock["now"])
    try:
        comparison_id = comparisons.register(s, raw(target_blocks=2), CATALOGUE)
        before = rows_of(s)
        clock["now"] = datetime(2030, 1, 20, tzinfo=UTC)
        with pytest.raises(SpecError, match="run out"):
            comparisons.extend(s, comparison_id, 1)
        assert rows_of(s) == before
    finally:
        s.close()


def rows_of(s: Store) -> list[dict]:
    return s.dump_tables()["comparison_units"] + s.dump_tables()["comparisons"]


# -- bridge ---------------------------------------------------------------------


def call(op: str, args: dict | None = None) -> dict:
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": None, "op": op, "args": args or {}})))


def ok(op: str, args: dict | None = None) -> dict:
    response = call(op, args)
    assert response["ok"], response
    return response["result"]


@pytest.fixture
def opened(tmp_path):
    def reset() -> None:
        if bridge._engine.store is not None:
            bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None
        bridge._engine.debug = False

    reset()
    ok("engine.open", {"path": str(tmp_path / "guna.db")})
    yield
    reset()


def test_bridge_ops(opened) -> None:
    assert ok("comparison.list") == {"comparisons": []}
    comparison_id = ok("comparison.register", {"spec": raw(start="2999-01-03")})["comparison_id"]
    key = {"comparison_id": comparison_id}
    assert ok("comparison.extend", {**key, "extra_blocks": 1})["version"] == 2
    got = ok("comparison.get", key)
    assert (got["status"], got["version"], len(got["units"])) == ("active", 2, 12)
    assert got["spec"]["seed"].isdigit()
    assert got["units"][0]["start"] == "2999-01-03T00:00:00.000000Z"
    unit = ok("comparison.today", {**key, "now": "2999-01-03T10:00:00Z"})["unit"]
    assert (unit["unit_index"], unit["arm"]) == (0, got["units"][0]["arm"])
    assert ok("comparison.today", key) == {"unit": None}
    assert ok("comparison.stop", key)["version"] == 3
    (listed,) = ok("comparison.list")["comparisons"]
    assert (listed["comparison_id"], listed["status"]) == (comparison_id, "stopped")
    assert "units" not in listed


@pytest.mark.parametrize(
    ("op", "args", "code", "field"),
    [
        ("comparison.register", {"spec": raw(arms=["measure-g1", "none"])}, "invalid_args", "arms"),
        ("comparison.extend", {"comparison_id": "x", "extra_blocks": 1}, "not_found", None),
        ("comparison.stop", {}, "invalid_args", "comparison_id"),
        ("comparison.get", {"comparison_id": "x"}, "not_found", None),
        ("comparison.list", {"status": "paused"}, "invalid_args", "status"),
        ("comparison.today", {"comparison_id": "x", "now": "soon"}, "invalid_args", "now"),
    ],
)
def test_bridge_errors(opened, op, args, code, field) -> None:
    error = call(op, args)["error"]
    assert error["code"] == code
    if field:
        assert error["detail"] == {"field": field}
