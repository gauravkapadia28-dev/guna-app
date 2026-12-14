package app.guna.tracker.sleep

import app.guna.tracker.engine.EngineFake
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
        phone: String = """{"status":"bouts","reason":null,
            "bouts":[{"start":"2026-01-03T03:12:00Z","end":"2026-01-03T03:18:00Z","from":"phone"},
                     {"start":"2026-01-03T05:00:00Z","end":"2026-01-03T05:04:00Z","from":"phone"}],
            "awakenings":2,"unknown_minutes":0}""",
        healthConnect: String = "null",
        agreement: String = "[]",
    ) = Fixtures.ok(
        """{"entry":{"entry_id":"s1","start":"$start","end":"$end","awakenings":1,
            "wake_bouts":[],"confirmed":$confirmed,"source":"manual"},
            "phone":$phone,"health_connect":$healthConnect,"agreement":$agreement,"input_report":{}}""",
    )

    private val history = Fixtures.entries(
        "versions",
        Fixtures.entry(id = "s1", kind = "sleep", payload = """{"awakenings":1,"quality":3}"""),
    )

    private fun fake(nightAnswer: String) = EngineFake(
        mapOf(
            "sleep.night" to nightAnswer,
            "store.history" to history,
            "store.confirm_draft" to Fixtures.ok("""{"entry_id":"s1"}"""),
            "store.edit" to Fixtures.ok("""{"entry_id":"s1"}"""),
        ),
    )

    private fun model(engine: EngineFake, settings: WakeBoutSettings = InMemoryWakeBoutSettings()) =
        SleepNightViewModel(engine, "s1", settings)

    private fun ready(model: SleepNightViewModel) = model.state.value as SleepNightState.Ready

    @Test
    fun parsesAllThreeSources() {
        val hc = """{"entry_id":"h1","start":"$start","end":"$end","awakenings":3,
            "wake_bouts":[{"start":"2026-01-03T01:00:00Z","end":"2026-01-03T01:10:00Z","from":"health_connect"}],
            "confirmed":false}"""
        val parsed = parseSleepNight(json(night(healthConnect = hc))["result"]!!)!!
        assertEquals("s1", parsed.entry.entryId)
        assertEquals(1, parsed.entry.awakenings)
        assertTrue(parsed.entry.confirmed)
        assertEquals(2, parsed.phone.bouts.size)
        assertEquals(at("2026-01-03T03:12:00Z"), parsed.phone.bouts[0].start)
        assertTrue(parsed.phone.hasBouts)
        assertEquals("h1", parsed.healthConnect!!.entryId)
        assertEquals(3, parsed.healthConnect!!.awakenings)
        assertEquals("health_connect", parsed.healthConnect!!.bouts.single().from)
        assertFalse(parsed.healthConnect!!.confirmed)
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
    fun useWakeTimesBuildsTheExactEditAndKeepsOtherFields() {
        val engine = fake(night())
        val model = model(engine)
        model.refresh()
        model.useWakeTimes()
        val edit = engine.calls.last { it.first == "store.edit" }.second
        val expected = json(
            """{"entry_id":"s1","changes":{"payload":{"awakenings":1,"quality":3,"wake_bouts":[
                {"start":"2026-01-03T03:12:00Z","end":"2026-01-03T03:18:00Z","from":"phone"},
                {"start":"2026-01-03T05:00:00Z","end":"2026-01-03T05:04:00Z","from":"phone"}]}}}""",
        )
        assertEquals(expected, edit)
        // His sleep was confirmed already, so there is nothing to confirm.
        assertTrue(engine.calls.none { it.first == "store.confirm_draft" })
        assertEquals(1, ready(model).saves)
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
    fun aDraftSleepIsConfirmedBeforeTheEdit() {
        val engine = fake(night(confirmed = false))
        val model = model(engine)
        model.refresh()
        model.useWakeTimes()
        val ops = engine.calls.map { it.first }
        assertTrue(ops.contains("store.confirm_draft"))
        assertTrue(ops.contains("store.edit"))
        assertTrue(ops.indexOf("store.confirm_draft") < ops.indexOf("store.edit"))
        assertEquals(json("""{"entry_id":"s1"}"""), engine.calls.first { it.first == "store.confirm_draft" }.second)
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
