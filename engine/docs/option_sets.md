# Option sets

`guna_engine.option_sets.build_set(anchor, supports, state=...)` builds one structured set
(#112): the anchor, supports, any compensator and the dependencies. `offer(store, set)`
freezes it in `offered_sets` (schema 7, append-only; read with `offered_sets()` and
`offered_set(set_id)`, also on `as_of` views).

With `state=None` (unknown), every member, named or compensator, must be offered in all
five states, and the set's `state` is `null`.

## Purity (Ca. Ni. 8.23)

| Verdict | Meaning |
| --- | --- |
| `pure` | Every member's direction is known and no doṣa rises |
| `compensated` | Every rise is answered by another member that lowers that doṣa |
| `weakened` | A rise has no compensator; `reasons` says which |
| `unknown` | Nothing is known to rise unanswered, but a member's direction is unknown |

The check is by direction only: amounts are not netted.

## Choices that are ours

- A measure's operation is read as doṣa pushes by projecting the qualities of
  Ca. Sū. 22.12-17 on the doṣa signatures, counting a push from 0.5. What a text states
  about a doṣa overrides it.
- Light measures carry no operation, so sets with them are `unknown`. Ca. Sū. 22.23 counts
  sun as lightening for the strong only, and strength is not recorded.
- A compensator the engine adds is always G0, without an unmet extra condition, the first
  that fits in catalogue order.
- An earlier bedtime carries dinner and the night routine as dependencies.
- Most measures state no direction, so many sets will be `unknown`.

## Season (ADR-007 §1)

`guna_engine.seasons.season_on(view, day)` gives the day to pass as
`build_set(..., season_day=...)`, which reads the season and the ṛtusandhi from it. `menu.today`
(`menu.md`) passes it. Without a season,
every measure with an `avoid` season rule is left unoffered as a compensator. A bare
`season=` (`seasons.season_for`) applies the season rules but is never paced.

`season_on(view, day)` also says the half, the day in the season, the ṛtusandhi, whether
the start came from the default calendar (ours) or from his `season_mark`, whether the mark
is unusual (over 45 days off) and which seasons the marks left without days.

Where ADR-007 is silent, these are ours:

- A mark belongs to the season-year whose default start for that season is nearest, so a
  śiśira mark in late December opens the next season-year.
- A mark past the next season's default start stands, and that next season is skipped.
- In a season shorter than a week, the transition at its start wins over the one at its end.

## Pacing across a ṛtusandhi (ADR-007 §2)

Sandhi days 1-7 end the outgoing season and days 8-14 open the incoming one.

| The measure's season rules | In the sandhi |
| --- | --- |
| `do` for the incoming season only | A quarter on day 1, half on days 2-3, three quarters on days 4-6, whole from day 7 |
| `do` for the outgoing season only (ours) | Three quarters on day 1, half on days 2-3, a quarter on days 4-6, not offered from day 7 |
| `avoid` for the incoming season | Not offered from day 8; not paced |
| `do` for both, or none | Unchanged |

A paced member's frozen record carries `step` and `step_text`. An `avoid` for the season of
the day wins over pacing up. A `do` rule restricts nothing outside a sandhi, so a measure
stepped down to nothing is offered again after day 14 unless an `avoid` rule applies.
