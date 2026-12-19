package app.guna.tracker.health

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class SourcePriorityTest {
    private val zone = ZoneId.of("UTC")
    private val t0 = Instant.parse("2026-01-05T08:00:00Z")
    private val t1 = Instant.parse("2026-01-05T09:00:00Z")

    @Test
    fun passiveAggregateUsesPriorityOrderAndDropsPartialOverlap() {
        val phone = HcRecord.Steps("p1", t1, t0, t1, 500, origin = "com.phone")
        val watch = HcRecord.Steps("w1", t1, t0.plusSeconds(1800), t1.plusSeconds(1800), 620, origin = "com.watch")
        val later = HcRecord.Steps("p2", t1, t1.plusSeconds(1800), t1.plusSeconds(3600), 200, origin = "com.phone")
        val chosen = reconcilePassiveWrites(
            Signal.STEPS,
            listOf(phone, watch, later),
            listOf("com.watch", "com.phone"),
            zone,
        )
        assertEquals(listOf("w1", "p2"), chosen.map { it.first.id })
    }

    @Test
    fun sleepSourcesAlwaysStaySideBySide() {
        val phone = HcRecord.Sleep("p1", t1, t0, t1, origin = "com.phone")
        val watch = HcRecord.Sleep("w1", t1, t0, t1, origin = "com.watch")
        val kept = reconcilePassiveWrites(
            Signal.SLEEP,
            listOf(phone, watch),
            listOf("com.watch", "com.phone"),
            zone,
        )
        assertEquals(listOf("p1", "w1"), kept.map { it.first.id })
    }
}
