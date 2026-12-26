package app.guna.tracker.settings

import app.guna.tracker.engine.EngineFake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun ok(result: String) = """{"v":1,"id":"1","ok":true,"result":$result}"""

    private fun model(engine: EngineFake) = SettingsViewModel(engine, Dispatchers.Unconfined)

    @Test
    fun anImportShowsItsCounts() {
        val none = """{"added":0,"updated":0,"unchanged":0}"""
        val dishes = """{"added":2,"updated":0,"unchanged":0}"""
        val engine = EngineFake(
            mapOf(
                "pack.import" to ok(
                    """{"added":2,"updated":0,"unchanged":0,"by_section":""" +
                        """{"medicines":$none,"phase_history":$none,"dishes":$dishes}}""",
                ),
            ),
        )
        val model = model(engine)

        model.importPack { "﻿{\"pack_version\":1}".encodeToByteArray() }

        val message = model.state.value.message!!
        assertTrue(message.startsWith("Imported: 2 added, 0 updated, 0 unchanged"))
        assertTrue("Dishes: 2 added" in message)
        assertEquals("{\"pack\":{\"pack_version\":1}}", engine.calls.single().second.toString())
    }

    @Test
    fun aBadPackShowsTheFirstErrorPath() {
        val error = """{"code":"invalid_args","message":"dishes[0].name: is required"}"""
        val model = model(
            EngineFake(mapOf("pack.import" to """{"v":1,"id":"1","ok":false,"error":$error}""")),
        )

        model.importPack { "{}".encodeToByteArray() }

        assertEquals("Not imported: dishes[0].name: is required", model.state.value.message)
    }

    @Test
    fun aFileThatIsNotAJsonObjectNeverReachesTheEngine() {
        val engine = EngineFake(emptyMap())
        val model = model(engine)

        model.importPack { "[1, 2]".encodeToByteArray() }

        assertTrue(model.state.value.message!!.startsWith("Not imported"))
        assertTrue(engine.calls.isEmpty())
    }

    @Test
    fun thePassphraseMustBeTypedTwiceAlike() {
        val model = model(EngineFake(emptyMap()))

        assertFalse(model.preparePassphrase("", ""))
        assertFalse(model.preparePassphrase("one-two-three", "one-two-four"))
        assertTrue(model.preparePassphrase("one-two-three", "one-two-three"))
    }

    @Test
    fun aNewPassphraseNeedsAtLeastEightCharacters() {
        val model = model(EngineFake(emptyMap()))

        assertFalse(model.preparePassphrase("short", "short"))
        assertEquals("Use at least 8 characters.", model.state.value.message)
        assertTrue(model.preparePassphrase("eightchr", "eightchr"))
    }

    @Test
    fun anExportWritesTheEncryptedDumpAndForgetsThePassphrase() {
        val model = model(EngineFake(mapOf("export.dump" to ok("""{"format":"guna-export"}"""))))
        var written: ByteArray? = null
        var discarded = 0

        model.preparePassphrase("synthetic", "synthetic")
        model.export(write = { written = it }, discard = { discarded++ })

        assertEquals("Exported.", model.state.value.message)
        assertEquals(
            "{\"format\":\"guna-export\"}",
            ExportCrypto.decrypt(written!!, "synthetic").decodeToString(),
        )
        assertEquals(0, discarded)

        model.export(write = { written = null }, discard = { discarded++ })
        assertEquals(1, discarded)
        assertTrue(written != null)
    }

    @Test
    fun aFailedExportRemovesTheNewFile() {
        val error = """{"code":"internal","message":"boom"}"""
        val model = model(
            EngineFake(mapOf("export.dump" to """{"v":1,"id":"1","ok":false,"error":$error}""")),
        )
        var discarded = 0

        model.preparePassphrase("synthetic", "synthetic")
        model.export(write = { error("nothing to write") }, discard = { discarded++ })

        assertEquals("Nothing was exported: boom", model.state.value.message)
        assertEquals(1, discarded)
    }
}
