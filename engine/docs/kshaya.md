# Kṣaya: doṣas running low

`guna_engine.kshaya.kshaya_reading(view, at)` and `state.kshaya` return a read-only
estimate (ADR-013 §3). Caraka describes the normal functions of the doṣas and
suggests that a decrease may show as loss of a function or a rise in an opposing
doṣa's function (Ca. Sū. 18.49–52, also 17.62). The mappings and thresholds in
`kshaya.json` are ours: hypotheses to test, not diagnoses or treatment advice.

The reading uses confirmed, non-retracted, non-back-filled entries whose start is
in `[at − 7 days, at)`, excluding `day_span` entries. Use an offset-aware `at`;
the bridge defaults to now. Average only the entries that log the given field,
then transform the mean and clip the piece to 0–1. The agni piece uses the
existing agni estimator over the same eligible entries.

| Doṣa | Piece ID | Reading |
| --- | --- | --- |
| vāta | `utsaha` | Energy `e`: `(-e - 1) / 2` when `e <= -2`, else 0 |
| vāta | `cheshta` | Slow start / 3 |
| vāta | `gaurava` | Heaviness / 3 (kapha's opposing rise) |
| pitta | `pakti` | Agni: 1 for `manda`; 0 for `sama`, `tikshna` or `vishama`; otherwise unknown |
| pitta | `kshut` | 1 − appetite |
| pitta | `ushma` | Thermal `t`: `-t / 3` when `t <= -1`, else 0 |
| pitta | `medha` | Fog / 3 |
| kapha | `sneha` | Dryness / 3 |
| kapha | `bala` | Weakness / 3 |
| kapha | `kshama` | Irritation / 3 |
| kapha | `alobha` | Wanting / 3 |

Each score is the mean of its known pieces, or `null` if none are known. With at
least two known pieces, a score of 0.4 or more reads `low`, and one below 0.2
reads `not_low`. Otherwise the sign-based reading is `unknown`. A doṣa listed
in the pack's `baseline.low_doshas` reads `low` with basis `baseline` unless the
signs read `not_low`. The baseline never changes the score or fills missing pieces.

Each missing piece is named in `input_report.missing` as `kind.field` (including
`agni.label`), with reason `not_logged`. Known direct fields are listed as used,
with coverage measured in 24-hour blocks from the start of the window. If the
agni label yields a known piece, the report includes its underlying used inputs.
If a doṣa reads low only because of the baseline, the report lists `pack.baseline`
as used. Report confidence is the fraction of known pieces, not a probability of
being low. Report basis is `data` if any doṣa has a score and `prior` otherwise.
A logged zero is evidence; a missing value is not (ADR-003).

## Forecasts

The portfolio method `kshaya` (`analysis/methods/kshaya.py`) scores the reading by its forecasts (ADR-013 §6). It forecasts `signs.vata.next_day`, `signs.pitta.next_day` and `signs.kapha.next_day`, starting from climatology's forecast; when that is the prior it comes back as is. When the target's doṣa reads `low` (from signs or the baseline), `mu` moves by `forecast_shift.low` (−0.3, ours), clipped to the range, with basis `data`. Otherwise climatology's forecast comes back under the method's name with basis `prior`. The input report merges climatology's with the reading's.
