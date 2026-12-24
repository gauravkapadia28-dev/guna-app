package app.guna.tracker.quick

import android.content.SharedPreferences

/** Just enough of SharedPreferences; [failCommits] imitates a full disk. */
class FakePrefs : SharedPreferences {
    val values = mutableMapOf<String, Any?>()
    var failCommits = false

    override fun getAll(): Map<String, *> = values.toMap()
    override fun getString(key: String, defValue: String?): String? = values[key] as String? ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String, defValue: Int): Int = defValue
    override fun getLong(key: String, defValue: Long): Long = defValue
    override fun getFloat(key: String, defValue: Float): Float = defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = defValue
    override fun contains(key: String): Boolean = key in values
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) {}

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private fun put(key: String, value: Any?) = apply { pending[key] = value }
        override fun putString(key: String, value: String?) = put(key, value)
        override fun putStringSet(key: String, value: MutableSet<String>?) = put(key, value)
        override fun putInt(key: String, value: Int) = put(key, value)
        override fun putLong(key: String, value: Long) = put(key, value)
        override fun putFloat(key: String, value: Float) = put(key, value)
        override fun putBoolean(key: String, value: Boolean) = put(key, value)
        override fun remove(key: String) = put(key, null)
        override fun clear() = apply { values.keys.forEach { pending[it] = null } }

        // As on Android, memory changes even when the disk write fails.
        override fun commit(): Boolean {
            pending.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            return !failCommits
        }

        override fun apply() {
            commit()
        }
    }
}

class FakeNotifier(var allowed: Boolean = true) : QuickNotifier {
    val shown = mutableListOf<QuickState>()
    var cancelled = 0

    override fun canPost() = allowed
    override fun show(state: QuickState, outcome: QuickOutcome) {
        shown += state
    }

    override fun cancel() {
        cancelled++
    }
}
