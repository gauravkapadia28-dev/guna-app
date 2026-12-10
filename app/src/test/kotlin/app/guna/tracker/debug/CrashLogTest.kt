package app.guna.tracker.debug

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.StartupState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

class CrashLogTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun log(folder: File = File(temporary.root, "crash")) =
        CrashLog(folder, { "test build" }, { Instant.parse("2026-01-02T08:10:00Z") })

    @Test
    fun anUncaughtExceptionIsWrittenAndThenHandedOn() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        val handedOn = mutableListOf<Throwable>()
        val folder = File(temporary.root, "crash")
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, error -> handedOn += error }
            log(folder).install()
            thread { throw IllegalStateException("synthetic failure") }.join()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }

        val record = File(folder, "last.txt").readText()
        assertTrue(record.startsWith("Time: 2026-01-02T08:10:00Z\nBuild: test build\n"))
        assertTrue("IllegalStateException: synthetic failure" in record)
        assertEquals("synthetic failure", handedOn.single().message)
    }

    @Test
    fun keepsTheLastThreeNewestFirst() {
        val log = log()
        (1..5).forEach { log.record(RuntimeException("number $it")) }

        val folder = File(temporary.root, "crash")
        assertEquals(KEPT_CRASHES, folder.list()!!.size)
        assertTrue("number 5" in log.latest()!!)
        assertTrue("number 3" in File(folder, "earlier-2.txt").readText())

        log.clear()
        assertNull(log.latest())
        assertEquals(0, folder.list()!!.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theViewModelShowsTheRecordEvenWhenTheEngineCannotStart() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val log = log()
            val model = DebugViewModel(EngineFake(emptyMap()), crashLog = log) {
                StartupState.Failed("no engine")
            }
            model.refreshCrash()
            assertNull(model.crash.value)

            log.record(RuntimeException("synthetic failure"))
            model.refreshCrash()
            assertTrue("synthetic failure" in model.crash.value!!)

            model.clearCrash()
            assertNull(model.crash.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
