# Coverage and input reports

`guna_engine.coverage` says which data exists for a signal, and records what a result rested on ([ADR-003](../../docs/adr/003-missing-data.md) §3–4). It only reads; absence is never stored.

## `coverage`

`coverage(view, signal, start, end, heartbeats)` returns intervals that tile `[start, end)` exactly. A signal is an entry kind.

An interval is `known` inside the occurred range of a live, confirmed entry. Unconfirmed drafts don't count. An `exact` entry at a single instant has no length, so it covers nothing; one reading says nothing about the hours around it. `entry_count(view, signal, start, end)` counts such points (and every other live, confirmed entry in the range), and `InputReport.build` takes those counts so a signal made only of points still counts as used.

Otherwise it is `unknown`, with a reason:

| Reason | Applies to | Meaning |
| --- | --- | --- |
| `app_not_running` | passive kinds | no heartbeat in the 20 minutes before (`HEARTBEAT_SPAN`) |
| `source_off` | passive kinds | the app was running, and the nearest heartbeat naming the signal says it is not `ok` |
| `no_data` | passive kinds | the app was running, with no such report, and nothing arrived |
| `not_logged` | all other kinds | no entry; says nothing about what happened |

Pass heartbeats from at least `HEARTBEAT_SPAN` before `start`. "Nearest" is chosen among those passed in.

### `include_spans`

When called with `include_spans=True`, `day_span` entries of the kind also mark days as
known. A day covered by a span (and not in its `except_days`) is known with
`Interval.precision == "day_span"`. A day in `except_days` stays `unknown` with reason
`not_logged`. Single entries override spans—if a day is covered by both, the interval is
known without a span precision.

When false (default) behaviour is unchanged.

`covered_fraction(intervals)` and `unknown_hours(intervals)` summarise a list.

## Input report

`InputReport.build(per_signal, sources, confidence, entries=None)`, then `to_json()`:

```json
{
  "used":    [{"signal": "sleep", "sources": ["manual"], "coverage": 0.5}],
  "missing": [{"signal": "sleep", "reason": "not_logged", "unknown_hours": 12.0}],
  "confidence": 0.55,
  "basis": "data"
}
```

A partly covered signal appears in both lists. `missing` gives the reason with the most unknown hours and the total unknown hours. A signal is used when it has a known interval or, per `entries`, at least one entry; a points-only signal is used with coverage 0. `basis` is `prior` when no signal is used. A `confidence` outside [0, 1] raises `ValueError`.

## Day totals

A day-total row (steps, screen time) covers its whole day as `known` here. Its `covered_minutes` field can be lower; an estimator that uses day totals must read that field and say how it scales (ADR-003 §3).

## Missing-data harness

Every new public estimation or menu function must be registered with `tolerates_missing` in `engine/tests/missing_data.py`, naming the entry kinds it reads; `test_missing_data.py` then runs it against full, gappy, manual-only, passive-only and empty weeks.
