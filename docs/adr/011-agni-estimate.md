# ADR-011: The agni estimate

- Status: accepted
- Date: 2026-12-14
- Issues: #362
- Amends: `engine/docs/rules.md` (input `agni_estimate` becomes available), ADR-004 §3 (a new method in the portfolio)

## Context

Two incompatibility checks need the state of digestion and can never fire without it:

- the `viruddha_digestion` kind (Ca. Sū. 26.86–87, 26.90): a heavy meal against weak digestion;
- the `strong_digestion` attenuator (Ca. Sū. 26.106).

`rules.md` lists `agni_estimate` as a stage-3 input, but stage 3 never built it. The texts name four states of agni. Vāgbhaṭa ties them to the doṣas (A.H. Sū. 1.8): viṣama (irregular) with vāta, tīkṣṇa (sharp) with pitta, manda (slow) with kapha, sama (balanced) when the three are even. Caraka gives the same four and how each behaves (Ca. Vi. 6.12): tīkṣṇa copes even with irregular eating, manda is upset by small irregularities, viṣama digests well at times and badly at others, sama digests properly when the regimen is proper.

The app already logs most of what these descriptions need: hunger before a meal, whether the last meal was digested, the time since the last meal, how he felt after a meal, the bowel log and body signs.

## Decisions

### 1. A reading, like two-lows

`agni.agni_estimate(view, at)` reads the signs logged in the 7 local days before `at` and returns one of `sama`, `tikshna`, `manda`, `vishama`, `mixed` or `unknown`, with a score per deviant state, the signs it used and an input report (ADR-003). The texts give the four states and their doṣa links (`mapping: classical`). Which logged field stands for which sign, every window and every threshold are ours (`mapping: ours`): priors to test (hard rule 6). The signs, their weights and the thresholds live in `data/classical/agni.json`, not in code.

Seven days, not one: agni is read from a pattern over several meals. One heavy dinner says little.

### 2. Signs

Each sign gives evidence from 0 to 1 toward one or two deviant states. Sama has no signs of its own: it is the reading when enough signs are known and none points anywhere.

| Sign | From | Evidence | Needs |
| --- | --- | --- | --- |
| `hunger_high` | mean `food.hunger_before` | tīkṣṇa: (mean − 2) clipped to 0–1 | 3 meals |
| `hunger_low` | mean `food.hunger_before` | manda: (1 − mean) clipped to 0–1 | 3 meals |
| `hunger_swings` | SD of `food.hunger_before` | viṣama: SD ÷ 1.5, clipped | 4 meals |
| `not_digested` | share of `not_yet` among `yes`/`not_yet` in `food.previous_digested` | manda: the share | 3 answers |
| `quick_hunger` | share of meals with `since_last_meal` under 3 h and `hunger_before` ≥ 2, among meals with both | tīkṣṇa: the share | 3 meals |
| `heavy_after` | share of `food_after` ratings with `heavy` or `sleepy` | manda: the share | 3 ratings |
| `bloated_after` | share of `food_after` ratings with `bloated` | viṣama: the share | 3 ratings |
| `hard_or_gas` | share of bowel entries with Bristol ≤ 2, `strain` or `gas` | viṣama: the share | 3 entries |
| `loose` | share of bowel entries with Bristol ≥ 6 | tīkṣṇa: the share | 3 entries |
| `appetite` | mean `body_signs.appetite` | tīkṣṇa: (mean − 2) clipped; manda: (1 − mean) clipped | 3 entries |
| `bloating` | mean `body_signs.bloating` | viṣama: mean ÷ 3 | 3 entries |

A sign without enough entries is unknown and is listed as missing. It never counts as 0.

### 3. From signs to a reading

- The score of a deviant state is the weighted mean of the evidence from its known signs. All weights are 1 in the data file, so later fits can change them without a code change.
- **The personal default.** His usual agni state, if the personal pack gives one, joins as one more piece of evidence for that state, with weight 0.5. It never counts toward the known-sign minimum. It lives in a new pack section `baseline` (`{"agni": "manda"}`), imported on the phone like the other sections, never in the repo (hard rule 2).
- **Label.**
  - Fewer than 3 known signs → `unknown`.
  - Otherwise, the top deviant score ≥ 0.4 and ahead of the next by ≥ 0.15 → that state.
  - Every deviant score < 0.2 → `sama`.
  - Anything else → `mixed`.
- **Strength.** `strong` is `true` for sama and tīkṣṇa, `false` for manda and viṣama, `null` for mixed and unknown (ours: Ca. Sū. 26.106 speaks of strong digestion without naming the states).

### 4. Rules that use it

- **`viruddha_digestion`** (a check on a sitting): the estimate at the sitting's start.
  - The meal is heavy when any portion is `large` or `overfull`, or any eaten catalogue item has the `heavy` pole on the `heavy_light` axis.
  - `conflict`: a heavy meal while the estimate is manda or viṣama.
  - `clear`: the estimate is known (not `unknown` or `mixed`) and there is no conflict, with every portion recorded and every item resolved to the catalogue.
  - `unknown` otherwise, listing what was missing.
- **`strong_digestion` attenuator:** `present` when `strong` is true, `absent` when false, `unknown` when null.
- `agni_estimate` leaves `UNSUPPLIED`. Missing data never loosens a gate: an unknown estimate gives `unknown`, never `clear`.

### 5. Learning: the reading is scored by its forecasts

A portfolio method `agni` (ADR-004 §3) forecasts two targets that already exist: `meal_after.heavy.next_day` and `bowel.next_day`. It starts from the target's 28-day history mean and SD, the same as the climatology baseline, and shifts the mean by the reading. The starting shifts are ours, set in `agni.json`, and the fits can learn them later (ADR-006):

| Reading | `meal_after.heavy` | `bowel` (Bristol) |
| --- | --- | --- |
| manda | +0.15 | +0 |
| tīkṣṇa | −0.10 | +0.7 |
| viṣama | +0.05 | −0.3, SD × 1.3 |
| sama | −0.05 | +0 |
| mixed, unknown | +0 (basis `prior`) | +0 (basis `prior`) |

The ledger scores it against the baselines like any other method. If it never beats climatology, the reading earns no trust, and the app shows that evidence count (hard rule 6).

### 6. What the app shows

The bridge op `state.agni` returns the reading. The state card shows one line ("Digestion reads as slow (7 days, 9 signs)") with the input report behind it, never as a verdict. Logging stays as it is: the signs come from fields he already fills in when he chooses to. No prompts (hard rule 3).

## Consequences

- `viruddha_digestion` and the strong-digestion attenuator can fire for the first time. Both still say `unknown` when the logs are thin.
- A new pack section: `pack.py` learns `baseline`. The import keeps its existing guard rails.
- One more method in the portfolio, scored with no special treatment.

## Rejected

- **A single "agni strength" number.** The texts describe four distinct patterns, and viṣama is irregular, not weak. One axis would erase the state that matters most for vāta.
- **Reading agni from one meal.** Too noisy, and the texts describe a person's tendency over many meals.
- **Defaulting to his usual state when signs are missing.** That would let a stored belief stand in for data and could flip a check to `clear` (ADR-003). The default only weighs in alongside logged signs.
