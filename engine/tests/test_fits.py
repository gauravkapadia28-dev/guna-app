"""Ledger parameter fits and ``ledger_fitted`` (#165, ADR-006 §3). Synthetic data only."""

from __future__ import annotations

import math
import random
from collections.abc import Iterator
from contextlib import closing
from datetime import UTC, datetime, timedelta

import pytest

from guna_engine.analysis import fits, rotation, runner
from guna_engine.analysis.methods import get_method
from guna_engine.analysis.methods.ledger import LedgerSettings
from guna_engine.analysis.targets import target
from guna_engine.fade_prior import wide_default
from guna_engine.items import CLASS_DEFAULT_HOURS
from guna_engine.quality_ledger import (
    ACTION_WEIGHT_KEYS,
    catalogue_items,
    main_fade_class,
    quality_reading,
    starting_action_weights,
)
from guna_engine.store import Store

D0 = datetime(2030, 3, 1, tzinfo=UTC)
DAY = timedelta(days=1)
H = timedelta(hours=1)
KAPHA = target("signs.kapha.next_day")
PORTIONS = ("small", "usual", "large", "overfull")
TRUE_BETA = 1.6


@pytest.fixture
def store() -> Iterator[Store]:
    with closing(Store(":memory:")) as s:
        yield s


def origin(day: int) -> datetime:
    return D0 + day * DAY + 4 * H


def eat(store: Store, day: int, item: str, portion: str) -> str:
    at = D0 + day * DAY + 19 * H
    return store.record(
        "food", {"items": [item], "portion": portion}, at, "exact", "manual", "UTC"
    ).entry_id


def heaviness(store: Store, day: int, value: int) -> None:
    at = D0 + day * DAY + 12 * H
    store.record("body_signs", {"heaviness": value}, at, "exact", "manual", "UTC")


def world(store: Store, days: int, beta: float = TRUE_BETA, seed: int = 4) -> list[str]:
    """One meal a day of varied food, size and hour; next-day heaviness follows the kapha load.

    The load is made with ``beta``. The meals differ in how much of their load is the action
    channel (rice has a lot, milk little, barley none), so ``beta`` can't hide in the scale.
    """
    rng = random.Random(seed)
    ids = []
    for day in range(days):
        item = rng.choice(("shali_rice", "cow_milk", "barley", "shali_rice"))
        at = D0 + day * DAY + rng.choice((8, 12, 16, 20)) * H
        ids.append(
            store.record(
                "food",
                {"items": [item], "portion": rng.choice(("usual", "large"))},
                at,
                "exact",
                "manual",
                "UTC",
            ).entry_id
        )
    for day in range(1, days):
        load = quality_reading(store, origin(day - 1), beta=beta).loads["kapha"]
        sign = round(0.3 * load + rng.choice((-0.4, -0.2, 0, 0.2, 0.4)))
        heaviness(store, day, max(0, min(3, sign)))
    return ids


def rows(store: Store) -> dict[tuple[str, str], object]:
    return {(f.name, f.scope): f for f in store.parameter_fits()}


# -- parameters and grids -------------------------------------------------------------------


def test_parameters_come_in_release_order_with_their_priors() -> None:
    params = fits.parameters()
    assert [p.key for p in params] == [
        "beta",
        "tau.potency",
        "w_rasa",
        "w_vipaka",
        "w_virya",
        "w_dosha_action",
        "tau.taste",
        "tau.post_digestive",
        "tau.effect",
    ]
    by_key = {p.key: p for p in params}
    assert by_key["beta"].prior.median_hours == 1.0
    assert by_key["beta"].prior.low_hours == 0.5 and by_key["beta"].prior.high_hours == 2.0
    start = starting_action_weights()
    for key in ACTION_WEIGHT_KEYS:
        prior = by_key[f"w_{key}"].prior
        assert prior.median_hours == start[key]
        assert prior.low_hours == start[key] / 2 and prior.high_hours == start[key] * 2
    for cls, hours in CLASS_DEFAULT_HOURS.items():
        assert by_key[f"tau.{cls}"].prior == wide_default(hours)


def test_item_taus_need_thirty_uses() -> None:
    rice = catalogue_items()["shali_rice"]
    few = fits.parameters({"shali_rice": fits.MIN_ITEM_USES - 1})
    many = fits.parameters({"shali_rice": fits.MIN_ITEM_USES, "not_a_food": 99})
    assert [p.key for p in few] == [p.key for p in fits.parameters()]
    extra = [p for p in many if p.name == "tau"]
    assert [(p.key, p.scope) for p in extra] == [("tau.shali_rice", "shali_rice")]
    assert main_fade_class(rice) == "post_digestive"


def test_grid_has_25_points_with_the_median_between_the_1st_and_99th_percentile() -> None:
    for prior in (fits._symmetric(1.0, 2.0), wide_default(24.0)):
        grid = fits._grid(prior)
        assert len(grid) == fits.GRID_POINTS and grid == sorted(grid)
        assert prior.median_hours in grid
        assert math.isclose(grid[0], prior.quantile(0.01)) and math.isclose(
            grid[-1], prior.quantile(0.99)
        )


def test_the_interval_is_read_from_the_normalised_grid() -> None:
    grid = fits._grid(fits._symmetric(1.0, 2.0))
    flat = [(v, 0.0) for v in grid]
    low, high = fits._interval(flat)
    assert grid[0] < low < high < grid[-1]
    peaked = [(v, -50.0 * math.log(v / 1.3) ** 2) for v in grid]
    low, high = fits._interval(peaked)
    assert low < 1.3 < high and high - low < 0.5
    assert fits._interval(flat[:2]) is None


def test_tau_order_skips_grid_points_that_break_it() -> None:
    modes = {"tau.taste": 3.0, "tau.potency": 24.0, "tau.post_digestive": 48.0}
    assert fits._order_ok("tau.taste", 24.0, modes)
    assert not fits._order_ok("tau.taste", 25.0, modes)
    assert not fits._order_ok("tau.potency", 2.0, modes)
    assert not fits._order_ok("tau.potency", 49.0, modes)
    assert not fits._order_ok("tau.post_digestive", 23.0, modes)
    assert fits._order_ok("tau.effect", 0.1, modes) and fits._order_ok("beta", 9.0, modes)


def test_settings_carry_only_released_parameters() -> None:
    params = fits.parameters()
    modes = {p.key: p.prior.median_hours for p in params}
    none = fits.settings_from([], modes)
    assert none == LedgerSettings(1.0, None, None)
    modes["beta"], modes["w_rasa"], modes["tau.potency"] = 1.4, 0.8, 30.0
    got = fits.settings_from(params[:3], modes)
    assert got == LedgerSettings(1.4, {"rasa": 0.8}, {"potency": 30.0})


# -- fades in the ledger --------------------------------------------------------------------


def test_fades_change_how_long_a_push_lasts(store: Store) -> None:
    eat(store, 0, "shali_rice", "large")
    at = D0 + 19 * H + 6 * H
    base = quality_reading(store, at)
    quick = quality_reading(store, at, fades={"post_digestive": 1.0})
    slow = quality_reading(store, at, fades={"post_digestive": 400.0})
    assert abs(quick.action["kapha"]) < abs(base.action["kapha"]) < abs(slow.action["kapha"])
    assert quality_reading(store, at, fades={}).action == base.action
    assert quality_reading(store, at, fades=None).loads == base.loads


def test_an_item_fade_beats_its_class_fade(store: Store) -> None:
    eat(store, 0, "shali_rice", "large")
    at = D0 + 19 * H + 6 * H
    cls = main_fade_class(catalogue_items()["shali_rice"])
    assert cls == "post_digestive"  # its slowest-fading action property
    by_class = quality_reading(store, at, fades={cls: 2.0})
    by_item = quality_reading(store, at, fades={cls: 2.0, "shali_rice": 300.0})
    assert abs(by_item.action["kapha"]) > abs(by_class.action["kapha"])
    assert any(r["fade_basis"] == "learned" for r in by_item.action_contributions)

    # An item's own tau reaches only its main class.
    def taste(reading) -> list[float]:
        return [r["push_now"] for r in reading.action_contributions if r["property"] == "rasa"]

    assert taste(by_item) == taste(quality_reading(store, at))


@pytest.mark.parametrize("bad", [{"nonsense": 5.0}, {"potency": 0.0}, {"potency": math.nan}])
def test_bad_fades_are_refused(store: Store, bad) -> None:
    with pytest.raises(ValueError):
        quality_reading(store, D0 + DAY, fades=bad)


# -- fitting --------------------------------------------------------------------------------


def test_beta_is_recovered_with_its_interval(store: Store) -> None:
    world(store, 90)
    result = fits.fit(store, origin(90), sweeps=2, release_limit=1)
    assert result.released == 1 and result.n_days >= 80
    beta = rows(store)[("beta", "global")]
    assert beta.basis == "learned" and beta.n == result.n_days
    assert beta.low80 <= TRUE_BETA <= beta.high80
    assert beta.prior["median"] == 1.0 and beta.input_report["used"]


def test_the_fit_follows_the_data_not_the_prior(store: Store) -> None:
    world(store, 90, beta=TRUE_BETA)
    fits.fit(store, origin(90), sweeps=2, release_limit=1)
    strong = rows(store)[("beta", "global")].value
    with closing(Store(":memory:")) as weak_store:
        world(weak_store, 90, beta=0.6)
        fits.fit(weak_store, origin(90), sweeps=2, release_limit=1)
        weak = rows(weak_store)[("beta", "global")].value
    assert strong > 1.0 > weak


def test_with_little_data_nothing_is_released_and_everything_is_prior(store: Store) -> None:
    world(store, 9)
    result = fits.fit_sweep(store, origin(9))
    assert result.released == 0 and result.wrote
    found = rows(store)
    assert {name for name, _ in found} >= {"beta", "w_rasa", "tau.taste", "tau.effect"}
    for fit_row in found.values():
        assert fit_row.basis == "prior" and fit_row.low80 is None and fit_row.high80 is None
    assert found[("beta", "global")].value == 1.0
    # Nothing new to say: the same call writes nothing.
    assert not fits.fit_sweep(store, origin(9)).wrote
    assert len(store.parameter_fit_history("beta", "global")) == 1


def test_released_parameters_never_exceed_known_days_over_ten(store: Store) -> None:
    world(store, 45)
    result = fits.fit_sweep(store, origin(45), release_limit=2)
    assert result.released == 2 <= result.n_days // fits.DAYS_PER_PARAMETER
    learned = [f for f in store.parameter_fits() if f.basis == "learned"]
    assert {f.name for f in learned} == {"beta", "tau.potency"}
    assert all(f.basis == "prior" for f in store.parameter_fits() if f not in learned)


def test_the_fitted_tau_order_holds_in_every_fit(store: Store) -> None:
    world(store, 80)
    fits.fit_sweep(store, origin(80), release_limit=7)
    got = rows(store)
    taste, potency, post = (got[(f"tau.{c}", "global")].value for c in _ORDER)
    assert taste <= potency <= post
    assert got[("tau.taste", "global")].basis == "learned"


_ORDER = ("taste", "potency", "post_digestive")


def test_an_edit_to_the_past_changes_the_next_fit_and_old_rows_stay(store: Store) -> None:
    ids = world(store, 60)
    fits.fit(store, origin(60), sweeps=1, release_limit=1)
    first = store.parameter_fit_history("beta", "global")
    assert len(first) == 1
    # Eating the other grain on most days moves what the loads say.
    for entry_id in ids[10:50]:
        store.edit(entry_id, {"payload": {"items": ["barley"], "portion": "usual"}})
    fits.fit(store, origin(60), sweeps=1, release_limit=1)
    history = store.parameter_fit_history("beta", "global")
    assert len(history) == 2 and history[0] == first[0]
    assert history[1].value != history[0].value or history[1].low80 != history[0].low80


def test_a_later_sweep_starts_from_the_last_learned_values(store: Store) -> None:
    world(store, 70)
    fits.fit_sweep(store, origin(70), release_limit=1)
    fits.fit_sweep(store, origin(70), release_limit=1)
    assert len(store.parameter_fit_history("beta", "global")) == 2


# -- ledger_fitted and ledger_parameters ----------------------------------------------------


def test_learned_settings_ignore_prior_rows_and_unknown_items(store: Store) -> None:
    def put(name: str, scope: str, value: float, basis: str) -> None:
        store.put_parameter_fit(name, scope, value, None, None, 50, basis, {}, {}, "t")

    put("beta", "global", 1.3, "learned")
    put("w_virya", "global", 3.0, "learned")
    put("w_rasa", "global", 9.0, "prior")
    put("tau.potency", "global", 30.0, "learned")
    put("tau", "shali_rice", 90.0, "learned")
    put("tau", "no_such_item", 5.0, "learned")
    put("w_unknown", "global", 5.0, "learned")
    got = fits.learned_settings(store)
    assert got == LedgerSettings(1.3, {"virya": 3.0}, {"potency": 30.0, "shali_rice": 90.0})
    assert fits.learned_settings(Store(":memory:")) == LedgerSettings(1.0, None, None)


def test_ledger_fitted_forecasts_like_the_texts_until_something_is_learned(store: Store) -> None:
    world(store, 50)
    fitted, texts = get_method("ledger_fitted"), get_method("ledger_texts")
    a = fitted.forecast(store, origin(40), KAPHA)
    b = texts.forecast(store, origin(40), KAPHA)
    assert a.method == "ledger_fitted" and a.distribution == b.distribution
    fits.fit(store, origin(50), sweeps=1, release_limit=1)
    after = fitted.forecast(store, origin(50), KAPHA)
    assert after.distribution != texts.forecast(store, origin(50), KAPHA).distribution


def test_a_forecast_reads_only_fits_that_existed_at_its_origin(store: Store) -> None:
    world(store, 50)
    before = store._now()
    fits.fit(store, origin(50), sweeps=1, release_limit=1)
    fitted = get_method("ledger_fitted")
    frozen = store.as_of(before - timedelta(seconds=1))
    assert fits.learned_settings(frozen) == LedgerSettings(1.0, None, None)
    assert fitted.forecast(frozen, origin(50), KAPHA).distribution == (
        get_method("ledger_texts").forecast(frozen, origin(50), KAPHA).distribution
    )


def test_ledger_parameters_are_defaults_until_the_fitted_method_is_active(store: Store) -> None:
    world(store, 70)
    fits.fit(store, origin(70), sweeps=1, release_limit=1)
    now = D0 + 71 * DAY
    shadow = fits.ledger_parameters(store, now)
    assert shadow["source"] == "default"
    for row in shadow["parameters"]:
        assert row["basis"] == "prior" and "n" in row
        assert row["label"] in (fits.DEFAULT_LABEL, fits.MODERN_LABEL)
    modern = [r for r in shadow["parameters"] if r["name"].startswith("fade.")]
    assert {r["name"] for r in modern} == {
        "fade.caffeine",
        "fade.alcohol",
        "fade.sleep_loss",
        "fade.bright_light",
    }
    assert all(r["label"] == fits.MODERN_LABEL for r in modern)
    beta = next(r for r in shadow["parameters"] if r["name"] == "beta")
    assert beta["value"] == 1.0

    store.put_method_state(
        "ledger_fitted", "1", KAPHA.id, "active", 0.3, "beat the texts' version", "t"
    )
    live = fits.ledger_parameters(store, now)
    assert live["source"] == "learned"
    beta = next(r for r in live["parameters"] if r["name"] == "beta")
    assert beta["basis"] == "learned" and beta["label"].startswith("learned from ")
    assert beta["low80"] is not None and beta["n"] >= 60
    rasa = next(r for r in live["parameters"] if r["name"] == "w_rasa")
    assert rasa["label"] == fits.DEFAULT_LABEL
    with pytest.raises(ValueError):
        fits.ledger_parameters(store, datetime(2030, 1, 1))


# -- the runner -----------------------------------------------------------------------------


def _still() -> float:
    """A monotonic clock that never moves, so a slow machine can't run out the budget."""
    return 0.0


class _Clock:
    def __init__(self, now: datetime) -> None:
        self.now = now

    def __call__(self) -> datetime:
        return self.now


def test_the_runner_fits_once_a_local_day_and_resumes(monkeypatch) -> None:
    clock = _Clock(origin(60) + H)
    with closing(Store(":memory:", clock=clock)) as store:
        world(store, 60)
        calls: list[int] = []

        def sweep(s, o, release_limit=None):
            calls.append(1)
            return fits.FitResult(60, 1, True)

        monkeypatch.setattr(fits, "fit_sweep", sweep)
        first = runner.run(store, clock.now, 2000, clock=_still)
        assert first.done["fits"] == fits.SWEEPS == len(calls)
        clock.now += 2 * H
        second = runner.run(store, clock.now, 2000, clock=_still)
        assert second.done["fits"] == 0 and len(calls) == fits.SWEEPS
        clock.now = origin(61) + H
        third = runner.run(store, clock.now, 2000, clock=_still)
        assert third.done["fits"] == fits.SWEEPS
        assert store.last_run().report["fit_day"] == origin(61).date().isoformat()


def test_a_budget_that_stops_mid_fit_resumes_the_same_day(monkeypatch) -> None:
    clock = _Clock(origin(60) + H)
    with closing(Store(":memory:", clock=clock)) as store:
        world(store, 60)
        calls: list[int] = []
        monkeypatch.setattr(
            fits,
            "fit_sweep",
            lambda s, o, release_limit=None: calls.append(1) or fits.FitResult(60, 1, True),
        )
        monkeypatch.setattr(fits, "SWEEPS", 3)
        real = runner._Budget.allows
        state = {"fit": 0}

        def allows(self, kind):
            if kind == "fit":
                state["fit"] += 1
                if state["fit"] == 2:
                    self.stopped = True
                    return False
            return real(self, kind)

        monkeypatch.setattr(runner._Budget, "allows", allows)
        runner.run(store, clock.now, 2000, clock=_still)
        assert len(calls) == 1 and store.last_run().report["fit_sweeps"] == 1
        monkeypatch.setattr(runner._Budget, "allows", real)
        clock.now += H
        runner.run(store, clock.now, 2000, clock=_still)
        assert len(calls) == 3  # two more sweeps, not three


def test_the_runner_survives_numpy_failing_to_load(monkeypatch) -> None:
    clock = _Clock(origin(60) + H)
    with closing(Store(":memory:", clock=clock)) as store:

        def boom(s, o, release_limit=None):
            raise ImportError("numpy")

        monkeypatch.setattr(fits, "fit_sweep", boom)
        report = runner.run(store, clock.now, 2000, clock=_still)
        assert report.done["fits"] == 0
        assert rotation  # imported for the portfolio; the run itself finished


def test_fade_fit_ignores_span_measure_rows_and_reports() -> None:
    with closing(Store(":memory:", clock=_Clock(origin(30) + H))) as store:
        _fade_fit_with_span(store)


def _fade_fit_with_span(store: Store) -> None:
    world(store, 30)
    start = D0 + 20 * DAY
    store.record(
        "measure_log",
        {
            "measure_id": "abhyanga",
            "status": "done",
            "span": {"mode": "typical", "days_off": 2},
        },
        (start, start + 7 * DAY),
        "day_span",
        "manual",
        "UTC",
    )
    fits.fit_sweep(store, origin(30))
    beta = rows(store)[("beta", "global")]
    assert any(
        item["signal"] == "exposures" and item["reason"] == "span_no_time"
        for item in beta.input_report["missing"]
    )


# --- Malformed legacy food history (Review B) ---------------------------------------------


def _seed_legacy_food(
    store: Store, entry_id: str, payload: dict[str, object], day: int = 1
) -> None:
    import json

    from guna_engine.store.common import fmt

    when = fmt(D0 + day * DAY + 12 * H)
    store._conn.execute(
        "INSERT INTO entry_versions ("
        "entry_id, version, kind, payload, occurred_start, occurred_end, precision, tz, "
        "logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref, "
        "source_modified_at, source_origin, draft_incomplete, retract_reason"
        ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            entry_id,
            1,
            "food",
            json.dumps(payload, separators=(",", ":")),
            when,
            when,
            "exact",
            "UTC",
            when,
            None,
            0,
            "passive",
            1,
            0,
            None,
            None,
            None,
            0,
            None,
        ),
    )


def test_malformed_legacy_food_null_item_and_bogus_portion_is_skipped(store: Store) -> None:
    _seed_legacy_food(store, "legacy-null-bogus", {"items": [None], "portion": "bogus"})
    assert fits._uses(store, origin(5)) == {}


@pytest.mark.parametrize(
    "payload",
    [
        {},
        {"items": "not-a-list", "portion": 123},
        {"items": [], "portion": "usual"},
        {"items": ["   "], "portion": "usual"},
        {"items": ["shali_rice", 42], "portion": "usual"},
        {"items": ["shali_rice"], "portion": "bogus"},
        {"items": ["shali_rice"], "portion": None},
        {"items": ["shali_rice"]},
    ],
)
def test_malformed_legacy_food_variants_are_skipped(
    store: Store, payload: dict[str, object]
) -> None:
    _seed_legacy_food(store, "legacy-bad", payload)
    assert fits._uses(store, origin(5)) == {}


def test_legacy_food_missing_portion_vs_null_and_valid_30th_meal(store: Store) -> None:
    for day in range(fits.MIN_ITEM_USES - 1):
        eat(store, day, "shali_rice", ("small", "usual", "large")[day % 3])
    _seed_legacy_food(store, "legacy-omitted", {"items": ["shali_rice"]}, day=30)

    uses = fits._uses(store, origin(40))
    assert uses["shali_rice"] == fits.MIN_ITEM_USES - 1
    assert all(p.key != "tau.shali_rice" for p in fits.parameters(uses))

    with closing(Store(":memory:")) as with_null:
        for day in range(fits.MIN_ITEM_USES - 1):
            eat(with_null, day, "shali_rice", ("small", "usual", "large")[day % 3])
        _seed_legacy_food(
            with_null, "legacy-null", {"items": ["shali_rice"], "portion": None}, day=30
        )
        null_uses = fits._uses(with_null, origin(40))
        assert null_uses["shali_rice"] == fits.MIN_ITEM_USES - 1
        assert all(p.key != "tau.shali_rice" for p in fits.parameters(null_uses))

    with closing(Store(":memory:")) as with_valid:
        for day in range(fits.MIN_ITEM_USES - 1):
            eat(with_valid, day, "shali_rice", ("small", "usual", "large")[day % 3])
        eat(with_valid, 30, "shali_rice", "usual")
        valid_uses = fits._uses(with_valid, origin(40))
        assert valid_uses["shali_rice"] == fits.MIN_ITEM_USES
        assert any(p.key == "tau.shali_rice" for p in fits.parameters(valid_uses))


def test_malformed_legacy_food_mixed_with_valid_manual_meals(store: Store) -> None:
    for day in range(fits.MIN_ITEM_USES - 1):
        eat(store, day, "shali_rice", ("small", "usual", "large")[day % 3])
    _seed_legacy_food(store, "legacy-1", {"items": [None], "portion": "bogus"}, day=30)
    _seed_legacy_food(store, "legacy-2", {}, day=31)
    _seed_legacy_food(store, "legacy-3", {"items": "not-a-list", "portion": 123}, day=32)
    _seed_legacy_food(store, "legacy-4", {"items": ["shali_rice"], "portion": "bogus"}, day=33)

    uses = fits._uses(store, origin(40))
    assert uses["shali_rice"] == fits.MIN_ITEM_USES - 1
    assert all(p.key != "tau.shali_rice" for p in fits.parameters(uses))


# --- Meal precision rules before counting (Review C §3) -----------------------------------


def test_imprecise_food_entries_do_not_count_toward_item_uses(store: Store) -> None:
    noon = D0 + 35 * DAY + 12 * H
    with closing(Store(":memory:", clock=lambda: noon)) as timed:
        for day in range(fits.MIN_ITEM_USES - 1):
            eat(timed, day, "shali_rice", ("small", "usual", "large")[day % 3])
        # Reproduced defect: 1 portioned part_of_day spanning 09:00-13:00 must not yield 30.
        timed.record(
            "food",
            {"items": ["shali_rice"], "portion": "usual"},
            (noon - 3 * H, noon + H),
            "part_of_day",
            "manual",
            "UTC",
        )
        # within_30min portioned food must also not count toward tau.<item> uses.
        timed.record(
            "food",
            {"items": ["shali_rice"], "portion": "usual"},
            (noon - 30 * timedelta(minutes=1), noon),
            "within_30min",
            "manual",
            "UTC",
        )
        uses = fits._uses(timed, origin(40))
        assert uses["shali_rice"] == 29
        assert all(p.key != "tau.shali_rice" for p in fits.parameters(uses))

        # Historical as_of cutoff before the 30th exact meal stays ineligible.
        from guna_engine.store.common import parse

        cutoff = parse(
            timed.connection.execute("SELECT MAX(logged_at) FROM entry_versions").fetchone()[0]
        )
        timed.record(
            "food",
            {"items": ["shali_rice"], "portion": "usual"},
            D0 + 36 * DAY + 12 * H,
            "exact",
            "manual",
            "UTC",
        )
        before_uses = fits._uses(timed.as_of(cutoff), origin(40))
        assert before_uses["shali_rice"] == 29
        assert all(p.key != "tau.shali_rice" for p in fits.parameters(before_uses))

        # After adding the 30th exact portioned meal, tau.shali_rice becomes eligible.
        after_uses = fits._uses(timed, origin(40))
        assert after_uses["shali_rice"] == 30
        assert any(p.key == "tau.shali_rice" for p in fits.parameters(after_uses))
