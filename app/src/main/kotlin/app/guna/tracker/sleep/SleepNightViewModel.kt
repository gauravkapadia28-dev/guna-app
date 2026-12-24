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
     * "Use these wake times": writes the proposed bouts as a single version-guarded edit (for a
     * confirmed sleep) or version-guarded `confirm_draft` with merged payload (for a draft sleep)
     * (ADR-009 section 3). No-op when unavailable or when the displayed version is missing.
     */
    fun useWakeTimes() {
        val ready = mutableState.value as? SleepNightState.Ready ?: return
        if (ready.busy) return
        val displayedVersion = ready.night.entry.version
        if (!ready.night.intervalAvailable || displayedVersion == null || !ready.night.phone.hasBouts) {
            return
        }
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
            val history = engine.call("store.history", idArgs)
            val versions = (history as? EngineResult.Ok)?.let { parseEntries(it.result, "versions") }
            if (versions == null) {
                val why = (history as? EngineResult.Err)?.message ?: "The sleep could not be read"
                mutableState.value = ready.copy(busy = false, message = "Not saved: $why")
                return@launch
            }
            val latest = versions.lastOrNull()
            if (latest == null) {
                mutableState.value = ready.copy(busy = false, message = "Not saved: The sleep could not be read")
                return@launch
            }
            if (
                latest.version != displayedVersion ||
                latest.retracted ||
                latest.confirmed != ready.night.entry.confirmed
            ) {
                mutableState.value = load(saves = ready.saves, message = STALE_SLEEP_TEXT)
                return@launch
            }
            val write = if (!ready.night.entry.confirmed) {
                engine.call(
                    "store.confirm_draft",
                    confirmWakeTimesArgs(entryId, displayedVersion, latest.payload, ready.proposed),
                )
            } else {
                engine.call(
                    "store.edit",
                    useWakeTimesArgs(entryId, displayedVersion, latest.payload, ready.proposed),
                )
            }
            when (write) {
                is EngineResult.Err -> {
                    if (write.code == "conflict") {
                        mutableState.value = load(saves = ready.saves, message = STALE_SLEEP_TEXT)
                    } else {
                        mutableState.value = ready.copy(busy = false, message = "Not saved: ${write.message}")
                    }
                }
                is EngineResult.Ok -> {
                    mutableState.value = load(saves = ready.saves + 1, message = "Wake times saved")
                }
            }
        }
    }

    private fun saves(): Int = (mutableState.value as? SleepNightState.Ready)?.saves ?: 0

    private fun changeProposed(change: (List<Bout>, SleepSource) -> List<Bout>) {
        val ready = mutableState.value as? SleepNightState.Ready ?: return
        if (ready.busy || !ready.night.canUseWakeTimes) return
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
                        proposed = if (night.canUseWakeTimes) night.phone.bouts else emptyList(),
                        message = message,
                        saves = saves,
                    )
                }
            }
        }
    }
}
