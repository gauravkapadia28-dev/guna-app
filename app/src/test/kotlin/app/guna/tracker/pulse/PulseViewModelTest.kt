package app.guna.tracker.pulse

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PulseViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val payload = Fixtures.ok(
        """{"window_days":14,"span_days":28,"dates":["2026-01-01","2026-01-02"],
            "series":{
              "sleep_hours":[{"date":"2026-01-01","value":7.2,"excluded":false,"exclude_reason":null,"median":7.2,"q25":7.2,"q75":7.2,"baseline_n":1},
                             {"date":"2026-01-02","value":null,"excluded":false,"exclude_reason":null,"median":7.2,"q25":7.2,"q75":7.2,"baseline_n":1}],
              "night_hr_low":[],"spo2_percent":[],"hrv_rmssd":[],"skin_temp_delta":[]},
            "felt":[{"date":"2026-01-01","sleep_quality":4,"awakenings":1,"mood":1,"energy":2}],
            "notes":{"skin_temp":"Delta vs 14d","spo2":"Trend only","mapping":"Separate"},
            "input_report":{}}""",
    )

    @Test
    fun parsesHollowGapAndSendsArtifactFlagWithoutDeleting() {
        val engine = EngineFake(
            mapOf(
                "baselines.series" to payload,
                "biometric_flags.set" to Fixtures.ok("""{"date":"2026-01-01","excluded":true,"reason":"travel"}"""),
            ),
        )
        val model = PulseViewModel(engine)
        model.refresh()
        val data = model.state.value.data!!
        assertEquals(7.2, data.sleepHours[0].value!!, 0.001)
        assertNull(data.sleepHours[1].value)
        assertTrue(data.mappingNote.contains("Separate"))

        model.setFlag("2026-01-01", excluded = true, reason = "travel")
        val call = engine.calls.first { it.first == "biometric_flags.set" }.second
        assertEquals(JsonPrimitive("travel"), call["reason"])
        assertEquals(JsonPrimitive(true), call["excluded"])
    }

    private fun pulseResult(sleepPoint: String, feltRow: String) = Fixtures.ok(
        """{"window_days":14,"span_days":28,"dates":["2026-03-08"],
            "series":{
              "sleep_hours":[$sleepPoint],
              "night_hr_low":[],"spo2_percent":[],"hrv_rmssd":[],"skin_temp_delta":[]},
            "felt":[$feltRow],
            "notes":{"skin_temp":"Delta vs 14d","spo2":"Trend only","mapping":"Separate"},
            "input_report":{}}""",
    )

    private fun parseOk(sleepPoint: String, feltRow: String): PulseData {
        val model = PulseViewModel(
            EngineFake(mapOf("baselines.series" to pulseResult(sleepPoint, feltRow))),
        )
        model.refresh()
        return model.state.value.data!!
    }

    @Test
    fun toleratesOlderEngineResponseOmittingNewFields() {
        val engine = EngineFake(
            mapOf(
                "baselines.series" to pulseResult(
                    """{"date":"2026-03-08","value":7.5,"excluded":false,"exclude_reason":null,"median":7.5,"q25":7.5,"q75":7.5,"baseline_n":1}""",
                    """{"date":"2026-03-08","sleep_quality":4,"awakenings":1,"mood":2,"energy":3}""",
                ),
            ),
        )
        val model = PulseViewModel(engine)
        model.refresh()
        val felt = model.state.value.data!!.felt.single()
        assertNull(felt.sleepEntryId)
        assertTrue(felt.otherSleepReports.isEmpty())
        assertEquals(4.0, felt.sleepQuality!!, 0.001)
        assertEquals(1.0, felt.awakenings!!, 0.001)
        assertEquals(2.0, felt.mood!!, 0.001)
        assertEquals(3.0, felt.energy!!, 0.001)
    }

    @Test
    fun skipsMalformedOtherSleepReportsAndWrongTypes() {
        val engine = EngineFake(
            mapOf(
                "baselines.series" to pulseResult(
                    """{"date":"2026-03-08","value":null,"excluded":false,"exclude_reason":null,"median":null,"q25":null,"q75":null,"baseline_n":0}""",
                    """{"date":"2026-03-08","sleep_entry_id":42,"sleep_quality":null,"awakenings":null,
                        "other_sleep_reports":[
                          "not-an-object",
                          {"start":"2026-03-08T12:45:00Z","end":"2026-03-08T13:15:00Z"},
                          {"entry_id":"   ","precision":"within_30min"},
                          {"entry_id":123,"precision":"within_30min"},
                          {"entry_id":"valid-id","start":99,"end":null,"precision":"exact","tz":false,
                           "quality":"4","awakenings":"2","nap":"true"}
                        ],
                        "mood":null,"energy":null}""",
                ),
            ),
        )
        val model = PulseViewModel(engine)
        model.refresh()
        val felt = model.state.value.data!!.felt.single()
        assertNull(felt.sleepEntryId)
        assertEquals(1, felt.otherSleepReports.size)
        val report = felt.otherSleepReports.single()
        assertEquals("valid-id", report.entryId)
        assertEquals("", report.start)
        assertEquals("", report.end)
        assertEquals("exact", report.precision)
        assertEquals("", report.tz)
        assertNull(report.quality)
        assertNull(report.awakenings)
        assertNull(report.nap)

        // Non-array other_sleep_reports defaults cleanly to empty list.
        val badData = parseOk(
            """{"date":"2026-03-08","value":null,"excluded":false,"exclude_reason":null,"median":null,"q25":null,"q75":null,"baseline_n":0}""",
            """{"date":"2026-03-08","sleep_entry_id":" ","other_sleep_reports":{"entry_id":"x"}}""",
        )
        assertNull(badData.felt.single().sleepEntryId)
        assertTrue(badData.felt.single().otherSleepReports.isEmpty())
    }

    @Test
    fun parsesS3S4AndS11AsHollowGapWithSeparateReport() {
        val cases = listOf(
            // S3: long approximate interval
            Triple(
                "s3-id",
                """{"entry_id":"s3-id","start":"2026-03-07T23:00:00Z","end":"2026-03-08T07:00:00Z","precision":"within_30min","tz":"UTC","quality":4,"awakenings":null,"nap":null}""",
                "Separate report · 4/5 · around 2026-03-07 23:00 to 2026-03-08 07:00",
            ),
            // S4: part_of_day night report
            Triple(
                "s4-id",
                """{"entry_id":"s4-id","start":"2026-03-07T21:00:00Z","end":"2026-03-08T05:00:00Z","precision":"part_of_day","tz":"UTC","quality":2,"awakenings":null,"nap":null}""",
                "Night · rested 2/5",
            ),
            // S11: exact nap only
            Triple(
                "s11-id",
                """{"entry_id":"s11-id","start":"2026-03-08T13:00:00Z","end":"2026-03-08T14:00:00Z","precision":"exact","tz":"UTC","quality":3,"awakenings":null,"nap":true}""",
                "Nap · 3/5 · 2026-03-08 13:00 to 14:00",
            ),
        )
        for ((expectedId, reportJson, expectedLabel) in cases) {
            val data = parseOk(
                """{"date":"2026-03-08","value":null,"excluded":false,"exclude_reason":null,"median":null,"q25":null,"q75":null,"baseline_n":0}""",
                """{"date":"2026-03-08","sleep_entry_id":null,"sleep_quality":null,"awakenings":null,"other_sleep_reports":[$reportJson],"mood":null,"energy":null}""",
            )
            assertNull(data.sleepHours.single().value)
            val felt = data.felt.single()
            assertNull(felt.sleepEntryId)
            assertNull(felt.sleepQuality)
            assertNull(felt.awakenings)
            val report = felt.otherSleepReports.single()
            assertEquals(expectedId, report.entryId)
            assertEquals(expectedLabel, formatOtherSleepLabel(report))
        }
    }

    @Test
    fun keepsMainNightDistinctFromSeparateReportsForS5S6AndS10() {
        // S5: exact night (q=4) + rough point S1 (q=1)
        val s5 = parseOk(
            """{"date":"2026-03-08","value":8.0,"excluded":false,"exclude_reason":null,"median":8.0,"q25":8.0,"q75":8.0,"baseline_n":1}""",
            """{"date":"2026-03-08","sleep_entry_id":"night-5","sleep_quality":4,"awakenings":null,
                "other_sleep_reports":[{"entry_id":"s1-5","start":"2026-03-08T12:45:00Z","end":"2026-03-08T13:15:00Z","precision":"within_30min","tz":"UTC","quality":1,"awakenings":null,"nap":null}],
                "mood":null,"energy":null}""",
        ).felt.single()
        assertEquals("night-5", s5.sleepEntryId)
        assertEquals(4.0, s5.sleepQuality!!, 0.001)
        assertEquals("Rested 4/5", formatMainSleepSummary(s5))
        assertEquals("s1-5", s5.otherSleepReports.single().entryId)
        assertFalse(s5.otherSleepReports.any { it.entryId == s5.sleepEntryId })
        assertEquals(
            "Separate report · 1/5 · around 2026-03-08 13:00",
            formatOtherSleepLabel(s5.otherSleepReports.single()),
        )

        // S6: exact night (q=4) + exact nap (q=1)
        val s6 = parseOk(
            """{"date":"2026-03-08","value":8.0,"excluded":false,"exclude_reason":null,"median":8.0,"q25":8.0,"q75":8.0,"baseline_n":1}""",
            """{"date":"2026-03-08","sleep_entry_id":"night-6","sleep_quality":4,"awakenings":null,
                "other_sleep_reports":[{"entry_id":"nap-6","start":"2026-03-08T13:00:00Z","end":"2026-03-08T14:00:00Z","precision":"exact","tz":"UTC","quality":1,"awakenings":null,"nap":true}],
                "mood":null,"energy":null}""",
        ).felt.single()
        assertEquals("night-6", s6.sleepEntryId)
        assertEquals(true, s6.otherSleepReports.single().nap)
        assertEquals(1.0, s6.otherSleepReports.single().quality!!, 0.001)
        assertEquals(
            "Nap · 1/5 · 2026-03-08 13:00 to 14:00",
            formatOtherSleepLabel(s6.otherSleepReports.single()),
        )

        // S10: unrated exact night + rough point S1 (q=1)
        val s10 = parseOk(
            """{"date":"2026-03-08","value":8.0,"excluded":false,"exclude_reason":null,"median":8.0,"q25":8.0,"q75":8.0,"baseline_n":1}""",
            """{"date":"2026-03-08","sleep_entry_id":"night-10","sleep_quality":null,"awakenings":null,
                "other_sleep_reports":[{"entry_id":"s1-10","start":"2026-03-08T12:45:00Z","end":"2026-03-08T13:15:00Z","precision":"within_30min","tz":"UTC","quality":1,"awakenings":null,"nap":null}],
                "mood":null,"energy":null}""",
        ).felt.single()
        assertEquals("night-10", s10.sleepEntryId)
        assertNull(s10.sleepQuality)
        assertEquals("Restedness unreported", formatMainSleepSummary(s10))
        assertEquals("s1-10", s10.otherSleepReports.single().entryId)
    }

    @Test
    fun keepsTwoIndependentImpressionsDistinctOnSameDay() {
        val felt = parseOk(
            """{"date":"2026-03-08","value":null,"excluded":false,"exclude_reason":null,"median":null,"q25":null,"q75":null,"baseline_n":0}""",
            """{"date":"2026-03-08","sleep_entry_id":null,"sleep_quality":null,"awakenings":null,
                "other_sleep_reports":[
                  {"entry_id":"imp-a","start":"2026-03-08T08:45:00Z","end":"2026-03-08T09:15:00Z","precision":"within_30min","tz":"UTC","quality":2,"awakenings":null,"nap":null},
                  {"entry_id":"imp-b","start":"2026-03-08T13:00:00Z","end":"2026-03-08T13:00:00Z","precision":"exact","tz":"UTC","quality":5,"awakenings":null,"nap":null}
                ],
                "mood":null,"energy":null}""",
        ).felt.single()
        assertEquals(listOf("imp-a", "imp-b"), felt.otherSleepReports.map { it.entryId })
        assertEquals(listOf(2.0, 5.0), felt.otherSleepReports.map { it.quality })
        assertEquals(
            "Separate report · 5/5 · at 2026-03-08 13:00",
            formatOtherSleepLabel(felt.otherSleepReports[1]),
        )
    }

    @Test
    fun preservesExplicitZeroAwakeningsDistinctFromNull() {
        val felt = parseOk(
            """{"date":"2026-03-08","value":1.0,"excluded":false,"exclude_reason":null,"median":1.0,"q25":1.0,"q75":1.0,"baseline_n":1}""",
            """{"date":"2026-03-08","sleep_entry_id":"s12-id","sleep_quality":null,"awakenings":0,
                "other_sleep_reports":[
                  {"entry_id":"zero-w","start":"2026-03-08T03:00:00Z","end":"2026-03-08T04:00:00Z","precision":"exact","tz":"UTC","quality":1,"awakenings":0,"nap":null},
                  {"entry_id":"null-w","start":"2026-03-08T05:00:00Z","end":"2026-03-08T06:00:00Z","precision":"exact","tz":"UTC","quality":2,"awakenings":null,"nap":null}
                ],
                "mood":null,"energy":null}""",
        ).felt.single()
        assertEquals(0.0, felt.awakenings!!, 0.001)
        assertEquals("Restedness unreported · awk 0", formatMainSleepSummary(felt))
        assertEquals(0, felt.otherSleepReports[0].awakenings)
        assertNull(felt.otherSleepReports[1].awakenings)
        assertEquals(
            "Separate report · 1/5 · awk 0 · 2026-03-08 03:00 to 04:00",
            formatOtherSleepLabel(felt.otherSleepReports[0]),
        )
        assertEquals(
            "Separate report · 2/5 · 2026-03-08 05:00 to 06:00",
            formatOtherSleepLabel(felt.otherSleepReports[1]),
        )
    }
}
