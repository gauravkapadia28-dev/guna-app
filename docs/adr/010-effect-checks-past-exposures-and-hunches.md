# ADR-010: Effect checks, the past-exposure view, and hunches scored against the engine

- Status: accepted
- Date: 2026-12-14
- Issues: #305 (effect checks), #306 (past-exposure view), #308 (hunches)
- Amends: ADR-006 §1 (a new family of sign targets), §3 (a felt fade time), §7 (hunches beside the methods)

## Context

Three things he asked for (approved 13 Dec 2026) share one principle. What he reports about himself is data to be scored, never ground truth and never a trigger for prompts:

- **Effect checks** (#305): how strongly he feels a substance or measure some time after taking it, on two scales, mind and body. Repeated checks show onset and fade.
- **Past-exposure view** (#306): "this used to work differently". Earlier exposures to the same item at a similar amount, with what followed each one and the context at the time.
- **Hunches** (#308): a dated guess ("a low may be starting"), with how sure he is, scored later beside the engine's own forecasts.

## Decisions

### 1. `effect_check`: a new kind

| Field | Type | Notes |
| --- | --- | --- |
| `exposure` | `entry_ref`, required | The entry it rates. The kinds allowed are `substance`, `measure_log` (done), `food`, `exercise` and `medicine_dose`, declared on the field as `ref_kinds`. The store refuses any other kind, and a reference to a retracted entry. |
| `mind` | int 0–3, optional | Mood lift, clarity, altered thinking. 0 is "not at all". |
| `body` | int 0–3, optional | Body and coordination. |
| `wearing_off` | bool, optional | He feels it fading. |

- `min_fields` is 2: the reference plus at least one rating. A missing scale is unknown, never 0 (ADR-003).
- Its `occurred_at` is when he felt it, normally "now". **Elapsed time** is its occurred time minus the exposure's occurred start. It is known only when both have precision `exact` or `within_30min`. With a coarser time, the check is kept and shown, but anything timed skips it with reason `coarse_time`.
- **Entry paths, his only:**
  - a "How strongly now?" button on an exposure's detail screen;
  - "Effect check" in the add list, which first picks one of the exposures logged in the last 24 hours, newest first. "The most recent exposure of a chosen item" resolves to an entry id at that moment.

  No timed follow-ups, ever (hard rule 3).
- A new field spec key, `ref_kinds`, is read by the store's `entry_ref` check. Existing `entry_ref` fields without it keep accepting any kind.

### 2. Effect checks in learning: a sign judged by forecasts

- **New targets** in the ADR-004 §3 roster: `effect.mind.at_check` and `effect.body.at_check`. Each is a Gaussian on 0–3, made for each effect check with a known elapsed time. The forecast's origin is the exposure time, so a method forecasts the felt level at the check's elapsed time from what was known when he took it.
- **Methods:**
  - the baseline: the mean of his earlier checks for the same item in the same elapsed band (0–1 h, 1–3 h, 3–8 h, over 8 h), else the scale midpoint as a prior;
  - the **felt-fade model**: `level(t) = a × exp(-(t - 30 min) / τ_felt)` for t ≥ 30 min, with `level = a × t / 30 min` before that (ours).

  Both are scored with the proper scores and rotated like any method. A good score for the fade model is what lets its fitted values be shown as learned.
- **Felt fade time** `τ_felt.<item>.<mind|body>`: a parameter in `parameter_fits`, fitted on the ADR-006 §3 grid. Its prior is the item's fade-class prior (ADR-005 §5); `a` has the prior Normal(1.5, 0.75) on 0–3.
  - It is released only when the item has at least 10 checks with known elapsed times spread over at least 3 exposures. Until then it stays at the prior with `basis: "prior"`.
  - It is a separate parameter from the ledger's `τ` (which later signs judge). The app shows both: "felt fade: learned from 14 checks" and "effect on signs: default, not yet learned". Neither is called classical.
  - Washout proposals (ADR-006 §6) keep reading the ledger's `τ` only.
- **Exposures (ADR-006 §5):** an effect check never changes an exposure's dose. A `measure_log` from an offered set that he partly followed is rated like any other exposure. The set's other members, done that day, are covariates of the felt-fade model as they are of the effect models.
- **Medicines:** checks on a `medicine_dose` are recorded and shown, and they feed the medicine curve's covariates (hard rule 5). No output of any model about them is an action on a medicine.

### 3. Past-exposure view (#306)

Engine op `exposures.similar {entry_id, limit?}` (`limit` 1–50, default 20). It is read-only and returns no menus, scores or recommendations about substances (hard rule 5, G3).

- **Same item:**
  - `substance`: same `substance` value, and for `other`, the same `unit` text (case-folded);
  - `food`: an item string in common (case-folded, trimmed);
  - `measure_log`: same `measure_id`, status `done`;
  - `exercise`: same `type`.
- **Similar amount:**
  - alcohol: grams of ethanol from the strength fields of #299 (`volume_ml × abv / 100 × 0.789`), within ±25%;
  - everything else: the same unit and an amount within ±25%.

  When either side's amount is unknown, the row is still listed, with `amount_match: "unknown"`. It is never dropped silently and never counted as a match.
- **Per earlier exposure, newest first:**
  - when it happened, the amount, and `amount_match`;
  - `stomach` as logged, or as inferred by #300, or unknown;
  - the phase rating nearest before it within 3 days, else unknown;
  - the medicine levels from the profile curves at that time (on the phone only);
  - days since the previous logged use of the same item. Before the first logged one it is `unknown`, never "first time";
  - the effect checks that rated it;
  - signs logged in the following 48 hours: `body_signs`, `mood_moment`, `low_signs`, and that night's sleep;
  - an input report per row listing what was unknown.
- **The current exposure's context** is shown in the same shape at the top, so he can compare the two directly.
- The app opens it from an exposure's detail screen: "Earlier times like this".

### 4. Hunches (#308)

**Kind `hunch`:**

| Field | Type | Notes |
| --- | --- | --- |
| `target` | enum: `phase_turn_down`, `phase_turn_up`, `other_sign` | What he expects. |
| `confidence` | int 0–100, required | How sure he is that it happens by `check_by`. |
| `check_by` | `date` (new field type: `YYYY-MM-DD`), required | 1 to 60 days after the hunch's occurred day. |
| `text` | string, optional | His words. |

**Kind `hunch_outcome`:** `hunch` (`entry_ref` with `ref_kinds: ["hunch"]`) and `happened` (bool). It is used only for `other_sign` hunches, which the engine can't judge.

**Outcome rules (ours):**

- `phase_turn_down`: within the window, from the hunch's occurred time to the end of `check_by`, either a phase rating is at least 1 step below the last rating before the hunch, or `change_points(series="phase")` places a downward change in the window. `phase_turn_up` is the mirror.
- With no phase rating in the window and no change point, the outcome is **unknown** and the hunch stays unscored (ADR-003). It is never counted as "didn't happen".
- `other_sign` is scored only from his `hunch_outcome`. Without one, it is unscored.

**Scoring:**

- Brier and log scores of `p = confidence / 100`, made once `check_by` has passed, or as soon as the outcome is known to be "happened".
- The score uses the hunch's latest version whose `logged_at` is before the outcome time. For "didn't happen", that is the end of `check_by`. Edits made after that are kept (hard rule 4) but never rescore it.
- Scores are recomputed from entries on read. They are not stored, so edits to the past flow through.

**Beside the engine:**

- For each scored phase hunch, the engine scores two references on the same window:
  - climatology: the share of his past windows of the same length that held such a turn, from data before the hunch;
  - when the `phase.next_day` method family has forecasts covering the window, the active ensemble's probability of the turn.
- The results screen shows his Brier score, climatology's and the ensemble's, rolling over the last 10 scored hunches and over all of them, with calibration in bands of 0–20, 20–40, ... 80–100.

**What appears when:** nothing notifies him when `check_by` arrives. The result just appears on the screen (hard rule 3). Hunches are also claims in the spirit of ADR-006 §7: they get a "your hunches" row on the claims screen, with the same evidence states.

## Consequences

Build issues:

1. engine: field spec `ref_kinds` and the store check; field type `date`;
2. engine: the `effect_check` kind and validation;
3. app: the "How strongly now?" button and the effect-check form;
4. engine: effect-check targets, the baseline and felt-fade methods, and the `τ_felt` fit (§2);
5. engine: the `exposures.similar` op (§3), after #299 and #300;
6. app: the "Earlier times like this" screen;
7. engine: the `hunch` and `hunch_outcome` kinds, outcome rules, scoring and the references (§4);
8. app: the hunch form and the hunch results screen.

Issue 4 touches learning, so it gets Opus review.

## Rejected

- **Effect checks as ground truth for fade times.** Felt intensity is one sign among others. The ledger's `τ` stays judged by later signs.
- **Timed "how do you feel now?" prompts.** They break hard rule 3.
- **Storing hunch scores.** They are derived. Storing them would need staleness handling, while recomputing on read is cheap.
