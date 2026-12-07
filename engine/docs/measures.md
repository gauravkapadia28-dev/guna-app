# The measure catalogue

`guna_engine.measures.load_measures()` reads `measures.json` (#110): every measure from the
design doc's Measures tab as an ADR-005 item with `item_class: measure`, wrapped with:

| Field | Meaning |
| --- | --- |
| `gate` | G0 offered freely; G1 offered with a 7-day watch (`watch_days: 7`); G2 never offered, a question for the psychiatrist; G3 never offered or listed |
| `offered_in` | States it may be offered in: `low_depletion`, `low_obstruction`, `rising`, `high`, `sliding`. Always empty for G2 and G3 |
| `when` | An extra condition, such as hot weather or after a short night |
| `mechanism` | Light, darkness, sleep timing, food, movement, breath, social, environment, sight, sound, smell, touch, daily care, natural urges, mind |
| `sense_kind` | For sense measures: add, cut back or swap (Ca. Sū. 11.37) |
| `evidence` | Grades shown for reference and used by the gates; never a rank (ADR-005 §7) |
| `season_rules` | Seasons where the texts say to do or avoid it, each with its source |
| `touch_ceiling` | Oiling, massage and bathing count as too much touch when frequent; #114 watches the frequency |
| `cautions`, `variants`, `note` | Plain text, each caution with its source |

G2 and G3 entries exist so that a self-started instance is recognised and opens the watch;
`offerable(measure, state)` is false for them in every state.

Items carry only `dosha_action` where a text states it (the Vāta, Pitta and Kapha regimens of
A.H. Sū. 13) and an `operation` where Ca. Sū. 22's classes clearly apply. Most measures have
empty `properties`: their effect is learned from trials. Every measure fades by one class,
`effect`, from the wide default (ADR-005 §5).

Left out at curation, and named in the file's `source`: supernatural routes, measures that are
not self-applied or that harm, sexual activity (an optional input, never suggested), rāga by
time of day (no source to cite) and personal practices, which live in the personal pack.
