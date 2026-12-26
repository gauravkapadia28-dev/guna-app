# Reference rules

`guna_engine.rules` loads and checks the rule files of ADR-005 §6 and evaluates pair rules.
Every rule is a prior to test, with its text and verse (hard rule 6).

| File | Holds |
| --- | --- |
| `rules_dosha_mapping.json` | Taste to doṣa (Ca. Vi. 1.6), post-digestive effect to doṣa (Ca. Sū. 26.61–62), potency to doṣa (ours, from Ca. Sū. 1.44 and 1.59–61), the override order (Ca. Sū. 26.72–73) |
| `rules_incompatibility.json` | The eighteen kinds of incompatible food (Ca. Sū. 26.86–101), named pairs (Ca. Sū. 26.82–84, 26.98; Su. Sū. 20.8, 20.13–15), taste clashes (Su. Sū. 20.16), the ingredient-tag vocabulary |

Both live in `data/classical/` with byte-identical packaged copies in
`engine/src/guna_engine/data/`, and follow `data/schemas/rule.schema.json`.

## API

- `load_rules(name) -> RuleSet`: reads the packaged file and refuses it if `validate_rules`
  finds problems. `RuleSet.of_kind(kind)`, `RuleSet.by_id(id)`, `RuleSet.tag_vocabulary`.
- `validate_rules(data) -> list[str]`: plain-language problems, standard library only.
- `evaluate_pair(rule, items, available_inputs) -> PairResult(verdict, missing, matched)`.

## Pair evaluation (ADR-003)

`items` are `MealItem(tags, position)` for one sitting. `tags=None` marks an item with no
ingredient tags.

| Situation | Verdict |
| --- | --- |
| Tags match and every other required input is present | `conflict` |
| Tags match but another required input is missing (amounts for honey and ghee) | `unknown`, listing it |
| No match, and some item has no tags | `unknown`, listing `ingredient_tags` |
| No match, every item tagged | `clear` |

`together` matches two items of the sitting or one dish carrying both tags. `after` matches an
item tagged `tags_b` taken after one tagged `tags_a`; one dish carrying both doesn't count.
The sitting window is a setting and is ours. The caller adds the derived tags: `heated` (the
dish is served hot or warm, or was boiled, fried, roasted or reheated) and `chilled` (it is
cold). Pairs with `severity_note: true` are cautions only, never trial arms or menu items.

## Input names

`inputs_required` names what a check needs. A name the engine can't supply yet makes the
check `unknown`, never `clear`.

| Input | Comes from | Available now |
| --- | --- | --- |
| `ingredient_tags` | Food entry, dish and catalogue tags (#115, #124) | Yes |
| `ingredient_amounts` | Per-ingredient amounts | No |
| `item_rasa`, `item_vipaka`, `item_virya`, `item_properties` | Item profiles (#124) | No |
| `meal_guna_profile`, `meal_rasa`, `meal_dosha_push` | The meal's items through the ledger (#125) | Partly (`guna`) |
| `food.portion`, `food.temperature`, `food.hunger_before`, `food.previous_digested`, `food.processing`, `food.liking` | Food entry fields | Yes |
| `food.freshness`, `cooking_quality`, `eating_conduct` | New food entry fields | No |
| `meal_sequence` | Order of items within and across food entries of a sitting | Partly |
| `local_humidity`, `local_temperature` | Measured or entered weather | No |
| `agni_estimate` | Agni estimate from logged signs (#368) | Yes |
| `state_estimate` | State estimation (stage 3) | No |
| `eating_history` | Past food entries | Yes |
| `bowel_history`, `bowel_log` | Bowel entries | Yes |
| `exercise_log`, `sleep_log` | Exercise and sleep entries | Yes |

## Checks on sittings (`guna_engine.incompatibility`, #139)

`check_sittings(view)` computes the checks; `recompute(store)` stores them in
`sitting_results`, adding a version when a sitting changes and a withdrawn one when an edit
removes it. The analysis run (`analysis.run`) calls it when a food entry changed since the
last run, and otherwise once a local day, which picks up dish changes. Its report counts the
versions appended as `sittings`.

Attenuators are context and never change a verdict. Three can be read today:
`strong_digestion` (the agni estimate's `strong` flag at the sitting's start: `present` when
true, `absent` when false, `unknown` when the estimate is unknown or mixed), `small_quantity`
(every entry's portion is small) and `habituation` (Ca. Sū. 26.106). Habituation is
`present` when every item of some conflicting pair is an established habit at the sitting's
start (`guna_engine.habituation`), `absent` when every conflicting item's habit is known and
none is established, and `unknown` otherwise. Dishes, names outside the catalogue and tags
picked for a whole entry name no catalogue item, so they stay `unknown`.

Choices that are ours:

- **Sitting.** Entries whose midpoints are within 45 minutes of the one before
  (`SITTING_WINDOW`), so grouping chains.
- **Order unknown.** Entry-level tags don't say which of several items they belong to, and
  overlapping part-of-day entries don't say which came first: an "after" pair that depends
  on either is `unknown` (`meal_sequence`).
- **Described items.** A catalogue item is fully described even when it carries no pair
  tags (rice carries none). A name the catalogue doesn't know is undescribed unless its dish
  declares tags or the entry's own picks cover it, so its pairs are `unknown`.
- **Processing pairs** (heated honey) need both tags on the same item. `heated` and
  `chilled` come from the entry's fields, so they apply to every item of that entry.
- **Unrecorded temperature or processing** leaves `heated` or `chilled` possible, so a pair
  that turns on it is `unknown`.
- **Kinds from pairs.** `viruddha_regimen` reads cold after ghee; `viruddha_prohibition`
  reads the other "after" pairs of kind `order`.
- **`viruddha_order`** reads hunger and digestion from the sitting's first entry, and is
  never `clear`, because urination is not logged.
- **`viruddha_rules`** is always `unknown`. Eating out or with people is neither a conflict nor
  a sign that the rules of eating were kept, and nothing he logs shows how he ate.
- **`viruddha_digestion`** (reading is ours) compares the sitting with
  `agni_estimate(view, first entry's start)`. The meal is heavy when any entry's portion is
  `large` or `overfull`, or an eaten catalogue item (dish ingredients included) has
  `heavy` on the `heavy_light` axis of its guna profile. `conflict`: heavy and agni is
  `manda` or `vishama`. `clear`: agni is `sama`, `tikshna`, `manda` or `vishama`, no
  conflict, every entry has a portion and every item resolved. Otherwise `unknown`, listing
  `agni_estimate` (label unknown or mixed), `food.portion` and/or `item_properties`.
- A kind with every input but no check yet reports `kind_check` as missing.

## What the rules don't cover

- **Combination exceptions.** Ca. Vi. 1.10–11 says some combinations don't follow their parts
  but names none, so no `combination_exception` rule exists. Learned pair effects (#117) carry
  the principle.
- **Named pairs without a usable tag** (rare greens, game birds, archaic preparations) are
  listed in the file's `source` text, to be added with a tag when needed.
- **Taste exceptions**: foods whose taste doesn't act as the mapping says (for example sweet
  foods that don't raise kapha) are not encoded yet.
