# Medicine exposure

`guna_engine.medicine` turns logged doses into an exposure level and a list of expected
effects, so that later estimators don't read a medicine's effects as a change in state.
Both are inputs only. Nothing here suggests or scores a change to a medicine (gate G3).

## Curve

The profile gives each medicine `onset_min`, `peak_min` and `duration_min`. For one dose:

| Time after the dose | Level |
| --- | --- |
| before onset | 0 |
| onset to peak | rises linearly to `r` |
| peak to duration | falls linearly to 0 |
| after duration | 0 |

`r` is the logged amount divided by the profile's first dose amount when both exist and
the units are the same string, else 1.0. Doses add. The dose time is the midpoint of the
entry's occurred range. A curve with `peak_min < onset_min` or
`duration_min <= peak_min` is invalid.

The straight lines are a simplification of ours, not a pharmacokinetic model.

## Statuses

| Status | Meaning | Level |
| --- | --- | --- |
| `known` | a logged dose is acting | above 0 |
| `zero` | doses logged within the duration, none acting (not yet begun, or just ended) | 0 |
| `not_logged` | no dose logged within the duration before the moment | none |
| `no_curve` | the profile has no valid curve | none |
| `unknown_medicine` | the id is not in the profile | none |

An unlogged medicine is `not_logged`, never `zero`: the profile's usual doses are not
assumed taken, and the absence of a log says nothing about what happened (ADR-003).
Unconfirmed drafts never count.

## State at a moment

`medicine_state(view, at)` lists the medicines the profile has in use on the date of `at`
(`started` and `ended` included, date read in the offset of `at`), sorted by id. Each
effect of a medicine with a level above 0 gets `weight` = level × size factor (small 0.5,
medium 1.0, large 1.5, absent 1.0).

The input report covers doses in the 24 hours before `at`, and `confidence` is the share
of listed medicines that are `known` or `zero`. A curve longer than 24 hours can use a
dose the report doesn't count.
