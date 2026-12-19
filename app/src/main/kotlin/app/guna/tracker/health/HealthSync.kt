package app.guna.tracker.health

import android.content.Context
import android.content.SharedPreferences
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The changes tokens, stored in the same preferences file as provenance and dirty ranges so
 * each page checkpoint commits durably as one unit (de06204 #1). Reads legacy `health_connect`
 * once if no token exists in `health_provenance`.
 */
class PreferenceTokenStore(context: Context) : TokenStore {
    private val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val legacy = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)

    override fun get(signal: Signal): String? {
        if (preferences.contains(tokenKey(signal))) {
            return preferences.getString(tokenKey(signal), null)
        }
        return legacy.getString(signal.kind, null)
    }

    override fun set(signal: Signal, token: String?) {
        val editor = preferences.edit()
        if (token == null) editor.remove(tokenKey(signal)) else editor.putString(tokenKey(signal), token)
        editor.commit()
        if (legacy.contains(signal.kind)) {
            legacy.edit().remove(signal.kind).commit()
        }
    }

    internal companion object {
        const val PREFS_NAME = "health_provenance"
        const val LEGACY_PREFS_NAME = "health_connect"
        fun tokenKey(signal: Signal) = "token:${signal.kind}"
    }
}

/**
 * Minimal local provenance, durable changes tokens, dirty reconciliation ranges, last sync
 * times, database binding id, and the last applied source priority in ONE private SharedPreferences
 * file committed synchronously (`.commit()`), so a process death never splits a token update
 * from its dirty range or provenance (E3-1, de06204 #1).
 *
 * Encoded as JSON so record ids containing `|` or newlines round-trip cleanly.
 * Holds only record ids, package names, and timestamps: no health values.
 */
class PreferenceProvenanceStore(context: Context) : ProvenanceStore, TokenStore {
    private val preferences = context.getSharedPreferences(
        PreferenceTokenStore.PREFS_NAME,
        Context.MODE_PRIVATE,
    )
    private val legacyTokens = context.getSharedPreferences(
        PreferenceTokenStore.LEGACY_PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    override fun get(signal: Signal): String? {
        val key = PreferenceTokenStore.tokenKey(signal)
        if (preferences.contains(key)) return preferences.getString(key, null)
        return legacyTokens.getString(signal.kind, null)
    }

    override fun set(signal: Signal, token: String?) {
        val editor = preferences.edit()
        putToken(editor, signal, token)
        editor.commit()
        if (legacyTokens.contains(signal.kind)) {
            legacyTokens.edit().remove(signal.kind).commit()
        }
    }

    override fun commitCheckpoint(
        signal: Signal,
        token: String?,
        dirtyRange: Pair<Instant, Instant>?,
        lastSyncedAt: Instant?,
        updateLastSyncedAt: Boolean,
        records: List<RecordProvenance>?,
    ) {
        val editor = preferences.edit()
        putToken(editor, signal, token)
        putDirty(editor, signal, dirtyRange)
        if (updateLastSyncedAt) putSynced(editor, signal, lastSyncedAt)
        if (records != null) putRecords(editor, signal, records)
        check(editor.commit()) { "Failed to commit health sync checkpoint for ${signal.kind}" }
        if (legacyTokens.contains(signal.kind)) {
            legacyTokens.edit().remove(signal.kind).commit()
        }
    }

    override fun records(signal: Signal): List<RecordProvenance> {
        val raw = preferences.getString(key(signal), null) ?: return emptyList()
        if (raw.trimStart().startsWith("[")) {
            val array = runCatching { Json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
                ?: return emptyList()
            return array.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val id = (obj["id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val origin = (obj["origin"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
                val startText = (obj["start"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val endText = (obj["end"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val start = runCatching { Instant.parse(startText) }.getOrNull() ?: return@mapNotNull null
                val end = runCatching { Instant.parse(endText) }.getOrNull() ?: return@mapNotNull null
                RecordProvenance(id, signal, origin, start, end)
            }
        }
        // Legacy pipe-delimited format fallback for existing installs; next write emits JSON.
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

    override fun replaceSignal(signal: Signal, records: List<RecordProvenance>) {
        write(signal, records)
    }

    override fun dirtyRange(signal: Signal): Pair<Instant, Instant>? {
        val raw = preferences.getString(dirtyKey(signal), null) ?: return null
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val from = (obj["from"] as? JsonPrimitive)?.content?.let { runCatching { Instant.parse(it) }.getOrNull() }
            ?: return null
        val to = (obj["to"] as? JsonPrimitive)?.content?.let { runCatching { Instant.parse(it) }.getOrNull() }
            ?: return null
        return from to to
    }

    override fun setDirtyRange(signal: Signal, range: Pair<Instant, Instant>?) {
        val editor = preferences.edit()
        putDirty(editor, signal, range)
        editor.commit()
    }

    override fun lastSyncedAt(signal: Signal): Instant? =
        preferences.getString(syncKey(signal), null)?.let { runCatching { Instant.parse(it) }.getOrNull() }

    override fun setLastSyncedAt(signal: Signal, at: Instant?) {
        val editor = preferences.edit()
        putSynced(editor, signal, at)
        editor.commit()
    }

    override fun boundDatabaseId(): String? = preferences.getString(DB_ID_KEY, null)

    override fun setBoundDatabaseId(id: String?) {
        val editor = preferences.edit()
        if (id == null) editor.remove(DB_ID_KEY) else editor.putString(DB_ID_KEY, id)
        editor.commit()
    }

    override fun lastPriority(): List<String> {
        val raw = preferences.getString(PRIORITY_KEY, null) ?: return emptyList()
        if (raw.trimStart().startsWith("[")) {
            val array = runCatching { Json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
                ?: return emptyList()
            return array.mapNotNull { (it as? JsonPrimitive)?.content }.filter { it.isNotBlank() }
        }
        return raw.lines().filter { it.isNotBlank() }
    }

    override fun setLastPriority(priority: List<String>) {
        val encoded = buildJsonArray {
            priority.forEach { add(JsonPrimitive(it)) }
        }.toString()
        preferences.edit().putString(PRIORITY_KEY, encoded).commit()
    }

    override fun clearAll() {
        preferences.edit().clear().commit()
        legacyTokens.edit().clear().commit()
    }

    private fun key(signal: Signal) = "prov:${signal.kind}"
    private fun dirtyKey(signal: Signal) = "dirty:${signal.kind}"
    private fun syncKey(signal: Signal) = "synced:${signal.kind}"

    private fun putToken(editor: SharedPreferences.Editor, signal: Signal, token: String?) {
        val k = PreferenceTokenStore.tokenKey(signal)
        if (token == null) editor.remove(k) else editor.putString(k, token)
    }

    private fun putDirty(
        editor: SharedPreferences.Editor,
        signal: Signal,
        range: Pair<Instant, Instant>?,
    ) {
        if (range == null) {
            editor.remove(dirtyKey(signal))
        } else {
            val encoded = buildJsonObject {
                put("from", range.first.toString())
                put("to", range.second.toString())
            }.toString()
            editor.putString(dirtyKey(signal), encoded)
        }
    }

    private fun putSynced(editor: SharedPreferences.Editor, signal: Signal, at: Instant?) {
        if (at == null) editor.remove(syncKey(signal)) else editor.putString(syncKey(signal), at.toString())
    }

    private fun putRecords(
        editor: SharedPreferences.Editor,
        signal: Signal,
        records: List<RecordProvenance>,
    ) {
        val encoded = buildJsonArray {
            for (r in records) {
                add(
                    buildJsonObject {
                        put("id", r.id)
                        r.origin?.let { put("origin", it) }
                        put("start", r.start.toString())
                        put("end", r.end.toString())
                    },
                )
            }
        }.toString()
        editor.putString(key(signal), encoded)
    }

    private fun write(signal: Signal, records: List<RecordProvenance>) {
        val editor = preferences.edit()
        putRecords(editor, signal, records)
        editor.commit()
    }

    private companion object {
        const val PRIORITY_KEY = "last_priority"
        const val DB_ID_KEY = "bound_db_id"
    }
}
