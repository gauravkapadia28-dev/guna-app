package app.guna.tracker.sleep

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.entry.parseEntries
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

sealed interface SleepNightState {
    data object Loading : SleepNightState
    data class Failed(val message: String) : SleepNightState

    /**
     * [proposed] are the phone's bouts as he has edited them; they count for nothing until he
     * uses them. [saves] counts the sleep versions written from here.
     */
    data class Ready(
        val night: SleepNight,
        val proposed: List<Bout>,
        val message: String? = null,
        val busy: Boolean = false,
        val saves: Int = 0,
    ) : SleepNightState
}

/** The three sources of one sleep side by side, and confirming the phone's wake bouts (ADR-009). */
class SleepNightViewModel(
    private val engine: Engine,
    private val entryId: String,
    private val settings: WakeBoutSettings,
) : ViewModel() {
    private val mutableState = MutableStateFlow<SleepNightState>(SleepNightState.Loading)
    val state: StateFlow<SleepNightState> = mutableState.asStateFlow()

    private val idArgs = buildJsonObject { put("entry_id", entryId) }

    fun refresh() {
        viewModelScope.launch { mutableState.value = load(saves = saves()) }
    }

    /** Drops the proposed bout at [index]. */
    fun drop(index: Int) = changeProposed { bouts, _ ->
        if (index in bouts.indices) bouts.filterIndexed { i, _ -> i != index } else bouts
    }

    /** Moves the start of the proposed bout at [index], clamped inside the sleep. */
    fun setStart(index: Int, start: Instant) = changeProposed { bouts, sleep ->
        edit(bouts, index, sleep) { it.copy(start = start) }
    }

    /** Moves the end of the proposed bout at [index], clamped inside the sleep. */
    fun setEnd(index: Int, end: Instant) = changeProposed { bouts, sleep ->
        edit(bouts, index, sleep) { it.copy(end = end) }
    }

    /**
     * "Use these wake times": writes the proposed bouts as a new version of the sleep. A draft
     * sleep is confirmed first, in the same action (ADR-009 section 3).
     */
    fun useWakeTimes() {
        val ready = mutableState.value as? SleepNightState.Ready ?: return
        if (ready.busy) return
        if (ready.proposed.isEmpty()) {
            mutableState.value = ready.copy(message = "There are no wake times to use")
            return
        }
        boutsProblem(ready.proposed)?.let {
            mutableState.value = ready.copy(message = it)
            return
        }
        mutableState.value = ready.copy(busy = true, message = null)
        viewModelScope.launch {
            var confirmedNow = false
            if (!ready.night.entry.confirmed) {
                val answer = engine.call("store.confirm_draft", idArgs)
                if (answer is EngineResult.Err) {
                    mutableState.value = ready.copy(busy = false, message = "Not saved: ${answer.message}")
                    return@launch
                }
                confirmedNow = true
            }
            val history = engine.call("store.history", idArgs)
            val latest = (history as? EngineResult.Ok)?.let { parseEntries(it.result, "versions") }?.lastOrNull()
            if (latest == null) {
                val why = (history as? EngineResult.Err)?.message ?: "The sleep could not be read"
                finish(ready, confirmedNow, "Not saved: $why")
                return@launch
            }
            val answer = engine.call("store.edit", useWakeTimesArgs(entryId, latest.payload, ready.proposed))
            if (answer is EngineResult.Err) {
                finish(ready, confirmedNow, "Not saved: ${answer.message}")
            } else {
                mutableState.value = load(saves = ready.saves + 1, message = "Wake times saved")
            }
        }
    }

    private suspend fun finish(ready: SleepNightState.Ready, confirmedNow: Boolean, message: String) {
        // A draft already confirmed stays confirmed, so show the sleep as it is now.
        val shown = if (confirmedNow) "The sleep was confirmed, but the wake times were not saved. $message" else message
        mutableState.value = load(saves = ready.saves + if (confirmedNow) 1 else 0, message = shown)
    }

    private fun saves(): Int = (mutableState.value as? SleepNightState.Ready)?.saves ?: 0

    private fun changeProposed(change: (List<Bout>, SleepSource) -> List<Bout>) {
        val ready = mutableState.value as? SleepNightState.Ready ?: return
        if (ready.busy) return
        val changed = change(ready.proposed, ready.night.entry)
        mutableState.value = ready.copy(proposed = changed, message = boutsProblem(changed))
    }

    private fun edit(
        bouts: List<Bout>,
        index: Int,
        sleep: SleepSource,
        change: (Bout) -> Bout,
    ): List<Bout> {
        if (index !in bouts.indices) return bouts
        val moved = change(bouts[index])
        // A bout that would end up empty is left as it was.
        val clamped = clampBout(moved, sleep.start, sleep.end) ?: return bouts
        return bouts.mapIndexed { i, bout -> if (i == index) clamped else bout }
    }

    private suspend fun load(saves: Int, message: String? = null): SleepNightState {
        val args: JsonObject = buildJsonObject {
            put("entry_id", entryId)
            put("merge_minutes", settings.mergeMinutes)
            put("margin_minutes", settings.marginMinutes)
        }
        return when (val answer = engine.call("sleep.night", args)) {
            is EngineResult.Err -> SleepNightState.Failed(answer.message)
            is EngineResult.Ok -> {
                val night = parseSleepNight(answer.result)
                if (night == null) {
                    SleepNightState.Failed("The sleep sources could not be read")
                } else {
                    SleepNightState.Ready(
                        night = night,
                        proposed = if (night.phone.hasBouts) night.phone.bouts else emptyList(),
                        message = message,
                        saves = saves,
                    )
                }
            }
        }
    }
}
