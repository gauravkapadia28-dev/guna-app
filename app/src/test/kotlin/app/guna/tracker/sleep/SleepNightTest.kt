package app.guna.tracker.sleep

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import app.guna.tracker.entry.Fixtures
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Sleep sources side by side and confirming wake bouts (ADR-009, #331). Every value is synthetic. */
@OptIn(ExperimentalCoroutinesApi::class)
class SleepNightTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun at(text: String) = Instant.parse(text)

    private val start = "2026-01-02T23:30:00Z"
    private val end = "2026-01-03T07:00:00Z"

    private fun night(
        confirmed: Boolean = true,
        version: String? = "1",
        intervalAvailable: String? = "true",
        phone: String = """{"status":"bouts","reason":null,
            "bouts":[{"start":"2026-01-03T03:12:00Z","end":"2026-01-03T03:18:00Z","from":"phone"},
                     {"start":"2026-01-03T05:00:00Z","end":"2026-01-03T05:04:00Z","from":"phone"}],
            "awakenings":2,"unknown_minutes":0}""",
        healthConnect: String = "null",
        agreement: String = "[]",
    ): String {
        val versionField = version?.let { """"version":$it,""" } ?: ""
        val intervalField = intervalAvailable?.let { """"interval_available":$it,""" } ?: ""
        return Fixtures.ok(
            """{"entry":{"entry_id":"s1",$versionField"start":"$start","end":"$end","awakenings":1,
                "wake_bouts":[],"confirmed":$confirmed,"source":"manual"},
                $intervalField"phone":$phone,"health_connect":$healthConnect,"agreement":$agreement,"input_report":{}}""",
        )
    }

    private fun history(
        version: Int = 1,
        confirmed: Boolean = true,
        payload: String = """{"awakenings":1,"quality":3}""",
        retracted: Boolean = false,
        source: String = if (confirmed) "manual" else "draft",
    ) = Fixtures.entries(
        "versions",
        Fixtures.entry(
            id = "s1",
            version = version,
            kind = "sleep",
            payload = payload,
            confirmed = confirmed,
            retracted = retracted,
            source = source,
        ),
    )

    private fun fake(
        nightAnswer: String,
        historyAnswer: String = history(),
        confirmAnswer: String = Fixtures.ok("""{"entry_id":"s1"}"""),
        editAnswer: String = Fixtures.ok("""{"entry_id":"s1"}"""),
    ) = EngineFake(
        mapOf(
            "sleep.night" to nightAnswer,
            "store.history" to historyAnswer,
            "store.confirm_draft" to confirmAnswer,
            "store.edit" to editAnswer,
        ),
    )

    private class RecordingEngine(private val handler: (String, JsonObject) -> String) : Engine {
        val calls = mutableListOf<Pair<String, JsonObject>>()

        override suspend fun call(op: String, args: JsonObject): EngineResult {
            calls += op to args
            return parseResponse(handler(op, args))
        }
    }

    private fun model(engine: Engine, settings: WakeBoutSettings = InMemoryWakeBoutSettings()) =
        SleepNightViewModel(engine, "s1", settings)

    private fun ready(model: SleepNightViewModel) = model.state.value as SleepNightState.Ready

    @Test
    fun parsesAllThreeSources() {
        val hc = """{"entry_id":"h1","start":"$start","end":"$end","awakenings":3,
            "wake_bouts":[{"start":"2026-01-03T01:00:00Z","end":"2026-01-03T01:10:00Z","from":"health_connect"}],
            "confirmed":false}"""
        val parsed = parseSleepNight(json(night(version = "2", healthConnect = hc))["result"]!!)!!
        assertEquals("s1", parsed.entry.entryId)
        assertEquals(2, parsed.entry.version)
        assertEquals(1, parsed.entry.awakenings)
        assertTrue(parsed.entry.confirmed)
        assertTrue(parsed.intervalAvailable)
        assertTrue(parsed.canUseWakeTimes)
        assertEquals(2, parsed.phone.bouts.size)
        assertEquals(at("2026-01-03T03:12:00Z"), parsed.phone.bouts[0].start)
        assertTrue(parsed.phone.hasBouts)
        assertEquals("h1", parsed.healthConnect!!.entryId)
        assertNull(parsed.healthConnect!!.version)
        assertEquals(3, parsed.healthConnect!!.awakenings)
        assertEquals("health_connect", parsed.healthConnect!!.bouts.single().from)
        assertFalse(parsed.healthConnect!!.confirmed)
    }

    @Test
    fun parsesUnavailableIntervalUnknownWithoutCoercingNullMinutes() {
        val phone = """{"status":"no_phone_data","reason":"interval_unknown","bouts":[],
            "awakenings":null,"unknown_minutes":null}"""
        val parsed = parseSleepNight(
            json(night(version = "2", intervalAvailable = "false", phone = phone))["result"]!!,
        )!!
        assertFalse(parsed.intervalAvailable)
        assertFalse(parsed.canUseWakeTimes)
        assertEquals(2, parsed.entry.version)
        assertEquals("no_phone_data", parsed.phone.status)
        assertEquals("interval_unknown", parsed.phone.reason)
        assertNull(parsed.phone.awakenings)
        assertNull(parsed.phone.unknownMinutes)
        assertNull(parsed.healthConnect)
        assertTrue(parsed.agreement.isEmpty())
        val text = phoneReasonText(parsed.phone)!!
        assertEquals(INTERVAL_UNKNOWN_TEXT, text)
        assertFalse(text.contains("No phone data", ignoreCase = true))
        assertFalse(text.contains("permission", ignoreCase = true))
        assertFalse(text.contains("watched all night", ignoreCase = true))
    }

    @Test
    fun legacyOrMalformedResponsesDefaultToReadOnlyAndNoOp() {
        val missingInterval = parseSleepNight(json(night(intervalAvailable = null))["result"]!!)!!
        assertFalse(missingInterval.intervalAvailable)
        assertFalse(missingInterval.canUseWakeTimes)

        val stringInterval = parseSleepNight(json(night(intervalAvailable = "\"true\""))["result"]!!)!!
        assertFalse(stringInterval.intervalAvailable)
        assertFalse(stringInterval.canUseWakeTimes)

        val missingVersion = parseSleepNight(json(night(version = null))["result"]!!)!!
        assertTrue(missingVersion.intervalAvailable)
        assertNull(missingVersion.entry.version)
        assertFalse(missingVersion.canUseWakeTimes)

        val stringVersion = parseSleepNight(json(night(version = "\"2\""))["result"]!!)!!
        assertNull(stringVersion.entry.version)
        assertFalse(stringVersion.canUseWakeTimes)

        for (answer in listOf(
            night(intervalAvailable = null),
            night(version = null),
            night(intervalAvailable = "false"),
        )) {
            val engine = fake(answer)
            val model = model(engine)
            model.refresh()
            assertFalse(ready(model).night.canUseWakeTimes)
            assertTrue(ready(model).proposed.isEmpty())
            val callsBeforeTap = engine.calls.size
            model.useWakeTimes()
            assertEquals(callsBeforeTap, engine.calls.size)
            assertTrue(engine.calls.none { it.first == "store.history" })
            assertTrue(engine.calls.none { it.first == "store.confirm_draft" })
            assertTrue(engine.calls.none { it.first == "store.edit" })
        }
    }

    @Test
    fun aBoutWithNoSourceReadsUnknownButPhoneBoutsAreThePhones() {
        val hc = """{"entry_id":"h1","start":"$start","end":"$end","awakenings":1,
            "wake_bouts":[{"start":"2026-01-03T01:00:00Z","end":"2026-01-03T01:10:00Z"}],
            "confirmed":false}"""
        val parsed = parseSleepNight(json(night(healthConnect = hc))["result"]!!)!!
        assertNull(parsed.healthConnect!!.bouts.single().from)
        assertEquals("source not given", fromName(null))
        assertTrue(parsed.phone.bouts.all { it.from == FROM_PHONE })
    }

    @Test
    fun noWatchRecordAndNoPhoneDataReadAsUnknown() {
        val phone = """{"status":"no_phone_data","reason":"app_not_running","bouts":[],
            "awakenings":null,"unknown_minutes":450}"""
        val engine = fake(night(phone = phone))
        val model = model(engine)
        model.refresh()
        val ready = ready(model)
        assertNull(ready.night.healthConnect)
        assertNull(ready.night.phone.awakenings)
        assertEquals("unknown", describeAwakenings(ready.night.phone.awakenings))
        assertFalse(ready.night.phone.hasBouts)
        assertTrue(ready.proposed.isEmpty())
        assertEquals("No phone data: the app was not running during this sleep.", phoneReasonText(ready.night.phone))
        assertNull(phoneReasonText(PhoneNight("bouts", null, emptyList(), 0, 0.0)))
    }

    @Test
    fun theDisagreeNoteNamesTheTwoSourcesOnlyWhenTheyDisagree() {
        val disagree = Agreement(listOf("entry", "phone"), listOf(1, 4), listOf(5.0, 30.0), 0.1, true)
        val agree = Agreement(listOf("entry", "phone"), listOf(1, 1), listOf(5.0, 6.0), 0.9, false)
        assertEquals("Phone and you disagree on wake times", disagreeNote(disagree))
        assertNull(disagreeNote(agree))
        val watch = Agreement(listOf("phone", "health_connect"), listOf(1, 4), listOf(5.0, 30.0), 0.1, true)
        assertEquals("Phone and Watch disagree on wake times", disagreeNote(watch))
    }

    @Test
    fun parsesTheAgreementOfAnAnswer() {
        val agreement = """[{"pair":["entry","phone"],"counts":[1,3],"wake_minutes":[5,20.5],
            "overlap_share":0.25,"disagree":true}]"""
        val engine = fake(night(agreement = agreement))
        val model = model(engine)
        model.refresh()
        val item = ready(model).night.agreement.single()
        assertEquals(listOf("entry", "phone"), item.pair)
        assertEquals(listOf(1, 3), item.counts)
        assertEquals(0.25, item.overlapShare!!, 0.0)
        assertTrue(item.disagree)
    }

    @Test
    fun useWakeTimesBuildsVersionGuardedEditAndPreservesUntouchedFields() {
        val engine = fake(
            night(confirmed = true, version = "2"),
            historyAnswer = history(
                version = 2,
                confirmed = true,
                payload = """{"awakenings":1,"quality":3,"nap":false,"sleep_aid":"none"}""",
            ),
        )
        val model = model(engine)
        model.refresh()
        model.useWakeTimes()
        val edit = engine.calls.single { it.first == "store.edit" }.second
        val expected = json(
            """{"entry_id":"s1","expected_version":2,"changes":{"payload":{
                "awakenings":1,"quality":3,"nap":false,"sleep_aid":"none","wake_bouts":[
                {"start":"2026-01-03T03:12:00Z","end":"2026-01-03T03:18:00Z","from":"phone"},
                {"start":"2026-01-03T05:00:00Z","end":"2026-01-03T05:04:00Z","from":"phone"}]}}}""",
        )
        assertEquals(expected, edit)
        assertTrue(engine.calls.none { it.first == "store.confirm_draft" })
        assertEquals(1, ready(model).saves)
        assertEquals("Wake times saved", ready(model).message)
    }

    @Test
    fun unconfirmedExactDraftUsesSingleVersionGuardedConfirmDraftWithMergedPayload() {
        val s2Phone = """{"status":"bouts","reason":null,
            "bouts":[{"start":"2026-01-03T13:10:00Z","end":"2026-01-03T13:15:00Z","from":"phone"}],
            "awakenings":1,"unknown_minutes":0}"""
        val engine = fake(
            night(confirmed = false, version = "3", phone = s2Phone),
            historyAnswer = history(
                version = 3,
                confirmed = false,
                payload = """{"quality":4,"nap":false,"sleep_aid":"tea"}""",
            ),
        )
        val model = model(engine)
        model.refresh()
        model.useWakeTimes()
        val confirms = engine.calls.filter { it.first == "store.confirm_draft" }
        assertEquals(1, confirms.size)
        assertTrue(engine.calls.none { it.first == "store.edit" })
        val expected = json(
            """{"entry_id":"s1","expected_version":3,"payload":{
                "quality":4,"nap":false,"sleep_aid":"tea","wake_bouts":[
                {"start":"2026-01-03T13:10:00Z","end":"2026-01-03T13:15:00Z","from":"phone"}]}}""",
        )
        assertEquals(expected, confirms.single().second)
        assertEquals(1, ready(model).saves)
        assertEquals("Wake times saved", ready(model).message)
    }

    @Test
    fun replacedDraftBetweenDisplayAndTapAbortsWithoutWriting() {
        var sleepNightCalls = 0
        val engine = RecordingEngine { op, _ ->
            when (op) {
                "sleep.night" -> {
                    sleepNightCalls += 1
                    if (sleepNightCalls == 1) {
                        night(confirmed = false, version = "1")
                    } else {
                        night(
                            confirmed = false,
                            version = "2",
                            intervalAvailable = "false",
                            phone = """{"status":"no_phone_data","reason":"interval_unknown","bouts":[],
                                "awakenings":null,"unknown_minutes":null}""",
                        )
                    }
                }
                "store.history" -> history(version = 2, confirmed = false, payload = """{"quality":4}""")
                else -> error("unexpected write op: $op")
            }
        }
        val model = model(engine)
        model.refresh()
        model.useWakeTimes()
        assertTrue(engine.calls.none { it.first == "store.confirm_draft" })
        assertTrue(engine.calls.none { it.first == "store.edit" })
        assertEquals(2, sleepNightCalls)
        assertEquals(STALE_SLEEP_TEXT, ready(model).message)
        assertEquals(0, ready(model).saves)
        assertFalse(ready(model).night.intervalAvailable)
        assertFalse(ready(model).night.canUseWakeTimes)
    }

    @Test
    fun conflictFromWriteRefreshesWithoutSavingOrConfirming() {
        val engine = fake(
            night(confirmed = false, version = "1"),
            historyAnswer = history(version = 1, confirmed = false),
            confirmAnswer = Fixtures.error("conflict", "entry s1 is at version 2, expected 1"),
        )
        val model = model(engine)
        model.refresh()
        model.useWakeTimes()
        assertEquals(1, engine.calls.count { it.first == "store.confirm_draft" })
        assertTrue(engine.calls.none { it.first == "store.edit" })
        assertEquals(2, engine.calls.count { it.first == "sleep.night" })
        assertEquals(STALE_SLEEP_TEXT, ready(model).message)
        assertEquals(0, ready(model).saves)
    }

    @Test
    fun failedConfirmDraftOrEditShowsErrorWithNoPartialConfirmation() {
        val draftEngine = fake(
            night(confirmed = false, version = "1"),
            historyAnswer = history(version = 1, confirmed = false),
            confirmAnswer = Fixtures.error("invalid_args", "wake_bouts outside sleep"),
        )
        val draftModel = model(draftEngine)
        draftModel.refresh()
        draftModel.useWakeTimes()
        assertEquals(1, draftEngine.calls.count { it.first == "store.confirm_draft" })
        assertTrue(draftEngine.calls.none { it.first == "store.edit" })
        assertEquals("Not saved: wake_bouts outside sleep", ready(draftModel).message)
        assertEquals(0, ready(draftModel).saves)
        assertFalse(ready(draftModel).busy)
        assertEquals(2, ready(draftModel).proposed.size)

        val editEngine = fake(
            night(confirmed = true, version = "2"),
            historyAnswer = history(version = 2, confirmed = true),
            editAnswer = Fixtures.error("invalid_args", "wake_bouts overlap"),
        )
        val editModel = model(editEngine)
        editModel.refresh()
        editModel.useWakeTimes()
        assertEquals(1, editEngine.calls.count { it.first == "store.edit" })
        assertTrue(editEngine.calls.none { it.first == "store.confirm_draft" })
        assertEquals("Not saved: wake_bouts overlap", ready(editModel).message)
        assertEquals(0, ready(editModel).saves)
        assertFalse(ready(editModel).busy)
        assertEquals(2, ready(editModel).proposed.size)
    }

    @Test
    fun droppingABoutLeavesTheOthersToBeUsed() {
        val engine = fake(night())
        val model = model(engine)
        model.refresh()
        model.drop(0)
        assertEquals(1, ready(model).proposed.size)
        model.useWakeTimes()
        val edit = engine.calls.last { it.first == "store.edit" }.second
        val bouts = ((edit["changes"] as JsonObject)["payload"] as JsonObject)["wake_bouts"].toString()
        assertEquals(
            """[{"start":"2026-01-03T05:00:00Z","end":"2026-01-03T05:04:00Z","from":"phone"}]""",
            bouts,
        )
    }

    @Test
    fun anEditedBoutIsClampedInsideTheSleep() {
        val engine = fake(night())
        val model = model(engine)
        model.refresh()
        model.setStart(0, at("2026-01-02T20:00:00Z"))
        assertEquals(at(start), ready(model).proposed[0].start)
        model.setEnd(1, at("2026-01-03T09:00:00Z"))
        assertEquals(at(end), ready(model).proposed[1].end)
        model.setEnd(0, at("2026-01-03T03:30:00Z"))
        assertEquals(at("2026-01-03T03:30:00Z"), ready(model).proposed[0].end)
    }

    @Test
    fun clampBoutMovesOrRefuses() {
        val bout = Bout(at("2026-01-02T22:00:00Z"), at("2026-01-03T00:00:00Z"), "phone")
        val clamped = clampBout(bout, at(start), at(end))!!
        assertEquals(at(start), clamped.start)
        assertEquals(at("2026-01-03T00:00:00Z"), clamped.end)
        assertNull(clampBout(Bout(at("2026-01-03T08:00:00Z"), at("2026-01-03T09:00:00Z"), "phone"), at(start), at(end)))
    }

    @Test
    fun overlappingBoutsAreRefusedAndNotWritten() {
        val engine = fake(night())
        val model = model(engine)
        model.refresh()
        model.setStart(1, at("2026-01-03T03:15:00Z"))
        assertEquals("Wake times can't overlap", ready(model).message)
        model.useWakeTimes()
        assertTrue(engine.calls.none { it.first == "store.edit" })
    }

    @Test
    fun theSettingsArePassedToSleepNight() {
        val engine = fake(night())
        val settings = InMemoryWakeBoutSettings(merge = 12, margin = 4)
        model(engine, settings).refresh()
        val args = engine.calls.first { it.first == "sleep.night" }.second
        assertEquals(json("""{"entry_id":"s1","merge_minutes":12,"margin_minutes":4}"""), args)
    }

    @Test
    fun theSettingsStayInRange() {
        val settings = InMemoryWakeBoutSettings()
        assertEquals(5, settings.mergeMinutes)
        assertEquals(2, settings.marginMinutes)
        val settingsModel = WakeBoutSettingsViewModel(settings)
        settingsModel.setMergeMinutes(99)
        settingsModel.setMarginMinutes(-3)
        assertEquals(WakeBoutSettingsState(30, 0), settingsModel.state.value)
        settingsModel.setMergeMinutes(0)
        assertEquals(1, settingsModel.state.value.mergeMinutes)
    }

    @Test
    fun anUnknownEntryFails() {
        val engine = EngineFake(
            mapOf("sleep.night" to Fixtures.error("not_found", "No such entry")),
        )
        val model = model(engine)
        model.refresh()
        assertEquals(SleepNightState.Failed("No such entry"), model.state.value)
    }
}
