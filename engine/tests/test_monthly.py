"""The monthly claim check (#173, ADR-006 §7). Synthetic data only."""

from __future__ import annotations

import random
from datetime import UTC, date, datetime, timedelta
from types import SimpleNamespace

import pytest
from test_pairs import T0, eat, fill

from guna_engine import residual
from guna_engine.analysis import claims, monthly, runner
from guna_engine.analysis.pairs import interval_p
from guna_engine.analysis.rotation import paired_test
from guna_engine.analysis.targets import History
from guna_engine.store import Store
from guna_engine.store.common import fmt

UTC_DAY = timedelta(days=1)


# --- Pure helpers -------------------------------------------------------------------------


def test_normal_part_gives_an_80_interval_and_a_two_sided_p():
    part = monthly.normal_part(1.0, 0.5, 30)
    assert part["n"] == 30 and part["estimate"] == 1.0
    assert part["low80"] == pytest.approx(1.0 - 1.2816 * 0.5, abs=1e-3)
    assert part["high80"] == pytest.approx(1.0 + 1.2816 * 0.5, abs=1e-3)
    assert part["p"] == pytest.approx(0.0455, abs=1e-3)
    assert monthly.normal_part(0.0, 0.0, 3)["p"] == 1.0
    assert monthly.normal_part(1.0, float("nan"), 3)["estimate"] is None


def test_paired_part_matches_paired_test():
    rng = random.Random(3)
    a = {i: 0.3 + rng.gauss(0, 1) for i in range(40)}
    b = {i: rng.gauss(0, 1) for i in range(40)}
    part = monthly.paired_part(a, b)
    test = paired_test(a, b)
    assert part["n"] == test.n == 40
    assert part["estimate"] == pytest.approx(test.mean_diff)
    assert part["low80"] < part["estimate"] < part["high80"]
    assert part["p"] == pytest.approx(2 * min(test.confidence, 1 - test.confidence))
    assert monthly.paired_part({1: 1.0}, {1: 0.0})["low80"] is None
    assert monthly.paired_part({}, {})["estimate"] is None


def test_interval_p_reads_unknown_as_unknown():
    assert interval_p(None, None, None) is None
    assert interval_p(0.0, -1.0, 1.0) == pytest.approx(1.0)
    assert interval_p(2.0, 2.0, 2.0) == 0.0
    assert interval_p(1.0, 0.5, 1.5) < 0.05


def test_sign_level_is_the_mean_of_known_doshas_and_never_zero_fills():
    d1, d2, d3 = date(2030, 1, 1), date(2030, 1, 2), date(2030, 1, 3)
    level = monthly.sign_level({"vata": {d1: 1.0, d2: None}, "pitta": {d1: 3.0}, "kapha": {}})
    assert level == {d1: 2.0}
    assert d2 not in level and d3 not in level


def test_split_by_season_keeps_unknown_days_unknown():
    d1, d2, d3 = date(2030, 1, 1), date(2030, 1, 2), date(2030, 1, 3)
    inside, outside = monthly._split_by_season(
        {d1: 1.0, d2: 1.0, d3: None}, {d1: "vasanta", d2: "grishma", d3: "vasanta"}, ["vasanta"]
    )
    assert inside == {d1: 1.0, d2: 0.0, d3: None}
    assert outside == {d1: 0.0, d2: 1.0, d3: None}
    inside, _ = monthly._split_by_season({d1: 1.0}, {d1: None}, ["vasanta"])
    assert inside == {d1: None}


# --- Evidence per claim kind ---------------------------------------------------------------


def _data(days, outcome, doses, season=None):
    return {
        "days": days,
        "outcomes": {"vata": outcome, "pitta": {}, "kapha": {}},
        "doses": doses,
        "habit": {},
        "numeric": {},
        "categorical": {"season": season or {}},
        "zone": UTC,
    }


def test_property_claims_get_paired_log_score_evidence(monkeypatch):
    rng = random.Random(7)
    origins = [T0 + UTC_DAY * i for i in range(30)]
    rasa = {(o, "prospective"): -1.0 + rng.gauss(0, 0.1) for o in origins}
    quality = {(o, "prospective"): -1.5 + rng.gauss(0, 0.1) for o in origins}
    series = {("ledger_rasa", "1"): rasa, ("ledger_quality", "1"): quality}
    monkeypatch.setattr(
        monthly.rotation,
        "scored_series",
        lambda view, target: series if target == "signs.vata.next_day" else {},
    )
    registered = {"property:rasa": origins[10], "property:virya": T0, "measure:x:vata": T0}
    found = monthly.property_evidence(None, registered)
    assert set(found) == {"property:rasa", "property:virya"}
    rasa_ev = found["property:rasa"]
    assert rasa_ev["prospective"]["n"] == 20 and rasa_ev["retrospective"]["n"] == 10
    assert rasa_ev["prospective"]["estimate"] == pytest.approx(0.5, abs=0.1)
    assert rasa_ev["prospective"]["low80"] > 0
    assert found["property:virya"]["prospective"]["n"] == 0  # no virya forecasts: unknown


def test_a_measure_claim_gets_the_regressions_summed_effect():
    rng = random.Random(11)
    days = [date(2030, 1, 1) + timedelta(days=i) for i in range(90)]
    dose = {d: float(rng.random() < 0.5) for d in days}
    outcome = {d: 2.0 - 0.8 * dose[d] + rng.gauss(0, 0.2) for d in days}
    data = _data(days, outcome, {"abhyanga": dose})
    since = datetime(2029, 12, 1, tzinfo=UTC)
    found = monthly.measure_evidence(None, since, {"measure:abhyanga:vata": since}, data)
    part = found["measure:abhyanga:vata"]["prospective"]
    assert part["n"] >= 80
    assert part["high80"] < 0  # lowers vata, as the text says
    assert found["measure:abhyanga:vata"]["retrospective"]["estimate"] is None


def test_a_season_claim_contrasts_outside_with_inside_its_seasons():
    rng = random.Random(13)
    days = [date(2030, 1, 1) + timedelta(days=i) for i in range(90)]
    season = {d: "hemanta" if i < 45 else "vasanta" for i, d in enumerate(days)}
    dose = {d: float(rng.random() < 0.5) for d in days}
    outcome = {
        d: 2.0 - (0.8 if season[d] == "hemanta" else 0.0) * dose[d] + rng.gauss(0, 0.2)
        for d in days
    }
    data = _data(days, outcome, {"abhyanga": dose}, season)
    since = datetime(2029, 12, 1, tzinfo=UTC)
    cid = "season:abhyanga:do"
    found = monthly.season_evidence({cid: since}, {cid: {"seasons": ["hemanta"]}}, data)
    part = found[cid]["prospective"]
    assert 0.25 < part["estimate"] < 1.0  # shrunk towards 0 by the ridge prior
    assert part["low80"] > 0
    missing = monthly.season_evidence(
        {"season:nothing:do": since}, {"season:nothing:do": {"seasons": ["hemanta"]}}, data
    )
    assert missing["season:nothing:do"]["prospective"]["estimate"] is None


def test_a_kind_claim_contrasts_conflict_with_clear_sittings(monkeypatch):
    store = Store(":memory:")
    try:
        rng = random.Random(17)
        sittings, signs = [], []
        for i in range(60):
            at = T0 + UTC_DAY * i + timedelta(hours=8)
            verdict = "conflict" if i % 2 else "clear"
            sittings.append(
                SimpleNamespace(
                    result={
                        "start": fmt(at),
                        "entry_ids": [],
                        "kinds": [{"rule_id": "viruddha_order", "verdict": verdict}],
                    }
                )
            )
            next_day = (at + UTC_DAY - timedelta(hours=4)).date()
            signs.append((next_day, (2.0 if verdict == "conflict" else 1.0) + rng.gauss(0, 0.2)))
        monkeypatch.setattr(store, "sitting_results", lambda: sittings)
        monkeypatch.setattr(monthly, "history", lambda view, tgt, now, days: History(signs, None))
        now = T0 + UTC_DAY * 70
        registered = {"kind:viruddha_order": T0 + UTC_DAY * 30}
        found = monthly.kind_evidence(store, now, registered)["kind:viruddha_order"]
        assert found["prospective"]["n"] == 30 and found["retrospective"]["n"] == 30
        assert found["prospective"]["estimate"] == pytest.approx(1.0, abs=0.2)
        assert found["prospective"]["low80"] > 0
        assert found["after_meal"]["prospective"]["estimate"] is None  # no ratings: unknown
    finally:
        store.close()


# --- The check ----------------------------------------------------------------------------


def test_the_check_writes_one_version_per_claim_with_the_bh_flag_and_best_property():
    now = [T0 + timedelta(days=100)]
    store = Store(":memory:", clock=lambda: now[0])
    try:
        fill(store, 0)
        result = monthly.monthly_check(store, now[0])
        registered = [r.subject_id for r in store.registrations(claims.REGISTRATION_SUBJECT)]
        assert result["claims"] == len(registered)
        for cid in registered:
            history = store.claim_history(cid)
            assert len(history) == 2  # the registration and this check
            assert "bh_filtered" in history[-1].evidence
        held = store.claim_history("pair:banana+cow_milk")[-1]
        assert held.state == "holding"
        # Holding on its 80% interval, but p is about 0.11 > q = 0.10: labelled, not hidden.
        assert held.evidence["retrospective"]["p"] > monthly.BH_Q
        assert held.evidence["bh_filtered"] is True
        open_claim = store.claim_history("property:rasa")[-1]
        assert open_claim.state == "open" and open_claim.evidence["bh_filtered"] is None
        fit = store.parameter_fits(monthly.BEST_PROPERTY)[0]
        assert fit.basis == "prior"  # no property has an estimate yet
        assert {r["claim_id"] for r in fit.prior["ranked"]} == {
            f"property:{p}" for p in claims.PROPERTIES
        }
        assert set(fit.prior["weights"]) == {
            "ledger_quality",
            "ledger_rasa",
            "ledger_vipaka",
            "ledger_virya",
        }
    finally:
        store.close()


def test_filtered_claims_are_labelled_may_be_chance_not_hidden():
    store = Store(":memory:")
    try:
        claims.register_claims(store, T0)
        cid = "property:rasa"
        evidence = claims.empty_evidence() | {"bh_filtered": True}
        claims.record_evidence(store, cid, evidence)
        row = next(r for r in claims.list_claims(store) if r["claim_id"] == cid)
        assert row["bh_filtered"] is True and row["label"] == claims.CHANCE_LABEL
        other = next(r for r in claims.list_claims(store) if r["claim_id"] == "property:virya")
        assert other["bh_filtered"] is None and other["label"] is None
    finally:
        store.close()


def test_a_learned_pair_warns_only_after_two_holding_checks_in_a_row():
    now = [T0 + timedelta(days=100)]
    store = Store(":memory:", clock=lambda: now[0])
    try:
        fill(store, 0)
        first = monthly.monthly_check(store, now[0])
        assert "pair:banana+cow_milk" not in first["warnings"]
        assert store.claim_history("pair:banana+cow_milk")[-1].evidence["learned_warning"] is False

        eat(store, 101, ["cow_milk", "banana"], [])
        now[0] = T0 + timedelta(days=102)
        assert [w for w in residual.check(store, now[0]).warnings if w.kind == "food_learned"] == []

        now[0] = T0 + timedelta(days=131)
        second = monthly.monthly_check(store, now[0])
        assert "pair:banana+cow_milk" in second["warnings"]
        assert len(store.claim_history("pair:banana+cow_milk")) == 3  # one version per check

        eat(store, 132, ["banana", "cow_milk"], [])
        now[0] = T0 + timedelta(days=133)
        learned = [w for w in residual.check(store, now[0]).warnings if w.kind == "food_learned"]
        assert len(learned) == 1
        assert residual.LEARNED_LABEL in learned[0].text
        eat(store, 140, ["banana"], [])
        now[0] = T0 + timedelta(days=141)
        assert [w for w in residual.check(store, now[0]).warnings if w.kind == "food_learned"] == []
    finally:
        store.close()


def test_a_break_in_holding_resets_the_learned_warning(monkeypatch):
    store = Store(":memory:")
    try:
        cid = "pair:a+b"
        spec = {"rule_id": "learned", "direction": None, "tier": "C", "mapping": "ours"}
        store.register(claims.REGISTRATION_SUBJECT, cid, spec)
        store.put_claim(cid, spec, "open", claims.empty_evidence(), "test")
        strong = {"n": 30, "estimate": 1.0, "low80": 0.5, "high80": 1.5, "p": 0.01}
        flat = {"n": 30, "estimate": 0.1, "low80": -0.5, "high80": 0.7, "p": 0.7}
        empty = claims.empty_evidence()["prospective"]
        sequence = [strong, flat, strong, strong]
        seen = []
        for part in sequence:
            evidence = {"prospective": part, "retrospective": empty}
            seen.append(monthly.learned_warning(store, cid, evidence))
            claims.record_evidence(store, cid, evidence)
        assert seen == [False, False, False, True]
    finally:
        store.close()


def test_naive_now_is_refused():
    store = Store(":memory:")
    try:
        with pytest.raises(ValueError):
            monthly.monthly_check(store, datetime(2030, 1, 1))
    finally:
        store.close()


# --- Scheduling -------------------------------------------------------------------------


def test_the_runner_checks_once_a_month(monkeypatch):
    now = [datetime(2030, 3, 1, 10, tzinfo=UTC)]
    store = Store(":memory:", clock=lambda: now[0])
    calls = []
    monkeypatch.setattr(
        runner.monthly,
        "monthly_check",
        lambda s, at: calls.append(at) or {"claims": 1, "states": {}},
    )
    try:
        for day in (1, 2, 15, 31):
            now[0] = datetime(2030, 3, day, 10, tzinfo=UTC)
            runner.run(store, now[0], 60_000)
        assert len(calls) == 1
        assert store.last_run().report["claims_day"] == "2030-03-01"
        now[0] = datetime(2030, 4, 1, 10, tzinfo=UTC)
        report = runner.run(store, now[0], 60_000)
        assert report.done["claims_checked"] == 1 and len(calls) == 2
        now[0] = datetime(2030, 4, 20, 10, tzinfo=UTC)
        assert runner.run(store, now[0], 60_000).done["claims_checked"] == 0
    finally:
        store.close()
