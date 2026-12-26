package app.guna.tracker.entry

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.parseResponse
import app.guna.tracker.sleep.Bout
import app.guna.tracker.sleep.WAKE_BOUTS_KEY
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepCorrectionTest {
    private val utc = ZoneId.of("UTC")
    private val now = Instant.parse("2026-03-08T10:00:00Z")

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun sleepKind(): KindSpec {
        val ok = parseResponse(Fixtures.kinds) as app.guna.tracker.engine.EngineResult.Ok
        return parseKinds(ok.result)!!.first { it.id == "sleep" }
    }

    @Test
    fun utcExampleElapsedAndEstimatedSleepWithKnownWakeBout() {
        val watch = Occurred(
            start = Instant.parse("2026-03-07T22:30:00Z"),
            end = Instant.parse("2026-03-08T07:30:00Z"),
            precision = "exact",
            tz = "UTC",
        )
        val watchSummary = sleepDurationSummary(watch, JsonObject(emptyMap()))
        assertEquals(540L, watchSummary.elapsedMinutes)
        assertEquals("9 h 00 min", formatDurationMinutes(watchSummary.elapsedMinutes!!))
        assertNull(watchSummary.estimatedSleepMinutes)

        val corrected = Occurred(
            start = Instant.parse("2026-03-07T23:15:00Z"),
            end = Instant.parse("2026-03-08T06:45:00Z"),
            precision = "exact",
            tz = "UTC",
        )
        val payload = buildJsonObject {
            put(
                WAKE_BOUTS_KEY,
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("start", "2026-03-08T02:00:00Z")
                            put("end", "2026-03-08T02:45:00Z")
                            put("from", "manual")
                        },
                    )
                },
            )
        }
        val summary = sleepDurationSummary(corrected, payload)
        assertEquals(450L, summary.elapsedMinutes)
        assertEquals(45L, summary.knownAwakeMinutes)
        assertEquals(405L, summary.estimatedSleepMinutes)
        val lines = formatSleepSummaryLines(summary)
        assertEquals(
            listOf(
                "Elapsed: 7 h 30 min",
                "In bed awake: 45 min",
                "Estimated sleep: 6 h 45 min",
            ),
            lines,
        )
    }

    @Test
    fun overlappingBoutsAreMergedWhenComputingAwakeMinutes() {
        val bouts = listOf(
            Bout(Instant.parse("2026-03-08T02:00:00Z"), Instant.parse("2026-03-08T02:30:00Z"), "manual"),
            Bout(Instant.parse("2026-03-08T02:15:00Z"), Instant.parse("2026-03-08T02:45:00Z"), "manual"),
        )
        assertEquals(45L, mergedAwakeMinutes(bouts))
    }

    @Test
    fun countAloneNeverSuppliesEstimatedSleepMinutes() {
        val occurred = Occurred(
            start = Instant.parse("2026-03-07T23:15:00Z"),
            end = Instant.parse("2026-03-08T06:45:00Z"),
            precision = "exact",
            tz = "UTC",
        )
        val payload = buildJsonObject { put("awakenings", 2) }
        val summary = sleepDurationSummary(occurred, payload)
        assertEquals(450L, summary.elapsedMinutes)
        assertNull(summary.knownAwakeMinutes)
        assertNull(summary.estimatedSleepMinutes)
        assertEquals("count only", summary.estimatedSleepUnknownReason)
        assertTrue(formatSleepSummaryLines(summary).contains("Estimated sleep: unknown (count only)"))
    }

    @Test
    fun shorteningSessionExcludesBoutWithoutSilentTrimming() {
        val bouts = listOf(
            Bout(Instant.parse("2026-03-08T02:00:00Z"), Instant.parse("2026-03-08T02:45:00Z"), "health_connect"),
            Bout(Instant.parse("2026-03-08T06:50:00Z"), Instant.parse("2026-03-08T07:00:00Z"), "health_connect"),
        )
        val excluded = excludedWakeBouts(
            start = Instant.parse("2026-03-07T23:15:00Z"),
            end = Instant.parse("2026-03-08T06:45:00Z"),
            bouts = bouts,
        )
        assertEquals(1, excluded.size)
        assertEquals(Instant.parse("2026-03-08T06:50:00Z"), excluded.single().start)
        assertEquals(Instant.parse("2026-03-08T07:00:00Z"), excluded.single().end)
        val msg = excludedWakeBoutsMessage(excluded, utc)
        assertNotNull(msg)
        assertTrue(msg!!.contains("06:50 to 07:00"))
        assertTrue(msg.contains("watch"))
    }

    @Test
    fun distinctNullZeroAndConfirmedEmptyListRoundTrip() {
        val kind = sleepKind()

        val unknownInput = inputFrom(kind, JsonObject(emptyMap()))
        assertNull(wakeBoutsOrNull(unknownInput))
        assertNull(explicitAwakeningsOrNull(unknownInput))
        assertEquals(JsonObject(emptyMap()), checkPayload(kind, unknownInput).payload)

        val zeroCountInput = inputFrom(kind, buildJsonObject { put("awakenings", 0) })
        assertNull(wakeBoutsOrNull(zeroCountInput))
        assertEquals(0, explicitAwakeningsOrNull(zeroCountInput))
        val zeroPayload = checkPayload(kind, zeroCountInput).payload
        assertEquals(0, zeroPayload["awakenings"]?.jsonPrimitive?.int)
        assertFalse(WAKE_BOUTS_KEY in zeroPayload)

        val emptyListInput = inputFrom(kind, buildJsonObject { put(WAKE_BOUTS_KEY, buildJsonArray {}) })
        assertEquals(emptyList<Bout>(), wakeBoutsOrNull(emptyListInput))
        assertNull(explicitAwakeningsOrNull(emptyListInput))
        val emptyPayload = checkPayload(kind, emptyListInput).payload
        assertTrue(WAKE_BOUTS_KEY in emptyPayload)
        assertEquals(0, (emptyPayload[WAKE_BOUTS_KEY] as JsonArray).size)
        assertFalse("awakenings" in emptyPayload)
    }

    @Test
    fun countVsListDisagreementExplainsAndPreservesExplicitCount() {
        val kind = sleepKind()
        val payload = buildJsonObject {
            put("awakenings", 3)
            put(
                WAKE_BOUTS_KEY,
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("start", "2026-03-08T02:00:00Z")
                            put("end", "2026-03-08T02:45:00Z")
                            put("from", "manual")
                        },
                    )
                },
            )
        }
        val input = inputFrom(kind, payload)
        val note = wakeBoutsCountDisagreement(explicitAwakeningsOrNull(input), wakeBoutsOrNull(input))
        assertNotNull(note)
        assertTrue(note!!.contains("3"))
        assertTrue(note.contains("1"))
        val checked = checkPayload(kind, input).payload
        assertEquals(3, checked["awakenings"]?.jsonPrimitive?.int)
        assertEquals(1, (checked[WAKE_BOUTS_KEY] as JsonArray).size)
    }

    @Test
    fun approximateAndPartOfDayShowNeitherElapsedNorEstimatedSleep() {
        val within30 = Occurred(
            start = Instant.parse("2026-03-07T23:00:00Z"),
            end = Instant.parse("2026-03-08T07:00:00Z"),
            precision = "within_30min",
            tz = "UTC",
        )
        val partOfDay = Occurred(
            start = Instant.parse("2026-03-07T21:00:00Z"),
            end = Instant.parse("2026-03-08T05:00:00Z"),
            precision = "part_of_day",
            tz = "UTC",
        )
        for (occ in listOf(within30, partOfDay)) {
            val summary = sleepDurationSummary(occ, buildJsonObject { put(WAKE_BOUTS_KEY, buildJsonArray {}) })
            assertTrue(summary.approximate)
            assertNull(summary.elapsedMinutes)
            assertNull(summary.knownAwakeMinutes)
            assertNull(summary.estimatedSleepMinutes)
            val lines = formatSleepSummaryLines(summary)
            assertTrue(lines.none { it.contains("Elapsed:") })
            assertTrue(lines.none { it.contains("Estimated sleep:") })
        }
    }

    @Test
    fun formViewModelSleepEditSendsExpectedVersionAndPreservesUntouchedFields() {
        val v1 = Fixtures.entry(
            id = "s1",
            version = 2,
            kind = "sleep",
            start = "2026-03-07T23:15:00.000000Z",
            end = "2026-03-08T06:45:00.000000Z",
            source = "draft",
            confirmed = false,
            payload = """{"quality":4,"nap":false,"sleep_aid":true,"awakenings":1}""",
        )
        val engine = EngineFake(
            mapOf(
                "kinds.list" to Fixtures.kinds,
                "settings.get" to Fixtures.ok("""{"rollover_hour":3}"""),
                "store.history" to Fixtures.entries("versions", v1),
                "store.edit" to Fixtures.ok(v1),
            ),
        )
        val vm = FormViewModel(engine, kindId = "sleep", entryId = "s1", zone = { utc }, clock = { now })

        vm.addWakeBout(
            Instant.parse("2026-03-08T02:00:00Z"),
            Instant.parse("2026-03-08T02:45:00Z"),
        )
        vm.save()

        val edit = engine.calls.single { it.first == "store.edit" }.second
        assertEquals("s1", edit["entry_id"]?.jsonPrimitive?.content)
        assertEquals(2, edit["expected_version"]?.jsonPrimitive?.int)
        val changes = edit["changes"] as JsonObject
        val savedPayload = changes["payload"] as JsonObject
        assertEquals(4, savedPayload["quality"]?.jsonPrimitive?.int)
        assertEquals(false, savedPayload["nap"]?.jsonPrimitive?.boolean)
        assertEquals(true, savedPayload["sleep_aid"]?.jsonPrimitive?.boolean)
        assertEquals(1, savedPayload["awakenings"]?.jsonPrimitive?.int)
        assertEquals(1, (savedPayload[WAKE_BOUTS_KEY] as JsonArray).size)
        assertTrue(engine.calls.none { it.first == "store.confirm_draft" })
    }

    @Test
    fun formViewModelConfirmSleepDraftUsesSingleConfirmCallWithExpectedVersion() {
        val v1 = Fixtures.entry(
            id = "s2",
            version = 1,
            kind = "sleep",
            start = "2026-03-07T22:30:00.000000Z",
            end = "2026-03-08T07:30:00.000000Z",
            source = "draft",
            confirmed = false,
            payload = """{"quality":3}""",
        )
        val engine = EngineFake(
            mapOf(
                "kinds.list" to Fixtures.kinds,
                "settings.get" to Fixtures.ok("""{"rollover_hour":3}"""),
                "store.history" to Fixtures.entries("versions", v1),
                "store.confirm_draft" to Fixtures.ok(v1),
            ),
        )
        val vm = FormViewModel(engine, kindId = "sleep", entryId = "s2", zone = { utc }, clock = { now })

        vm.setWhen(
            WhenChoice.Interval(
                endDate = LocalDate.of(2026, 3, 8),
                from = LocalTime.of(23, 15),
                to = LocalTime.of(6, 45),
                approximate = false,
            ),
        )
        vm.addWakeBout(
            Instant.parse("2026-03-08T02:00:00Z"),
            Instant.parse("2026-03-08T02:45:00Z"),
        )
        vm.confirmSleepDraft()

        assertTrue(engine.calls.none { it.first == "store.edit" })
        val confirm = engine.calls.single { it.first == "store.confirm_draft" }.second
        assertEquals("s2", confirm["entry_id"]?.jsonPrimitive?.content)
        assertEquals(1, confirm["expected_version"]?.jsonPrimitive?.int)
        assertEquals(3, (confirm["payload"] as JsonObject)["quality"]?.jsonPrimitive?.int)
        assertEquals(1, ((confirm["payload"] as JsonObject)[WAKE_BOUTS_KEY] as JsonArray).size)
        val occurred = confirm["occurred"] as JsonObject
        assertEquals("2026-03-07T23:15:00Z", occurred["start"]?.jsonPrimitive?.content)
        assertEquals("2026-03-08T06:45:00Z", occurred["end"]?.jsonPrimitive?.content)
    }

    @Test
    fun detailViewModelSleepRetractSendsExpectedVersion() {
        val sleepV3 = Fixtures.entry(
            id = "s3",
            version = 3,
            kind = "sleep",
            start = "2026-03-07T23:15:00.000000Z",
            end = "2026-03-08T06:45:00.000000Z",
            payload = "{}",
        )
        val engine = EngineFake(
            mapOf(
                "kinds.list" to Fixtures.kinds,
                "store.history" to Fixtures.entries("versions", sleepV3),
                "store.retract" to Fixtures.ok(sleepV3),
            ),
        )
        val vm = DetailViewModel(engine, entryId = "s3", zone = { utc }, clock = { now })
        vm.refresh()
        vm.retract()

        val retract = engine.calls.single { it.first == "store.retract" }.second
        assertEquals("s3", retract["entry_id"]?.jsonPrimitive?.content)
        assertEquals(3, retract["expected_version"]?.jsonPrimitive?.int)
    }

    @Test
    fun formViewModelBlocksShorteningSleepThatExcludesWakeBout() {
        val v1 = Fixtures.entry(
            id = "s4",
            version = 1,
            kind = "sleep",
            start = "2026-03-07T22:30:00.000000Z",
            end = "2026-03-08T07:30:00.000000Z",
            source = "draft",
            confirmed = false,
            payload = """{"wake_bouts":[{"start":"2026-03-08T06:50:00Z","end":"2026-03-08T07:00:00Z","from":"health_connect"}]}""",
        )
        val engine = EngineFake(
            mapOf(
                "kinds.list" to Fixtures.kinds,
                "settings.get" to Fixtures.ok("""{"rollover_hour":3}"""),
                "store.history" to Fixtures.entries("versions", v1),
            ),
        )
        val vm = FormViewModel(engine, kindId = "sleep", entryId = "s4", zone = { utc }, clock = { now })

        vm.setWhen(
            WhenChoice.Interval(
                endDate = LocalDate.of(2026, 3, 8),
                from = LocalTime.of(23, 15),
                to = LocalTime.of(6, 45),
                approximate = false,
            ),
        )
        vm.save()
        vm.confirmSleepDraft()

        assertFalse(vm.state.value.canSave)
        assertFalse(vm.state.value.canConfirmSleepDraft)
        assertTrue(vm.state.value.sleepBoutError?.contains("06:50 to 07:00") == true)
        assertTrue(engine.calls.none { it.first == "store.edit" || it.first == "store.confirm_draft" })
    }
}
