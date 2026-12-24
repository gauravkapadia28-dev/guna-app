# PRD · Two Android follow-ups on v14

Build spec for the two corrections in [Review C, Focused recheck](recording-review-c.md#focused-recheck). Each packet stands alone and touches its own files, so two agents can work at the same time. Read only your packet and the files it lists.

**Rules for both packets**

- Kotlin only. No schema change (stay on v14), engine change, new dependency, new permission, web code or framework change.
- Synthetic test data only. Never log queries, meals or snippets.
- The Android SDK isn't available in cloud sessions, so nothing compiles locally. Re-read each edit for imports, named arguments and `when` exhaustiveness. CI is the compiler.
- Don't touch files outside your packet. Don't commit or push. Leave the handoff to the integrator.
- Keep existing tests unless the packet names one to change.

## Packet S · Search refreshes on return from Detail

**Files:** `search/DiarySearchViewModel.kt`, `search/DiarySearchScreen.kt` (under `app/src/main/kotlin/app/guna/tracker/`) and `DiarySearchViewModelTest.kt`.

**Problem.** The search ViewModel outlives the screen while Detail is open. Coming back after an edit or retraction shows the old snippet and total.

**Outcome.** Leaving the screen drops the cached results. Coming back runs the last submitted search once, and the list returns to where it was.

### S1. ViewModel

1. Add to `DiarySearchState`: `submittedQuery: String = ""` (the text last searched for) and `restoreScroll: Boolean = false` (the list position is waiting for results).
2. `search()`, and `reloadAfterStale()`, set `submittedQuery = it.query` in their first `mutableState.update`. `buildSearchArgs` sends `snapshot.submittedQuery` as `query`. Text typed but not submitted therefore stays in the box and is not searched on return.
3. Add `private var hidden = false` and:

   ```kotlin
   /** The screen left: drop private previews and ignore any answer still on its way. */
   fun onHidden() {
       hidden = true
       ++requestSeq
       mutableState.update {
           it.copy(results = emptyList(), total = 0, loading = true, error = null, restoreScroll = true)
       }
   }

   /** The screen is showing. The first showing uses the initial search; a return searches again. */
   fun onShown() {
       if (!hidden) return
       hidden = false
       val seq = ++requestSeq
       viewModelScope.launch { executeSearch(seq = seq, rebindInstance = false) }
   }

   fun onScrollRestored() {
       mutableState.update { it.copy(restoreScroll = false) }
   }
   ```

   `onShown` must not change `query`, `submittedQuery`, filters, sort or scroll. It must never pass `rebindInstance = true`: a restored database shows the existing stale card until he taps "Reload search".
4. `updateScroll` returns early while `restoreScroll` is true. Otherwise the short loading list would overwrite the saved position.

### S2. Screen

1. Before the scroll `LaunchedEffect`, add:

   ```kotlin
   DisposableEffect(model) {
       model.onShown()
       onDispose { model.onHidden() }
   }
   ```
2. After it, add:

   ```kotlin
   LaunchedEffect(state.loading, state.restoreScroll) {
       if (!state.loading && state.restoreScroll) {
           listState.scrollToItem(state.scrollIndex, state.scrollOffset)
           model.onScrollRestored()
       }
   }
   ```
3. In the empty-results text, use `state.submittedQuery` in place of `state.query`.

### S3. Tests (add to `DiarySearchViewModelTest`)

| Test | Checks |
|---|---|
| `firstShowingDoesNotRepeatTheInitialSearch` | After construction and `onShown()`, there is exactly one `diary.search` call. |
| `returningShowsARenamedEntry` | The snippet changes while hidden. `onHidden()` empties results and total at once. `onShown()` makes exactly one more call and shows the new snippet. |
| `returningDropsARetractedEntry` | The engine returns no match after the retraction. Results are empty, total is 0, no error. |
| `returningKeepsSubmittedQueryFiltersAndScroll` | Search "dal" with a sort, day filter and hidden kind, set scroll 4/128, then type "dal ri" without searching. Hide, call `updateScroll(0, 0)`, show. The call sends `query = "dal"` with the same filters; the box still says "dal ri"; scroll is still 4/128 and `restoreScroll` is true until `onScrollRestored()`. |
| `answerFromBeforeLeavingIsIgnored` | A search is waiting on a `CompletableDeferred` when `onHidden()` runs. Return completes with fresh results, then the old answer arrives. The fresh results stay. Also check that an old answer arriving while hidden leaves results empty. |
| `returningInPrivateModeShowsNoSnippets` | With private mode on, the return call sends `private_mode = true`, and a snippet in the answer is stripped. |
| `returningToARestoredDatabaseAsksBeforeRebinding` | `dbId` changes while hidden. On return `staleInstance` is true, results are empty, `boundInstance` is still the old id and no new `diary.search` call was made. `reloadAfterStale()` then binds the new id. |

## Packet R · Recap recovers unfinished meals

**Files:** `entry/RecapViewModel.kt`, `ui/RecapScreen.kt`, `RecapViewModelTest.kt`. Read, don't edit: `entry/PendingDiaryActionStore.kt`, `entry/When.kt`, `entry/EntryVersion.kt` (`describeOccurred`), `FoodTest.kt`.

**Problem.** A pending save is stored under its row number. If row 0 saves, row 1 commits but its reply is lost, and the app restarts, retyping that meal in row 0 misses row 1's receipt and creates a second entry. A retry after the day rolls over can also change `backfilled` and lose the original action.

**Outcome.** Every meal in a "Save all" is stored under its own action before the first is sent. On reopening, anything unresolved appears as an "Unfinished meal" card, with no retyping. Finishing it replays the exact stored command, so the engine's receipt prevents a second entry.

### R1. State and keys

1. Pending key: `"recap_action_${actionId}"`, never a row number. Replace `rowActionKey`.
2. Recover every action from `pendingActionStore.loadAll()` whose `actionKey` starts with `"recap_action_"` or `"recap_row_"` (saved by earlier builds) and whose `intent` is `"ate"`. Skip, without deleting, any whose payload or time can't be read. Sort by `occurredStart`, then `actionKey`.
3. Add:

   ```kotlin
   /** A meal from an earlier "Save all" whose result never came back. */
   data class UnfinishedMeal(
       val actionKey: String,
       val items: List<String>,
       val portion: String,
       val occurred: Occurred,
       /** Started in another database, so it can't be finished in this one. */
       val databaseChanged: Boolean = false,
   )
   ```

   and to `RecapState`: `unfinished: List<UnfinishedMeal> = emptyList()` and `notice: String? = null`.
4. `canSave` also requires `unfinished.none { !it.databaseChanged }`. He finishes or dismisses those first, so a new identical meal is always a deliberate repeat. Cards from another database don't block saving.
5. Load `unfinished` synchronously when the ViewModel is created. In the existing `init` coroutine, call `engine.info` only if the list isn't empty, and set `databaseChanged = instance != dbId` for each. If the id can't be read, leave the flags false; finishing checks again.

### R2. One dispatcher

1. Remember each row's stored action in memory: `private data class RowAction(val row: RecapRow, val date: LocalDate, val action: PendingDiaryAction)` in a `mutableMapOf<Int, RowAction>()`.
2. Reuse a row's action **unchanged** when its `row` and `date` equal the remembered ones. Don't recompute or compare time, zone or `backfilled`. Otherwise mint a new action, save it, and only then clear the old one.
3. Write one `private suspend fun dispatch(action: PendingDiaryAction): EngineResult` that builds the `diary.save_meal` arguments only from the stored action: `instance`, `action_id`, `intent`, `payload` (parsed from `payloadJson`), `occurred` (`Occurred(...).toJson()`) and `backfilled`. Both paths below use it.

### R3. `save()`

Keep today's messages and the order of checks. The steps are:

1. Read the database id. On failure, show "Not saved: could not verify database instance."
2. If any filled row has a remembered action from another instance, send nothing. Move those rows out of `rows` and into `unfinished` with `databaseChanged = true`, keep their stored actions, and show the existing "Database changed since you started saving. Please review the remaining meal(s) before retrying." message (with the "Saved N earlier meal(s). " prefix when it applies).
3. Prepare every filled row (R2.2) **before sending any**. If a store save fails, clear the actions newly minted in this call, forget them, send nothing, and show "Could not persist pending meal safely. Nothing was sent." Clear a replaced old action only after every save has worked.
4. Send in row order, handling each answer as now:
   - Success: clear the action, forget it, remove the row, add 1 to `savedCount`.
   - `retracted: true`: clear and forget that action, keep the row, show the existing "already removed" message, stop.
   - `stale_instance`: clear and forget the actions of this row and every later row in the batch, keep the rows, show the existing message, stop.
   - Any other error: keep the action and row, show "Not saved: …", stop. Later rows keep their stored actions too.
5. `saved = true` once all are sent. If `unfinished` still holds cards from another database, set `saving = false` and `notice = "Meals saved."` instead, so the screen stays open.

`removeRow` clears and forgets the row's remembered action.

### R4. Finish, enter again, dismiss

All three do nothing while `saving` or `saved`. Look the action up again with `pendingActionStore.load(actionKey)`; if it's gone, drop the card.

- `finishUnfinished(actionKey)`: set `saving = true`, clear `error` and `notice`. Read the database id; on failure keep the card and show the "could not verify" message. If the instance differs, set `databaseChanged = true`, send nothing, and show "Database changed since you started saving. Check your diary before entering this meal again." Otherwise `dispatch` the stored action:
  - Success: clear it, drop the card, `notice = "Meal saved."`, then `loadExistingForDate(state.date)`. Don't set `saved` or change `savedCount`.
  - `retracted: true`: clear it, drop the card, show "That earlier meal was already removed. Enter it again if you still want it."
  - `stale_instance`: keep the stored action, mark the card `databaseChanged`, show the same database message as above.
  - Other error: keep the card and action, show "Not saved: …".
  - Always end with `saving = false`.
- `enterAgain(actionKey)`: only for `databaseChanged` cards. Work out the row in the stored zone (`ZoneId.of(tz)`): `partOfDayFor(occurred, zone)` gives `part`; for `within_30min`, `time` is the local time 15 minutes after the start. The date is the local date of the start (for a time, of start + 15 minutes). If a filled row exists and the date differs from `state.date`, change nothing and show "Save or remove the meals below first. This one is from another day." Otherwise replace blank rows with the new row (`nextId++`; items joined by newline; `keepAsOne = true` when one item would otherwise split), set the date, drop the card, clear the stored action, then `loadExistingForDate(date)`. Saving it later mints a new action.
- `dismissUnfinished(actionKey)`: clear the stored action and drop the card.

`change()` also clears `notice`, and recomputes `future` and `duplicates` as it does now.

### R5. Screen

Above the date button, one `Card` per unfinished meal:

- Title "Unfinished meal", then the items joined by " · ", then `describeOccurred(occurred)` and the portion (`humanise`).
- Same database: "This meal may already be saved. Finishing it won't save it twice." Buttons "Finish saving" and "Dismiss".
- `databaseChanged`: "This was started in a different copy of your diary. Check your diary first, then enter it again if it's missing." Buttons "Enter again" and "Dismiss".
- Buttons are at least 48 dp high, wrap in a `FlowRow`, and are disabled while `saving`.

Show `notice` where `error` is shown, in the normal text colour. When a same-database card is present, show "Finish or dismiss the unfinished meals before saving new ones." above "Save all".

### R6. Tests (in `RecapViewModelTest`)

Write one fake engine with receipts: a map from `action_id` to entry id, a list of created entries, a changeable `dbId`, and a set of call numbers whose reply is lost **after** the entry is created. A repeated `action_id` returns the first entry with `replayed: true`; if any other argument differs from the first call, it returns an error.

| Test | Checks |
|---|---|
| `lostSecondReplyIsFinishedAfterRestartWithoutRetyping` | Two rows; the first saves, the second commits and loses its reply. A new ViewModel on the same store shows one unfinished meal with the right items, portion and time, and `canSave` is false. Finishing sends the same `action_id`, `payload`, `occurred`, `backfilled` and `instance`. There are exactly two entries, no card and nothing pending. |
| `mealsNotYetSentSurviveARestart` | Three rows; the second loses its reply. After recreation both the second and third are unfinished. Finishing both gives exactly three entries. |
| `finishingAfterRolloverAndZoneChangeKeepsTheOriginalCommand` | Recreate with a clock two days later and another zone. The replayed arguments equal the originals. |
| `retryInTheSameScreenAfterRolloverKeepsTheOriginalCommand` | Save a meal for today, lose the reply, move the clock past rollover, save again. Same arguments, one entry. |
| `rowKeyFromAnEarlierBuildIsRecovered` | An action stored under `recap_row_1` appears and can be finished. |
| `unfinishedMealFromAnotherDatabaseIsNeverSent` | After `dbId` changes, the card is `databaseChanged`, finishing sends nothing and the stored action remains. `enterAgain` fills a row and saving it uses a new action and the new instance. |
| `failedFinishKeepsTheMeal` | An error keeps the card and the stored action; a second finish works with the same id. |
| `finishingARemovedMealDoesNotSayItWasSaved` | `retracted: true` drops the card, shows the "already removed" message and no notice. |
| `deliberateRepeatAfterFinishingIsANewEntry` | After finishing, typing the same meal and saving uses a new `action_id` and gives one more entry. |
| `dismissedMealIsForgotten` | The stored action is gone and `canSave` works again. |

Update existing tests that load `recap_row_N` to use `pending.loadAll()`. `freshRecapViewModelReusesPersistedActionIdAndExactCommand` finishes the card instead of retyping. In `dbIdChangeBeforeRetryFailsClosedWithoutRetagging`, the stored action is unchanged and the meal becomes a `databaseChanged` card. Keep every other assertion.

## Integration

Review both diffs against this page, update [the handoff](recording-handoff.md), open one PR, and let CI run the full Android suite once. Hardware checks stay deferred: real process death, TalkBack, and the visible scroll position on return.
