package app.guna.tracker.health

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class SourcePriorityTest {
    private val t0 = Instant.parse("2026-01-05T08:00:00Z")
    private val t1 = Instant.parse("2026-01-05T09:00:00Z")

    @Test
    fun passiveAggregateUsesPriorityOrder() {
        val phone = HcRecord.Steps("p1", t1, t0, t1, 500, origin = "com.phone")
        val watch = HcRecord.Steps("w1", t1, t0, t1, 620, origin = "com.watch")
        val chosen = applySourcePriority(Signal.STEPS, listOf(phone, watch), listOf("com.watch", "com.phone"))
        assertEquals(listOf("w1"), chosen.map { it.id })
    }

    @Test
    fun sleepSourcesAlwaysStaySideBySide() {
        val phone = HcRecord.Sleep("p1", t1, t0, t1, origin = "com.phone")
        val watch = HcRecord.Sleep("w1", t1, t0, t1, origin = "com.watch")
        val kept = applySourcePriority(Signal.SLEEP, listOf(phone, watch), listOf("com.watch", "com.phone"))
        assertEquals(listOf("p1", "w1"), kept.map { it.id })
    }
}
