package app.guna.tracker

import org.junit.Assert.assertEquals
import org.junit.Test

class EngineStatusTest {
    @Test
    fun showsVersion() {
        assertEquals("Engine version: 0.1.0 (ok=true)", describeEngine("0.1.0", true))
    }

    @Test
    fun handlesMissingAnswer() {
        assertEquals("Engine did not answer", describeEngine(null, false))
    }
}
