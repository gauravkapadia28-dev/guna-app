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
import org.junit.Assert.assertTrue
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
    fun exerciseCarriesItsTypeOnlyAndAsksEffortOnceOnConfirm() {
        val written = args(Signal.EXERCISE, HcRecord.Exercise("r1", modified, start, end, ExerciseType.OTHER))

        assertEquals(json("""{"type":"other"}"""), written["payload"])
        assertEquals(JsonPrimitive("draft"), written["source"])
        assertEquals(JsonPrimitive(true), written["incomplete"])
        assertEquals(null, written["intensity"])
    }

    @Test
    fun originIsIncludedWhenKnownAndOmittedWhenUnknown() {
        val known = args(
            Signal.STEPS,
            HcRecord.Steps("r1", modified, start, end, 40, origin = "com.example.watch"),
        )
        val unknown = args(Signal.STEPS, HcRecord.Steps("r2", modified, start, end, 40))
        assertEquals(JsonPrimitive("com.example.watch"), known["origin"])
        assertEquals(null, unknown["origin"])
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
        assertEquals(
            json("""{"bpm_min":60,"bpm_avg":66,"bpm_max":71,"samples":2}"""),
            writes[0].args["payload"],
        )
        assertEquals(
            json("""{"bpm_min":80,"bpm_avg":80,"bpm_max":80,"samples":1}"""),
            writes[1].args["payload"],
        )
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
        assertEquals(listOf("store.record_passive"), engine.calls.map { it.first }.filterNot { it == "engine.info" })
    }

    private class FakeSource(
        var granted: Set<Signal> = setOf(Signal.STEPS),
        var records: List<HcRecord> = emptyList(),
        var bySignal: Map<Signal, List<HcRecord>> = emptyMap(),
        var page: ChangesPage = ChangesPage(emptyList(), "t2", hasMore = false, expired = false),
        var pages: Map<String, ChangesPage>? = null,
        var failingChangesToken: String? = null,
        var failing: Signal? = null,
        var present: Boolean = true,
        var unsupported: Set<Signal> = emptySet(),
        var stepTotals: Map<java.time.LocalDate, Long> = emptyMap(),
        var supportsAggregates: Boolean? = null,
        var failingAggregateDay: java.time.LocalDate? = null,
        var readRanges: MutableList<Triple<Signal, Instant, Instant>> = mutableListOf(),
    ) : HealthSource {
        val reads = mutableListOf<Signal>()

        override fun available() = present
        override fun supported(signal: Signal) = signal !in unsupported
        override fun supportsStepAggregates(): Boolean = supportsAggregates ?: stepTotals.isNotEmpty()
        override suspend fun granted() = granted
        override suspend fun changesToken(signal: Signal) = "t1"
        override suspend fun read(signal: Signal, from: Instant, to: Instant): List<HcRecord> {
            if (signal == failing) error("broken")
            reads += signal
            readRanges += Triple(signal, from, to)
            return bySignal[signal] ?: if (signal == Signal.STEPS) records else emptyList()
        }
        override suspend fun changes(signal: Signal, token: String): ChangesPage {
            if (token == failingChangesToken) error("changes failed")
            return pages?.get(token) ?: page
        }
        override suspend fun dailyStepTotals(
            origin: String?,
            from: Instant,
            to: Instant,
            zone: ZoneId,
        ): Map<java.time.LocalDate, Long> {
            val failDay = failingAggregateDay
            if (failDay != null) {
                val failStart = failDay.atStartOfDay(zone).toInstant()
                val failEnd = failDay.plusDays(1).atStartOfDay(zone).toInstant()
                if (from.isBefore(failEnd) && to.isAfter(failStart)) error("aggregate failed for $failDay")
            }
            return stepTotals
        }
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
            "engine.info" to EngineFake.INFO,
            "store.record_passive" to Fixtures.ok("""{"status":"added","entry_id":"a1","version":1}"""),
            "store.retract_external" to Fixtures.ok("""{"retracted":1}"""),
        ),
    )

    private fun collector(
        source: HealthSource,
        engine: EngineFake,
        tokens: TokenStore,
        priority: () -> List<String> = { emptyList() },
        provenance: ProvenanceStore = MemoryProvenanceStore(),
    ) = HealthCollector(source, engine, tokens, { zone }, { end }, sourcePriority = priority, provenance = provenance)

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
        assertEquals(listOf("store.record_passive"), engine.calls.map { it.first }.filterNot { it == "engine.info" })
        assertEquals(mapOf(Signal.STEPS to "t1"), tokens.map)
    }

    @Test
    fun aLaterRunFollowsTheTokenAndRetractsDeletions() = runTest {
        // Raw STEPS deletes reconcile daily aggregates via a read; draft deletes need no read.
        val stepsSource = FakeSource(page = ChangesPage(listOf(HcChange.Delete("r9")), "t2", false, false))
        val stepsEngine = engine()
        val stepsTokens = MapTokens().apply { set(Signal.STEPS, "t1") }
        collector(stepsSource, stepsEngine, stepsTokens).collect()
        assertEquals(listOf(Signal.STEPS), stepsSource.reads)
        val (op, args) = stepsEngine.calls.filterNot { it.first == "engine.info" }.single()
        assertEquals("store.retract_external", op)
        assertEquals(JsonPrimitive("hc:steps:r9"), args["external_ref"])
        assertEquals("t2", stepsTokens.get(Signal.STEPS))

        val sleepSource = FakeSource(
            granted = setOf(Signal.SLEEP),
            page = ChangesPage(listOf(HcChange.Delete("sl9")), "t2", false, false),
        )
        val sleepEngine = engine()
        val sleepTokens = MapTokens().apply { set(Signal.SLEEP, "t1") }
        collector(sleepSource, sleepEngine, sleepTokens).collect()
        assertEquals(emptyList<Signal>(), sleepSource.reads)
        val (sleepOp, sleepArgs) = sleepEngine.calls.filterNot { it.first == "engine.info" }.single()
        assertEquals("store.retract_external", sleepOp)
        assertEquals(JsonPrimitive("hc:sleep:sl9"), sleepArgs["external_ref"])
        assertEquals("t2", sleepTokens.get(Signal.SLEEP))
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

    @Test
    fun unsupportedFeatureIsReportedAsNoSensorAndNotRead() = runTest {
        val source = FakeSource(
            granted = setOf(Signal.SKIN_TEMP, Signal.STEPS),
            records = listOf(HcRecord.Steps("r1", modified, start, end, 5)),
            unsupported = setOf(Signal.SKIN_TEMP),
        )
        val statuses = collector(source, engine(), MapTokens()).collect()
        assertEquals("no_sensor", statuses[Signal.SKIN_TEMP])
        assertEquals("ok", statuses[Signal.STEPS])
        assertEquals(listOf(Signal.STEPS), source.reads.filter { it != Signal.SLEEP })
    }

    @Test
    fun exerciseDraftSendsOriginAndIncompleteFlag() = runTest {
        val source = FakeSource(
            granted = setOf(Signal.EXERCISE),
            bySignal = mapOf(
                Signal.EXERCISE to listOf(
                    HcRecord.Exercise(
                        "e1", modified, start, end, ExerciseType.WALK, origin = "com.example.watch",
                    ),
                ),
            ),
        )
        val engine = engine()
        collector(source, engine, MapTokens()).collect()
        val args = engine.calls.single { it.first == "store.record_passive" }.second
        assertEquals(json("""{"type":"walk"}"""), args["payload"])
        assertEquals(JsonPrimitive(true), args["incomplete"])
        assertEquals(JsonPrimitive("com.example.watch"), args["origin"])
    }

    @Test
    fun stepsUseOneAuthoritativeDailyAggregateNeverRawRecords() = runTest {
        val day = java.time.LocalDate.of(2026, 1, 2)
        val source = FakeSource(
            granted = setOf(Signal.STEPS),
            bySignal = mapOf(
                Signal.STEPS to listOf(
                    HcRecord.Steps("r1", modified, start, start.plusSeconds(600), 100, origin = "com.phone"),
                    HcRecord.Steps("r2", modified, start, end, 620, origin = "com.watch"),
                ),
            ),
            stepTotals = mapOf(day to 650L),
        )
        val engine = engine()
        collector(source, engine, MapTokens(), priority = { listOf("com.watch", "com.phone") }).collect()
        val writes = engine.calls.filter { it.first == "store.record_passive" }
        assertEquals(1, writes.size)
        val args = writes.single().second
        assertEquals(JsonPrimitive("hc:steps:day:$day"), args["external_ref"])
        assertEquals(json("""{"count":650}"""), args["payload"])
        assertEquals(JsonPrimitive("com.watch"), args["origin"])
        assertEquals(JsonPrimitive("passive"), args["source"])
    }

    @Test
    fun priorityChangeReconcilesOldSourceAwayAndWritesTheNewOne() = runTest {
        val hrv = listOf(
            HcRecord.Hrv("w1", modified, start, 50.0, origin = "com.watch"),
            HcRecord.Hrv("p1", modified, start, 60.0, origin = "com.phone"),
        )
        val source = FakeSource(granted = setOf(Signal.HRV), bySignal = mapOf(Signal.HRV to hrv))
        val engine = engine()
        val tokens = MapTokens()
        var priority = listOf("com.watch", "com.phone")
        val sharedProvenance = MemoryProvenanceStore()
        collector(source, engine, tokens, { priority }, sharedProvenance).collect()
        val firstWrites = engine.calls.filter { it.first == "store.record_passive" }
        assertEquals(1, firstWrites.size)
        assertEquals(JsonPrimitive("hc:hrv:w1"), firstWrites.single().second["external_ref"])
        engine.calls.clear()

        priority = listOf("com.phone", "com.watch")
        collector(source, engine, tokens, { priority }, sharedProvenance).collect()
        val retracted = engine.calls.filter { it.first == "store.retract_external" }
            .map { (it.second["external_ref"] as JsonPrimitive).content }
        assertTrue("hc:hrv:w1" in retracted)
        val writes = engine.calls.filter { it.first == "store.record_passive" }
        assertEquals(listOf("hc:hrv:p1"), writes.map { (it.second["external_ref"] as JsonPrimitive).content })
        assertEquals(JsonPrimitive("com.phone"), writes.single().second["origin"])
    }

    @Test
    fun deletingThePreferredSourcePromotesAnEligibleAlternative() = runTest {
        val watch = HcRecord.Hrv("w1", modified, start, 50.0, origin = "com.watch")
        val phone = HcRecord.Hrv("p1", modified, start, 60.0, origin = "com.phone")
        val source = FakeSource(
            granted = setOf(Signal.HRV),
            bySignal = mapOf(Signal.HRV to listOf(watch, phone)),
        )
        val engine = engine()
        val tokens = MapTokens()
        val priority = { listOf("com.watch", "com.phone") }
        val sharedProvenance = MemoryProvenanceStore()
        collector(source, engine, tokens, priority, sharedProvenance).collect()
        engine.calls.clear()

        // The watch record disappears from Health Connect; the change page reports its id.
        source.bySignal = mapOf(Signal.HRV to listOf(phone))
        source.page = ChangesPage(listOf(HcChange.Delete("w1")), "t2", hasMore = false, expired = false)
        collector(source, engine, tokens, priority, sharedProvenance).collect()

        val retracted = engine.calls.filter { it.first == "store.retract_external" }
            .map { (it.second["external_ref"] as JsonPrimitive).content }
        assertTrue("hc:hrv:w1" in retracted)
        val writes = engine.calls.filter { it.first == "store.record_passive" }
        assertEquals(listOf("hc:hrv:p1"), writes.map { (it.second["external_ref"] as JsonPrimitive).content })
    }

    @Test
    fun partlyOverlappingRecordsKeepTheirNonConflictingBuckets() = runTest {
        val watch = HcRecord.HeartRate(
            "w1", modified,
            listOf(at(1) to 60L, at(16) to 62L),
            origin = "com.watch",
        )
        val phone = HcRecord.HeartRate(
            "p1", modified,
            listOf(at(16) to 70L, at(31) to 72L),
            origin = "com.phone",
        )
        val source = FakeSource(
            granted = setOf(Signal.HEART_RATE),
            bySignal = mapOf(Signal.HEART_RATE to listOf(watch, phone)),
        )
        val engine = engine()
        collector(
            source, engine, MapTokens(), priority = { listOf("com.watch", "com.phone") },
        ).collect()

        val refs = engine.calls.filter { it.first == "store.record_passive" }
            .map { (it.second["external_ref"] as JsonPrimitive).content }
        val base = start.epochSecond
        assertEquals(
            listOf(
                "hc:heart_rate:w1:$base",
                "hc:heart_rate:w1:${base + 900}",
                "hc:heart_rate:p1:${base + 1800}",
            ),
            refs,
        )
    }

    @Test
    fun expiredTokenReReadsAndReconcilesWithoutDuplicates() = runTest {
        val hrv = listOf(HcRecord.Hrv("w1", modified, start, 50.0, origin = "com.watch"))
        val source = FakeSource(
            granted = setOf(Signal.HRV),
            bySignal = mapOf(Signal.HRV to hrv),
            page = ChangesPage(emptyList(), "t2", hasMore = false, expired = true),
        )
        val engine = engine()
        val tokens = MapTokens().apply { set(Signal.HRV, "old") }
        val shared = MemoryProvenanceStore()
        collector(source, engine, tokens, { listOf("com.watch") }, shared).collect()
        assertEquals(listOf(Signal.HRV), source.reads)
        assertEquals("t1", tokens.get(Signal.HRV))
        val writes = engine.calls.filter { it.first == "store.record_passive" }
        assertEquals(1, writes.size)
    }

    @Test
    fun rawStepsDeleteReconcilesDailyAggregateAndFailedReconcileKeepsDirtyRange() = runTest {
        val day = java.time.LocalDate.of(2026, 1, 2)
        val prevDay = java.time.LocalDate.of(2026, 1, 1)
        val midnightSpan = HcRecord.Steps(
            "s1",
            modified,
            Instant.parse("2026-01-01T23:30:00Z"),
            Instant.parse("2026-01-02T00:30:00Z"),
            400,
            origin = "com.watch",
        )
        val source = FakeSource(
            granted = setOf(Signal.STEPS),
            bySignal = mapOf(Signal.STEPS to listOf(midnightSpan)),
            stepTotals = mapOf(prevDay to 100L, day to 300L),
            supportsAggregates = true,
        )
        val engine = engine()
        val tokens = MapTokens()
        val prov = MemoryProvenanceStore()
        collector(source, engine, tokens, { listOf("com.watch") }, prov).collect()
        val initialWrites = engine.calls.filter { it.first == "store.record_passive" }
            .associate {
                (it.second["external_ref"] as JsonPrimitive).content to
                    ((it.second["occurred"] as JsonObject)["end"] as JsonPrimitive).content
            }
        // Midnight-spanning record covers both days; partial current day capped at clock() = end (08:00Z).
        assertEquals(setOf("hc:steps:day:$prevDay", "hc:steps:day:$day"), initialWrites.keys)
        assertEquals(end.toString(), initialWrites["hc:steps:day:$day"])

        // Delete raw record id 's1' (not in provenance under "day:*"): must reconcile and retract!
        engine.calls.clear()
        source.bySignal = emptyMap()
        source.stepTotals = emptyMap()
        source.page = ChangesPage(listOf(HcChange.Delete("s1")), "t2", hasMore = false, expired = false)
        // First fail reconcile read -> token must NOT advance and dirtyRange stays persisted.
        source.failing = Signal.STEPS
        val failed = collector(source, engine, tokens, { listOf("com.watch") }, prov).collect()
        assertEquals("error", failed[Signal.STEPS])
        assertEquals("t1", tokens.get(Signal.STEPS))
        assertTrue(prov.dirtyRange(Signal.STEPS) != null)

        // Retry succeeds -> retracts both day rows, clears dirtyRange, advances token to t2.
        source.failing = null
        val ok = collector(source, engine, tokens, { listOf("com.watch") }, prov).collect()
        assertEquals("ok", ok[Signal.STEPS])
        assertEquals("t2", tokens.get(Signal.STEPS))
        assertNull(prov.dirtyRange(Signal.STEPS))
        val retracted = engine.calls.filter { it.first == "store.retract_external" }
            .map { (it.second["external_ref"] as JsonPrimitive).content }
        assertTrue("hc:steps:day:$prevDay" in retracted && "hc:steps:day:$day" in retracted)
    }

    @Test
    fun draftUpsertDiscoversOriginsAndDbIdChangeClearsCachedState() = runTest {
        val discovered = mutableSetOf<String>()
        val sleep = HcRecord.Sleep("sl1", modified, start, end, origin = "com.watch.sleep")
        val source = FakeSource(
            granted = setOf(Signal.SLEEP),
            page = ChangesPage(listOf(HcChange.Upsert(sleep)), "t2", hasMore = false, expired = false),
        )
        val tokens = MapTokens().apply { set(Signal.SLEEP, "t1") }
        val prov = MemoryProvenanceStore().apply {
            setBoundDatabaseId("db-old")
            put(RecordProvenance("old-rec", Signal.SLEEP, "com.old", start, end))
        }
        val engine = EngineFake(
            mapOf(
                "engine.info" to Fixtures.ok("""{"db_id":"db-old"}"""),
                "store.record_passive" to Fixtures.ok("""{"status":"added","entry_id":"a1","version":1}"""),
                "store.retract_external" to Fixtures.ok("""{"retracted":0}"""),
            ),
        )
        HealthCollector(
            source, engine, tokens, { zone }, { end },
            onOriginsDiscovered = { discovered += it },
            provenance = prov,
        ).collect()
        assertEquals(setOf("com.watch.sleep"), discovered)
        assertEquals("t2", tokens.get(Signal.SLEEP))

        // Restoring a backup changes db_id: cached provenance & tokens clear and full read runs.
        val restoredEngine = EngineFake(
            mapOf(
                "engine.info" to Fixtures.ok("""{"db_id":"db-new"}"""),
                "store.current" to Fixtures.entries("entries"),
                "store.record_passive" to Fixtures.ok("""{"status":"added","entry_id":"a1","version":1}"""),
                "store.retract_external" to Fixtures.ok("""{"retracted":0}"""),
            ),
        )
        HealthCollector(
            source, restoredEngine, tokens, { zone }, { end }, provenance = prov,
        ).collect()
        assertEquals("db-new", prov.boundDatabaseId())
        assertEquals(listOf(Signal.SLEEP), source.reads)
        assertEquals("t1", tokens.get(Signal.SLEEP))
    }

    @Test
    fun movingAPassiveRecordReconcilesItsOldWindow() = runTest {
        val later = start.plusSeconds(7200)
        val watchOld = HcRecord.Hrv("w1", modified, start, 50.0, origin = "com.watch")
        val phone = HcRecord.Hrv("p1", modified, start, 60.0, origin = "com.phone")
        val watchMoved = HcRecord.Hrv("w1", modified.plusSeconds(60), later, 52.0, origin = "com.watch")
        val source = FakeSource(
            granted = setOf(Signal.HRV),
            bySignal = mapOf(Signal.HRV to listOf(watchOld, phone)),
        )
        val engine = engine()
        val tokens = MapTokens()
        val prov = MemoryProvenanceStore()
        collector(source, engine, tokens, { listOf("com.watch", "com.phone") }, prov).collect()
        engine.calls.clear()

        source.bySignal = mapOf(Signal.HRV to listOf(watchMoved, phone))
        source.page = ChangesPage(listOf(HcChange.Upsert(watchMoved)), "t2", hasMore = false, expired = false)
        collector(source, engine, tokens, { listOf("com.watch", "com.phone") }, prov).collect()

        val writtenRefs = engine.calls.filter { it.first == "store.record_passive" }
            .map { (it.second["external_ref"] as JsonPrimitive).content }
            .toSet()
        // Both moved watch record and newly unshadowed phone record at old window are written.
        assertEquals(setOf("hc:hrv:w1", "hc:hrv:p1"), writtenRefs)
    }

    @Test
    fun multiPageChangesAdvanceOnlyCompletedPagesAndRetrySafely() = runTest {
        val first = HcRecord.Hrv("r1", modified, start, 50.0, origin = "com.watch")
        val second = HcRecord.Hrv("r2", modified, end, 60.0, origin = "com.watch")
        val source = FakeSource(
            granted = setOf(Signal.HRV),
            bySignal = mapOf(Signal.HRV to listOf(first, second)),
            pages = mapOf(
                "t0" to ChangesPage(listOf(HcChange.Upsert(first)), "t1", hasMore = true, expired = false),
                "t1" to ChangesPage(listOf(HcChange.Upsert(second)), "t2", hasMore = false, expired = false),
            ),
        )
        val tokens = MapTokens().apply { set(Signal.HRV, "t0") }
        val prov = MemoryProvenanceStore()
        val engine = engine()
        source.failingChangesToken = "t1"
        val failed = collector(source, engine, tokens, provenance = prov).collect()
        assertEquals("error", failed[Signal.HRV])
        assertEquals("t1", tokens.get(Signal.HRV))
        assertTrue(prov.dirtyRange(Signal.HRV) != null)
        assertTrue(engine.calls.none { it.first == "store.record_passive" })

        source.failingChangesToken = null
        val ok = collector(source, engine, tokens, provenance = prov).collect()
        assertEquals("ok", ok[Signal.HRV])
        assertEquals("t2", tokens.get(Signal.HRV))
        assertNull(prov.dirtyRange(Signal.HRV))
        val refs = engine.calls.filter { it.first == "store.record_passive" }
            .map { (it.second["external_ref"] as JsonPrimitive).content }
            .toSet()
        assertEquals(setOf("hc:hrv:r1", "hc:hrv:r2"), refs)
    }

    @Test
    fun revokingAccessClearsCursorsAndRegrantDoesAFullRead() = runTest {
        val hrv = HcRecord.Hrv("r1", modified, start, 50.0, origin = "com.watch")
        val source = FakeSource(
            granted = setOf(Signal.HRV),
            bySignal = mapOf(Signal.HRV to listOf(hrv)),
        )
        val tokens = MapTokens()
        val prov = MemoryProvenanceStore()
        val engine = engine()
        assertEquals("ok", collector(source, engine, tokens, provenance = prov).collect()[Signal.HRV])
        assertEquals("t1", tokens.get(Signal.HRV))
        val readsAfterFirst = source.reads.count { it == Signal.HRV }

        source.granted = emptySet()
        val revoked = collector(source, engine, tokens, provenance = prov).collect()
        assertEquals("no_permission", revoked[Signal.HRV])
        assertNull(tokens.get(Signal.HRV))
        assertNull(prov.dirtyRange(Signal.HRV))

        source.granted = setOf(Signal.HRV)
        engine.calls.clear()
        assertEquals("ok", collector(source, engine, tokens, provenance = prov).collect()[Signal.HRV])
        assertEquals(readsAfterFirst + 1, source.reads.count { it == Signal.HRV })
        assertEquals("t1", tokens.get(Signal.HRV))
        val refs = engine.calls.filter { it.first == "store.record_passive" }
            .map { (it.second["external_ref"] as JsonPrimitive).content }
            .toSet()
        assertTrue("hc:hrv:r1" in refs)
    }

    @Test
    fun stepsKeepDstDayBoundariesRealZeroAndNoDataSeparate() = runTest {
        val london = ZoneId.of("Europe/London")
        val dstDay = java.time.LocalDate.of(2026, 3, 29)
        val nextDay = java.time.LocalDate.of(2026, 3, 30)
        val dstStart = java.time.Instant.parse("2026-03-29T00:00:00Z")
        val dstEnd = java.time.Instant.parse("2026-03-29T23:00:00Z")
        val zeroStart = java.time.Instant.parse("2026-03-29T23:00:00Z")
        val zeroEnd = java.time.Instant.parse("2026-03-30T23:00:00Z")
        val noDataStart = java.time.Instant.parse("2026-03-30T23:00:00Z")
        val noDataEnd = java.time.Instant.parse("2026-03-31T23:00:00Z")
        val records = listOf(
            HcRecord.Steps("s-dst", modified, dstStart, dstEnd, 1000, origin = "com.watch"),
            HcRecord.Steps("s-zero", modified, zeroStart, zeroEnd, 0, origin = "com.watch"),
            HcRecord.Steps("s-none", modified, noDataStart, noDataEnd, 300, origin = "com.watch"),
        )
        val source = FakeSource(
            granted = setOf(Signal.STEPS),
            bySignal = mapOf(Signal.STEPS to records),
            stepTotals = mapOf(dstDay to 1000L, nextDay to 0L),
        )
        val now = java.time.Instant.parse("2026-03-31T12:00:00Z")
        val engine = engine()
        HealthCollector(
            source, engine, MapTokens(), { london }, { now },
            sourcePriority = { listOf("com.watch") },
        ).collect()
        val writes = engine.calls.filter { it.first == "store.record_passive" }
            .associate { call ->
                val ref = (call.second["external_ref"] as JsonPrimitive).content
                val occurred = call.second["occurred"] as JsonObject
                val count = (call.second["payload"] as JsonObject)["count"] as JsonPrimitive
                ref to Triple(
                    occurred["start"] as JsonPrimitive,
                    occurred["end"] as JsonPrimitive,
                    count,
                )
            }
        assertEquals(setOf("hc:steps:day:$dstDay", "hc:steps:day:$nextDay"), writes.keys)
        val dst = writes.getValue("hc:steps:day:$dstDay")
        assertEquals(JsonPrimitive(dstStart.toString()), dst.first)
        assertEquals(JsonPrimitive(dstEnd.toString()), dst.second)
        assertEquals(JsonPrimitive(1000), dst.third)
        val zero = writes.getValue("hc:steps:day:$nextDay")
        assertEquals(JsonPrimitive(0), zero.third)
        assertTrue("hc:steps:day:$noDataEnd" !in writes)
    }

    @Test
    fun stepsPickOneAuthoritativeSourcePerDayAndStageBeforeRetracting() = runTest {
        val mon = java.time.LocalDate.of(2026, 1, 5)
        val tue = java.time.LocalDate.of(2026, 1, 6)
        val wed = java.time.LocalDate.of(2026, 1, 7)
        val now = Instant.parse("2026-01-08T12:00:00Z")
        val records = listOf(
            HcRecord.Steps("m1", modified, mon.atStartOfDay(zone).toInstant(), mon.plusDays(1).atStartOfDay(zone).toInstant(), 1100, origin = "com.a"),
            HcRecord.Steps("t1", modified, tue.atStartOfDay(zone).toInstant(), tue.plusDays(1).atStartOfDay(zone).toInstant(), 2200, origin = "com.b"),
            HcRecord.Steps("w1", modified, wed.atStartOfDay(zone).toInstant(), wed.plusDays(1).atStartOfDay(zone).toInstant(), 3300, origin = "com.a"),
            HcRecord.Steps("w2", modified, wed.atStartOfDay(zone).toInstant(), wed.plusDays(1).atStartOfDay(zone).toInstant(), 9999, origin = "com.b"),
        )
        val requestedOrigins = mutableMapOf<java.time.LocalDate, String?>()
        val source = object : HealthSource {
            override fun available() = true
            override fun supportsStepAggregates() = true
            override suspend fun granted() = setOf(Signal.STEPS)
            override suspend fun changesToken(signal: Signal) = "t-next"
            override suspend fun read(signal: Signal, from: Instant, to: Instant) = records
            override suspend fun changes(signal: Signal, token: String) =
                ChangesPage(emptyList(), "t-next", hasMore = false, expired = false)
            override suspend fun dailyStepTotals(
                origin: String?,
                from: Instant,
                to: Instant,
                zone: ZoneId,
            ): Map<java.time.LocalDate, Long> {
                val day = from.atZone(zone).toLocalDate()
                requestedOrigins[day] = origin
                return when (day to origin) {
                    mon to "com.a" -> mapOf(mon to 1100L)
                    tue to "com.b" -> mapOf(tue to 2200L)
                    wed to "com.a" -> mapOf(wed to 3300L)
                    else -> emptyMap()
                }
            }
        }
        val engine = engine()
        HealthCollector(
            source, engine, MapTokens(), { zone }, { now },
            sourcePriority = { listOf("com.a", "com.b") },
        ).collect()
        val writes = engine.calls.filter { it.first == "store.record_passive" }.associate {
            (it.second["external_ref"] as JsonPrimitive).content to
                ((it.second["origin"] as JsonPrimitive).content to
                    ((it.second["payload"] as JsonObject)["count"] as JsonPrimitive).content.toLong())
        }
        assertEquals(mapOf(mon to "com.a", tue to "com.b", wed to "com.a"), requestedOrigins)
        assertEquals(
            mapOf(
                "hc:steps:day:$mon" to ("com.a" to 1100L),
                "hc:steps:day:$tue" to ("com.b" to 2200L),
                "hc:steps:day:$wed" to ("com.a" to 3300L),
            ),
            writes,
        )
    }

    @Test
    fun partialAggregateFailureKeepsPreviousDataAndDirtyCursor() = runTest {
        val mon = java.time.LocalDate.of(2026, 1, 5)
        val tue = java.time.LocalDate.of(2026, 1, 6)
        val now = Instant.parse("2026-01-07T12:00:00Z")
        val records = listOf(
            HcRecord.Steps("m1", modified, mon.atStartOfDay(zone).toInstant(), mon.plusDays(1).atStartOfDay(zone).toInstant(), 1100, origin = "com.a"),
            HcRecord.Steps("t1", modified, tue.atStartOfDay(zone).toInstant(), tue.plusDays(1).atStartOfDay(zone).toInstant(), 2200, origin = "com.b"),
        )
        val source = FakeSource(
            granted = setOf(Signal.STEPS),
            bySignal = mapOf(Signal.STEPS to records),
            stepTotals = mapOf(mon to 1100L, tue to 2200L),
            supportsAggregates = true,
        )
        val engine = engine()
        val tokens = MapTokens()
        val prov = MemoryProvenanceStore()
        HealthCollector(
            source, engine, tokens, { zone }, { now },
            sourcePriority = { listOf("com.a", "com.b") },
            provenance = prov,
        ).collect()
        engine.calls.clear()

        // Tuesday aggregate fails transiently -> nothing written, nothing retracted, token stays t1.
        source.page = ChangesPage(listOf(HcChange.Upsert(records[1])), "t2", hasMore = false, expired = false)
        source.failingAggregateDay = tue
        val failed = HealthCollector(
            source, engine, tokens, { zone }, { now },
            sourcePriority = { listOf("com.a", "com.b") },
            provenance = prov,
        ).collect()
        assertEquals("error", failed[Signal.STEPS])
        assertEquals("t1", tokens.get(Signal.STEPS))
        assertTrue(prov.dirtyRange(Signal.STEPS) != null)
        assertTrue(engine.calls.none { it.first == "store.retract_external" })
        assertTrue(engine.calls.none { it.first == "store.record_passive" })
    }

    @Test
    fun expiredTokenReadsFullDirtyRangeAndNeverRetractsOutsideIt() = runTest {
        val now = Instant.parse("2026-02-20T12:00:00Z")
        val oldStart = Instant.parse("2026-01-01T00:00:00Z")
        val oldEnd = Instant.parse("2026-01-01T01:00:00Z")
        val source = FakeSource(
            granted = setOf(Signal.HRV),
            page = ChangesPage(emptyList(), "t2", hasMore = false, expired = true),
        )
        val tokens = MapTokens().apply { set(Signal.HRV, "expired") }
        val prov = MemoryProvenanceStore().apply {
            setDirtyRange(Signal.HRV, oldStart to oldEnd)
            put(RecordProvenance("old-rec", Signal.HRV, "com.a", oldStart, oldEnd))
        }
        val engine = engine()
        HealthCollector(
            source, engine, tokens, { zone }, { now }, provenance = prov,
        ).collect()
        val read = source.readRanges.single { it.first == Signal.HRV }
        assertEquals(oldStart, read.second)
        assertEquals(now, read.third)
        assertEquals("t1", tokens.get(Signal.HRV))
        assertNull(prov.dirtyRange(Signal.HRV))
    }

    @Test
    fun dbRestoreRebuildsProvenanceAndRetractsObsoleteRawSteps() = runTest {
        val day = java.time.LocalDate.of(2026, 1, 2)
        val now = Instant.parse("2026-01-02T12:00:00Z")
        val dayStart = day.atStartOfDay(zone).toInstant()
        val dayEnd = now
        val raw = HcRecord.Steps("r1", modified, dayStart, dayStart.plusSeconds(3600), 500, origin = "com.watch")
        val source = FakeSource(
            granted = setOf(Signal.STEPS),
            bySignal = mapOf(Signal.STEPS to listOf(raw)),
            stepTotals = mapOf(day to 800L),
            supportsAggregates = true,
        )
        val engine = EngineFake(
            mapOf(
                "engine.info" to Fixtures.ok("""{"db_id":"db-restored"}"""),
                "store.current" to Fixtures.ok(
                    """{"entries":[""" +
                        """{"entry_id":"e-raw","version":1,"kind":"steps","payload":{"count":500},""" +
                        """"occurred":{"start":"2026-01-02T00:00:00Z","end":"2026-01-02T01:00:00Z","precision":"exact","tz":"UTC"},""" +
                        """"logged_at":"2026-01-02T01:00:00Z","supersedes":null,"retracted":false,"source":"passive","confirmed":true,""" +
                        """"backfilled":false,"external_ref":"hc:steps:r1","source_origin":"com.watch"},""" +
                        """{"entry_id":"e-day","version":1,"kind":"steps","payload":{"count":700},""" +
                        """"occurred":{"start":"2026-01-02T00:00:00Z","end":"2026-01-02T12:00:00Z","precision":"exact","tz":"UTC"},""" +
                        """"logged_at":"2026-01-02T02:00:00Z","supersedes":null,"retracted":false,"source":"passive","confirmed":true,""" +
                        """"backfilled":false,"external_ref":"hc:steps:day:2026-01-02","source_origin":"com.watch"}""" +
                        """]}""",
                ),
                "store.record_passive" to Fixtures.ok("""{"status":"updated","entry_id":"e-day","version":2,"retracted":false}"""),
                "store.retract_external" to Fixtures.ok("""{"retracted":1}"""),
            ),
        )
        val prov = MemoryProvenanceStore()
        HealthCollector(
            source, engine, MapTokens(), { zone }, { now },
            sourcePriority = { listOf("com.watch") },
            provenance = prov,
        ).collect()
        val retracted = engine.calls.filter { it.first == "store.retract_external" }
            .map { (it.second["external_ref"] as JsonPrimitive).content }
        assertTrue("hc:steps:r1" in retracted)
        assertEquals(listOf("day:$day"), prov.records(Signal.STEPS).map { it.id })

        // A later aggregate failure or unavailable aggregate must NOT switch back to raw rows.
        source.supportsAggregates = false
        source.stepTotals = emptyMap()
        source.page = ChangesPage(listOf(HcChange.Upsert(raw)), "t2", hasMore = false, expired = false)
        engine.calls.clear()
        val status = HealthCollector(
            source, engine, MapTokens().apply { set(Signal.STEPS, "t1") }, { zone }, { now },
            sourcePriority = { listOf("com.watch") },
            provenance = prov,
        ).collect()
        assertEquals("error", status[Signal.STEPS])
        assertTrue(engine.calls.none { it.first == "store.record_passive" })
    }

    @Test
    fun provenanceIsNotMarkedLiveWhenEngineReturnsRetractedTrue() = runTest {
        val hrv = HcRecord.Hrv("dismissed-1", modified, start, 50.0, origin = "com.watch")
        val source = FakeSource(
            granted = setOf(Signal.HRV),
            bySignal = mapOf(Signal.HRV to listOf(hrv)),
        )
        val engine = EngineFake(
            mapOf(
                "engine.info" to EngineFake.INFO,
                "store.record_passive" to Fixtures.ok(
                    """{"status":"unchanged","entry_id":"h1","version":2,"retracted":true}""",
                ),
                "store.retract_external" to Fixtures.ok("""{"retracted":0}"""),
            ),
        )
        val prov = MemoryProvenanceStore()
        collector(source, engine, MapTokens(), provenance = prov).collect()
        assertTrue(prov.records(Signal.HRV).isEmpty())
    }

    @Test
    fun aggregateFailureDoesNotFallBackToRawRowsAndCancellationPropagates() = runTest {
        val day = java.time.LocalDate.of(2026, 1, 2)
        val raw = HcRecord.Steps("r1", modified, start, end, 500, origin = "com.watch")
        val source = FakeSource(
            granted = setOf(Signal.STEPS),
            bySignal = mapOf(Signal.STEPS to listOf(raw)),
            supportsAggregates = true,
            failingAggregateDay = day,
        )
        val engine = engine()
        val status = collector(source, engine, MapTokens()).collect()
        assertEquals("error", status[Signal.STEPS])
        assertTrue(engine.calls.none { it.first == "store.record_passive" })

        val cancelling = object : HealthSource {
            override fun available() = true
            override fun supportsStepAggregates() = true
            override suspend fun granted() = setOf(Signal.STEPS)
            override suspend fun changesToken(signal: Signal) = "t1"
            override suspend fun read(signal: Signal, from: Instant, to: Instant) = listOf(raw)
            override suspend fun changes(signal: Signal, token: String) =
                ChangesPage(emptyList(), "t1", false, false)
            override suspend fun dailyStepTotals(
                origin: String?,
                from: Instant,
                to: Instant,
                zone: ZoneId,
            ): Map<java.time.LocalDate, Long> = throw kotlinx.coroutines.CancellationException("cancelled")
        }
        var caughtCancel = false
        try {
            collector(cancelling, engine(), MapTokens()).collect()
        } catch (_: kotlinx.coroutines.CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)
    }

    @Test
    fun dstFallBackTwentyFiveHourDayAndMidnightBoundaryDoNotRetractNeighbour() = runTest {
        val london = ZoneId.of("Europe/London")
        val oct25 = java.time.LocalDate.of(2026, 10, 25)
        val oct26 = java.time.LocalDate.of(2026, 10, 26)
        val oct25Start = oct25.atStartOfDay(london).toInstant() // 2026-10-24T23:00Z
        val oct26Start = oct26.atStartOfDay(london).toInstant() // 2026-10-26T00:00Z (25h day!)
        val oct27Start = oct26.plusDays(1).atStartOfDay(london).toInstant()
        val rec25 = HcRecord.Steps("s25", modified, oct25Start, oct26Start, 2500, origin = "com.watch")
        val rec26 = HcRecord.Steps("s26", modified, oct26Start, oct26Start.plusSeconds(3600), 400, origin = "com.watch")
        val source = FakeSource(
            granted = setOf(Signal.STEPS),
            bySignal = mapOf(Signal.STEPS to listOf(rec25, rec26)),
            stepTotals = mapOf(oct25 to 2500L, oct26 to 400L),
            supportsAggregates = true,
        )
        val engine = engine()
        val now = Instant.parse("2026-10-26T12:00:00Z")
        HealthCollector(
            source, engine, MapTokens(), { london }, { now },
            sourcePriority = { listOf("com.watch") },
        ).collect()
        val writes = engine.calls.filter { it.first == "store.record_passive" }.associate {
            (it.second["external_ref"] as JsonPrimitive).content to (it.second["occurred"] as JsonObject)
        }
        assertEquals(JsonPrimitive(oct25Start.toString()), writes.getValue("hc:steps:day:$oct25")["start"])
        assertEquals(JsonPrimitive(oct26Start.toString()), writes.getValue("hc:steps:day:$oct25")["end"])
        assertEquals(
            25L,
            java.time.Duration.between(oct25Start, oct26Start).toHours(),
        )
        assertEquals(JsonPrimitive(oct26Start.toString()), writes.getValue("hc:steps:day:$oct26")["start"])
        assertEquals(JsonPrimitive(now.toString()), writes.getValue("hc:steps:day:$oct26")["end"])
        assertTrue(oct27Start.isAfter(now))

        // Half-open overlap: reconciling HR starting exactly at oct26Start must NOT retract a
        // record ending exactly at oct26Start.
        val hr26 = HcRecord.HeartRate("h26", modified, listOf(oct26Start to 60L, oct26Start.plusSeconds(600) to 62L), origin = "com.watch")
        val hrSource = FakeSource(
            granted = setOf(Signal.HEART_RATE),
            bySignal = mapOf(Signal.HEART_RATE to listOf(hr26)),
            page = ChangesPage(listOf(HcChange.Upsert(hr26)), "t2", hasMore = false, expired = false),
        )
        val hrProv = MemoryProvenanceStore().apply {
            setLastPriority(listOf("com.watch"))
            put(RecordProvenance("h25", Signal.HEART_RATE, "com.watch", oct25Start, oct26Start))
        }
        val hrEngine = engine()
        HealthCollector(
            hrSource, hrEngine, MapTokens().apply { set(Signal.HEART_RATE, "t1") },
            { london }, { now }, sourcePriority = { listOf("com.watch") }, provenance = hrProv,
        ).collect()
        val retracted = hrEngine.calls.filter { it.first == "store.retract_external" }
            .map { (it.second["external_ref"] as JsonPrimitive).content }
        assertTrue("hc:heart_rate:h25" !in retracted)
    }
}
