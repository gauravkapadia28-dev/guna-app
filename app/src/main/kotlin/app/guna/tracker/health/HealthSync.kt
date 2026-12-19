package app.guna.tracker.health

import android.content.Context
import java.time.Instant

/** The changes tokens, in app preferences. */
class PreferenceTokenStore(context: Context) : TokenStore {
    private val preferences = context.getSharedPreferences("health_connect", Context.MODE_PRIVATE)

    override fun get(signal: Signal): String? = preferences.getString(signal.kind, null)

    override fun set(signal: Signal, token: String?) {
        preferences.edit().putString(signal.kind, token).apply()
    }
}

/**
 * Minimal local provenance and the last applied source priority, in private app storage.
 * Holds only record ids, package names and time intervals: no health values.
 */
class PreferenceProvenanceStore(context: Context) : ProvenanceStore {
    private val preferences = context.getSharedPreferences("health_provenance", Context.MODE_PRIVATE)

    override fun records(signal: Signal): List<RecordProvenance> {
        val raw = preferences.getString(key(signal), null) ?: return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split('|', limit = 5)
            if (parts.size != 5) return@mapNotNull null
            val start = runCatching { Instant.parse(parts[3]) }.getOrNull() ?: return@mapNotNull null
            val end = runCatching { Instant.parse(parts[4]) }.getOrNull() ?: return@mapNotNull null
            RecordProvenance(parts[1], signal, parts[2].ifEmpty { null }, start, end)
        }.toList()
    }

    override fun put(record: RecordProvenance) {
        val current = records(record.signal).filterNot { it.id == record.id } + record
        write(record.signal, current)
    }

    override fun remove(signal: Signal, id: String) {
        write(signal, records(signal).filterNot { it.id == id })
    }

    override fun lastPriority(): List<String> =
        preferences.getString(PRIORITY_KEY, null).orEmpty().lines().filter { it.isNotBlank() }

    override fun setLastPriority(priority: List<String>) {
        preferences.edit().putString(PRIORITY_KEY, priority.joinToString("\n")).apply()
    }

    private fun key(signal: Signal) = "prov:${signal.kind}"

    private fun write(signal: Signal, records: List<RecordProvenance>) {
        val text = records.joinToString("\n") { r ->
            "${signal.kind}|${r.id}|${r.origin.orEmpty()}|${r.start}|${r.end}"
        }
        preferences.edit().putString(key(signal), text).apply()
    }

    private companion object {
        const val PRIORITY_KEY = "last_priority"
    }
}
