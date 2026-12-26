package app.guna.tracker.similar

import app.guna.tracker.engine.EngineFake
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SimilarViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun ok(result: String) = """{"v":1,"id":"1","ok":true,"result":$result}"""

    private fun occurred(start: String) =
        """{"start":"$start","end":"$start","precision":"exact"}"""

    @Suppress("LongParameterList")
    private fun row(
        id: String,
        start: String,
        match: String?,
        amount: String = """{"value":2.0,"unit":"cups"}""",
        stomach: String = "empty",
        source: String = "logged",
        phase: String = """{"entry_id":"p1","occurred":${occurred(start)},"phase":1}""",
        days: String = "2.5",
        levels: String = """[{"medicine_id":"m1","level":0.5,"status":"known"}]""",
        checks: String = "[]",
        after: String = """{"body_signs":[],"mood_moment":[],"low_signs":[],"sleep":null}""",
    ) = """{"entry_id":"$id","kind":"substance","occurred":${occurred(start)},""" +
        """"amount":$amount,"amount_match":${match?.let { "\"$it\"" }},"stomach":"$stomach",""" +
        """"stomach_source":"$source","phase":$phase,"medicine_levels":$levels,""" +
        """"days_since_previous":$days,"effect_checks":$checks,"after_48h":$after,""" +
        """"input_report":{}}"""

    private val report = """{"used":[],"missing":[],"confidence":1.0,"basis":"data"}"""

    private val medicines = ok("""{"items":[{"id":"m1","name":"Example medicine","doses":[]}]}""")

    private fun answer(current: String, vararg rows: String, total: Int = rows.size) =
        ok("""{"current":$current,"rows":[${rows.joinToString(",")}],"total":$total,"input_report":$report}""")

    private fun model(envelope: String, fake: EngineFake? = null): SimilarViewModel {
        val engine = fake ?: EngineFake(
            mapOf("exposures.similar" to envelope, "pack.medicines" to medicines),
        )
        return SimilarViewModel(engine, "e1", { true }, ZoneId.of("UTC"))
    }

    private val current = row("e1", "2026-01-10T08:00:00.000000Z", null)

    private fun shown(model: SimilarViewModel): SimilarState.Shown {
        model.refresh()
        return model.state.value as SimilarState.Shown
    }

    @Test
    fun groupsInTheEnginesOrderAndKeepsRowOrder() {
        val state = shown(
            model(
                answer(
                    current,
                    row("a", "2026-01-09T08:00:00.000000Z", "similar"),
                    row("b", "2026-01-08T08:00:00.000000Z", "similar"),
                    row("c", "2026-01-07T08:00:00.000000Z", "unknown"),
                    row("d", "2026-01-06T08:00:00.000000Z", "different"),
                ),
            ),
        )

        assertEquals(
            listOf("Similar amount", "Amount unknown", "Different amount"),
            state.groups.map { it.heading },
        )
        assertEquals(listOf("a", "b"), state.groups[0].rows.map { it.entryId })
    }

    @Test
    fun emptyGroupsAreSkipped() {
        val state = shown(model(answer(current, row("d", "2026-01-06T08:00:00.000000Z", "different"))))

        assertEquals(listOf("Different amount"), state.groups.map { it.heading })
    }

    @Test
    fun noEarlierTimesSaysSo() {
        val state = shown(model(answer(current)))

        assertTrue(state.groups.isEmpty())
        assertTrue(NO_EARLIER in allText(state))
    }

    @Test
    fun askedForTheEntry() {
        val fake = EngineFake(mapOf("exposures.similar" to answer(current), "pack.medicines" to medicines))

        shown(model("", fake))

        val call = fake.calls.first { it.first == "exposures.similar" }
        assertEquals("\"e1\"", call.second["entry_id"].toString())
    }

    @Test
    fun unknownValuesReadUnknownNeverBlankOrZero() {
        val bare = row(
            "u",
            "2026-01-05T08:00:00.000000Z",
            "unknown",
            amount = "null",
            stomach = "unknown",
            source = "null",
            phase = "null",
            days = "null",
            levels = "[]",
        )
        val state = shown(model(answer(current, bare)))

        val lines = rowLines(state.groups[0].rows[0])

        assertEquals("Amount: unknown", lines[0])
        assertEquals("Stomach: unknown", lines[1])
        assertEquals("Phase: unknown", lines[2])
        assertEquals("Days since the previous use: unknown", lines[3])
        assertTrue("Effect checks: unknown" in lines)
        assertTrue("Signs in the next 48 hours: unknown" in lines)
        assertTrue("That night's sleep: unknown" in lines)
    }

    @Test
    fun knownValuesShowAsLogged() {
        val state = shown(model(answer(current, row("a", "2026-01-09T08:00:00.000000Z", "similar"))))

        val lines = rowLines(state.groups[0].rows[0])

        assertEquals("Amount: 2 cups", lines[0])
        assertEquals("Stomach: empty", lines[1])
        assertEquals("Phase: 1", lines[2])
        assertEquals("Days since the previous use: 2.5 days", lines[3])
    }

    @Test
    fun unknownStomachAndMissingMedicineLevelsOnTheTopCard() {
        val bare = row("e1", "2026-01-10T08:00:00.000000Z", null, stomach = "unknown", levels = "[]")
        val state = shown(model(answer(bare)))

        val lines = currentLines(state)

        assertTrue("Stomach: unknown" in lines)
        assertTrue("Medicine levels: unknown" in lines)
    }

    @Test
    fun inferredStomachSaysWhereItCameFrom() {
        val state = shown(
            model(answer(current, row("a", "2026-01-09T08:00:00.000000Z", "similar", source = "inferred"))),
        )

        assertEquals(
            "Stomach: empty (read from food logged before)",
            rowLines(state.groups[0].rows[0])[1],
        )
    }

    @Test
    fun levelAgainstTypicalIsHigherUsualOrLower() {
        assertEquals("higher than your typical", levelWords(1.0, listOf(0.5, 0.5)))
        assertEquals("usual", levelWords(0.55, listOf(0.5, 0.5)))
        assertEquals("lower than your typical", levelWords(0.2, listOf(0.5, 0.5)))
        assertEquals(UNKNOWN, levelWords(null, listOf(0.5)))
        assertEquals(UNKNOWN, levelWords(0.5, emptyList()))
    }

    @Test
    fun topCardNamesTheMedicineAndComparesItsLevel() {
        val high = row("e1", "2026-01-10T08:00:00.000000Z", null, levels = """[{"medicine_id":"m1","level":1.0,"status":"known"}]""")
        val state = shown(model(answer(high, row("a", "2026-01-09T08:00:00.000000Z", "similar"))))

        assertTrue("Example medicine: higher than your typical" in currentLines(state))
    }

    @Test
    fun medicineLevelWithoutAKnownStatusIsUnknown() {
        val unlogged = row(
            "e1",
            "2026-01-10T08:00:00.000000Z",
            null,
            levels = """[{"medicine_id":"m1","level":null,"status":"not_logged"}]""",
        )
        val state = shown(model(answer(unlogged, row("a", "2026-01-09T08:00:00.000000Z", "similar"))))

        assertTrue("Example medicine: unknown" in currentLines(state))
    }

    @Test
    fun effectChecksAndWhatFollowed() {
        val checks = """[{"entry_id":"c1","occurred":${occurred("2026-01-09T08:45:00.000000Z")},""" +
            """"mind":2,"body":null,"wearing_off":null,"elapsed_minutes":45}]"""
        val after = """{"body_signs":[{"entry_id":"s1","occurred":${occurred("2026-01-09T20:00:00.000000Z")},""" +
            """"values":{"dryness":2,"thirst":1}}],"mood_moment":[],"low_signs":[],""" +
            """"sleep":{"entry_id":"z1","occurred":{"start":"2026-01-09T22:00:00.000000Z",""" +
            """"end":"2026-01-10T06:00:00.000000Z","precision":"exact"},"values":{"quality":4}}}"""
        val state = shown(
            model(answer(current, row("a", "2026-01-09T08:00:00.000000Z", "similar", checks = checks, after = after))),
        )

        val lines = rowLines(state.groups[0].rows[0])

        assertTrue("Mind 2, body unknown, 45 min after (2026-01-09 08:45)" in lines)
        assertTrue("Body signs: dryness 2, thirst 1 (2026-01-09 20:00)" in lines)
        assertTrue("That night's sleep: 2026-01-09 22:00 to 2026-01-10 06:00, quality 4" in lines)
    }

    @Test
    fun noteSaysWhenOnlySomeRowsAreShown() {
        val state = shown(model(answer(current, row("a", "2026-01-09T08:00:00.000000Z", "similar"), total = 30)))

        assertEquals("Showing 30 earlier times, the first 1.", state.note)
    }

    @Test
    fun noWordOfAdviceOnTheScreen() {
        val checks = """[{"entry_id":"c1","occurred":${occurred("2026-01-09T08:45:00.000000Z")},""" +
            """"mind":2,"body":1,"wearing_off":null,"elapsed_minutes":45}]"""
        val state = shown(
            model(
                answer(
                    current,
                    row("a", "2026-01-09T08:00:00.000000Z", "similar", checks = checks),
                    row("b", "2026-01-08T08:00:00.000000Z", "unknown", amount = "null"),
                    row("c", "2026-01-07T08:00:00.000000Z", "different"),
                    total = 40,
                ),
            ),
        )

        val text = (allText(state) + allText(SimilarState.Loading) + allText(SimilarState.Failed("Earlier times aren't available: x")))
            .joinToString("\n").lowercase()

        for (word in listOf("should", "try", "recommend")) {
            assertFalse("screen text contains $word", word in text)
        }
        assertTrue(text.isNotBlank())
    }

    @Test
    fun anErrorIsShownAsAMessage() {
        val envelope = """{"v":1,"id":"1","ok":false,"error":{"code":"invalid_args","message":"not an exposure","detail":null}}"""
        val model = model(envelope)

        model.refresh()

        val failed = model.state.value as SimilarState.Failed
        assertTrue("not an exposure" in failed.message)
    }

    @Test
    fun waitsForTheEngineToBeReady() {
        val model = SimilarViewModel(EngineFake(emptyMap()), "e1", { false }, ZoneId.of("UTC"))

        model.refresh()

        assertEquals(SimilarState.Loading, model.state.value)
    }

    @Test
    fun plainNumbersDropTheTrailingZero() {
        assertEquals("2", plainNumber(2.0))
        assertEquals("2.5", plainNumber(2.5))
    }
}
