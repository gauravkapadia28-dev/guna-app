"""The residual check on partly followed sets (#113). Synthetic data only."""

from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.measures import STATES, load_measures
from guna_engine.option_sets import build_set, offer
from guna_engine.residual import check, skip_records
from guna_engine.store import Store

T0 = datetime(2030, 1, 1, 8, tzinfo=UTC)
HOUR = timedelta(hours=1)


@pytest.fixture
def clock():
    return [T0]


@pytest.fixture
def store(tmp_path, clock):
    found = Store(str(tmp_path / "g.db"), clock=lambda: clock[0])
    yield found
    found.close()


def log(store, measure_id, status="done", at=T0 + HOUR):
    return store.record(
        "measure_log", {"measure_id": measure_id, "status": status}, at, "exact", "manual", "UTC"
    )


def offered(store, anchor="abhyanga", state="low_depletion"):
    built = build_set(anchor, state=state)
    offer(store, built)
    partner = next((m.id for m in built.members if m.role == "compensator"), None)
    return built, partner


def test_a_balanced_set_shows_nothing(store):
    _, partner = offered(store)
    log(store, "abhyanga")
    log(store, partner)
    result = check(store, T0 + 2 * HOUR)
    assert result.warnings == ()
    assert result.input_report.basis == "data"


def test_a_compensator_not_logged_is_not_a_skip(store):
    _, partner = offered(store)
    log(store, "abhyanga")
    result = check(store, T0 + 2 * HOUR)
    assert result.warnings == ()
    assert f"measure_log:{partner}" in [m.signal for m in result.input_report.missing]


def test_a_skipped_compensator_warns_with_a_fix(store):
    _, partner = offered(store)
    log(store, "abhyanga")
    log(store, partner, "not_done")
    [warning] = check(store, T0 + 2 * HOUR).warnings
    assert warning.kind == "compensator_skipped"
    assert warning.dosha == "kapha"
    assert "Kapha load up" in warning.text
    # In a depletion low nothing else offered lowers kapha.
    assert warning.fix_id is None
    assert "No fix fits today" in warning.text


def test_the_smallest_fix_skips_what_was_already_skipped(store):
    _, partner = offered(store, "warmth_sweating")
    log(store, "warmth_sweating")
    log(store, partner, "not_done")
    [warning] = check(store, T0 + 2 * HOUR).warnings
    assert warning.dosha == "pitta"
    assert warning.fix_id not in (None, partner)
    assert load_measures().by_id(warning.fix_id).gate == "G0"
    assert "Smallest fix" in warning.text


def test_later_the_fix_is_not_worth_it(store):
    _, partner = offered(store)
    log(store, "abhyanga")
    log(store, partner, "not_done")
    [warning] = check(store, T0 + 20 * HOUR).warnings
    assert warning.fix_id is None
    assert "Not worth fixing today" in warning.text


def test_a_later_done_outranks_the_skip(store):
    _, partner = offered(store)
    log(store, "abhyanga")
    log(store, partner, "not_done")
    log(store, partner, at=T0 + 2 * HOUR)
    assert check(store, T0 + 3 * HOUR).warnings == ()


def test_self_started_measures_are_checked_too(store):
    log(store, "abhyanga")
    [warning] = check(store, T0 + 2 * HOUR).warnings
    assert warning.kind == "uncompensated"
    assert warning.set_id is None
    assert "nothing logged lowers kapha" in warning.text
    # State unknown, so the fix is something offered in every state.
    assert load_measures().by_id(warning.fix_id).offered_in == frozenset(STATES)


def test_a_skipped_dependency_warns(store):
    offered(store, "bedtime_earlier_gradual", "sliding")
    log(store, "bedtime_earlier_gradual")
    log(store, "dinner_time", "not_done")
    [warning] = check(store, T0 + 2 * HOUR).warnings
    assert warning.kind == "dependency_skipped"
    assert warning.fix_id == "dinner_time"
    [late] = check(store, T0 + 20 * HOUR).warnings
    assert late.fix_id is None


def test_a_gated_item_without_its_partner_opens_its_watch(store):
    offered(store, "midday_daylight", "low_depletion")
    log(store, "midday_daylight")
    result = check(store, T0 + 2 * HOUR)
    [watch] = result.watches
    assert (watch.measure_id, watch.gate) == ("midday_daylight", "G1")
    assert watch.until - watch.since == timedelta(days=7)
    assert check(store, T0 + timedelta(days=6)).watches
    assert not check(store, T0 + timedelta(days=9)).watches


def test_missing_data(store):
    empty = check(store, T0)
    assert empty.warnings == () and empty.watches == ()
    assert empty.input_report.basis == "prior"
    assert [m.signal for m in empty.input_report.missing] == ["measure_log"]
    log(store, "something_of_his_own")
    result = check(store, T0 + 2 * HOUR)
    assert result.warnings == ()
    assert result.input_report.confidence == 0.0


def test_an_edit_to_the_past_changes_the_answer(store):
    entry = log(store, "abhyanga")
    assert check(store, T0 + 2 * HOUR).warnings
    store.retract(entry.entry_id)
    assert check(store, T0 + 2 * HOUR).warnings == ()


def test_skips_carry_the_state_of_their_set(store):
    _, partner = offered(store)
    log(store, partner, "not_done")
    log(store, "gardens_of_his_own", "not_done")
    found = {s.measure_id: s for s in skip_records(store, T0, T0 + 2 * HOUR)}
    assert found[partner].state == "low_depletion"
    assert found["gardens_of_his_own"].state is None


def test_the_bridge_op(tmp_path):
    def call(op, args):
        import json

        request = {"v": 1, "id": "1", "op": op, "args": args}
        return json.loads(bridge.handle(json.dumps(request)))

    assert call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
    try:
        answer = call("menu.warnings", {"now": "2030-01-01T00:00:00Z"})
        assert answer["ok"], answer
        assert answer["result"]["warnings"] == []
        assert answer["result"]["watches"] == []
    finally:
        bridge._engine.store.close()
        bridge._engine.store = None
        bridge._engine.path = None
