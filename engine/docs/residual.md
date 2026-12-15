# The residual check

`guna_engine.residual.check(view, now)` (#113; bridge op `menu.warnings`) re-reads the
measures logged in the last 24 hours and says what now pushes the wrong way.

| Case | Result |
| --- | --- |
| Every rise has something done that lowers it | Nothing |
| The set's compensator not logged yet | Nothing; listed as missing in the input report |
| The set's compensator logged as not done | `compensator_skipped` |
| A rise with no planned partner (self-started, or a weakened set) | `uncompensated` |
| A dependency logged as not done after its member was done | `dependency_skipped` |
| A done measure that lowers a doṣa the kṣaya reading reads as low (ADR-013 §4) | `lowers_low`, one per measure and doṣa, saying whether the low comes from his signs or his baseline; the kṣaya inputs join the input report while a doṣa reads low |
| A G1, G2 or G3 measure done | A 7-day watch in `watches`, partner or not |

The smallest fix is one G0 measure that may be offered in the set's state (in every state
when no set is known), not already logged and not in a running comparison. Once more than
the measure's fade time has passed, the warning says a fix isn't worth it today. Both are
our choices, as are the 24-hour window and the wording.

`skip_records(view, start, end)` returns each "not done" with the state frozen on the
offered set it came from, for later adjustment.

## Food (#139)

The same check runs on the food logged in the last 24 hours, through
`incompatibility.check_sittings`. Each sitting that ended in the window gives:

| Verdict | Result |
| --- | --- |
| A pair rule in `conflict` | `food_pair`, naming the two tags that matched and the verse |
| A caution-only pair (heated honey) in `conflict` | `food_caution` |
| `viruddha_palatability`, `viruddha_order` or `viruddha_rules` in `conflict` | `food_kind` |
| Both foods of a learned pair the monthly check marked (`learned_warning`) | `food_learned`, labelled "learned from your entries" |
| `unknown`, `clear`, taste clashes | Nothing |

Kinds read through pairs (combination, dose, prohibition, regimen) show as their pair, not a
second time. Attenuators never remove a warning. Food warnings carry no measure, doṣa, set or
fix. The wording is ours, and the app's note under the warnings says they come from the
texts and our reading, not yet checked on him (hard rule 6).
