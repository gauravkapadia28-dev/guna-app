# ADR-013: Kṣaya: a doṣa running low, and warnings when a measure lowers it further

- Status: accepted
- Date: 2026-12-14
- Issues: #364
- Amends: `engine/docs/residual.md` (a new warning), option-set building (held-back measures), ADR-011 §3 (the `baseline` pack section gains low doṣas)

## Context

The texts read each doṣa as increased (vṛddhi) or decreased (kṣaya), and give signs for both (A.H. Sū. 11, cross-checked against Caraka Sū. 17 and 18). The app reads only one direction. The residual check warns when something done raises a doṣa with nothing to lower it. It never warns when a measure lowers a doṣa that is already low. A known, lasting deficiency of one doṣa (held in the personal pack, never in the repo) is therefore open to the measures that lower it, such as dry powder massage, vigorous exercise and light food, with nothing flagging it.

## Decisions

### 1. Data: `data/classical/kshaya.json`

The kṣaya signs of each doṣa, as the texts give them, each with text, verse and `checked_against`:
- vāta low: weariness of the body, less speech and movement, dulled awareness, with signs of kapha rising;
- pitta low: weak digestion, cold, loss of lustre;
- kapha low: giddiness, a feeling of emptiness in kapha's seats, palpitations, loose joints.

The verse numbers are set in the data issue after checking. A sign not found at the verse is not marked classical. Each link from a sign to an app field is `mapping: ours`.

### 2. New optional fields

`body_signs` gains `dizziness` (0–3) and `palpitations` (0–3), manual only, never prompted (hard rule 3).

### 3. The reading: `kshaya.kshaya_reading(view, at)`

It reads the 7 days before `at`, the same window as agni: a doṣa runs low over days, not hours. All thresholds are ours. Each piece is 0–1 and unknown when its field isn't logged:

| Doṣa | Pieces |
| --- | --- |
| vāta | `mood_moment.energy` ≤ −2 → (−energy − 1) ÷ 2; `low_signs.weakness` ÷ 3; `low_signs.fog` ÷ 3; `body_signs.heaviness` ÷ 3 (kapha rising alongside) |
| pitta | agni reads `manda` → 1 (other known labels → 0; ADR-011); `body_signs.appetite` → (1 − mean), clipped; `body_signs.thermal` ≤ −1 → −thermal ÷ 3 |
| kapha | `body_signs.dizziness` ÷ 3; `body_signs.palpitations` ÷ 3; `body_signs.dryness` ÷ 3 |

For each doṣa: the score is the mean of its known pieces. The label is:
- `low` when the score ≥ 0.4 with ≥ 2 known pieces;
- `not_low` when the score < 0.2 with ≥ 2 known pieces;
- `unknown` otherwise.

**The personal baseline.** The pack's `baseline` section (ADR-011 §3) gains an item `low_doshas` (`{"doshas": ["kapha"]}`, synthetic here). A doṣa listed there reads `low`, with basis `baseline`, unless its signs say `not_low`. Warning on a stored belief is the cautious direction: it narrows what is offered and never loosens a gate (ADR-003). The input report says the reading rests on the baseline.

### 4. Warnings

`residual.check` gains warning kind `lowers_low`. A measure done in the last 24 hours that lowers a doṣa read as `low` gives: "<measure>: done. It lowers <doṣa>, which reads as low (kṣaya)." The warning names the reading's basis (signs or baseline) and its evidence count. It sits beside the existing `uncompensated` warning, with the same fields.

### 5. Menus: held back, not hidden

While a doṣa reads `low`:
- the option-set builder leaves out measures that lower it, and lists them in the menu's report as `held_back: [{id, dosha, reason: "kshaya"}]`;
- a measure in a running randomised comparison stays on its schedule (the comparison's integrity comes first, ADR-004), and the day's menu carries the `lowers_low` warning;
- gates are unchanged.

### 6. Learning

A portfolio method `kshaya` forecasts `signs.<doṣa>.next_day` for each doṣa:
- a doṣa read `low` shifts the climatology mean by −0.3;
- `not_low` and `unknown` give climatology with basis `prior`;
- the shift is ours and lives in `kshaya.json`.

The ledger scores it like the agni and guṇa methods (ADR-006).

### 7. The app

The state card shows "Kapha reads as low (signs: 3)" or "Kapha reads as low (from your baseline)" for each doṣa read low, with the evidence behind it. Nothing shows for `unknown`.

## Consequences

- Measures that lower a doṣa read as low leave menus while it reads low, with the reason shown, and a done one is flagged.
- The baseline makes this work from day one for a known deficiency, and his logged signs can override it.

## Rejected

- **Penalising instead of holding back.** A smaller weight would still offer a measure that pushes a low doṣa lower. Holding it back is simpler and safer, and the report keeps it visible.
- **Reading kṣaya from the doṣa load model alone.** The load model counts pushes, not the body's state. The texts read kṣaya from signs.
