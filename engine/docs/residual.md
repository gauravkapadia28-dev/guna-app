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
| A G1, G2 or G3 measure done | A 7-day watch in `watches`, partner or not |

The smallest fix is one G0 measure that may be offered in the set's state (in every state
when no set is known), not already logged and not in a running comparison. Once more than
the measure's fade time has passed, the warning says a fix isn't worth it today. Both are
our choices, as are the 24-hour window and the wording.

`skip_records(view, start, end)` returns each "not done" with the state frozen on the
offered set it came from, for later adjustment.

Food incompatibilities are not part of this check yet: they come from #139.
