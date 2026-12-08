# Option sets

`guna_engine.option_sets.build_set(anchor, supports, state=...)` builds one structured set
(#112): the anchor, supports, any compensator and the dependencies. `offer(store, set)`
freezes it in `offered_sets` (schema 7, append-only; read with `offered_sets()` and
`offered_set(set_id)`, also on `as_of` views).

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

`guna_engine.seasons.season_for(view, now, tz)` gives the season id to pass as
`build_set(..., season=...)` and `find_compensator(..., season=...)`. **The bridge op that
builds menus must pass it** (no op builds menus yet). Without it, every measure with an
`avoid` season rule is left unoffered.

`season_on(view, day)` also says the half, the day in the season, the ṛtusandhi, whether
the start came from the default calendar (ours) or from his `season_mark`, whether the mark
is unusual (over 45 days off) and which seasons the marks left without days.

Where ADR-007 is silent, these are ours:

- A mark belongs to the season-year whose default start for that season is nearest, so a
  śiśira mark in late December opens the next season-year.
- A mark past the next season's default start stands, and that next season is skipped.
- In a season shorter than a week, the transition at its start wins over the one at its end.
