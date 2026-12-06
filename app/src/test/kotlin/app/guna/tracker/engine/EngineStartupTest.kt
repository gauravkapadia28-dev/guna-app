package app.guna.tracker.engine

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineStartupTest {
    @Test
    fun opensTheStoreAfterTheVersionCheck() = runTest {
        val fake = EngineFake(mapOf("engine.info" to EngineFake.INFO, "engine.open" to EngineFake.OPEN))
        val state = startEngine(fake, "/tmp/guna.db", debug = true)

        assertEquals(StartupState.Ready(EngineInfo("0.1.0", "3.13.1", null)), state)
        assertEquals(listOf("engine.info", "engine.open"), fake.calls.map { it.first })
        assertEquals("/tmp/guna.db", fake.calls.last().second.string("path"))
    }

    @Test
    fun anUnknownBridgeVersionNeverOpensTheStore() = runTest {
        val info = EngineFake.INFO.replace("\"bridge_versions\":[1]", "\"bridge_versions\":[2]")
        val fake = EngineFake(mapOf("engine.info" to info))

        assertTrue(startEngine(fake, "/tmp/guna.db", debug = false) is StartupState.Failed)
        assertEquals(listOf("engine.info"), fake.calls.map { it.first })
    }

    @Test
    fun aFailedOpenIsReported() = runTest {
        val open = """{"v":1,"id":"1","ok":false,"error":{"code":"internal","message":"disk","detail":null}}"""
        val fake = EngineFake(mapOf("engine.info" to EngineFake.INFO, "engine.open" to open))

        val state = startEngine(fake, "/tmp/guna.db", debug = false)
        assertEquals(StartupState.Failed("engine.open failed (internal): disk"), state)
    }
}
