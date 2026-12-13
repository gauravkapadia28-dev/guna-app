# Today's menu

`guna_engine.menu.menu_today(store, now)`, bridge op `menu.today {now?}`. It builds up to
three option sets (`option_sets.md`), freezes them and returns them.

## When it is built

One menu per menu day, which starts at 04:00 in the zone of his latest entry. The first call
of the day builds it; later calls return the frozen sets unchanged. Nothing is built in the
background and nothing notifies (hard rule 3). A menu with no sets freezes nothing, so a
later call that day tries again.

## How sets are drawn (ours, `uniform_v1`)

1. The state comes from `state.now`. When unknown, only measures offered in all five states
   are candidates, for anchors and compensators alike.
2. The source preference is applied, and arms of active comparisons are left out, as are G1
   measures with an extra condition (`when`), which the engine can't check.
3. Each candidate is tried as an anchor with `build_set`. One it refuses (a season avoid, a
   season step-down) is recorded in `dropped` with the reason.
4. `k = min(3, M)` of the `M` mechanisms with a candidate left are drawn uniformly without
   replacement, then one measure uniformly in each.

A set's `offer_probability` is `(k / M) * (1 / n)`, with `n` the candidates of the anchor's
mechanism. It is the chance of that anchor being on the menu. Because all candidates are
tried before the draw, the number is exact; `approximate` is set whenever something was
dropped.

## What is frozen

Each set's record in `offered_sets` carries `menu`: `{menu_id, day, slot, policy, seed,
offer_probability, approximate, candidates_n, mechanisms_n, dropped, state}`. `seed` is a
decimal string for `random.Random`; `state` is the whole `state.now` reading.

`note`, `sources` and `mechanism` in the answer are looked up in the catalogue when read.

## Purity wording

| Verdict | `purity_text` |
| --- | --- |
| `pure` | Nothing in this set is known to push a doṣa up. |
| `compensated` | One part pushes a doṣa up; another part answers it. |
| `weakened` | Weaker: the set's reasons, joined with "; ". |
| `unknown` | Not every part has a known direction, so the balance is unknown. |

## Input report

The state's report and every set's report, each signal once. `confidence` is the lowest of
them. With no sets, `menu_candidates:<why>` is listed as missing: `source_preference`,
`held_out` or `dropped`.

## Not covered yet

Some measures carry an extra condition (`when`, for example "After any short night"). The
engine doesn't know whether it holds. A G0 one can still be drawn as an anchor, and the
answer passes `when` on for the app to show; a G1 one is never drawn (Opus review of #286:
it would be offered on the engine's own account). Neither is added as a compensator. Once
conditions are recorded, `build_set(conditions=...)` can let them in.
