package app.guna.tracker.ui

import android.content.Context
import app.guna.tracker.entry.FoodLevel
import app.guna.tracker.entry.LevelStore

/** The food level in the app's private preferences, which no backup includes (hard rule 1). */
class PreferenceLevelStore(context: Context) : LevelStore {
    private val preferences = context.getSharedPreferences("entry", Context.MODE_PRIVATE)

    override fun load(): FoodLevel =
        FoodLevel.entries.firstOrNull { it.name == preferences.getString(KEY, null) }
            ?: FoodLevel.MINIMAL

    override fun save(level: FoodLevel) {
        preferences.edit().putString(KEY, level.name).apply()
    }

    private companion object {
        const val KEY = "food_level"
    }
}
