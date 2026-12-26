package app.guna.tracker.intake

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class IntakeSettingsState(
    val enabled: Boolean = false,
    val acknowledged: Boolean = false,
    val showOptIn: Boolean = false,
)

/** The settings-side AI intake switch: default off, explicit first opt-in, local only. */
class IntakeSettingsViewModel(private val settings: IntakeSettings) : ViewModel() {
    private val mutableState = MutableStateFlow(
        IntakeSettingsState(settings.enabled, settings.optInAcknowledged),
    )
    val state: StateFlow<IntakeSettingsState> = mutableState.asStateFlow()

    init {
        // Observe the one enablement authority so composing and Settings stay in step (C4-1).
        viewModelScope.launch {
            settings.capability.collect { capability ->
                mutableState.value = mutableState.value.copy(
                    enabled = capability.enabled,
                    acknowledged = capability.optInAcknowledged,
                )
            }
        }
    }

    fun requestEnable() {
        if (mutableState.value.enabled) return
        if (mutableState.value.acknowledged) {
            settings.enabled = true
            mutableState.value = mutableState.value.copy(enabled = true)
        } else {
            mutableState.value = mutableState.value.copy(showOptIn = true)
        }
    }

    fun acknowledge() {
        settings.optInAcknowledged = true
        settings.enabled = true
        mutableState.value = IntakeSettingsState(enabled = true, acknowledged = true)
    }

    fun decline() {
        mutableState.value = mutableState.value.copy(showOptIn = false)
    }

    fun disable() {
        settings.clearTransient()
        settings.enabled = false
        mutableState.value = mutableState.value.copy(enabled = false, showOptIn = false)
    }
}
