package app.guna.tracker.phone

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** All data is fake and synthetic. */
class PhoneCollectorTest {
    private val now = Instant.parse("2026-01-03T09:00:00Z")

    private class FakeSource(
        var usage: PhoneRead<List<UsageEvent>> = PhoneRead.Off("no_permission"),
        var calendar: PhoneRead<List<CalendarInstance>> = PhoneRead.Off("no_permission"),
        var calls: PhoneRead<List<CallRow>> = PhoneRead.Off("no_permission"),
        var pressure: PhoneRead<Double?> = PhoneRead.Off("no_sensor"),
    ) : PhoneSource {
        override fun usage(from: Instant, to: Instant) = usage
        override fun category(pkg: String) = "other"
        override fun calendar(from: Instant, to: Instant) = calendar
        override fun calls(from: Instant, to: Instant) = calls
        override suspend fun pressure() = pressure
    }

    private class MemoryWatermark : Watermark {
        override var screen: Instant? = null
    }

    private fun engine() = EngineFake(
        mapOf(
            "store.record_passive" to Fixtures.ok("""{"status":"added","entry_id":"a1","version":1}"""),
            "store.heartbeat" to Fixtures.ok("""{"what":"app_open","at":"2026-01-03T09:00:00Z"}"""),
        ),
    )

    private fun collector(source: PhoneSource, engine: EngineFake, mark: Watermark = MemoryWatermark()) =
        PhoneCollector(source, engine, mark, { ZoneId.of("UTC") }, { now })

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun refs(engine: EngineFake) =
        engine.calls.map { (it.second["external_ref"] as JsonPrimitive).content }

    @Test
    fun signalsThatCannotBeReadWriteNothing() = runTest {
        val engine = engine()

        val statuses = collector(FakeSource(), engine).collect()

        assertEquals(
            mapOf(
                "screen_session" to "no_permission",
                "app_use_day" to "no_permission",
                "media_minutes_day" to "no_permission",
                "barometer" to "no_sensor",
                "calendar_day" to "no_permission",
                "calls_day" to "no_permission",
            ),
            statuses,
        )
        assertEquals(emptyList<Any>(), engine.calls)
    }

    @Test
    fun dayTotalsAreKeyedByDayAndCoverTheWholeDay() = runTest {
        val engine = engine()
        val source = FakeSource(calls = PhoneRead.Data(listOf(CallRow(now.minusSeconds(86_400), 120))))

        collector(source, engine).collect()

        assertEquals(
            json(
                """{"kind":"calls_day","payload":{"calls":1,"minutes":2,"covered_minutes":1440},""" +
                    """"occurred":{"start":"2026-01-02T00:00:00Z","end":"2026-01-03T00:00:00Z",""" +
                    """"tz":"UTC"},"external_ref":"phone:calls_day:2026-01-02",""" +
                    """"modified_at":"2026-01-03T00:00:00Z"}""",
            ),
            engine.calls.single().second,
        )
    }

    @Test
    fun calendarWritesYesterdayAndToday() = runTest {
        val engine = engine()

        collector(FakeSource(calendar = PhoneRead.Data(emptyList())), engine).collect()

        assertEquals(
            listOf("phone:calendar_day:2026-01-02", "phone:calendar_day:2026-01-03"),
            refs(engine),
        )
        assertEquals(
            JsonPrimitive("2026-01-03T09:00:00Z"),
            engine.calls.last().second["modified_at"],
        )
    }

    @Test
    fun anOpenScreenSessionIsReadAgainFromItsStart() = runTest {
        val on = now.minusSeconds(600)
        val off = now.minusSeconds(300)
        val again = now.minusSeconds(100)
        val source = FakeSource(
            usage = PhoneRead.Data(
                listOf(
                    UsageEvent(on, UsageType.SCREEN_ON),
                    UsageEvent(off, UsageType.SCREEN_OFF),
                    UsageEvent(again, UsageType.SCREEN_ON),
                ),
            ),
        )
        val engine = engine()
        val mark = MemoryWatermark()

        collector(source, engine, mark).collect()

        assertEquals(listOf("phone:screen_session:${on.epochSecond}"), refs(engine))
        assertEquals(json("""{"seconds":300}"""), engine.calls.single().second["payload"])
        assertEquals(again, mark.screen)
    }

    @Test
    fun aHeartbeatWithoutSignalsLeavesTheFieldOut() = runTest {
        val engine = engine()

        heartbeat(engine, BEAT_APP_OPEN, now)

        assertNull(engine.calls.single().second["signals"])
    }
}
