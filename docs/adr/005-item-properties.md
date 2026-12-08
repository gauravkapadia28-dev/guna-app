# ADR-005: Item properties by the texts, layered profiles, source labels and fade priors

- Status: accepted; amended by [ADR-006](006-learning-from-properties-pace-and-pairs.md) §6 (a washout proposed from learned fade times)
- Date: 2026-12-07
- Issue: #109
- Binds: every catalogued item (food, drink, applied substance, measure, logged action, environment), every reference rule, the quality ledger from stage 2 on, the measure catalogue and option sets of stage 4, and the learning of stage 5
- Amends: [ADR-004](004-analysis-engine.md) §1 (tier D wording) and §2 (comparison priors)

## Context

The design now treats the classical texts as a source in their own right: every measure they prescribe is a candidate, and his own N-of-1 trials test it (design doc, Measures tab, "Where measures come from"). Modern research decides the safety gates, not how highly a measure ranks.

Caraka names five properties of a substance (Ca. Sū. 26.66–72): taste (rasa), qualities (guṇa), potency (vīrya), post-digestive effect (vipāka) and special action (prabhāva). Not every item has all five, and the texts say which overrides which when strengths are equal (26.72). Measures that are not substances (music, moonlight, a walk) carry qualities and the doṣa action their text states, nothing more.

The ledger built in #101 and #104 already reads a ten-axis quality profile per input (`data/classical/input_qualities.json`) with a fixed `fade_hours`. This ADR extends that shape; it must not break it.

The research sweeps of 7 Dec (design doc, Measures tab, "How long effects last") found that the texts give the order in which a food's properties act but almost no durations. On 7 Dec Gaurav agreed that four inputs whose timing in the body is measured start from modern figures, and everything else from a wide default.

## Decisions

### 1. One item record, holding only the properties the item has

Every catalogued thing is an **item** (`data/schemas/item_profile.schema.json`). Fields:

- `id`, `english`, optional `sanskrit`.
- `item_class`: `food`, `drink`, `applied` (oils, pastes), `measure`, `action` (a logged action that is not a catalogue measure, such as exercise), `environment` (air, fan, light), `substance` (caffeine, alcohol and the like, logged as inputs).
- `properties`, each optional, each carrying its own `source` and `mapping` (`classical` when the text states it, `ours` when we derived it):

| Property | Shape | Allowed on |
| --- | --- | --- |
| `rasa` | list of `{taste, strength}`, taste one of `sweet, sour, salty, pungent, bitter, astringent` | `food`, `drink` |
| `guna` | list of `{axis, pole, strength}`, the same shape as `input_qualities.json` | every class |
| `virya` | `{value: hot \| cold, strength}` | `food`, `drink`, `applied`, `substance` |
| `vipaka` | `{value: sweet \| sour \| pungent}` | `food`, `drink` |
| `prabhava` | `{actions: [{dosha, direction, strength}], note}` | any class, only with a named source |
| `dosha_action` | list of `{dosha, direction: lowers \| raises, strength}` as the text states it | `measure`, `action`, `environment` |

  A property the item doesn't have is absent, never empty or zero. A property the texts don't give for an item is absent too, and the ledger's input report lists it as missing (ADR-003). A measure whose texts state neither qualities nor a doṣa action (most conduct and sense cut-back measures) has an empty `properties`; its effect is learned from trials (amended by #110; every other class still needs at least one property).
- `dominant_property`: `rasa`, `guna`, `virya`, `vipaka`, `prabhava` or `null`. Set only where the text names it (foods mostly act through taste, medicines through potency, 26.71). `null` means the override order of §3 applies.
- `operation`: one of the six operations of Ca. Sū. 22 (`langhana`, `brmhana`, `ruksana`, `snehana`, `svedana`, `stambhana`) or `null`. One tag per measure; the overshoot signs of that operation are read from his entries only.
- `layers`: properties the classical texts don't supply, each labelled (§4).
- `fade`: one or more fade classes with their priors (§5).
- `ingredient_tags`: for dishes and foods, the tags pair rules match on (§6).
- `source_kind`: where the item as a whole comes from, used by the Source preference (#116): `classical` (Caraka, Suśruta, Vāgbhaṭa), `other_text` (for example the Bhagavad Gītā), `study` (modern research), `own` (added on the phone by him). `own` items live in the personal pack and never enter the repo (hard rule 2).
- `sources`: at least one `{text, verse}` or `{study, url}`, with an optional `checked_against`. Hard rule 6: no item without a source.

The ten-axis profile that #101 and #104 read is exactly `properties.guna`. Existing data stays valid: a later issue converts `input_qualities.json` and `foods_ca_su_27.json` into item files, and the ledger keeps its current numbers for any input that gains no new property.

### 2. Two channels into the doṣa loads

- **Quality channel (unchanged from #104).** `guna` profiles add up on the ten axes and are projected onto each doṣa's signature (Ca. Sū. 1.59–61).
- **Doṣa-action channel (new).** `rasa`, `vipaka`, `virya`, `prabhava` and `dosha_action` each give a signed push per doṣa, through rule tables (#111): taste to doṣa (Ca. Vi. 1; Ca. Sū. 26.43), post-digestive effect to doṣa, potency to doṣa. `dosha_action` and `prabhava` give the push directly.
- The load for a doṣa is the quality channel plus `β ×` the action channel. `β` starts at 1 (ours) and is a stage-5 parameter (#117). A property contributes nothing until its rule table exists; the result then reports the table as missing, not the push as zero.

### 3. Which property wins: starting weights from the override order

Ca. Sū. 26.72: when strengths are equal, post-digestive effect overrides taste, potency overrides both, special action overrides all three. As starting weights (ours, labelled so):

| Property | Starting weight |
| --- | --- |
| `rasa` | 1.0 |
| `vipaka` | 1.5 |
| `virya` | 2.0 |
| `prabhava` | replaces the other action-channel pushes for each doṣa it names |
| `dosha_action` | 1.0 |

`dominant_property`, when set, doubles that property's weight for the item. These are priors. Stage 5 fits per-property weights from his data and reports which property predicts best for him (Engine plan, "How it learns and gets revised").

### 4. Layers the texts don't supply

Each layer entry is `{layer, value, source_kind, source, mapping}`, with `source_kind` `other_text` or `study`:

- `mental_guna`: sattva, rajas, tamas; for food from Bhagavad Gītā 17 (`other_text`).
- `body_clock`: the item's effect on timing (light, meals, exercise) (`study`).
- `arousal`: activating or settling (`study` or `ours`).
- `medicine_link`: a named interaction class. Medicine names, doses and his profile never enter the repo; generic classes only (hard rules 2 and 5).

The app shows a layer's label next to anything it drives. A `study` layer may inform a safety gate or a check. It never sets the prior on how much a measure helps (§7).

### 5. Fade times: classes, priors, fitting

The ledger fades each contribution as `exp(−Δt / τ)` (`quality_ledger.py`), so `τ` is the e-folding time, not a half-life (half-life = `τ · ln 2`).

**Fade classes.**

- Things eaten or drunk have three classes, in the order Ca. Sū. 26.66 gives: `taste` (from contact), `potency` (from intake to excretion), `post_digestive` (last). The lengths are ours. Fitting keeps the order `τ_taste ≤ τ_potency ≤ τ_post_digestive`. The `potency` window may end at his next logged bowel entry; that reading is ours, and with no such entry the window falls back to `τ`.
- Every other item has one class, `effect`.
- The five-day tissue figure (Su. Sū. 14.14, from one page's gloss) is beyond the three-day lags of ADR-004's regression. It stays a caution, not a test target and not a washout.

**Priors.** Every fade class has `fade_prior = {basis, median_hours, low_hours, high_hours, source}`. The three numbers are exactly the median and the 5th and 95th percentiles of `τ`, and together they define the prior (amended by #134):

- **Form: a two-piece log-normal.** `ln τ` is normal with mean `μ = ln(median_hours)`, with spread `σ_low` below the median and `σ_high` above it, each half holding half the mass:
  - `σ_low = ln(median_hours / low_hours) / z₀.₉₅`
  - `σ_high = ln(high_hours / median_hours) / z₀.₉₅`, with `z₀.₉₅ ≈ 1.645`.
- **Why not a plain log-normal.** It has two parameters, so it holds all three numbers only when the median is the geometric mean of the range (`median² = low × high`). The wide default and the alcohol row satisfy that, and for them the two halves share one `σ`: the ordinary log-normal. The caffeine, sleep-loss and bright-light rows don't, because their sources are skewed: caffeine's range runs further below its typical value than above, and sleep loss and bright light have long upper tails. Deriving the median from the range, or taking one `σ` from the wider tail, would change numbers Gaurav agreed; this form keeps all of them.
- **Validity.** A prior needs `0 < low_hours < median_hours < high_hours`. A `wide_default` prior also needs `low_hours = median_hours / 4` and `high_hours = 4 × median_hours`.
- **Fitting.** The density of `ln τ` steps at the median when `σ_low ≠ σ_high`, so a fit evaluates it on a grid over `ln τ` (one dimension per fade class) and doesn't follow gradients across the median.
- **Reference code.** `engine/src/guna_engine/fade_prior.py` (`FadePrior`: `quantile`, `cdf`, `log_density_log_tau`; `wide_default`); `engine/tests/test_fade_prior.py` checks every fade prior stored under `data/` against these rules.

- `basis: "wide_default"` for everything except the four inputs below: foods by taste, potency and post-digestive effect, sensory and conduct measures, seasonal rules and every measure under trial. The median is the item's current value (the `fade_hours` in `input_qualities.json`, or the class default below) and the interval runs from a quarter of it to four times it. A measure's fade is part of what its trial tests, so it starts uninformed.

  | Class default (ours) | Median τ |
  | --- | --- |
  | `taste` | 3 h |
  | `potency` | 24 h (the current `FOOD_FADE_HOURS`) |
  | `post_digestive` | 48 h |
  | `effect`, with no current value | 12 h |

- `basis: "modern"` for four inputs whose timing in the body is measured (agreed by Gaurav, 7 Dec 2026). Each is shown as a modern prior.

  | Input | Median τ | 90% range | Basis |
  | --- | --- | --- | --- |
  | Caffeine | 7 h | 2–14 h | Plasma half-life about 5 h, range 1.5–9.5 h, first-order (IOM 2001); τ = half-life ÷ ln 2 |
  | Alcohol, when logged as an input | 6 h | 3–12 h | Elimination is roughly constant at about 0.015 g/dL per hour (0.010–0.020), so a moderate dose clears in hours; the exponential is an approximation. Alcohol is never a measure (G3) |
  | Sleep loss | 48 h | 24–120 h | One night of recovery sleep, even 10 h, leaves some deficits after five nights of restriction (Banks 2010); residual deficits after several recovery nights (Yamazaki 2021) |
  | Bright light (body-clock layer) | 24 h | 12–72 h | A phase shift persists to the next night and beyond; a 1 h pulse gives a peak-to-trough response of about 2.2 h (St Hilaire 2012) |

- `basis: "profile"` for medicines: the timing curve in his personal profile, imported on the phone (ADR-001 §6). Nothing about it enters the repo.

The modern table lives in `data/modern/fade_priors.json` (schema `data/schemas/fade_priors.schema.json`), one record per input with its sources. Adding a row needs Gaurav's yes.

**Until stage 5** the ledger uses the prior median as `τ`. **From stage 5** (#117) `τ` is fitted from his entries under its prior, and the app shows it as "learned" with the number of entries behind it. Before fitting it shows "default, not yet learned" or "modern prior, not yet learned". A fade time is never shown as classical.

**Washout** stays as ADR-004 §2 has it: a spec setting (defaults 0 and 24 hours, at most 72), checked by the carry-over test. Fade priors don't set it.

### 6. Rules: one schema, several kinds

Reference rules live in data files validated by `data/schemas/rule.schema.json`. Every rule has `id`, `kind`, `source` (`text`, `verse`, optional `checked_against`), `mapping` (`classical` or `ours`) and `inputs_required`. Kinds:

- `taste_dosha`, `vipaka_dosha`, `virya_dosha`: the mappings the action channel reads (§2).
- `override_order`: the 26.72 order and the starting weights of §3.
- `incompatibility_kind`: one of the eighteen kinds (Ca. Sū. 26.86–101), with what it compares and the inputs it needs.
- `pair`: two tag sets, `relation` (`together` or `after`), `pair_kind` (`combination`, `order`, `dose`, `processing`) and `severity_note`. A pair the text ties to death or grave harm has `severity_note: true` and is a caution only: never a trial arm and never on a menu. The time window for "together" and "after" is a setting and is shown as ours.
- `taste_clash`: Su. Sū. 20's clashes between tastes in one, two or three respects. Read literally, every pair of the six tastes clashes, so the starting weight is 0 and scales with the number of respects that clash.
- `combination_exception`: the non-additive cases of Ca. Vi. 1 (vikṛti-viṣama-samaveta), as named combinations with the effect the text gives.
- `taste_exception` (amended by #140): items whose taste doesn't act as the taste's general rule says. Fields: `tastes`, `cancels` (what the taste generally does that these items don't) and `applies_to` (the named items). Details below.

**Taste exceptions (#140).** The texts state general rules of taste with "generally" (*prāyaḥ*) and then name the items they don't hold for.

- **Representation.** A rule kind in `rules_dosha_mapping.json`, next to the `taste_dosha` mappings it qualifies, not a per-item `prabhava`. The texts give the exceptions as departures from a taste rule, in one passage with one source; several named items (pomegranate, āmalaka, guḍūcī) aren't catalogued yet, and a per-item field would scatter one verse across item files and lose the link to the rule it qualifies. A `prabhava` an item record states still applies on top (§3).
- **`cancels`** has three channels. `dosha` names a push of the taste's `taste_dosha` rule (a test checks it exists). `potency` (the taste's usual potency) and `action` (`avrsya`, `stambhana`, `eye_harm`) are descriptive: the action channel doesn't read them, since potency comes only from the item record (§1) and is never inferred from taste.
- **Dropped, not reversed.** A `dosha` cancel removes that push for the item. The texts say these items don't raise kapha (say), not that they lower it.
- **`applies_to`** entries carry `english` and `sanskrit`, and match by catalogue `item_id` or by ingredient `tag` (the shared vocabulary in `rules_incompatibility.json`; #140 added `meat_dryland`). An entry with neither matches nothing until the item is catalogued. An optional `condition` (`aged`, for old rice and barley) must be recorded for the exception to hold.
- **Missing data (ADR-003).** With the item's identity or a condition unrecorded, the general push stands and the result lists `item_identity` or `item_aged` as missing. Reference code: `guna_engine.rules.cancelled_taste_pushes`.
- **What the texts gave (checked against the Sanskrit on 7 Dec 2026).**
  - A.H. Sū. 10.33–35½ (the issue's guess of 10.23–26 was off): sweet generally raises kapha, except old śāli rice and barley, green gram, wheat, honey, sugar and the meat of dry-land animals; sour generally causes pitta, except pomegranate and āmalaka; salty is generally bad for the eyes, except rock salt; bitter and pungent are generally not aphrodisiac and provoke vāta, except guḍūcī, paṭola, dry ginger, long pepper and garlic; astringent is generally cold and binding, except harītakī. Reading "old" as qualifying barley as well as rice is ours. The bitter–pungent verse lists its five items for both statements without assigning them to a taste, so the rule applies all five to both.
  - Ca. Sū. 26.48–51 gives potency and action exceptions only: some sweet, astringent and bitter things are hot (the greater five roots, meat of water and marsh animals; arka, aguru and guḍūcī among the bitter); rock salt and āmalaka are not hot; long pepper and dry ginger are aphrodisiac though pungent; harītakī is the astringent that is neither cold nor binding. No doṣa push, so all are descriptive.
  - Ca. Sū. 26.50 (some sour things bind, such as kapittha, others loosen, such as āmalaka) names no general rule to depart from and isn't encoded.

**Evaluation (ADR-003).** A rule returns `conflict`, `clear` or `unknown`. It returns `unknown` whenever a missing input in `inputs_required` could change the answer; for example, a dish with no `ingredient_tags` matches no pair and the result says the tags were missing, and honey with ghee is `unknown` until amounts are recorded. `unknown` is never `clear`. Reference code: `guna_engine.rules.evaluate_pair` (#111).

**Pair relations (#111).** `together`: items tagged `tags_a` and `tags_b` in one sitting, or one dish carrying both. `after`: an item tagged `tags_b` taken after one tagged `tags_a`. The sitting window is a setting and is ours.

**Combination.** Effects are additive through the shared profile by default. Explicit rules are kept only where effects don't simply add: incompatibilities, combination exceptions, medicine labels, the body clock and his own constraints. A pair effect learned from his data needs repeated co-occurrence and starts at zero (#117).

**Ingredient tags.** The starting vocabulary, from the named pairs (Food tab, "The named pairs"): `milk`, `curd`, `buttermilk`, `fish`, `meat_domestic`, `meat_marsh`, `meat_water`, `pork`, `honey`, `jaggery`, `radish`, `banana`, `sour_fruit`, `black_gram`, `sprouted_grain`, `ghee`, `hot_water`. A new tag is added with the rule that needs it. The vocabulary lives in `tag_vocabulary` of `data/classical/rules_incompatibility.json`, which #111 extended for its pairs. Two tags are derived on the phone and never typed: `heated` (served hot or warm, or boiled, fried, roasted or reheated) and `chilled` (served cold).

**What the texts gave the first rule files (#111, checked against the Sanskrit on 7 Dec 2026).**

- `taste_dosha` follows Ca. Vi. 1.6: three tastes raise and three lower each doṣa. It differs from `data/classical/tastes.json` (Ca. Sū. 26.43), which describes tastes by their actions and the harms of excess (pungent not listed as raising pitta; sour and salty "liquefy" kapha). That table stays as descriptive data; the action channel reads the rules.
- `vipaka_dosha` has raising pushes only: Ca. Sū. 26.61–62 names the doṣa each post-digestive effect raises and none that it lowers.
- `virya_dosha` is ours: Ca. Sū. 26.64–65 names hot and cold potency without their doṣa actions, so the mapping comes from the doṣa qualities (Ca. Sū. 1.59–61) and like increasing like (1.44).
- Several pairs earlier attributed to Caraka are Suśruta's (Su. Sū. 20.8, 20.13): banana with milk, curd or buttermilk; pork with milk, jaggery or honey; fish with sugarcane products.
- `taste_clash` respects follow Su. Sū. 20.16 word by word; every pair includes taste itself, and two pairs (sour and salty, bitter and astringent) clash in taste alone.
- No `combination_exception` rule: Ca. Vi. 1.10–11 states that some combinations don't follow their parts but names none.

### 7. Modern research and the priors (amends ADR-004)

- **Effect priors** (how much a measure is expected to help) come from classical rules or are neutral. A study about a measure is shown as context with its citation, and may change a gate, but it doesn't set the prior.
- **Exceptions:** the four modern fade priors of §5, which Gaurav agreed on 7 Dec, and the safety gates.
- ADR-004 §1 tier D becomes two labels: "Prior only: classical rule, not yet checked on you" and "Study only: not yet checked on you". ADR-004 §2's comparison prior `s` comes from the outcome's own spread or a classical prior, never a study's effect size.

## Consequences

- New schemas: `item_profile.schema.json`, `rule.schema.json`, `fade_priors.schema.json`.
- Issues filed with this ADR:
  - item files from `foods_ca_su_27.json` and `input_qualities.json`, with a loader and validator (Sonnet);
  - `data/modern/fade_priors.json` with the values in §5 (Haiku);
  - the ledger's doṣa-action channel, fade classes and fade priors (Sonnet), after the rule tables of #111.
- The measure catalogue (#110) is `data/measures.json` under `data/schemas/measures.schema.json`: each entry wraps an item with `item_class: measure` and adds its gate, states, mechanism, evidence and season rules; `guna_engine.measures` loads it.
- Existing issues follow this ADR: #110 (catalogue entries are items with `item_class: measure`, plus gate and states), #111 (rule kinds and the pair record), #114 (habituation per item `id`), #115 (food entries carry `ingredient_tags` and processing), #116 (`source_kind` values), #117 (fitting `τ`, `β` and property weights).
- The ledger's numbers don't change until those issues land, and then only for inputs that gain a property.

## Rejected

- **Seeding fade times from the texts.** They give order and stages, not hours.
- **Modern figures for every channel.** For a measure under trial that would prejudge the test; for foods and senses there is no measured timing to use.
- **A fixed five-property vector on every item, with zeros for absent properties.** A zero reads as "no effect", which ADR-003 forbids.
- **A pair rule for every pair of items.** Effects are additive through profiles; only the non-additive cases get rules.

## Sources

- Aṣṭāṅga Hṛdaya, Sūtrasthāna 10.33–35½: Devanagari on ahsutrasthana.blogspot.com (Rasabhedīya), verse numbers per ayurveda-origin.pages.dev; checked 7 Dec 2026 (#140).
- Caraka Saṃhitā, Sūtrasthāna 26.43, 26.48–52 (checked 7 Dec 2026, #140), 26.61–73, 26.82–106; Sūtrasthāna 22; Vimānasthāna 1.6, 1.10–11. Verse numbers follow carakasamhitaonline.com, which prints the Sanskrit; checked for 26.61–62, 26.64–65, 26.72–73, 26.82–106 and Vi. 1.6 on 7 Dec 2026 (#111).
- Suśruta Saṃhitā, Sūtrasthāna 14.14 and 20. Su. Sū. 20.8, 20.13–17 and 20.22 checked against the Sanskrit of the Ācārya 1938 edition on 7 Dec 2026 (#111).
- Institute of Medicine (2001), *Caffeine for the Sustainment of Mental Task Performance*, ch. 2: https://www.ncbi.nlm.nih.gov/books/NBK223808/
- Banks S. et al. (2010), Neurobehavioral dynamics following chronic sleep restriction: dose-response effects of one night for recovery, Sleep 33:1013–1026: https://pubmed.ncbi.nlm.nih.gov/20815182/
- Yamazaki E.M. et al. (2021), Residual, differential neurobehavioral deficits linger after multiple recovery nights: https://pmc.ncbi.nlm.nih.gov/articles/PMC8274462
- St Hilaire M.A. et al. (2012), Human phase response curve to a 1 h pulse of bright white light, J Physiol 590:3035–3045: https://pmc.ncbi.nlm.nih.gov/articles/PMC3406389
- Ethanol elimination rate, about 0.015 g/dL per hour: https://www.bgsu.edu/recwell/wellness-connection/alcohol-education/alcohol-metabolism.html
