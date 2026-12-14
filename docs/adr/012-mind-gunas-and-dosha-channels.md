# ADR-012: The mind's doṣas (rajas, tamas) and the body doṣa they show through

- Status: accepted
- Date: 2026-12-14
- Issues: #361
- Amends: `engine/docs/state.md` (`state_now` carries a guṇa reading), the measures catalogue (`offered_in` gains a channel route), ADR-006 (a new competing reading)

## Context

The texts read the mind at two levels. Rajas and tamas are the mind's own doṣas, and sattva is the balanced mind (Ca. Sū. 1.57; A.H. Sū. 1.21). Body doṣas show through the mind as well. The app has no mind-level reading. It also hard-codes one body-level reading the texts don't make: highs are pitta (`data/measures.json`: "The classical use is for Pitta (rising, high)"). So vāta measures such as oil massage and head and foot oil are never offered in a high, even when the signs point at vāta.

This ADR adds a guṇa reading, makes the body doṣa of a state a set of competing candidates, and lets his logs score them.

## Decisions

### 1. Data: `data/classical/mahagunas.json`

The three guṇas of the mind, each with:
- its qualities and signs as the texts give them, with text and verse;
- the mental constitution types (Ca. Śā. 4.36–40: seven sāttvika, six rājasa, three tāmasa), as reference only; the app does not type him.

Every link from a text sign to an app field is `mapping: ours`. A verse not yet checked is marked `checked_against: null`, and the data PR does not merge until each is checked.

### 2. New optional sign fields (manual only)

The `mind` kind gains optional fields. They are logged only when he chooses, with no prompts (hard rule 3):

| Field | Type | Meaning |
| --- | --- | --- |
| `racing` | int 0–3 | How fast the mind is running |
| `racing_object` | enum `about_something`, `about_nothing`, `unsure` | Whether it is running *at* something (wanting, comparing, irritated by someone) |
| `wanting` | int 0–3 | Wanting more, comparing, restless pursuit |
| `irritation` | int 0–3 | Irritated or angry at something |
| `inertia` | int 0–3 | Can't get going; dull, unwilling |

Existing entries stay valid and keep their meaning (ADR-003).

### 3. The reading: `gunas.guna_reading(view, at)`

It reads the 24 hours before `at`, because the mind moves faster than agni. All thresholds are ours.

- **Rajas evidence:** mean of `wanting` ÷ 3, `irritation` ÷ 3, and `racing` ÷ 3 when `racing_object` is `about_something`.
- **Tamas evidence:** `inertia` ÷ 3, `low_signs.fog` ÷ 3, `low_signs.slow_start` ÷ 3. Tamas counts only when heavy body signs are low (§4).
- **Body-channel evidence**, from the same window:
  - vāta: `body_signs.dryness` ÷ 3; cold (`thermal` ≤ −1 → (−thermal) ÷ 3); a bowel entry with Bristol ≤ 2 or `gas`; a sleep with `awakenings` ≥ 2 (or 2+ `wake_bouts`); `racing` ÷ 3 when `racing_object` is `about_nothing`;
  - pitta: `thermal` ≥ 1 → thermal ÷ 3; `body_signs.thirst` ÷ 3; Bristol ≥ 6;
  - kapha: `body_signs.heaviness` ÷ 3; `low_signs.slow_start` ÷ 3; oversleeping (the two-lows sign).
- A score is the mean of its known pieces. With no known pieces it is `null`, never 0.

### 4. Telling the levels apart (ours)

The rules from #361, written so they can be tested:

- A racing mind *with* an object reads as **rajas**.
- A racing mind *without* an object, with vāta body signs (vāta score ≥ 0.33), reads as **vāta**. Without vāta signs it stays rajas-leaning and the label is `mixed`.
- Inertia with heavy body signs (kapha score ≥ 0.33) reads as **kapha**; without them, as **tamas**.
- Sattva (balanced): rajas and tamas both known and both < 0.2.

The output is `{label, mind: {rajas, tamas, sattva_balanced}, channels: {vata, pitta, kapha}, candidates, input_report}`.
- `label` is one of `rajas`, `tamas`, `vata`, `pitta`, `kapha`, `sattva`, `mixed` or `unknown`.
- `candidates` lists the body doṣas whose channel score is ≥ 0.33, highest first.
- With fewer than 2 known pieces in total, the label is `unknown`.

### 5. State: no fixed high = pitta

- `state_now` gains `guna` (the reading's JSON). Its input report merges into the state's.
- For the `high` and `rising` bands, the candidate body doṣas are **vāta and pitta**, both on the table. `candidates` from the reading orders them, and a channel with no evidence stays a candidate.
- The `low` band keeps two-lows and adds the guṇa reading beside it.
- `measures.json` keeps the classical text in each note but marks the high → pitta link `mapping: ours`, with vāta as the competing reading.

### 6. Measures: a channel route into `offered_in`

A measure can list `offered_via_channel: {"vata": ["rising", "high"]}`.

`measures.offerable(measure, state, channels=None)` is true when:
- `state` is in `offered_in` (as today), or
- `state` is listed under a channel in `offered_via_channel`, and that channel is in the reading's `candidates`.

The gate is never changed by this (hard rule 5): a G1 measure keeps its 7-day watch, and G2 and G3 are never offered. Abhyanga and head and foot oil get `{"vata": ["rising", "high"]}`.

Guṇa-action properties, only where a source supports one:
- sattvāvajaya (Ca. Sū. 11.54);
- replacing an emotion with its opposite (Ca. Ci. 9, verse to check);
- waiting before acting;
- chanting;
- pacing set from outside, which builds tamas (ours).

These become `properties.guna_action: {"rajas": "decrease" | "increase", "tamas": ...}` with sources. They are informational now; learning can use them later.

### 7. Learning: competing readings, scored

ADR-006 judges a reading by its forecasts. Two portfolio methods enter (ADR-004 §3), both starting from climatology:

- **`gunas`** forecasts:
  - `mood.next_day` and `energy.next_day`: rajas → energy +0.3; tamas → energy −0.3; sattva and the rest → +0;
  - `signs.vata.next_day` and `signs.pitta.next_day`: +0.5 × (that channel's score − 0.33) when the channel score is known.
- **`high_pitta`**, the reading the app hard-coded until now: on days whose state band is `high` or `rising`, `signs.pitta.next_day` +0.3 and `signs.vata.next_day` +0; otherwise climatology.

All shifts are ours and live in the data file. The ledger scores both against the baselines and each other. Whichever forecasts the logged signs better earns the weight, and the app shows the evidence counts (hard rule 6).

## Consequences

- Vāta measures can be offered in highs when the signs support it, and only then.
- Nothing is offered on mind signs alone: missing signs give `unknown`, and that never widens what is offered or loosens a gate (ADR-003).
- Five new optional fields on `mind`. The app form shows them like the other fields.

## Rejected

- **Typing him as sāttvika, rājasa or tāmasa.** The texts describe constitution types, but a fixed type would freeze a reading his logs should test, and the label would add nothing a forecast can check.
- **Inferring rajas or tamas from phone signals.** Too far from the texts' signs. The guṇa layer reads only what he logs.
- **Dropping pitta for highs.** The point is to compete the readings, not to replace one fixed choice with another.
