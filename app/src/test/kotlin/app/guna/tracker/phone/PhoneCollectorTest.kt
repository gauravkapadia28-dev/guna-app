package app.guna.tracker.phone

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import java.time.Instant
import java.time.LocalDate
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
        override var unlocksSupported: Boolean = true,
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
        val days = mutableMapOf<PhoneSignal, LocalDate>()
        override fun day(signal: PhoneSignal) = days[signal]
        override fun setDay(signal: PhoneSignal, date: LocalDate) {
            days[signal] = date
        }
    }

    /** Every source readable, with a screen event at noon on each of the given days. */
    private fun allOn(vararg dates: String) = FakeSource(
        usage = PhoneRead.Data(
            dates.map { UsageEvent(Instant.parse("${it}T12:00:00Z"), UsageType.RESUMED, "a") },
        ),
        calendar = PhoneRead.Data(emptyList()),
        calls = PhoneRead.Data(emptyList()),
    )

    private val dayKinds = listOf("app_use_day", "media_minutes_day", "calendar_day", "calls_day")

    private fun marked(date: String) = MemoryWatermark().apply {
        listOf(PhoneSignal.APP_USE, PhoneSignal.MEDIA, PhoneSignal.CALENDAR, PhoneSignal.CALLS)
            .forEach { setDay(it, LocalDate.parse(date)) }
    }

    private fun written(engine: EngineFake, kind: String) =
        refs(engine).filter { it.startsWith("phone:$kind:") }.map { it.substringAfterLast(':') }

    private val lastTenDays = (24..31).map { "2025-12-$it" } + listOf("2026-01-01", "2026-01-02")

    @Test
    fun aThreeDayGapIsFilledOnceForEveryDayTotal() = runTest {
        val engine = engine()
        val mark = marked("2025-12-30")
        val collector = collector(allOn(*lastTenDays.toTypedArray()), engine, mark)

        collector.collect()

        val missed = listOf("2025-12-31", "2026-01-01", "2026-01-02")
        assertEquals(missed, written(engine, "app_use_day"))
        assertEquals(missed, written(engine, "media_minutes_day"))
        assertEquals(missed, written(engine, "calls_day"))
        assertEquals(missed + "2026-01-03", written(engine, "calendar_day"))

        engine.calls.clear()
        collector.collect()

        // Only today's calendar total, which follows the calendar until the day is over.
        assertEquals(listOf("phone:calendar_day:2026-01-03"), refs(engine))
    }

    @Test
    fun aLongGapIsFilledForTheLastSevenDaysOnly() = runTest {
        val engine = engine()

        collector(allOn(*lastTenDays.toTypedArray()), engine, marked("2025-12-23")).collect()

        val week = lastTenDays.takeLast(7)
        for (kind in dayKinds - "calendar_day") assertEquals(kind, week, written(engine, kind))
        assertEquals(week + "2026-01-03", written(engine, "calendar_day"))
    }

    @Test
    fun aSignalThatIsOffKeepsItsMark() = runTest {
        val engine = engine()
        val mark = marked("2025-12-30")

        val statuses = collector(FakeSource(), engine, mark).collect()

        assertEquals("no_permission", statuses["calls_day"])
        assertEquals(emptyList<Any>(), engine.calls)
        assertEquals(marked("2025-12-30").days, mark.days)
    }

    @Test
    fun aDayWithoutUsageEventsIsLeftUnwritten() = runTest {
        val engine = engine()
        val mark = marked("2025-12-30")

        collector(allOn("2026-01-01"), engine, mark).collect()

        assertEquals(listOf("2026-01-01"), written(engine, "app_use_day"))
        assertEquals(listOf("2026-01-01"), written(engine, "media_minutes_day"))
        assertEquals(LocalDate.parse("2026-01-01"), mark.days[PhoneSignal.APP_USE])
    }

    @Test
    fun aFailedWriteKeepsTheMark() = runTest {
        val engine = EngineFake(emptyMap())
        val mark = marked("2025-12-30")

        val statuses = collector(allOn("2025-12-31"), engine, mark).collect()

        assertEquals("error", statuses["calls_day"])
        assertEquals(marked("2025-12-30").days, mark.days)
    }

    @Test
    fun afterARestoreTheLastWeekIsReadAgain() = runTest {
        val engine = engine()
        val mark = marked("2026-01-02")
        mark.rewind()

        collector(allOn(*lastTenDays.toTypedArray()), engine, mark).collect()

        assertEquals(lastTenDays.takeLast(7), written(engine, "calls_day"))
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
                "unlock" to "no_permission",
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
    fun unlocksAreWrittenAsExactInstantsWithTheEpochMillisRef() = runTest {
        val first = now.minusSeconds(120)
        val second = now.minusSeconds(60)
        val source = FakeSource(
            usage = PhoneRead.Data(
                listOf(
                    UsageEvent(second, UsageType.UNLOCK),
                    UsageEvent(first, UsageType.UNLOCK),
                    UsageEvent(first, UsageType.UNLOCK),
                ),
            ),
        )
        val engine = engine()

        collector(source, engine).collect()

        assertEquals(
            listOf("phone:unlock:${first.toEpochMilli()}", "phone:unlock:${second.toEpochMilli()}"),
            refs(engine),
        )
        assertEquals(
            json(
                """{"kind":"unlock","payload":{},""" +
                    """"occurred":{"start":"$first","end":"$first","tz":"UTC"},""" +
                    """"external_ref":"phone:unlock:${first.toEpochMilli()}",""" +
                    """"modified_at":"$first"}""",
            ),
            engine.calls.first().second,
        )
    }

    @Test
    fun aRerunWritesTheSameUnlockRefsSoTheStoreDedupes() = runTest {
        val at = now.minusSeconds(60)
        val source = FakeSource(usage = PhoneRead.Data(listOf(UsageEvent(at, UsageType.UNLOCK))))
        val engine = engine()
        val collector = collector(source, engine)

        collector.collect()
        val first = refs(engine)
        engine.calls.clear()
        collector.collect()

        assertEquals(listOf("phone:unlock:${at.toEpochMilli()}"), first)
        assertEquals(first, refs(engine))
    }

    @Test
    fun unlocksAreNoSourceBelowApi28() = runTest {
        val engine = engine()
        val source = FakeSource(unlocksSupported = false, usage = PhoneRead.Data(emptyList()))

        val statuses = collector(source, engine).collect()

        assertEquals("no_source", statuses["unlock"])
        assertEquals(emptyList<Any>(), engine.calls)
    }

    @Test
    fun aHeartbeatWithoutSignalsLeavesTheFieldOut() = runTest {
        val engine = engine()

        heartbeat(engine, BEAT_APP_OPEN, now)

        assertNull(engine.calls.single().second["signals"])
    }
}
