package app.guna.tracker.engine

import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Codes the app adds for failures the engine itself cannot report. */
const val CODE_CALL_FAILED = "call_failed"
const val CODE_MALFORMED_RESPONSE = "malformed_response"

/** One thread for every engine call, so SQLite sees one writer (ADR-001 section 1). */
fun newEngineDispatcher(): CoroutineDispatcher =
    Executors.newSingleThreadExecutor { Thread(it, "guna-engine") }.asCoroutineDispatcher()

/**
 * Talks to `guna_engine.bridge.handle` in JSON. [handle] is the raw string-in, string-out call
 * (Chaquopy on the phone, a fake in tests); it only ever runs on [dispatcher].
 */
class EngineClient(
    private val dispatcher: CoroutineDispatcher,
    private val handle: (String) -> String,
) : Engine {
    override suspend fun call(op: String, args: JsonObject): EngineResult = withContext(dispatcher) {
        val request = buildJsonObject {
            put("v", BRIDGE_VERSION)
            put("id", UUID.randomUUID().toString())
            put("op", op)
            put("args", args)
        }
        try {
            parseResponse(handle(request.toString()))
        } catch (e: Exception) {
            EngineResult.Err(CODE_CALL_FAILED, e.message ?: e.javaClass.simpleName)
        }
    }
}

/** Reads one response envelope. Anything that doesn't fit it is [CODE_MALFORMED_RESPONSE]. */
fun parseResponse(response: String): EngineResult {
    val malformed = EngineResult.Err(CODE_MALFORMED_RESPONSE, "The engine's answer could not be read")
    val envelope = try {
        Json.parseToJsonElement(response) as? JsonObject
    } catch (e: SerializationException) {
        null
    } ?: return malformed
    val ok = (envelope["ok"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    return when (ok) {
        true -> envelope["result"]?.let { EngineResult.Ok(it) } ?: malformed
        false -> {
            val error = envelope["error"] as? JsonObject ?: return malformed
            val code = error.string("code") ?: return malformed
            val message = error.string("message") ?: return malformed
            EngineResult.Err(code, message, error["detail"] as? JsonObject)
        }
        null -> malformed
    }
}

/** The value of [key] if it is a JSON string, else null. */
fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
