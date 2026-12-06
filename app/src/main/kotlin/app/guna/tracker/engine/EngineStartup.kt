package app.guna.tracker.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** What `engine.info` reports; [numpy] is null when it isn't importable. */
data class EngineInfo(val engine: String, val python: String, val numpy: String?)

sealed interface StartupState {
    data class Ready(val info: EngineInfo) : StartupState
    data class Failed(val message: String) : StartupState
}

/** Checks the bridge version, then opens the store at [dbPath] (ADR-001 sections 1 and 2). */
suspend fun startEngine(engine: Engine, dbPath: String, debug: Boolean): StartupState {
    val info = when (val answer = engine.call("engine.info")) {
        is EngineResult.Err -> return failed("engine.info", answer)
        is EngineResult.Ok -> answer.result as? JsonObject
    } ?: return StartupState.Failed("engine.info gave no information")

    val versions = (info["bridge_versions"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.intOrNull }
    if (BRIDGE_VERSION !in versions) {
        return StartupState.Failed(
            "The engine speaks bridge versions $versions; this app needs version $BRIDGE_VERSION",
        )
    }
    val version = info.string("engine")
    val python = info.string("python")
    if (version == null || python == null) {
        return StartupState.Failed("engine.info is missing the engine or Python version")
    }

    val args = buildJsonObject {
        put("path", dbPath)
        put("debug", debug)
    }
    val opened = engine.call("engine.open", args)
    if (opened is EngineResult.Err) return failed("engine.open", opened)
    return StartupState.Ready(EngineInfo(version, python, info.string("numpy")))
}

private fun failed(op: String, error: EngineResult.Err) =
    StartupState.Failed("$op failed (${error.code}): ${error.message}")
