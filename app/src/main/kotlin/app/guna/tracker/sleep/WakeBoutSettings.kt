package app.guna.tracker.sleep

import android.content.Context
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

const val MERGE_MIN = 1
const val MERGE_MAX = 30
const val MERGE_DEFAULT = 5
const val MARGIN_MIN = 0
const val MARGIN_MAX = 10
const val MARGIN_DEFAULT = 2

/** How phone signals are grouped into wake bouts (ADR-009 section 2). Values are always in range. */
interface WakeBoutSettings {
    /** Gaps up to this many minutes join two signals into one bout; 1 to 30. */
    var mergeMinutes: Int

    /** Minutes added after the last signal of a bout; 0 to 10. */
    var marginMinutes: Int
}

/** Settings held in memory only, for tests. */
class InMemoryWakeBoutSettings(merge: Int = MERGE_DEFAULT, margin: Int = MARGIN_DEFAULT) : WakeBoutSettings {
    override var mergeMinutes: Int = merge.coerceIn(MERGE_MIN, MERGE_MAX)
        set(value) {
            field = value.coerceIn(MERGE_MIN, MERGE_MAX)
        }
    override var marginMinutes: Int = margin.coerceIn(MARGIN_MIN, MARGIN_MAX)
        set(value) {
            field = value.coerceIn(MARGIN_MIN, MARGIN_MAX)
        }
}

/** The settings in the app's private preferences, which no backup includes (hard rule 1). */
class PreferenceWakeBoutSettings(context: Context) : WakeBoutSettings {
    private val preferences = context.getSharedPreferences("wake_bouts", Context.MODE_PRIVATE)

    override var mergeMinutes: Int
        get() = preferences.getInt(MERGE_KEY, MERGE_DEFAULT).coerceIn(MERGE_MIN, MERGE_MAX)
        set(value) {
            preferences.edit().putInt(MERGE_KEY, value.coerceIn(MERGE_MIN, MERGE_MAX)).apply()
        }

    override var marginMinutes: Int
        get() = preferences.getInt(MARGIN_KEY, MARGIN_DEFAULT).coerceIn(MARGIN_MIN, MARGIN_MAX)
        set(value) {
            preferences.edit().putInt(MARGIN_KEY, value.coerceIn(MARGIN_MIN, MARGIN_MAX)).apply()
        }

    private companion object {
        const val MERGE_KEY = "merge_minutes"
        const val MARGIN_KEY = "margin_minutes"
    }
}

data class WakeBoutSettingsState(val mergeMinutes: Int, val marginMinutes: Int)

/** The two numbers behind "Wake bouts" in settings. */
class WakeBoutSettingsViewModel(private val settings: WakeBoutSettings) : ViewModel() {
    private val mutableState = MutableStateFlow(read())
    val state: StateFlow<WakeBoutSettingsState> = mutableState.asStateFlow()

    fun setMergeMinutes(value: Int) {
        settings.mergeMinutes = value
        mutableState.value = read()
    }

    fun setMarginMinutes(value: Int) {
        settings.marginMinutes = value
        mutableState.value = read()
    }

    private fun read() = WakeBoutSettingsState(settings.mergeMinutes, settings.marginMinutes)
}
