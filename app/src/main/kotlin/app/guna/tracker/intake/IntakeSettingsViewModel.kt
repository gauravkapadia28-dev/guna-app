package app.guna.tracker.intake

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
        settings.enabled = false
        settings.clearTransient()
        mutableState.value = mutableState.value.copy(enabled = false, showOptIn = false)
    }
}
