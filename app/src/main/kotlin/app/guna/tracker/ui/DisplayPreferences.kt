package app.guna.tracker.ui

import android.content.Context
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "Follow system"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark"),
    BLACK("black", "Pure black"),
    ;

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/**
 * Device-local display and UX preferences in private SharedPreferences (never backed up,
 * never synced; hard rule 1). Engine-side settings like rollover_hour and home_tiles live
 * in append-only `profile_items` instead.
 */
interface DisplayPreferences {
    val themeMode: StateFlow<ThemeMode>
    val hapticsEnabled: StateFlow<Boolean>
    val animationsEnabled: StateFlow<Boolean>
    val widgetDiscreetMode: StateFlow<Boolean>
    val todayMoreSignsExpanded: StateFlow<Boolean>
    val dataDarkUntil: StateFlow<LocalDate?>
    val hcSyncEnabled: StateFlow<Boolean>
    val hcSourcePriority: StateFlow<List<String>>
    val hcDiscoveredOrigins: StateFlow<List<String>>
    val hcCancelledCount: StateFlow<Int>

    fun setThemeMode(mode: ThemeMode)
    fun setHapticsEnabled(enabled: Boolean)
    fun setAnimationsEnabled(enabled: Boolean)
    fun setWidgetDiscreetMode(enabled: Boolean)
    fun setTodayMoreSignsExpanded(expanded: Boolean)
    fun setDataDarkUntil(until: LocalDate?)
    fun setHcSyncEnabled(enabled: Boolean)
    fun setHcSourcePriority(packages: List<String>)
    fun addHcDiscoveredOrigins(packages: Collection<String>)
    fun incrementHcCancelled()
    fun resetHcCancelled()

    fun isDataDark(today: LocalDate): Boolean {
        val until = dataDarkUntil.value ?: return false
        return !today.isAfter(until)
    }
}

class InMemoryDisplayPreferences(
    initialTheme: ThemeMode = ThemeMode.SYSTEM,
    initialHaptics: Boolean = false,
    initialAnimations: Boolean = true,
) : DisplayPreferences {
    private val _theme = MutableStateFlow(initialTheme)
    private val _haptics = MutableStateFlow(initialHaptics)
    private val _animations = MutableStateFlow(initialAnimations)
    private val _discreet = MutableStateFlow(false)
    private val _moreSigns = MutableStateFlow(false)
    private val _dataDark = MutableStateFlow<LocalDate?>(null)
    private val _hcSync = MutableStateFlow(true)
    private val _hcPriority = MutableStateFlow<List<String>>(emptyList())
    private val _hcOrigins = MutableStateFlow<List<String>>(emptyList())
    private val _hcCancelled = MutableStateFlow(0)

    override val themeMode = _theme.asStateFlow()
    override val hapticsEnabled = _haptics.asStateFlow()
    override val animationsEnabled = _animations.asStateFlow()
    override val widgetDiscreetMode = _discreet.asStateFlow()
    override val todayMoreSignsExpanded = _moreSigns.asStateFlow()
    override val dataDarkUntil = _dataDark.asStateFlow()
    override val hcSyncEnabled = _hcSync.asStateFlow()
    override val hcSourcePriority = _hcPriority.asStateFlow()
    override val hcDiscoveredOrigins = _hcOrigins.asStateFlow()
    override val hcCancelledCount = _hcCancelled.asStateFlow()

    override fun setThemeMode(mode: ThemeMode) { _theme.value = mode }
    override fun setHapticsEnabled(enabled: Boolean) { _haptics.value = enabled }
    override fun setAnimationsEnabled(enabled: Boolean) { _animations.value = enabled }
    override fun setWidgetDiscreetMode(enabled: Boolean) { _discreet.value = enabled }
    override fun setTodayMoreSignsExpanded(expanded: Boolean) { _moreSigns.value = expanded }
    override fun setDataDarkUntil(until: LocalDate?) { _dataDark.value = until }
    override fun setHcSyncEnabled(enabled: Boolean) { _hcSync.value = enabled }
    override fun setHcSourcePriority(packages: List<String>) { _hcPriority.value = packages }
    override fun addHcDiscoveredOrigins(packages: Collection<String>) {
        _hcOrigins.value = (_hcOrigins.value + packages).distinct()
    }
    override fun incrementHcCancelled() { _hcCancelled.value += 1 }
    override fun resetHcCancelled() { _hcCancelled.value = 0 }
}

class PreferenceDisplayStore(context: Context) : DisplayPreferences {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _theme = MutableStateFlow(ThemeMode.fromKey(prefs.getString(KEY_THEME, null)))
    private val _haptics = MutableStateFlow(prefs.getBoolean(KEY_HAPTICS, false))
    private val _animations = MutableStateFlow(prefs.getBoolean(KEY_ANIMATIONS, true))
    private val _discreet = MutableStateFlow(prefs.getBoolean(KEY_WIDGET_DISCREET, false))
    private val _moreSigns = MutableStateFlow(prefs.getBoolean(KEY_MORE_SIGNS, false))
    private val _dataDark = MutableStateFlow(
        prefs.getString(KEY_DATA_DARK, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
    )
    private val _hcSync = MutableStateFlow(prefs.getBoolean(KEY_HC_SYNC, true))
    private val _hcPriority = MutableStateFlow(
        prefs.getString(KEY_HC_PRIORITY, null)
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            .orEmpty(),
    )
    private val _hcOrigins = MutableStateFlow(
        prefs.getString(KEY_HC_ORIGINS, null)
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            .orEmpty(),
    )
    private val _hcCancelled = MutableStateFlow(prefs.getInt(KEY_HC_CANCELLED, 0))

    override val themeMode = _theme.asStateFlow()
    override val hapticsEnabled = _haptics.asStateFlow()
    override val animationsEnabled = _animations.asStateFlow()
    override val widgetDiscreetMode = _discreet.asStateFlow()
    override val todayMoreSignsExpanded = _moreSigns.asStateFlow()
    override val dataDarkUntil = _dataDark.asStateFlow()
    override val hcSyncEnabled = _hcSync.asStateFlow()
    override val hcSourcePriority = _hcPriority.asStateFlow()
    override val hcDiscoveredOrigins = _hcOrigins.asStateFlow()
    override val hcCancelledCount = _hcCancelled.asStateFlow()

    override fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME, mode.key).apply()
        _theme.value = mode
    }

    override fun setHapticsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HAPTICS, enabled).apply()
        _haptics.value = enabled
    }

    override fun setAnimationsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ANIMATIONS, enabled).apply()
        _animations.value = enabled
    }

    override fun setWidgetDiscreetMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WIDGET_DISCREET, enabled).apply()
        _discreet.value = enabled
    }

    override fun setTodayMoreSignsExpanded(expanded: Boolean) {
        prefs.edit().putBoolean(KEY_MORE_SIGNS, expanded).apply()
        _moreSigns.value = expanded
    }

    override fun setDataDarkUntil(until: LocalDate?) {
        prefs.edit().putString(KEY_DATA_DARK, until?.toString()).apply()
        _dataDark.value = until
    }

    override fun setHcSyncEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HC_SYNC, enabled).apply()
        _hcSync.value = enabled
    }

    override fun setHcSourcePriority(packages: List<String>) {
        val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs.edit().putString(KEY_HC_PRIORITY, cleaned.joinToString("\n")).apply()
        _hcPriority.value = cleaned
    }

    override fun addHcDiscoveredOrigins(packages: Collection<String>) {
        val cleaned = (_hcOrigins.value + packages).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned == _hcOrigins.value) return
        prefs.edit().putString(KEY_HC_ORIGINS, cleaned.joinToString("\n")).apply()
        _hcOrigins.value = cleaned
    }

    override fun incrementHcCancelled() {
        val next = _hcCancelled.value + 1
        prefs.edit().putInt(KEY_HC_CANCELLED, next).apply()
        _hcCancelled.value = next
    }

    override fun resetHcCancelled() {
        prefs.edit().putInt(KEY_HC_CANCELLED, 0).apply()
        _hcCancelled.value = 0
    }

    companion object {
        const val PREFS_NAME = "display"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_HAPTICS = "haptics_enabled"
        private const val KEY_ANIMATIONS = "animations_enabled"
        private const val KEY_WIDGET_DISCREET = "widget_discreet_mode"
        private const val KEY_MORE_SIGNS = "today_more_signs_expanded"
        private const val KEY_DATA_DARK = "data_dark_until"
        private const val KEY_HC_SYNC = "hc_sync_enabled"
        private const val KEY_HC_PRIORITY = "hc_source_priority"
        private const val KEY_HC_ORIGINS = "hc_discovered_origins"
        private const val KEY_HC_CANCELLED = "hc_cancelled_count"
    }
}
