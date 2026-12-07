# Coverage and input reports

`guna_engine.coverage` says which data exists for a signal, and records what a result rested on ([ADR-003](../../docs/adr/003-missing-data.md) §3–4). It only reads; absence is never stored.

## Coverage

`coverage(view, signal, start, end, heartbeats)` returns intervals that tile `[start, end)` exactly. A signal is an entry kind.

An interval is `known` inside the occurred range of a live, confirmed entry. Unconfirmed drafts don't count. An `exact` entry at a single instant has no length, so it covers nothing.

Otherwise it is `unknown`, with a reason:

| Reason | Applies to | Meaning |
| --- | --- | --- |
| `app_not_running` | passive kinds | no heartbeat in the 20 minutes before (`HEARTBEAT_SPAN`) |
| `source_off` | passive kinds | the app was running, and the nearest heartbeat naming the signal says it is not `ok` |
| `no_data` | passive kinds | the app was running, with no such report, and nothing arrived |
| `not_logged` | all other kinds | no entry; says nothing about what happened |

Pass heartbeats from at least `HEARTBEAT_SPAN` before `start`. "Nearest" is chosen among those passed in.

`covered_fraction(intervals)` and `unknown_hours(intervals)` summarise a list.

## Input report

`InputReport.build(per_signal, sources, confidence)`, then `to_json()`:

```json
{
  "used":    [{"signal": "sleep", "sources": ["manual"], "coverage": 0.5}],
  "missing": [{"signal": "sleep", "reason": "not_logged", "unknown_hours": 12.0}],
  "confidence": 0.55,
  "basis": "data"
}
```

A partly covered signal appears in both lists. `missing` gives the reason with the most unknown hours and the total unknown hours. `basis` is `prior` when no signal has any known interval. A `confidence` outside [0, 1] raises `ValueError`.
