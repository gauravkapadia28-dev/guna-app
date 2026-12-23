# Recording baseline and reproducible examples

[PRD](recording-prd.md) · [Work packets](recording-work-packets.md) · [Resume here](recording-handoff.md)

Measured on local revision `fdc6077dc0312a9a212c3b1668e6640b3c37bfe7`, schema 13, Python 3.13.12. All examples are synthetic. The two Python blocks below run independently from the repo root with the engine installed. They open fresh in-memory stores, print observations and close them. They do not implement any change. Copy a block into a Python session or run it as a scratch script. Save the **new** results in the handoff. Keep the baseline below for comparison.

## Sleep

The day is March 8 in UTC with a 03:00 rollover for Pulse, Night HR and Calendar. Times are offsets in hours from midnight. A negative hour is on March 7. Each case starts clean. A single 15-minute HR bucket and an unlock start at 13:00, or 01:00 for S3, S4 and S9. The unlock deliberately distinguishes recognizing phone activity independently from interpreting it as a wake within sleep.

| ID | Records in creation order | What the result establishes | Acceptance after the relevant packets |
|---|---|---|---|
| S1 | Around 13:00, rating 1 | Pulse invents half an hour. Regularity, HR and phone bouts all use the precision window. | Preserve the 1 as an independent report. No elapsed hours, grid coverage, night candidate or phone comparison. The unlock can still establish awake. |
| S2 | Exact 13:00–13:30, rating 3 | Identical width to S1, different meaning. | Retain 0.5 h, 3 and exact interval eligibility. No minimum-length filter. |
| S3 | Approximate 23:00–07:00, rating 4 | Pulse treats 8 h like an exact interval. Two existing exact-only readers decline it. | Show both approximate ends, about 8 h and its own 4 in detail. Keep exact-only consumers strict. |
| S4 | Night part, 21:00–05:00, rating 2 | No Pulse hours, yet a candidate night, asleep tag and proposed wake. | Preserve the 2. No inferred bedtime, wake time, HR or bouts. |
| S5 | Exact 23:00–07:00 rated 4, then S1 | Later impression displaces 4. | 8 h with 4. The 1 remains findable independently. |
| S6 | Same night, then exact 13:00–14:00 nap rated 1 | The mismatch also occurs with two precise intervals. | 8 h with 4. The nap keeps 1, its duration and valid HR tags. |
| S7 | 03:00–04:00 rated 1 with 2 wakes, then 05:00–12:00 without either field | Both values leak into the longer session. | 7 h with both fields null. The forecast can still sum 8 h. |
| S8 | Exact point at 13:00 rated 5 | Zero-length sleep enters night candidate selection. | Keep the 5 with its point. No night candidate. |
| S9 | Exact 23:00–07:00 rated 4 | Good control for duration. Only the start day returns the entry in Calendar. | 8 h, 4. After the Calendar work both days open the same ID with one occurrence count. |
| S10 | Unrated exact 23:00–07:00, then S1 | An unrelated rating fills the blank. | 8 h and unknown rating. The 1 remains independent. |
| S11 | Only an explicitly marked nap, rated 3 | Longest-of-day currently doubles as a night in Night HR. | Preserve nap duration, diary rating, grid and tags. Exclude from main-night readings. |
| S12 | Exact hour, explicit empty list of wake bouts | Pulse shows unknown, though ADR-009 and `sleep_awakenings` distinguish this case. | 0 wakes. Removing the list without supplying a count restores unknown. |

`gridDays` counts civil days touched in Regularity. `candidates` counts Night HR rows even if coverage is too low for a BPM value. `phone` describes the **last** entry in each case. `forecastHours` is a target reading over the supplied wide test window, unrelated to a forecast prediction. `twoLowsHours` is the private longest-night reader. These readers have different aggregation rules. A raw `None` below means no value returned.

```python
from datetime import UTC, datetime, timedelta

from guna_engine.analysis.targets import target, value_in
from guna_engine.baselines import baselines_series
from guna_engine.calendar_view import day_view
from guna_engine.hr_tags import hr_tags
from guna_engine.night_hr import night_heart_rate
from guna_engine.regularity import regularity
from guna_engine.sleep_bouts import sleep_night
from guna_engine.store import Store
from guna_engine.two_lows import _night

day = datetime(2026, 3, 8, tzinfo=UTC)


def t(hour):
    return day + timedelta(hours=hour)


now = t(18)
around = (13, "within_30min", {"quality": 1})
exact = ((-1, 7), "exact", {"quality": 4})
cases = {
    "S1": [around],
    "S2": [((13, 13.5), "exact", {"quality": 3})],
    "S3": [((-1, 7), "within_30min", {"quality": 4})],
    "S4": [((-3, 5), "part_of_day", {"quality": 2})],
    "S5": [exact, around],
    "S6": [exact, ((13, 14), "exact", {"quality": 1, "nap": True})],
    "S7": [((3, 4), "exact", {"quality": 1, "awakenings": 2}), ((5, 12), "exact", {})],
    "S8": [(13, "exact", {"quality": 5})],
    "S9": [exact],
    "S10": [((-1, 7), "exact", {}), around],
    "S11": [((13, 14), "exact", {"quality": 3, "nap": True})],
    "S12": [((13, 14), "exact", {"wake_bouts": []})],
}

print("case hours quality wakes gridDays candidates tag phone forecastHours twoLowsHours")
for name, rows in cases.items():
    store = Store(":memory:", clock=lambda: now)
    try:
        for when, precision, payload in rows:
            bounds = tuple(map(t, when)) if isinstance(when, tuple) else t(when)
            entry = store.record("sleep", payload, bounds, precision, "manual", "UTC")
        start = t(1 if name in {"S3", "S4", "S9"} else 13)
        end = start + timedelta(minutes=15)
        store.record_passive(
            "heart_rate", {"bpm_min": 55, "bpm_avg": 60, "bpm_max": 66},
            (start, end), "hc:hr:1", end, "UTC",
        )
        store.record_passive("unlock", {}, start, "unlock:1", start, "UTC")
        pulse = baselines_series(store, now, tz="UTC", rollover_hour=3, span_days=7)
        felt = pulse["felt"][-1]
        sleeps = store.current("sleep")
        low = _night(sleeps, t(-4), now)
        detail = sleep_night(store, entry.entry_id, [])
        print(
            name, pulse["series"]["sleep_hours"][-1]["value"],
            felt["sleep_quality"], felt["awakenings"], regularity(store, now).days_known,
            len(night_heart_rate(store, now, tz="UTC", rollover_hour=3).nights),
            hr_tags(store, start, end).tags[0].tag, (detail.get("phone") or {}).get("status"),
            value_in(target("sleep_hours.night"), sleeps, t(-4), now),
            low[0] if low else None,
        )
        if name == "S9":
            for date in (t(-1).date(), day.date()):
                items = day_view(store, date, "UTC", 3)["entries"]
                print("same ID on", date, any(x["entry_id"] == entry.entry_id for x in items))
    finally:
        store.close()
```

Observed output on the baseline revision

```text
case hours quality wakes gridDays candidates tag phone forecastHours twoLowsHours
S1 0.5 1.0 None 1 1 asleep bouts None None
S2 0.5 3.0 None 1 1 asleep bouts 0.5 0.5
S3 8.0 4.0 None 2 1 asleep bouts None None
S4 None 2.0 None 0 1 asleep bouts None None
S5 8.0 1.0 None 2 1 asleep bouts 8.0 8.0
S6 8.0 1.0 None 2 1 asleep bouts 8.0 8.0
S7 7.0 1.0 2 1 1 awake no_phone_data 8.0 7.0
S8 None 5.0 None 0 1 awake no_phone_data None None
S9 8.0 4.0 None 2 1 asleep bouts 8.0 8.0
same ID on 2026-03-07 True
same ID on 2026-03-08 False
S10 8.0 1.0 None 2 1 asleep bouts 8.0 8.0
S11 1.0 3.0 None 1 1 asleep bouts None None
S12 1.0 None None 1 1 asleep bouts 1.0 1.0
```

## Additional compatibility checks

These are helper-level probes. The missing portion and synthetic units go directly to the helpers. They demonstrate what could happen if validators were relaxed. They do not show that the current forms accept these inputs. The two air inputs use existing rule parameters from [input_qualities.json](../data/classical/input_qualities.json). Values are internal weights expressed in hours, not a claim that the UI displayed those hours.

```python
from datetime import UTC, datetime, timedelta

from guna_engine.incompatibility import _eating_rules
from guna_engine.medicine import _relative_amount
from guna_engine.quality_ledger import _amount, _portion_weight
from guna_engine.store import Store, schema

d = datetime(2026, 3, 8, 16, tzinfo=UTC)
s = Store(":memory:", clock=lambda: d + timedelta(hours=6))
try:
    print("schema", schema.SCHEMA_VERSION)
    for precision, when in [("exact", d), ("part_of_day", (d, d + timedelta(hours=5)))]:
        fan = s.record("ac_fan", {"device": "fan"}, when, precision, "manual", "UTC")
        print(precision, _amount({"type": "hours"}, fan))
    air = s.record("fresh_air", {"source": "walk"}, d, "exact", "manual", "UTC")
    print("air", _amount({"type": "minutes_field", "field": "minutes", "default_minutes": 30}, air))
    print("portion", _portion_weight({}), _portion_weight({"portion": "usual"}))
    print("relative", [_relative_amount(p, {"doses": [{"amount": 2, "unit": "u"}]})
                       for p in ({}, {"amount": 4, "unit": "v"}, {"taken": False})])
    meal = s.record("food", {"items": ["A"], "portion": "small", "place": "outside",
                             "company": "with_people"}, d, "exact", "manual", "UTC")
    print("context", _eating_rules([meal]))
finally:
    s.close()
```

Observed output on the baseline revision

```text
schema 13
exact 0.25
part_of_day 5.0
air 0.5
portion 1.0 1.0
relative [1.0, 1.0, 0.0]
context ('conflict', [])
```

A point and an evening window supply no explicit fan duration. The fresh air entry omits minutes. The empty portion gets the same weight as usual. Both missing and incompatible amounts return one reference amount. The explicit negative remains distinct. The context result comes solely from eating outside with company in this fixture. Use separate reviewed changes for rule or scoring changes.

## Limits of this evidence

The probes exercise the engine directly, including a few private helpers. They do not measure Android rendering, UI reachability, physical sensors, sync, backup restoration, or the installed app. The Morning auto-selection and Patterns fallback in the PRD come from reading code. A code path alone does not establish what happened on a particular phone. No personal database or external intake service is needed to reproduce these results.
