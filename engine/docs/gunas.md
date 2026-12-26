# The guṇa reading

`guna_engine.gunas` ([ADR-012](../../docs/adr/012-mind-gunas-and-dosha-channels.md) §3-4; bridge op `state.gunas`).

`guna_reading(view, at)` reads the 24 hours before `at` and scores rajas and tamas (the mind's doṣas, Ca. Sū. 1.57; A.H. Sū. 1.21) and the vāta, pitta and kapha channels they show through. Which field stands for which sign, and every threshold, is ours (`thresholds_mapping: "ours"`); the numbers are in `data/mahagunas.json` under `thresholds`. It never builds a menu or changes a gate.

## Window

Confirmed, non-retracted entries that are not `day_span` and not back-filled, with `occurred_start` in `[at - 24 h, at)`. For each field the latest value in the window is used (latest `occurred_start`, then entry id).

## Pieces

Each piece is 0 to 1; a piece is unknown (`value: null`, `known: false`) when its field is not logged.

- Rajas: `mind.wanting` / 3; `mind.irritation` / 3; `mind.racing` / 3 only when `racing_object` is `about_something`.
- Tamas: `mind.inertia` / 3; `low_signs.fog` / 3; `low_signs.slow_start` / 3.
- Vāta: `body_signs.dryness` / 3; `-thermal` / 3 when thermal is -1 or lower (else 0 when thermal is known); 1 if any bowel entry has Bristol 2 or lower, or `gas: true` (otherwise 0 if either field was logged); 1 if a sleep has 2 or more awakenings (`awakenings`, else the count of `wake_bouts`; else 0 when a sleep has a count); `racing` / 3 when `racing_object` is `about_nothing`.
- Pitta: `thermal` / 3 when thermal is 1 or higher (else 0 when known); `body_signs.thirst` / 3; 1 if a bowel entry has Bristol 6 or higher (otherwise 0 if Bristol was logged).
- Kapha: `body_signs.heaviness` / 3; `low_signs.slow_start` / 3.

A score is the mean of its known pieces, or `null` with none, never 0.

## Label

Bristol and gas each count once when logged anywhere in the window, even on separate entries. An explicit `gas: false` counts. An attempt alone contributes neither field.

In this order:

1. Fewer than 2 known fields (a field two pieces share, such as `slow_start`, counts once; `racing` and its `racing_object` are two) gives `unknown`.
2. `racing_object` is `about_nothing` and `racing` is 2 or more: `vata` if the vāta score from the body pieces (not counting `racing`) is 0.33 or more, else `mixed`.
3. Rajas 0.4 or more and not below tamas: `rajas`.
4. Tamas 0.4 or more: `kapha` if kapha is 0.33 or more, else `tamas`.
5. Rajas and tamas both known and both below 0.2: `sattva` (`mind.sattva_balanced: true`).
6. Pitta 0.5 or more and above vāta and kapha (a channel with no score does not block): `pitta`.
7. Else `mixed`.

`candidates` are the channels scoring 0.33 or more, highest first; ties go vāta, pitta, kapha.

## Input report

`used` lists each kind that gave a known piece; `missing` lists each unknown field not logged as `{signal: "<kind>.<field>", reason: "not_logged", unknown_hours: 0}`; `confidence` is known pieces over all 16; `basis` is `data` unless the label is `unknown`, then `prior`.

## Forecasts

Two portfolio methods (`analysis/methods/gunas.py`) turn the competing readings into forecasts, so the ledger scores them side by side (ADR-012 §7). Both start from climatology's forecast; when that is the prior it comes back as is. The shifts are ours, in `forecast_shift` of `data/mahagunas.json`. `mu` is clipped to the target's range and `sigma` is kept. The input report merges climatology's with the reading's.

- `gunas` forecasts `mood.next_day`, `energy.next_day`, `signs.vata.next_day` and `signs.pitta.next_day` from the guṇa reading at the origin:
  - energy: rajas +0.3, tamas −0.3, any other label +0; mood +0 (kept so the ledger scores it);
  - vāta and pitta signs: +0.5 × (channel score − 0.33) when that channel is known, else +0;
  - an `unknown` reading gives climatology's forecast with basis `prior`.
- `high_pitta` forecasts the vāta and pitta signs from `state_now`'s band: `high` or `rising` moves pitta +0.3 and vāta +0; any other band gives climatology's forecast with basis `prior`.
