package app.guna.tracker.engine

import kotlinx.serialization.json.JsonObject

/** Answers each op from a canned response envelope, read by the real parser. */
class EngineFake(private val responses: Map<String, String>) : Engine {
    val calls = mutableListOf<Pair<String, JsonObject>>()

    override suspend fun call(op: String, args: JsonObject): EngineResult {
        calls += op to args
        return parseResponse(responses[op] ?: error("no canned answer for $op"))
    }

    companion object {
        const val INFO = """{"v":1,"id":"1","ok":true,"result":{"engine":"0.1.0","bridge_versions":[1],"schema_version":1,"python":"3.13.1","numpy":null}}"""
        const val OPEN = """{"v":1,"id":"1","ok":true,"result":{"schema_version":1,"path":"/tmp/guna.db"}}"""
    }
}
