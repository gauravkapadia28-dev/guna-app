# The measure catalogue

`guna_engine.measures.load_measures()` reads `measures.json` (#110): every measure from the
design doc's Measures tab as an ADR-005 item with `item_class: measure`, wrapped with:

| Field | Meaning |
| --- | --- |
| `gate` | G0 offered freely; G1 offered with a 7-day watch (`watch_days: 7`); G2 never offered, a question for the psychiatrist; G3 never offered or listed |
| `offered_in` | States it may be offered in: `low_depletion`, `low_obstruction`, `rising`, `high`, `sliding`. Always empty for G2 and G3 |
| `offered_via_channel` | Optional channel route (ADR-012 §6): `{vata\|pitta\|kapha: [states]}`. Those states also open when the reading names that doṣa as a candidate. Empty for G2 and G3 |
| `when` | An extra condition, such as hot weather or after a short night |
| `mechanism` | Light, darkness, sleep timing, food, movement, breath, social, environment, sight, sound, smell, touch, daily care, natural urges, mind |
| `sense_kind` | For sense measures: add, cut back or swap (Ca. Sū. 11.37) |
| `evidence` | Grades shown for reference and used by the gates; never a rank (ADR-005 §7) |
| `season_rules` | Seasons where the texts say to do or avoid it, each with its source |
| `touch_ceiling` | Oiling, massage and bathing count as too much touch when frequent; #114 watches the frequency |
| `cautions`, `variants`, `note` | Plain text, each caution with its source |

G2 and G3 entries exist so that a self-started instance is recognised and opens the watch;
`offerable(measure, state)` is false for them in every state, with or without a channel.

## The channel route (ADR-012 §6, #376)

A high is not always pitta: vāta can drive one too. `offered_via_channel` is an optional
second route into a state, keyed by body doṣa:

```json
"offered_via_channel": {"vata": ["rising", "high"]}
```

`abhyanga` and `head_foot_oil` carry that route, so the Vāta regimen's oils can be offered in
a rising or high state that the reading rests on vāta.

- `offerable(measure, state, channels=None)` checks the gate first — only G0 and G1, never
  G2 or G3 — and then asks whether `state` is in `offered_in` **or** one of `channels` lists
  it in `offered_via_channel`. `offerable(abhyanga, "high")` is false;
  `offerable(abhyanga, "high", ["vata"])` is true; with `["pitta"]` it is false.
- `channels` are the reading's `candidate_doshas` (`state_now`, #375), most likely first. The
  order does not change eligibility.
- `resolve_channels(catalogue, state, channels)` returns the catalogue as that reading sees
  it: the routed state folded into `offered_in` (and into the record's copy of it) for G0 and
  G1 measures only. Set building asks only `offered_in`, so this is where the route reaches
  it, for anchors and compensators alike. Nothing is written back: the stored catalogue and
  every frozen offer stay as they were (hard rule 4).
- A missing route is unknown, never a widening (ADR-003): with no state, no channels, or no
  route for the doṣas named, eligibility is exactly what it was before.

Gates never change. A G2 or G3 measure with a route is still never offerable, and the
validator refuses a non-empty route on one, an unknown doṣa key, an unknown state and a
repeated state.

## Guṇa actions

Where `mahagunas.json`'s `guna_actions` names a catalogue measure, the item carries
`properties.guna_action`: the action's id, what it does to rajas and tamas (`acts_on`), the
source from that file, and whether the acts-on reading is ours (`acts_on_mapping`).
`sattvavajaya` (Ca. Sū. 11.54) and `opposite_emotion` (ours until the verse is checked) carry
it. It is informational only; nothing reads it yet (#376).

Items carry only `dosha_action` where a text states it (the Vāta, Pitta and Kapha regimens of
A.H. Sū. 13) and an `operation` where Ca. Sū. 22's classes clearly apply. Most measures have
empty `properties`: their effect is learned from trials. Every measure fades by one class,
`effect`, from the wide default (ADR-005 §5).

Left out at curation, and named in the file's `source`: supernatural routes, measures that are
not self-applied or that harm, sexual activity (an optional input, never suggested), rāga by
time of day (no source to cite) and personal practices, which live in the personal pack.
