package app.guna.tracker.health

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

/** All records are fake and synthetic. */
class HealthCollectorTest {
    private val zone = ZoneId.of("UTC")
    private val start = Instant.parse("2026-01-02T01:00:00Z")
    private val end = Instant.parse("2026-01-02T08:00:00Z")
    private val modified = Instant.parse("2026-01-02T09:00:00Z")

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun at(minutes: Long) = start.plusSeconds(minutes * 60)

    private fun stages(vararg awake: Boolean?) = awake.mapIndexed { i, a -> HcStage(at(i * 10L), a) }

    private fun args(signal: Signal, record: HcRecord) = passiveWrites(signal, record, zone).single().args

    @Test
    fun sleepBecomesADraftAndLeavesAwakeningsOutWithoutStages() {
        val written = args(Signal.SLEEP, HcRecord.Sleep("r1", modified, start, end))

        assertEquals(
            json(
                """{"kind":"sleep","payload":{},"occurred":{"start":"2026-01-02T01:00:00Z",""" +
                    """"end":"2026-01-02T08:00:00Z","tz":"UTC"},"external_ref":"hc:sleep:r1",""" +
                    """"modified_at":"2026-01-02T09:00:00Z","source":"draft"}""",
            ),
            written,
        )
    }

    @Test
    fun awakeningsCountOnlySpellsInsideTheSleep() {
        assertEquals(2, awakenings(stages(true, false, true, true, false, true, false, true)))
        assertEquals(0, awakenings(stages(true, false, false)))
        assertNull(awakenings(stages(null, null)))
        assertNull(awakenings(emptyList()))
    }

    @Test
    fun wakeBoutsAreAwakeRunsWithSleepOnBothSides() {
        val bout = Instant.parse("2026-01-02T02:00:00Z") to Instant.parse("2026-01-02T02:15:00Z")
        val record = listOf(
            HcStage(Instant.parse("2026-01-01T23:00:00Z"), false),
            HcStage(Instant.parse("2026-01-02T02:00:00Z"), true),
            HcStage(Instant.parse("2026-01-02T02:10:00Z"), true),
            HcStage(Instant.parse("2026-01-02T02:15:00Z"), false),
            // Trailing awake: no sleep stage after it, so it is not inside.
            HcStage(Instant.parse("2026-01-02T06:00:00Z"), true),
        )

        assertEquals(listOf(bout), wakeBouts(record))
        assertNull(wakeBouts(emptyList()))
        assertNull(wakeBouts(stages(true, true)))
        assertEquals(emptyList<Pair<Instant, Instant>>(), wakeBouts(stages(false, false)))
    }

    @Test
    fun sleepDraftCarriesWakeBoutsInTheIntervalListShape() {
        val record = HcRecord.Sleep(
            "r1",
            modified,
            start,
            end,
            listOf(
                HcStage(Instant.parse("2026-01-02T01:00:00Z"), false),
                HcStage(Instant.parse("2026-01-02T02:00:00Z"), true),
                HcStage(Instant.parse("2026-01-02T02:10:00Z"), true),
                HcStage(Instant.parse("2026-01-02T02:15:00Z"), false),
            ),
        )
        val written = args(Signal.SLEEP, record)

        assertEquals(
            json(
                """{"kind":"sleep","payload":{"awakenings":1,"wake_bouts":[""" +
                    """{"start":"2026-01-02T02:00:00Z","end":"2026-01-02T02:15:00Z",""" +
                    """"from":"health_connect"}]},"occurred":{"start":"2026-01-02T01:00:00Z",""" +
                    """"end":"2026-01-02T08:00:00Z","tz":"UTC"},"external_ref":"hc:sleep:r1",""" +
                    """"modified_at":"2026-01-02T09:00:00Z","source":"draft"}""",
            ),
            written,
        )
    }

    @Test
    fun wakeBoutsAreClippedToTheRecordWholeSecondsAndNeverEmpty() {
        val sleepStart = Instant.parse("2026-01-02T01:00:00Z")
        val sleepEnd = Instant.parse("2026-01-02T03:00:00Z")
        val stages = listOf(
            HcStage(Instant.parse("2026-01-02T00:30:00Z"), false),
            HcStage(Instant.parse("2026-01-02T00:40:00Z"), true),
            HcStage(Instant.parse("2026-01-02T01:10:00Z"), false),
            HcStage(Instant.parse("2026-01-02T02:00:00.400Z"), true),
            HcStage(Instant.parse("2026-01-02T02:05:30.900Z"), false),
            HcStage(Instant.parse("2026-01-02T02:30:00Z"), true),
            HcStage(Instant.parse("2026-01-02T02:30:00Z"), false),
        )
        assertEquals(
            listOf(
                Instant.parse("2026-01-02T01:00:00Z") to Instant.parse("2026-01-02T01:10:00Z"),
                Instant.parse("2026-01-02T02:00:00Z") to Instant.parse("2026-01-02T02:05:30Z"),
            ),
            wakeBouts(stages, sleepStart to sleepEnd),
        )
    }

    @Test
    fun sleepWithoutAnAsleepStageOrWithNoInsideRunHasNoBouts() {
        val awakeOnly = args(
            Signal.SLEEP,
            HcRecord.Sleep("r1", modified, start, end, stages(true, true)),
        )
        val noRun = args(
            Signal.SLEEP,
            HcRecord.Sleep("r2", modified, start, end, stages(false, false)),
        )

        assertEquals(json("{}"), awakeOnly["payload"])
        assertEquals(json("""{"awakenings":0,"wake_bouts":[]}"""), noRun["payload"])
    }

    @Test
    fun exerciseCarriesItsTypeAndAPlaceholderIntensity() {
        val written = args(Signal.EXERCISE, HcRecord.Exercise("r1", modified, start, end, ExerciseType.OTHER))

        assertEquals(json("""{"type":"other","intensity":"moderate"}"""), written["payload"])
        assertEquals(JsonPrimitive("draft"), written["source"])
    }

    @Test
    fun sexualActivityIsAnEmptyDraftAndStepsAreMeasurements() {
        val activity = args(Signal.SEXUAL_ACTIVITY, HcRecord.SexualActivity("r1", modified, start))
        val steps = args(Signal.STEPS, HcRecord.Steps("r2", modified, start, end, 40))

        assertEquals(json("{}"), activity["payload"])
        assertEquals(JsonPrimitive("draft"), activity["source"])
        assertEquals(json("""{"count":40}"""), steps["payload"])
        assertEquals(JsonPrimitive("passive"), steps["source"])
    }

    @Test
    fun heartRateIsSummedUpPerQuarterHour() {
        val record = HcRecord.HeartRate("r1", modified, listOf(at(1) to 60L, at(2) to 71L, at(16) to 80L))
        val writes = passiveWrites(Signal.HEART_RATE, record, zone)

        assertEquals(
            listOf(
                "hc:heart_rate:r1:${start.epochSecond}",
                "hc:heart_rate:r1:${start.epochSecond + 900}",
            ),
            writes.map { it.externalRef },
        )
        assertEquals(json("""{"bpm_min":60,"bpm_avg":66,"bpm_max":71}"""), writes[0].args["payload"])
    }

    @Test
    fun bloodOxygenIsOnePointReading() {
        val writes = passiveWrites(Signal.SPO2, HcRecord.Spo2("r1", modified, start, 97.0), zone)

        assertEquals(listOf("hc:spo2:r1"), writes.map { it.externalRef })
        assertEquals(
            json(
                """{"kind":"spo2","payload":{"percent":97.0},"occurred":{"start":"2026-01-02T01:00:00Z",""" +
                    """"end":"2026-01-02T01:00:00Z","tz":"UTC"},"external_ref":"hc:spo2:r1",""" +
                    """"modified_at":"2026-01-02T09:00:00Z","source":"passive"}""",
            ),
            writes.single().args,
        )
    }

    @Test
    fun refusedBloodOxygenLeavesOtherSignalsReading() = runTest {
        val source = FakeSource(records = listOf(HcRecord.Steps("r1", modified, start, end, 5)))
        val engine = engine()

        val statuses = collector(source, engine, MapTokens()).collect()

        assertEquals("no_permission", statuses[Signal.SPO2])
        assertEquals("ok", statuses[Signal.STEPS])
        assertEquals(listOf("store.record_passive"), engine.calls.map { it.first })
    }

    private class FakeSource(
        var granted: Set<Signal> = setOf(Signal.STEPS),
        var records: List<HcRecord> = emptyList(),
        var page: ChangesPage = ChangesPage(emptyList(), "t2", hasMore = false, expired = false),
        var failing: Signal? = null,
        var present: Boolean = true,
    ) : HealthSource {
        val reads = mutableListOf<Signal>()

        override fun available() = present
        override suspend fun granted() = granted
        override suspend fun changesToken(signal: Signal) = "t1"
        override suspend fun read(signal: Signal, from: Instant, to: Instant): List<HcRecord> {
            if (signal == failing) error("broken")
            reads += signal
            return if (signal == Signal.STEPS) records else emptyList()
        }
        override suspend fun changes(signal: Signal, token: String) = page
    }

    private class MapTokens : TokenStore {
        val map = mutableMapOf<Signal, String>()
        override fun get(signal: Signal) = map[signal]
        override fun set(signal: Signal, token: String?) {
            if (token == null) map.remove(signal) else map[signal] = token
        }
    }

    private fun engine() = EngineFake(
        mapOf(
            "store.record_passive" to Fixtures.ok("""{"status":"added","entry_id":"a1","version":1}"""),
            "store.retract_external" to Fixtures.ok("""{"retracted":1}"""),
        ),
    )

    private fun collector(source: HealthSource, engine: EngineFake, tokens: TokenStore) =
        HealthCollector(source, engine, tokens, { zone }, { end })

    @Test
    fun oneRefusedOrFailedSignalDoesNotStopTheOthers() = runTest {
        val source = FakeSource(
            granted = setOf(Signal.SLEEP, Signal.STEPS),
            records = listOf(HcRecord.Steps("r1", modified, start, end, 5)),
            failing = Signal.SLEEP,
        )
        val engine = engine()
        val tokens = MapTokens()

        val statuses = collector(source, engine, tokens).collect()

        assertEquals("error", statuses[Signal.SLEEP])
        assertEquals("ok", statuses[Signal.STEPS])
        assertEquals("no_permission", statuses[Signal.HRV])
        assertEquals(listOf("store.record_passive"), engine.calls.map { it.first })
        assertEquals(mapOf(Signal.STEPS to "t1"), tokens.map)
    }

    @Test
    fun aLaterRunFollowsTheTokenAndRetractsDeletions() = runTest {
        val source = FakeSource(page = ChangesPage(listOf(HcChange.Delete("r9")), "t2", false, false))
        val engine = engine()
        val tokens = MapTokens().apply { set(Signal.STEPS, "t1") }

        collector(source, engine, tokens).collect()

        assertEquals(emptyList<Signal>(), source.reads)
        val (op, args) = engine.calls.single()
        assertEquals("store.retract_external", op)
        assertEquals(JsonPrimitive("hc:steps:r9"), args["external_ref"])
        assertEquals("t2", tokens.get(Signal.STEPS))
    }

    @Test
    fun anExpiredTokenReadsAgain() = runTest {
        val source = FakeSource(page = ChangesPage(emptyList(), "t2", false, expired = true))
        val tokens = MapTokens().apply { set(Signal.STEPS, "old") }

        collector(source, engine(), tokens).collect()

        assertEquals(listOf(Signal.STEPS), source.reads)
        assertEquals("t1", tokens.get(Signal.STEPS))
    }

    @Test
    fun withoutHealthConnectEverySignalHasNoSource() = runTest {
        val statuses = collector(FakeSource(present = false), engine(), MapTokens()).collect()

        assertEquals(Signal.entries.associateWith { "no_source" }, statuses)
    }
}
