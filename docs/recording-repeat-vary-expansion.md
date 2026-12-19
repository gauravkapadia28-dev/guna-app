# Selective repeat/vary expansion (W2-5)

Companion to [recording-and-intake-plan.md](recording-and-intake-plan.md) §2 "Expand
selectively". Every row names one ordinary entry, one per-occurrence exception, one
ambiguous example, the engine reader that actually consumes the field, and the
regression test in `engine/tests/test_repeat_vary_expansion.py`. No new dimension,
pillar or score is introduced: each row uses an existing field or an explicit note.
All examples are synthetic and validated by the tests.

| Area | Ordinary entry | Exception for this occasion | Ambiguous example (kept unknown or a note) | Engine reader | Regression test |
| --- | --- | --- | --- | --- | --- |
| Other food differences | `food` with `portion: usual`, `temperature: warm`, `processing: [boiled]`, `ingredient_tags: [milk]` | `portion: large`, `temperature: cold` (still boiled) | `amount: "oilier"` stays free text; it never sets `processing: fried` or a salt amount | `quality_ledger._portion_weight`, `_matches`; `exposures._food_rows`; `incompatibility._eating_rules` | `test_other_food_differences_use_existing_fields` |
| Exercise and ordinary practices | `exercise` with `type: walk`, `intensity: light`, `minutes: 25` | `type: walk`, `intensity: vigorous` for a harder walk | "harder than usual" cannot become `intensity`; it stays a note or unanswered | `quality_ledger.quality_reading` (input qualities by `intensity`) | `test_exercise_effort_is_explicit_never_inferred` |
| Short practice amount | `measure_log` with `measure_id`, `status: done`, `amount: 10`, `unit: min` | `status: skipped` with no amount (unknown dose, never 0) | "a bit longer" is not an amount/unit; habit target unchanged | `exposures._measure_rows`, `habituation.counts_as_done` | `test_short_practice_amount_does_not_alter_habits` |
| Sleep | `sleep` interval with `quality: 4`, `nap: false` | same night with `wake_bouts` and `awakenings: 2` | "restless" alone gives neither an awakening count nor a stage | `sleep_bouts.sleep_night`, `night_hr._wake_minutes` | `test_sleep_keeps_interval_quality_and_bouts_separate` |
| Mood, mind, body, bowel, libido and cravings | `mood_moment` with both `mood` and `energy`; `body_signs` with `thirst: 2` | `mind` with one sign, or `bowel` with explicit Bristol type | a note with no scale stays a `note`; no mood value is implied | `agni._hunger_high`, `_body`, `_hard_or_gas`; `incompatibility` | `test_mood_mind_body_and_bowel_use_anchored_fields` |
| Substances and medicines | `substance` alcohol with `volume_ml: 330`, `abv_percent: 5`, `stomach: empty` | coffee with `amount: 1`, `unit: cup` (no measured caffeine dose) | "stronger coffee" supplies no caffeine amount; dose is stored as taken/skipped only | `exposures.alcohol_grams`, `stomach_reading`; `medicine.medicine_state` | `test_substances_and_medicines_keep_units_and_confirmation` |
| Environment, company, stays and seasons | `fresh_air` with `source: walk`, `minutes: 20`; `company` with `with: friends` | `stay` with `land: dry`, `company: alone`; `season_mark` overriding the calendar | felt temperature (`thermal: 2`) is separate from a measured `setting_c` | `quality_ledger` input qualities; `seasons._marks` | `test_environment_stays_and_seasons_keep_scope` |
| Linked observations and private events | `food_after` linked to a live confirmed `food`; `hunch_outcome` linked to its `hunch` | `effect_check` linked to an exposure from the last 24 hours | an unknown target is refused on write, never manufactured; legacy invalid links stay readable and are flagged | `food_variations._link_problem`, `store._check_payload` | `test_links_and_private_events_are_resolved_locally` |

Private/intimate kinds (`sexual_activity`, `libido`, unrestricted `note`) stay out of the
public extraction view and shortcuts by default; they remain manual local entries.
