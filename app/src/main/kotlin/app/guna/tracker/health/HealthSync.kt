package app.guna.tracker.health

import android.content.Context

/** The changes tokens, in app preferences. */
class PreferenceTokenStore(context: Context) : TokenStore {
    private val preferences = context.getSharedPreferences("health_connect", Context.MODE_PRIVATE)

    override fun get(signal: Signal): String? = preferences.getString(signal.kind, null)

    override fun set(signal: Signal, token: String?) {
        preferences.edit().putString(signal.kind, token).apply()
    }
}
