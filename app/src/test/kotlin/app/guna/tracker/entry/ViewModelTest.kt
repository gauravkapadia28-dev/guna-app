package app.guna.tracker.entry

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineInfo
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.StartupState
import app.guna.tracker.engine.parseResponse
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelTest {
    private val zone = { ZoneId.of("UTC") }
    private val clock = { Instant.parse("2026-01-05T10:00:00Z") }
    private val ready = StartupState.Ready(EngineInfo("0.1.0", "3.13.1", null))

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun fake(vararg answers: Pair<String, String>) =
        EngineFake(
            mapOf(
                "kinds.list" to Fixtures.kinds,
                "settings.get" to Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}"""),
                "food.recent_meals" to Fixtures.ok("""{"meals":[]}"""),
                "store.drafts" to Fixtures.entries("entries"),
                "state.agni" to Fixtures.error("unknown_op", "unknown op"),
                "state.now" to Fixtures.error("unknown_op", "unknown op"),
                "state.kshaya" to Fixtures.error("unknown_op", "unknown op"),
                *answers,
            ),
        )

    private fun agni(
        label: String,
        known: Int = 3,
        used: List<String> = listOf("food", "bowel"),
        missing: List<String> = listOf("body_signs.appetite"),
    ): String {
        val signs = (1..known).joinToString(",") { """{"id":"s$it","known":true}""" }
        val usedJson = used.joinToString(",") {
            """{"kind":"$it","sources":["manual"],"coverage":1.0}"""
        }
        val missingJson = missing.joinToString(",") {
            """{"signal":"$it","reason":"not_logged","hours":0.0}"""
        }
        return Fixtures.ok(
            """{"at":"2026-01-05T10:00:00Z","label":"$label","strong":null,"scores":{},""" +
                """"signs":[$signs],"baseline":null,"thresholds_mapping":"ours",""" +
                """"input_report":{"used":[$usedJson],"missing":[$missingJson],""" +
                """"confidence":0.5,"basis":"data"}}""",
        )
    }

    private fun stateNow(
        label: String,
        band: String = "steady",
        candidates: List<String> = emptyList(),
        used: List<String> = listOf("mind", "sleep"),
        missing: List<String> = listOf("body_signs.thermal"),
    ): String {
        val usedJson = used.joinToString(",") {
            """{"kind":"$it","sources":["manual"],"coverage":1.0}"""
        }
        val missingJson = missing.joinToString(",") {
            """{"signal":"$it","reason":"not_logged","hours":0.0}"""
        }
        val candidatesJson = candidates.joinToString(",") { "\"$it\"" }
        return Fixtures.ok(
            """{"at":"2026-01-05T10:00:00Z","band":"$band","guna":{"label":"$label",""" +
                """"input_report":{"used":[$usedJson],"missing":[$missingJson],""" +
                """"confidence":0.5,"basis":"data"}},"candidate_doshas":[$candidatesJson]}""",
        )
    }

    private fun form(engine: EngineFake, kind: String, entryId: String? = null) =
        FormViewModel(engine, kind, entryId, zone, clock)

    @Test
    fun homePutsTheMostUsedKindFirstAndHidesKindsThatNeedAPicker() {
        val engine = fake(
            "store.current" to Fixtures.entries(
                "entries",
                Fixtures.entry(id = "a1"),
                Fixtures.entry(id = "a2", start = "2026-01-03T08:00:00Z"),
            ),
        )
        val model = HomeViewModel(engine, { ready })
        model.refresh()

        val state = model.state.value as HomeState.Ready
        assertEquals("note", state.tiles.first().kind)
        assertEquals("mood_moment", state.tiles[1].kind)
        assertTrue(state.tiles.none { it.kind in KINDS_WITHOUT_TILE })
        assertEquals(listOf("a2", "a1"), state.recent.map { it.entryId })
    }

    private fun kshaya(): String = Fixtures.ok(
        """
        {"at":"2026-01-02T00:00:00Z","low":["kapha","vata"],"thresholds_mapping":"ours",
         "doshas":{
           "kapha":{"label":"low","score":0.7,"basis":"signs","pieces":[
             {"id":"dryness","value":1.0,"known":true},
             {"id":"weakness","value":0.6,"known":true},
             {"id":"irritation","value":null,"known":false}]},
           "vata":{"label":"low","score":null,"basis":"baseline","pieces":[
             {"id":"energy","value":null,"known":false}]},
           "pitta":{"label":"unknown","score":null,"basis":null,"pieces":[]}},
         "input_report":{"used":[],"missing":[],"confidence":0.0,"basis":"data"}}
        """.trimIndent(),
    )

    @Test
    fun aLowDoshaGetsALineWithItsBasisAndUnknownGetsNone() {
        val engine = fake(
            "store.current" to Fixtures.entries("entries"),
            "state.kshaya" to kshaya(),
        )
        val model = HomeViewModel(engine, { ready })
        model.refresh()

        val lines = (model.state.value as HomeState.Ready).kshaya
        assertEquals(
            listOf("Kapha reads as low (signs: 2)", "Vāta reads as low (from your baseline)"),
            lines.map { it.text },
        )
        assertEquals(listOf("dryness", "weakness"), lines[0].known)
        assertEquals(listOf("irritation"), lines[0].missing)
        assertTrue(lines.none { it.dosha == "pitta" })
    }

    @Test
    fun anEngineErrorGivesNoKshayaLine() {
        val engine = fake(
            "store.current" to Fixtures.entries("entries"),
            "state.kshaya" to Fixtures.error("unknown_op", "unknown op"),
        )
        val model = HomeViewModel(engine, { ready })
        model.refresh()
        assertEquals(emptyList<KshayaLine>(), (model.state.value as HomeState.Ready).kshaya)
    }

    @Test
    fun agniLabelsMapToReadingLinesAndUnknownShowsNothing() {
        val expected = mapOf(
            "sama" to "Digestion reads as balanced",
            "tikshna" to "Digestion reads as sharp",
            "manda" to "Digestion reads as slow",
            "vishama" to "Digestion reads as irregular",
            "mixed" to "Digestion signs are mixed",
        )
        for ((label, text) in expected) {
            val engine = fake(
                "store.current" to Fixtures.entries("entries"),
                "state.agni" to agni(label, known = 3),
            )
            val model = HomeViewModel(engine, { ready })
            model.refresh()

            val line = (model.state.value as HomeState.Ready).agni
            assertEquals("$text (7 days, 3 signs)", line?.text)
            assertEquals(3, line?.knownSigns)
            assertEquals(listOf("food", "bowel"), line?.used)
            assertEquals(listOf("body_signs.appetite"), line?.missing)
        }

        val unknown = fake(
            "store.current" to Fixtures.entries("entries"),
            "state.agni" to agni("unknown", known = 0),
        )
        val unknownModel = HomeViewModel(unknown, { ready })
        unknownModel.refresh()
        assertEquals(null, (unknownModel.state.value as HomeState.Ready).agni)
    }

    @Test
    fun gunaLabelsMapToReadingLinesAndUnknownShowsNothing() {
        val expected = mapOf(
            "rajas" to "Mind leans rajas (energised, driven, restless)",
            "tamas" to "Mind leans tamas (resting, heavy, slow)",
            "vata" to "Restless, with vāta body signs",
            "kapha" to "Slow, with kapha body signs",
            "pitta" to "Warm / sharp signs (pitta)",
            "sattva" to "Mind leans sattva (clear, steady)",
            "mixed" to "Mind signs point several ways",
        )
        for ((label, text) in expected) {
            val engine = fake(
                "store.current" to Fixtures.entries("entries"),
                "state.now" to stateNow(label),
            )
            val model = HomeViewModel(engine, { ready })
            model.refresh()

            val line = (model.state.value as HomeState.Ready).guna
            assertEquals(text, line?.text)
        }

        val unknown = fake(
            "store.current" to Fixtures.entries("entries"),
            "state.now" to stateNow("unknown"),
        )
        val unknownModel = HomeViewModel(unknown, { ready })
        unknownModel.refresh()
        assertEquals(null, (unknownModel.state.value as HomeState.Ready).guna)
    }

    @Test
    fun candidateDoshasAppearOnlyInHighOrRisingBands() {
        for (band in listOf("high", "rising")) {
            val engine = fake(
                "store.current" to Fixtures.entries("entries"),
                "state.now" to stateNow("rajas", band = band, candidates = listOf("vata", "pitta")),
            )
            val model = HomeViewModel(engine, { ready })
            model.refresh()

            val line = (model.state.value as HomeState.Ready).guna
            assertEquals("Could be: vāta, pitta", line?.candidates)
        }

        for (band in listOf("low", "falling", "steady", "unknown")) {
            val engine = fake(
                "store.current" to Fixtures.entries("entries"),
                "state.now" to stateNow("rajas", band = band, candidates = listOf("vata", "pitta")),
            )
            val model = HomeViewModel(engine, { ready })
            model.refresh()

            val line = (model.state.value as HomeState.Ready).guna
            assertEquals(null, line?.candidates)
        }

        val ordered = fake(
            "store.current" to Fixtures.entries("entries"),
            "state.now" to stateNow("rajas", band = "high", candidates = listOf("pitta", "vata")),
        )
        val orderedModel = HomeViewModel(ordered, { ready })
        orderedModel.refresh()
        assertEquals(
            "Could be: pitta, vāta",
            (orderedModel.state.value as HomeState.Ready).guna?.candidates,
        )
    }

    @Test
    fun gunaEvidenceShowsUsedAndMissing() {
        val engine = fake(
            "store.current" to Fixtures.entries("entries"),
            "state.now" to stateNow(
                "rajas",
                used = listOf("mind", "sleep"),
                missing = listOf("body_signs.thermal"),
            ),
        )
        val model = HomeViewModel(engine, { ready })
        model.refresh()

        val line = (model.state.value as HomeState.Ready).guna
        assertEquals(listOf("mind", "sleep"), line?.used)
        assertEquals(listOf("body_signs.thermal"), line?.missing)
    }

    @Test
    fun aGunaEngineErrorShowsNoLine() {
        val engine = fake(
            "store.current" to Fixtures.entries("entries"),
            "state.now" to Fixtures.error("unknown_op", "unknown op"),
        )
        val model = HomeViewModel(engine, { ready })
        model.refresh()

        assertEquals(null, (model.state.value as HomeState.Ready).guna)
    }

    @Test
    fun anAgniEngineErrorShowsNoLine() {
        val engine = fake(
            "store.current" to Fixtures.entries("entries"),
            "state.agni" to Fixtures.error("unknown_op", "unknown op"),
        )
        val model = HomeViewModel(engine, { ready })
        model.refresh()

        assertEquals(null, (model.state.value as HomeState.Ready).agni)
    }

    @Test
    fun openingTheHomeScreenAndEveryTileRecordsNothing() {
        val engine = fake(
            "store.current" to Fixtures.entries("entries"),
            "pack.medicines" to medicines,
            "pack.dishes" to Fixtures.error("unknown_op", "unknown op"),
            "food.recent_items" to Fixtures.error("unknown_op", "unknown op"),
        )
        val model = HomeViewModel(engine, { ready })
        model.refresh()
        // A tap on a tile opens that kind's form and does nothing else.
        for (tile in (model.state.value as HomeState.Ready).tiles) form(engine, tile.kind)

        assertTrue(engine.calls.none { it.first.startsWith("store.record") })
    }

    @Test
    fun aKindWithNoFieldsIsSavedOnlyBySaveWithNowOrAChosenTime() {
        for (kind in listOf("laughing", "sexual_activity")) {
            val engine = fake("store.record" to Fixtures.ok(Fixtures.entry(kind = kind, payload = "{}")))
            val model = form(engine, kind)
            assertTrue(model.state.value.canSave)
            assertTrue(engine.calls.none { it.first == "store.record" })
            model.save()

            assertEquals(JsonPrimitive(kind), recorded(engine)["kind"])
            assertEquals(json("{}"), recorded(engine)["payload"])
            assertEquals(
                json(
                    """{"start":"2026-01-05T10:00:00Z","end":"2026-01-05T10:00:00Z",""" +
                        """"precision":"exact","tz":"UTC"}""",
                ),
                recorded(engine)["occurred"],
            )
        }

        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry(kind = "laughing", payload = "{}")))
        val model = form(engine, "laughing")
        model.setWhen(WhenChoice.Part(LocalDate.of(2026, 1, 2), DayPart.EVENING))
        model.save()

        val occurred = recorded(engine)["occurred"] as JsonObject
        assertEquals(JsonPrimitive("part_of_day"), occurred["precision"])
        assertEquals(JsonPrimitive("2026-01-02T16:00:00Z"), occurred["start"])
    }

    @Test
    fun tileOrderStaysPutAfterASaveUntilTheAppRestarts() {
        val answers = mutableMapOf(
            "kinds.list" to Fixtures.kinds,
            "settings.get" to Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}"""),
            "store.drafts" to Fixtures.entries("entries"),
            "store.current" to Fixtures.entries("entries"),
            "state.agni" to Fixtures.error("unknown_op", "unknown op"),
            "state.now" to Fixtures.error("unknown_op", "unknown op"),
            "state.kshaya" to Fixtures.error("unknown_op", "unknown op"),
        )
        val engine = EngineFake(answers)
        val model = HomeViewModel(engine, { ready })
        fun order(home: HomeViewModel) = (home.state.value as HomeState.Ready).tiles.map { it.kind }
        model.refresh()
        val first = order(model)

        answers["store.current"] = Fixtures.entries("entries", Fixtures.entry(kind = "laughing", payload = "{}"))
        model.refresh()
        assertEquals(first, order(model))

        // A new ViewModel is what the next app start gets.
        val restarted = HomeViewModel(engine, { ready })
        restarted.refresh()
        assertEquals("laughing", order(restarted).first())
    }

    @Test
    fun recentCardsShowTheTimeAndUpToTwoValues() {
        val engine = fake(
            "pack.medicines" to medicines,
            "store.current" to Fixtures.entries(
                "entries",
                Fixtures.entry(id = "a1", kind = "laughing", payload = "{}", start = "2026-01-04T08:00:00Z"),
                Fixtures.entry(
                    id = "a2",
                    kind = "medicine_dose",
                    payload = """{"unit":"mg","amount":2.5,"medicine_id":"med-a"}""",
                    start = "2026-01-03T08:00:00Z",
                ),
                Fixtures.entry(id = "a3", start = "2026-01-02T08:00:00Z"),
            ),
        )
        val model = HomeViewModel(engine, { ready })
        model.refresh()

        assertEquals(
            listOf(
                "Logged · 2026-01-04 08:00",
                "2026-01-03 08:00 · Medicine: Medicine A · Amount: 2.5",
                "2026-01-02 08:00 · Text: Example",
            ),
            (model.state.value as HomeState.Ready).recent.map { it.detail },
        )
    }

    @Test
    fun aBackDatedPartOfDayIsSavedWithItsLocalRange() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry()))
        val model = form(engine, "note")
        assertFalse(model.state.value.canSave)

        model.change("text") { it.withText("text", "Example") }
        model.setWhen(WhenChoice.Part(LocalDate.of(2026, 1, 2), DayPart.EVENING))
        model.save()

        val args = engine.calls.first { it.first == "store.record" }.second
        assertEquals(
            json(
                """{"start":"2026-01-02T16:00:00Z","end":"2026-01-02T21:00:00Z",""" +
                    """"precision":"part_of_day","tz":"UTC"}""",
            ),
            args["occurred"],
        )
        assertEquals(JsonPrimitive("manual"), args["source"])
        assertEquals(JsonPrimitive(true), args["backfilled"])
        assertTrue(model.state.value.saved)
    }

    @Test
    fun postMidnightBeforeRolloverIsNotBackfilled() {
        val afterMidnight = { Instant.parse("2026-01-05T01:30:00Z") }
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry()))
        val model = FormViewModel(engine, "note", null, zone, afterMidnight, rolloverHour = { 3 })
        model.change("text") { it.withText("text", "Late entry") }
        model.setWhen(WhenChoice.Part(LocalDate.of(2026, 1, 4), DayPart.EVENING))
        model.save()
        assertEquals(JsonPrimitive(false), recorded(engine)["backfilled"])
        assertEquals(LocalDate.of(2026, 1, 4), logicalDate(afterMidnight(), zone(), 3))
    }

    @Test
    fun currentLogicalDayEntryIsNotBackfilled() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry()))
        val model = form(engine, "note")
        model.change("text") { it.withText("text", "Now entry") }
        model.save()
        assertEquals(JsonPrimitive(false), recorded(engine)["backfilled"])
    }

    @Test
    fun pastDayBackfillFlagCanBeOverriddenToLoggedRightAway() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry()))
        val model = form(engine, "note")
        model.change("text") { it.withText("text", "Remembered") }
        model.setWhen(WhenChoice.Part(LocalDate.of(2026, 1, 2), DayPart.EVENING))
        assertTrue(model.state.value.defaultBackfilled)
        model.setBackfilledOverride(false)
        model.save()
        assertEquals(JsonPrimitive(false), recorded(engine)["backfilled"])
    }

    @Test
    fun aSleepStartsAsAnEmptyIntervalAndIsSavedAsTheRange() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry(kind = "sleep", payload = "{}")))
        val model = form(engine, "sleep")
        val empty = WhenChoice.Interval(LocalDate.of(2026, 1, 5))
        assertEquals(empty, model.state.value.choice)
        assertFalse(model.state.value.canSave)

        model.setWhen(empty.copy(from = LocalTime.of(23, 10)))
        assertFalse(model.state.value.canSave)
        model.setWhen(empty.copy(from = LocalTime.of(23, 10), to = LocalTime.of(6, 40)))
        model.save()

        val args = engine.calls.first { it.first == "store.record" }.second
        assertEquals(
            json(
                """{"start":"2026-01-04T23:10:00Z","end":"2026-01-05T06:40:00Z",""" +
                    """"precision":"exact","tz":"UTC"}""",
            ),
            args["occurred"],
        )
    }

    @Test
    fun aFutureTimeCannotBeSaved() {
        val model = form(fake(), "note")
        model.change("text") { it.withText("text", "Example") }
        model.setWhen(WhenChoice.Part(LocalDate.of(2026, 1, 6), DayPart.MORNING))

        assertFalse(model.state.value.canSave)
    }

    @Test
    fun anEngineErrorIsShownOnItsField() {
        val engine = fake("store.record" to Fixtures.error("invalid_payload", "text is too long", "text"))
        val model = form(engine, "note")
        model.change("text") { it.withText("text", "Example") }
        model.save()

        assertEquals(mapOf("text" to "text is too long"), model.state.value.engineErrors)
        assertFalse(model.state.value.saved)
    }

    @Test
    fun editingKeepsTheTimeUnlessItIsChanged() {
        val engine = fake(
            "store.history" to Fixtures.entries("versions", Fixtures.entry()),
            "store.edit" to Fixtures.ok(Fixtures.entry(version = 2)),
        )
        val model = form(engine, "note", "a1")
        assertEquals("Example", model.state.value.input.texts["text"])

        model.change("text") { it.withText("text", "Changed") }
        model.save()

        val args = engine.calls.first { it.first == "store.edit" }.second
        assertEquals(json("""{"payload":{"text":"Changed"}}"""), args["changes"])
        assertTrue(model.state.value.saved)
    }

    @Test
    fun editingAStayKeepsItsTimesUnlessTheDaysAreChanged() {
        val stay = Fixtures.entry(
            kind = "stay",
            payload = """{"land":"dry"}""",
            start = "2026-01-02T14:10:00.000000Z",
        )
        val engine = fake(
            "store.history" to Fixtures.entries("versions", stay),
            "store.edit" to Fixtures.ok(Fixtures.entry(kind = "stay", version = 2)),
        )
        val model = form(engine, "stay", "a1")
        assertEquals(WhenChoice.Unchanged, model.state.value.choice)
        assertEquals(java.time.LocalDate.of(2026, 1, 2), model.state.value.dayRange?.startDate)

        model.change("land") { it.withValue("land", JsonPrimitive("marshy")) }
        model.save()

        val args = engine.calls.first { it.first == "store.edit" }.second
        assertEquals(json("""{"payload":{"land":"marshy"}}"""), args["changes"])
    }

    @Test
    fun savingAnUntouchedEditWritesNothing() {
        val engine = fake("store.history" to Fixtures.entries("versions", Fixtures.entry()))
        val model = form(engine, "note", "a1")
        model.save()

        assertTrue(model.state.value.saved)
        assertTrue(engine.calls.none { it.first == "store.edit" })
    }

    @Test
    fun detailShowsEveryVersionAndRetracts() {
        val engine = fake(
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(),
                Fixtures.entry(version = 2, retracted = true),
            ),
            "store.retract" to Fixtures.ok(Fixtures.entry(version = 2, retracted = true)),
        )
        val model = DetailViewModel(engine, "a1")
        model.retract()

        val state = model.state.value as DetailState.Ready
        assertEquals(listOf(1, 2), state.versions.map { it.version })
        assertFalse(state.editable)
        assertEquals(Instant.parse("2026-01-02T09:00:00Z"), state.current.loggedAt)
        assertEquals("store.retract", engine.calls.first().first)
    }

    private fun recorded(engine: EngineFake) = engine.calls.first { it.first == "store.record" }.second

    private val medicines = Fixtures.ok(
        """{"items":[{"id":"med-a","name":"Medicine A","classes":["other"],""" +
            """"doses":[{"amount":2.5,"unit":"mg"},{"amount":9,"unit":"mg"}]},""" +
            """{"id":"med-b","name":"Medicine B","classes":["other"]}]}""",
    )

    @Test
    fun anEntrySavedForAnEarlierDaySaysWhichOne() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry(kind = "laughing")))
        val today = logicalDate(clock(), zone(), 3)
        val earlier = form(engine, "laughing")
        earlier.setWhen(WhenChoice.Part(today.minusDays(2), DayPart.MORNING))
        assertEquals(null, earlier.savedEarlierDay())
        earlier.save()
        assertEquals(today.minusDays(2), earlier.savedEarlierDay())

        val now = form(engine, "laughing")
        now.save()
        assertTrue(now.state.value.saved)
        assertEquals(null, now.savedEarlierDay())
    }

    @Test
    fun bowelNeedsSomethingAndKeepsItsFlags() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry(kind = "bowel")))
        val model = form(engine, "bowel")
        assertFalse(model.state.value.canSave)

        model.change("gas") { it.withValue("gas", JsonPrimitive(true)) }
        assertTrue(model.state.value.canSave)
        model.change("bristol") { it.withValue("bristol", JsonPrimitive(4)) }
        model.save()

        assertEquals(json("""{"bristol":4,"gas":true}"""), recorded(engine)["payload"])
    }

    @Test
    fun bodySignsNeedAtLeastOneAndTakeANegativeThermal() {
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry(kind = "body_signs")))
        val model = form(engine, "body_signs")
        assertFalse(model.state.value.canSave)

        model.change("thermal") { it.withValue("thermal", JsonPrimitive(-2)) }
        model.change("thirst") { it.withValue("thirst", JsonPrimitive(0)) }
        model.save()

        assertEquals(json("""{"thermal":-2,"thirst":0}"""), recorded(engine)["payload"])
    }

    @Test
    fun aMedicineDoseIsPrefilledFromTheFirstDose() {
        val engine = fake(
            "pack.medicines" to medicines,
            "store.record" to Fixtures.ok(Fixtures.entry(kind = "medicine_dose")),
        )
        val model = form(engine, "medicine_dose")
        assertFalse(model.state.value.canSave)
        val (first, second) = model.state.value.medicines

        model.pickMedicine(second)
        assertEquals("", model.state.value.input.texts["amount"])
        model.pickMedicine(first)
        model.save()

        assertEquals(
            json("""{"medicine_id":"med-a","amount":2.5,"unit":"mg"}"""),
            recorded(engine)["payload"],
        )
    }

    @Test
    fun pickingTheSameMedicineAgainKeepsATypedAmount() {
        val model = form(fake("pack.medicines" to medicines), "medicine_dose")
        val first = model.state.value.medicines.first()
        model.pickMedicine(first)
        model.change("amount") { it.withText("amount", "5") }
        model.pickMedicine(first)

        assertEquals("5", model.state.value.input.texts["amount"])
    }

    @Test
    fun withoutAPackNoMedicineCanBeLogged() {
        val answers = listOf(
            Fixtures.ok("""{"items":[]}"""),
            Fixtures.error("unknown_op", "unknown op"),
        )
        for (answer in answers) {
            val state = form(fake("pack.medicines" to answer), "medicine_dose").state.value
            assertTrue(state.medicines.isEmpty())
            assertEquals(null, state.medicinesError)
            assertFalse(state.canSave)
        }
    }

    @Test
    fun aMedicineEntryShowsTheMedicineByName() {
        val engine = fake(
            "pack.medicines" to medicines,
            // A dose is an exposure, so its detail screen also looks for effect checks on it.
            "store.current" to Fixtures.entries("entries"),
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(kind = "medicine_dose", payload = """{"medicine_id":"med-a"}"""),
            ),
        )
        val model = DetailViewModel(engine, "a1")
        model.refresh()

        val state = model.state.value as DetailState.Ready
        assertEquals(
            listOf("Medicine: Medicine A"),
            describePayload(state.current.payload, state.medicineNames),
        )
    }

    @Test
    fun everyBodyAndEnvironmentKindSavesAndReadsBack() {
        val payloads = mapOf(
            "sleep" to """{"awakenings":2,"quality":3,"nap":true}""",
            "exercise" to """{"type":"walk","intensity":"light"}""",
            "bowel" to """{"bristol":3,"strain":true}""",
            "body_signs" to """{"dryness":1,"thermal":-3}""",
            "cravings" to """{"warm_cool":-2,"company_solitude":0}""",
            "mind" to """{"immersed_hours":1.5,"crying_release":true}""",
            "libido" to """{"level":2}""",
            "sexual_activity" to "{}",
            "substance" to """{"substance":"caffeine","amount":1,"unit":"cup"}""",
            "fresh_air" to """{"source":"window","minutes":10}""",
            "ac_fan" to """{"device":"ac","setting_c":24}""",
        )
        val kinds = parseKinds((parseResponse(Fixtures.kinds) as EngineResult.Ok).result)!!
        for ((id, payload) in payloads) {
            val kind = kinds.first { it.id == id }
            val check = checkPayload(kind, inputFrom(kind, json(payload)))
            assertTrue(id, check.ok)
            assertEquals(id, json(payload), check.payload)
        }
    }

    @Test
    fun laughingContextIsSavedWhenPicked() {
        val engine = fake(
            "store.record" to Fixtures.ok(
                Fixtures.entry(kind = "laughing", payload = """{"context":"watching_reading"}"""),
            ),
        )
        val model = form(engine, "laughing")
        model.change("context") { it.withValue("context", JsonPrimitive("watching_reading")) }
        model.save()

        assertEquals(json("""{"context":"watching_reading"}"""), recorded(engine)["payload"])
    }

    @Test
    fun aNewFormKeepsItsUnsavedDraftAndResumesOrDiscardsIt() {
        val store = MemoryUnsavedDraftStore()
        val engine = fake("store.record" to Fixtures.ok(Fixtures.entry()))
        val model = FormViewModel(engine, "note", null, zone, clock, draftStore = store)
        model.change("text") { it.withText("text", "Unsaved thought") }

        val discarded = FormViewModel(engine, "note", null, zone, clock, draftStore = store)
        assertEquals("Unsaved thought", discarded.state.value.pendingDraft?.texts?.get("text"))
        assertEquals(FormInput(), discarded.state.value.input)
        discarded.discardDraft()
        assertNull(store.loadForm("note"))

        model.change("text") { it.withText("text", "Unsaved thought") }
        val resumed = FormViewModel(engine, "note", null, zone, clock, draftStore = store)
        assertEquals("Unsaved thought", resumed.state.value.pendingDraft?.texts?.get("text"))
        resumed.resumeDraft()
        assertEquals("Unsaved thought", resumed.state.value.input.texts["text"])
        assertNull(resumed.state.value.pendingDraft)
    }

    @Test
    fun savingANewEntryClearsItsDraftAndEditsNeverUseOne() {
        val store = MemoryUnsavedDraftStore()
        val engine = fake(
            "store.record" to Fixtures.ok(Fixtures.entry()),
            "store.history" to Fixtures.entries("versions", Fixtures.entry()),
        )
        val model = FormViewModel(engine, "note", null, zone, clock, draftStore = store)
        model.change("text") { it.withText("text", "Example") }
        assertTrue(store.loadForm("note") != null)
        model.save()
        assertNull(store.loadForm("note"))

        // Editing an existing entry never offers or overwrites a new-entry draft.
        store.saveForm(FormDraft("note", emptyMap(), mapOf("text" to "Leftover")))
        val edit = FormViewModel(engine, "note", "a1", zone, clock, draftStore = store)
        assertNull(edit.state.value.pendingDraft)
        edit.change("text") { it.withText("text", "Changed") }
        assertEquals("Leftover", store.loadForm("note")?.texts?.get("text"))
    }

    private fun dateOnlyMeal(id: String, localDate: String) =
        """{"entry_id":"$id","version":1,"kind":"food","payload":{"items":["Example"]},""" +
            """"occurred":{"start":"${localDate}T00:00:00.000000Z","end":"${localDate}T23:59:59.000000Z",""" +
            """"precision":"part_of_day","tz":"UTC"},"local_date":"$localDate",""" +
            """"logged_at":"2026-01-05T11:00:00.000000Z","retracted":false,"source":"manual",""" +
            """"confirmed":true,"draft_incomplete":false,"source_origin":null}"""

    @Test
    fun todaySoFarHasTodaysDateOnlyMealAndLeavesOutPrivateAndPassiveEntries() {
        val engine = fake(
            "store.current" to Fixtures.entries(
                "entries",
                Fixtures.entry(id = "n1", kind = "note", start = "2026-01-05T08:00:00Z"),
                dateOnlyMeal("d1", "2026-01-05"),
                Fixtures.entry(id = "l1", kind = "libido", start = "2026-01-05T09:00:00Z"),
                Fixtures.entry(id = "p1", kind = "sleep", start = "2026-01-05T06:00:00Z", source = "passive"),
                Fixtures.entry(id = "y1", kind = "note", start = "2026-01-04T08:00:00Z"),
            ),
        )
        val model = HomeViewModel(engine, { ready }, clock, zone)
        model.refresh()

        val state = model.state.value as HomeState.Ready
        assertEquals(listOf("n1", "d1"), state.todaySoFar.map { it.entryId })
        assertEquals(0, state.todayMore)
    }

    @Test
    fun todaySoFarShowsFiveNewestAndCountsTheRest() {
        val notes = (1..7).map {
            // Hours after the 03:00 rollover, so all seven fall on the same logical day.
            Fixtures.entry(id = "t$it", kind = "note", start = "2026-01-05T%02d:00:00Z".format(it + 2))
        }
        val engine = fake("store.current" to Fixtures.entries("entries", *notes.toTypedArray()))
        val model = HomeViewModel(engine, { ready }, clock, zone)
        model.refresh()

        val state = model.state.value as HomeState.Ready
        assertEquals(listOf("t7", "t6", "t5", "t4", "t3"), state.todaySoFar.map { it.entryId })
        assertEquals(2, state.todayMore)
    }

    @Test
    fun todaySoFarIsEmptyWhenNothingIsRecordedToday() {
        val engine = fake(
            "store.current" to Fixtures.entries(
                "entries",
                Fixtures.entry(id = "y1", kind = "note", start = "2026-01-04T08:00:00Z"),
            ),
        )
        val model = HomeViewModel(engine, { ready }, clock, zone)
        model.refresh()

        val state = model.state.value as HomeState.Ready
        assertTrue(state.todaySoFar.isEmpty())
        assertEquals(0, state.todayMore)
    }

    @Test
    fun aNewHomeHasNoPrivateShortcutsUnlessPinned() {
        val kinds = requireNotNull(parseKinds(Json.parseToJsonElement(Fixtures.kinds).jsonObject["result"]!!))
        val all = tiles(kinds, emptyList())
        val unpinned = HomeState.Ready(all, emptyList())
        assertTrue(unpinned.homeTiles().none { it.kind == "libido" || it.kind == "sexual_activity" })
        assertTrue(unpinned.homeTiles().size <= 6)

        val pinned = HomeState.Ready(all, emptyList(), pinnedKinds = listOf("libido"))
        assertEquals(listOf("libido"), pinned.homeTiles().map { it.kind })
    }
}
