package app.guna.tracker.phone

import app.guna.tracker.engine.Engine
import java.time.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val BEAT_COLLECTOR = "collector"
const val BEAT_APP_OPEN = "app_open"

/** Writes one heartbeat. [signals] is left out when the beat tried none (ADR-003 section 3). */
suspend fun heartbeat(
    engine: Engine,
    what: String,
    at: Instant,
    signals: Map<String, String>? = null,
) {
    engine.call(
        "store.heartbeat",
        buildJsonObject {
            put("what", what)
            put("at", at.toString())
            if (signals != null) {
                put("signals", buildJsonObject { signals.forEach { (k, v) -> put(k, v) } })
            }
        },
    )
}
