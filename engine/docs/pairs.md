# Learned pair effects

`analysis/pairs.py` asks where two things together act differently from their sum
(ADR-006 §4). Everything here is ours, not classical; the classical rules are the priors on
trial. All estimates are tier C.

## Candidates and outcomes

| Candidate | Co-occurrence | Contrast | Outcome |
| --- | --- | --- | --- |
| `pair` rule or `taste_clash` | sitting with verdict `conflict` | verdict `clear` | after-meal heavy (logistic) |
| two food ids | same sitting | one without the other, or neither | after-meal heavy (logistic) |
| two measure ids | both done on one local day | logged `not_done` | each doṣa's sign target, next day (Gaussian) |

Learned candidates need `cooccur.MIN_CO` and `MIN_ALONE` (8 each). Dishes count as their
ingredients.

## Model

One model per pair and outcome: intercept (flat), the two main effects, the interaction, then
phase and the state on the offered set of the previous 24 hours.

- Interaction prior: `priors.LOGIT_INTERACTION_PRIOR`, or `priors.interaction_prior`.
- Other priors: `N(0, 1)` on the log-odds scale, or `N(0, (0.5 × SD)²)` for signs.
- No estimate before 8 co-occurrences with a known outcome, or with fewer than 10 units per
  free parameter (ADR-004 §4). Covariates are dropped, and listed, when the guard is tight.

## Missing data (ADR-003)

Unknown outcomes and `unknown` verdicts are left out and counted. A sitting with an untagged
item is `unknown` for a classical rule, never `clear`. A measure with no log on a day is
unknown, so a measure pair needs `not_done` logs for its contrast. A missing phase gets its
own flag column.

## Claims

`pair_claim_evidence` gives the monthly check (`monthly.md`, #173) each food pair claim's
evidence: it registers learned food pairs (no direction) and splits sittings at each claim's
registration. Each part carries a two-sided `p` from its 80% interval (`interval_p`), for the
check's BH step. `record_pair_claims` writes those versions on their own.
`pair` rules and taste clashes carry the direction "worsens". Measure pairs are reported by
`pair_effects` but not written as claims: one claim id has no single outcome among the three
sign targets. Nothing here warns anyone; severity pairs stay cautions, and learned warnings
are the monthly check's.
