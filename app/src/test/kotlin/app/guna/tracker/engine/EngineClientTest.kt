package app.guna.tracker.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineClientTest {
    private fun client(handle: (String) -> String) = EngineClient(Dispatchers.Unconfined, handle)

    @Test
    fun sendsTheEnvelopeAndReadsAResult() = runTest {
        var sent = ""
        val result = client {
            sent = it
            """{"v":1,"id":"x","ok":true,"result":{"entries":[]}}"""
        }.call("store.current", buildJsonObject { put("kind", "bowel") })

        val request = Json.parseToJsonElement(sent).jsonObject
        assertEquals("1", request.getValue("v").jsonPrimitive.content)
        assertEquals("store.current", request.string("op"))
        assertEquals("bowel", request.getValue("args").jsonObject.string("kind"))
        assertTrue(request.string("id")!!.isNotEmpty())
        assertTrue(result is EngineResult.Ok)
    }

    @Test
    fun readsAnError() = runTest {
        val result = client {
            """{"v":1,"id":"x","ok":false,"error":{"code":"invalid_payload","message":"bad","detail":{"field":"bristol"}}}"""
        }.call("store.record")

        val detail = JsonObject(mapOf("field" to JsonPrimitive("bristol")))
        assertEquals(EngineResult.Err("invalid_payload", "bad", detail), result)
    }

    @Test
    fun readsAnErrorWithNullDetail() {
        val result = parseResponse(
            """{"v":1,"id":null,"ok":false,"error":{"code":"not_open","message":"m","detail":null}}""",
        )
        assertEquals(EngineResult.Err("not_open", "m"), result)
    }

    @Test
    fun malformedAnswersAreErrors() {
        val answers = listOf(
            "",
            "not json",
            "{\"ok\":",
            "[]",
            "{}",
            """{"ok":"true","result":1}""",
            """{"ok":true}""",
            """{"ok":false}""",
            """{"ok":false,"error":{"code":7,"message":"m"}}""",
        )
        for (answer in answers) {
            val result = parseResponse(answer)
            assertEquals(answer, CODE_MALFORMED_RESPONSE, (result as EngineResult.Err).code)
        }
    }

    @Test
    fun aThrowingCallBecomesAnError() = runTest {
        val result = client { throw IllegalStateException("no Python") }.call("engine.info")
        assertEquals(EngineResult.Err(CODE_CALL_FAILED, "no Python"), result)
    }
}
