package app.guna.tracker.engine

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The envelope version this app speaks (ADR-001 section 2). */
const val BRIDGE_VERSION = 1

/** What one bridge call gave. Errors are values, as on the engine side. */
sealed interface EngineResult {
    data class Ok(val result: JsonElement) : EngineResult
    data class Err(val code: String, val message: String, val detail: JsonObject? = null) : EngineResult
}

/** The engine as the rest of the app sees it; see `engine/docs/bridge.md` for the ops. */
interface Engine {
    suspend fun call(op: String, args: JsonObject = JsonObject(emptyMap())): EngineResult
}
