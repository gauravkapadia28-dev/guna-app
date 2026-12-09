"""The claim registry and ``claims.list`` (ADR-006 §7). All data here is synthetic."""

import json
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine import bridge
from guna_engine.analysis import claims
from guna_engine.store import NotFoundError, Store

T0 = datetime(2030, 1, 1, tzinfo=UTC)


@pytest.fixture
def store(tmp_path):
    ticks = iter(T0 + timedelta(seconds=i) for i in range(100_000))
    return Store(str(tmp_path / "s.db"), clock=lambda: next(ticks))


def _evidence(n, est, low, high):
    part = {"n": n, "estimate": est, "low80": low, "high80": high}
    return {
        "prospective": part,
        "retrospective": {"n": 0, "estimate": None, "low80": None, "high80": None},
    }


def test_registers_every_rule_kind(store):
    added = claims.register_claims(store, T0)
    kinds = {claims.parse_claim_id(c)[0] for c in added}
    assert kinds == set(claims.CLAIM_KINDS)
    assert {"property:rasa", "property:vipaka", "property:virya"} <= set(added)
    assert "pair:pair_fish_milk" in added
    assert "measure:abhyanga:vata" in added
    assert "season:abhyanga:avoid" in added
    assert len(added) == len(set(added)) == len(store.claims())


def test_registration_is_idempotent(store):
    first = claims.register_claims(store, T0)
    assert claims.register_claims(store, T0 + timedelta(days=1)) == []
    assert len(store.registrations("claim")) == len(first)
    assert all(len(store.claim_history(c)) == 1 for c in first)


def test_first_version_is_open_with_spec(store):
    claims.register_claims(store, T0)
    c = store.claim_history("measure:abhyanga:vata")[0]
    reg = next(r for r in store.registrations("claim") if r.subject_id == c.claim_id)
    assert c.state == "open" and c.evidence["basis"] == "none"
    assert c.spec["reg_id"] == reg.reg_id
    assert c.spec["direction"] == -1 and c.spec["mapping"] == "ours" and c.spec["source"]
    assert store.claim_history("pair:pair_fish_milk")[0].spec["direction"] == 1


def test_naive_now_refused(store):
    with pytest.raises(ValueError):
        claims.register_claims(store, datetime(2030, 1, 1))  # noqa: DTZ001


def test_record_evidence_stores_state_and_basis(store):
    claims.register_claims(store, T0)
    state = claims.record_evidence(store, "measure:abhyanga:vata", _evidence(30, -0.4, -0.7, -0.1))
    last = store.claim_history("measure:abhyanga:vata")[-1]
    assert state == last.state == "holding"
    assert last.evidence["basis"] == "prospective" and last.evidence["prospective"]["n"] == 30
    assert len(store.claim_history("measure:abhyanga:vata")) == 2


def test_too_little_evidence_stays_open(store):
    claims.register_claims(store, T0)
    assert (
        claims.record_evidence(store, "pair:pair_fish_milk", _evidence(5, 1.0, 0.5, 1.5)) == "open"
    )


def test_unknown_claim_raises(store):
    with pytest.raises(NotFoundError):
        claims.record_evidence(store, "pair:nope", _evidence(30, 1, 0, 2))


def test_list_claims_words_and_filter(store):
    claims.register_claims(store, T0)
    claims.record_evidence(store, "measure:abhyanga:vata", _evidence(30, -0.4, -0.7, -0.1))
    rows = claims.list_claims(store)
    assert len(rows) == len(store.claims())
    held = claims.list_claims(store, "holding")
    assert [r["claim_id"] for r in held] == ["measure:abhyanga:vata"]
    assert held[0]["text"].startswith("Holding so far") and held[0]["n"] == 30
    assert not any("proven" in r["text"].lower() for r in rows)
    with pytest.raises(ValueError):
        claims.list_claims(store, "proven")


def _call(op, args):
    return json.loads(bridge.handle(json.dumps({"v": 1, "id": None, "op": op, "args": args})))


def test_bridge_claims_list(tmp_path):
    assert _call("engine.open", {"path": str(tmp_path / "b.db")})["ok"]
    out = _call("claims.list", {})
    assert out["ok"] and out["result"] == {"claims": []}
    bad = _call("claims.list", {"state": "x"})
    assert not bad["ok"] and bad["error"]["code"] == "invalid_args"
    bridge._engine.store.close()
    bridge._engine.store = None
