package app.guna.tracker.hunch

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.WhenChoice
import app.guna.tracker.entry.occurred
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val HUNCH_KIND = "hunch"
const val HUNCH_OUTCOME_KIND = "hunch_outcome"

/** What he can expect, as the engine's `target` values (ADR-010 section 4). */
enum class HunchTarget(val id: String, val label: String) {
    LOW_STARTING("phase_turn_down", "A low starting"),
    HIGH_STARTING("phase_turn_up", "A high starting"),
    OTHER("other_sign", "Something else"),
}

/** The check-by date runs from 1 to 60 days after the day he logs the hunch. */
const val MIN_CHECK_DAYS = 1
const val MAX_CHECK_DAYS = 60
const val DEFAULT_CHECK_DAYS = 7

/** Confidence moves in steps of this many percent. */
const val CONFIDENCE_STEP = 5

/**
 * The hunch form. [target] and [confidence] stay unset until he sets them: nothing is assumed
 * (ADR-003). The check-by date only labels the hunch; it schedules nothing (hard rule 3).
 */
data class HunchFormState(
    val target: HunchTarget? = null,
    val confidence: Int? = null,
    val checkByDays: Int = DEFAULT_CHECK_DAYS,
    /** The local date [checkByDays] after today. */
    val checkBy: LocalDate,
    val text: String = "",
    val saving: Boolean = false,
    val saved: Boolean = false,
    val fieldErrors: Map<String, String> = emptyMap(),
    val error: String? = null,
) {
    val canSave: Boolean get() = target != null && confidence != null && !saving && !saved
}

class HunchFormViewModel(
    private val engine: Engine,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        HunchFormState(checkBy = clock().atZone(zone()).toLocalDate().plusDays(DEFAULT_CHECK_DAYS.toLong())),
    )
    val state: StateFlow<HunchFormState> = mutableState.asStateFlow()

    fun setTarget(target: HunchTarget) {
        mutableState.update { it.copy(target = target, fieldErrors = emptyMap(), error = null) }
    }

    /** Sets how sure he is, rounded to a step and kept within 0 to 100. */
    fun setConfidence(percent: Int) {
        val stepped = (percent.coerceIn(0, 100) + CONFIDENCE_STEP / 2) / CONFIDENCE_STEP * CONFIDENCE_STEP
        mutableState.update {
            it.copy(confidence = stepped.coerceAtMost(100), fieldErrors = emptyMap(), error = null)
        }
    }

    /** Sets the check-by date as days after today, kept within 1 to 60. */
    fun setCheckByDays(days: Int) {
        val kept = days.coerceIn(MIN_CHECK_DAYS, MAX_CHECK_DAYS)
        val today = clock().atZone(zone()).toLocalDate()
        mutableState.update {
            it.copy(checkByDays = kept, checkBy = today.plusDays(kept.toLong()), fieldErrors = emptyMap(), error = null)
        }
    }

    fun setText(text: String) {
        mutableState.update { it.copy(text = text) }
    }

    fun save() {
        val current = mutableState.value
        val target = current.target ?: return
        val confidence = current.confidence ?: return
        if (!current.canSave) return
        val time = occurred(WhenChoice.Now, zone(), clock()) ?: return
        val args = buildJsonObject {
            put("kind", HUNCH_KIND)
            put(
                "payload",
                buildJsonObject {
                    put("target", target.id)
                    put("confidence", confidence)
                    put("check_by", current.checkBy.toString())
                    // The words are optional: an empty box is left out, not stored as "".
                    if (current.text.isNotBlank()) put("text", current.text.trim())
                },
            )
            put("occurred", time.toJson())
            put("source", "manual")
        }
        mutableState.value = current.copy(saving = true, fieldErrors = emptyMap(), error = null)
        viewModelScope.launch {
            val answer = engine.call("store.record", args)
            mutableState.update {
                when (answer) {
                    is EngineResult.Ok -> it.copy(saving = false, saved = true)
                    is EngineResult.Err -> failed(it, answer)
                }
            }
        }
    }

    private fun failed(state: HunchFormState, error: EngineResult.Err): HunchFormState {
        val field = error.detail?.string("field")
        return if (error.code == "invalid_payload" && field != null) {
            state.copy(saving = false, fieldErrors = mapOf(field to error.message))
        } else {
            state.copy(saving = false, error = "Not saved: ${error.message}")
        }
    }
}
