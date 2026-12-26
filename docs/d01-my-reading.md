# D01 · What can I understand about myself right now?

**Owner direction.** When I open my reading, show me **my current state and why**. Then tell me how the **Charaka Samhita** might guide what I do **at this moment, for the rest of today and tomorrow**. Let me volunteer feedback that can improve the analysis. I can read the whole answer without filling anything in.

This order applies when I ask for a reading. It leaves the opening tab and [neutral day review](intelligence-and-day-review.md) open. The example, wording and survey below are proposals for [UI01 and I10](../TRACKER.md). No change to the app, inference rules or safety gates is approved here.

## A reading I can use

Fictional Tuesday, 15:20. The two suggestions assume today's menu includes both options. The questions below are the order of the answer.

### What does the analysis say about me right now?

> **Your latest phase rating is a step up from the last three days.** You rated today +1 at 15:10, after three days at 0. At 15:15 you also described your thoughts as moving fast (2 of 3).
>
> Guna calls the phase trend *rising*. I can’t tell which guṇa pattern fits those thoughts yet, what caused the change or whether it will last. One higher rating doesn’t establish a longer trend.

**Why?** Open the four ratings and the Mind entry, with their times and sources. The phase comparison uses the earlier three ratings. Thought speed contributes to a separate interpretation. A rising phase alone cannot identify a body doṣa. If the signals disagree, show the disagreement. Keep the person's account visible alongside Guna’s interpretation.

### What can I do?

| When | Guna’s application in this example | What the text contributes |
|---|---|---|
| **At this moment** | If the sound around you feels too loud, turn it down or move somewhere quieter. If it’s already quiet, leave it as it is. | The text describes very loud sounds as excessive use of hearing. [Sūtrasthāna 11.37](https://www.carakasamhitaonline.com/index.php?title=Tistraishaniya_Adhyaya) |
| **Today** | Before taking on another demanding task, notice whether you’re already at your limit. If so, pause there. | The text cautions against overloading the intellect and senses. [Sūtrasthāna 8.27](https://www.carakasamhitaonline.com/index.php?title=Indriyopakramaniya_Adhyaya) |
| **Tomorrow** | If tomorrow also feels busy, decide where you could pause before taking on more. If you feel settled, there’s no reason here to carry today’s plan forward. | This applies the same principle conditionally. The verse gives no next-day prediction. [Sūtrasthāna 8.27](https://www.carakasamhitaonline.com/index.php?title=Indriyopakramaniya_Adhyaya) |

**Why these options for me?** Both fit the menu rules across all five states. Fast thoughts make the question of overload worth considering. Guna has no evidence here that the room is loud, that overload caused the change or that either option has helped this person. Say so. When personal comparisons exist, show the relevant outcome, comparable cases, exceptions and exclusions. A contrary experience belongs beside the classical expectation.

## Optional survey

**One question I choose to open.** In Review, offer **Clarify an entry** when different answers could affect a named finding. Let me answer before seeing an interpretation, or come back from the reading. Show the observation and time alone while asking. No predicted answer, preselection, reminders, required sequence or penalty for skipping.

> **Mind · Tuesday 15:15**  
> At that moment, were your thoughts about anything in particular?  
> About something specific · Nothing in particular · Unsure  
> **Save answer** / **Skip**

On Save, update that same observation with a version check. Preserve its other fields, occurrence time and precision. Keep the new save time and previous version. If the record changed elsewhere, reopen it for review. After recalculation, show **what changed and why**, with a way to inspect or correct the answer.

| Choice in this example | What I should see |
|---|---|
| About something specific | “Your thoughts had a focus. Guna now leans toward **rajas** on that one report. Your phase trend is still rising.” |
| Nothing in particular | “The pattern is **mixed**. There aren’t enough body signs here to support a vāta reading.” |
| Unsure | “The pattern is still **unclear**.” Keep the explicit uncertainty. |
| Skip | Leave the record and analysis untouched. Keep the full reading available. |

Three different kinds of feedback have different uses.

* **What I experienced** can clarify an observation or correct a source. If I feel different now, record a new moment instead of revising the earlier one.
* **What happened afterwards** can help evaluate a forecast or personal comparison. Separate what I tried from what I felt later. A later change alone cannot establish what helped. Missing follow-up stays unknown.
* **Whether the answer was useful** can guide presentation. Agreement, a tap or a dismissal supplies no evidence about my state or whether a measure worked.

Keep feedback on the phone. Reuse supported fields first. I10 still needs to decide how to select questions, handle feedback after reveal and evaluate whether answers improve later readings. Do not count an answer influenced by the displayed result as independent validation of that result.

## How I recognise a useful answer

1. I can point to the observation behind the headline, its age, my comparison and what remains uncertain. With only watch data I can see what was measured. After a gap I can see the last supported finding and its date, or that none exists. Neither case invents how I feel now.
2. I can tell what Charaka says, what Guna adapted and what my own experience supports. I can choose one relevant step or see why none fits. A missing source, unmet condition or safety restriction cannot be filled with an invented recommendation.
3. Tomorrow’s plan has a condition that would change it. A forecast, when available, names its target, window and uncertainty separately. Tomorrow’s actual options depend on tomorrow’s evidence and safety checks.
4. I can skip every question. If I do answer, I can tell which conclusion changed, stayed the same or is still being recalculated. I can revisit an earlier prediction and see where it failed.

## Checks against the existing engine

* **Reproduced in memory.** Three previous daily phase ratings of 0, then +1 and a single `mind.racing=2` entry gave `rising` and `unknown`. Editing only `racing_object` gave the outcomes above. Each run kept one live Mind entry, the original as-of reading and the same frozen menu. The example used 3 March 2026 UTC, all ratings at 15:10 on their respective days, the menu at 15:20 (test seed 359) and the edit at 15:21. See [state](../engine/docs/state.md), [guṇa](../engine/docs/gunas.md) and [fields](../data/kinds/entry_kinds.json).
* **I04 / I10.** Phase can use a rating two local days old. Guṇa reads the latest value of each field separately over 24 hours. Check that speed and focus refer to the same moment before explaining them together. A fresh calculation can still contain an old observation.
* **I06 / I11.** The two examples use `quieter_surroundings` and `stop_before_overload` from the [catalogue](../data/measures.json). Preserve the full option sets, source preferences, conditions and [safety rules](../CLAUDE.md). Keep past offers identifiable if later evidence changes their relevance. The [menu](../engine/docs/menu.md) and [next-day targets](../engine/src/guna_engine/analysis/targets.py) use 04:00 boundaries that can differ from the selected diary day. Show actual dates and windows. Never draw tomorrow’s menu early or rewrite an issued forecast.
