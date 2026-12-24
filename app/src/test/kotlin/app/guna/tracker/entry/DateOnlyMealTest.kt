package app.guna.tracker.entry

import app.guna.tracker.backup.newestText
import app.guna.tracker.calendar.CalendarViewModel
import app.guna.tracker.calendar.entryLabel
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import app.guna.tracker.patterns.buildTernaryDays
import app.guna.tracker.search.parseDiarySearchResponse
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Meals saved for a day without a time (ADR-014 Phase 2). Every value is synthetic. */
@OptIn(ExperimentalCoroutinesApi::class)
class DateOnlyMealTest {
    private val zone = { ZoneId.of("UTC") }
    private val now = Instant.parse("2030-03-09T10:00:00Z")
    private var clockNow = now
    private val clock = { clockNow }
    private val day = LocalDate.of(2030, 3, 7)

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun ack(id: String = "m1", version: Int = 1, retracted: Boolean = false) = Fixtures.ok(
        """{"entry_id":"$id","version":$version,"current_version":$version,""" +
            """"time_shape":"date_only","retracted":$retracted,"replayed":false}""",
    )

    private val dated = """{"entry_id":"m1","version":1,"kind":"food","payload":{"items":["Dish 1"]},""" +
        """"occurred":{"start":"2030-03-07T04:00:00.000000Z","end":"2030-03-08T04:00:00.000000Z",""" +
        """"precision":"part_of_day","tz":"UTC"},"local_date":"2030-03-07",""" +
        """"logged_at":"2030-03-08T09:00:00.000000Z","retracted":false,"source":"manual","confirmed":true}"""

    private inner class Fake : Engine {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var dbId = "db-1"
        var save: (JsonObject) -> String = { ack() }
        var retract: String = ack(version = 2, retracted = true)

        override suspend fun call(op: String, args: JsonObject): EngineResult {
            calls += op to args
            return parseResponse(
                when (op) {
                    "kinds.list" -> Fixtures.kinds
                    "settings.get" -> Fixtures.ok("""{"rollover_hour":4}""")
                    "engine.info" -> Fixtures.ok("""{"db_id":"$dbId"}""")
                    "store.history" -> Fixtures.entries("versions", dated)
                    "store.current" -> Fixtures.entries("entries")
                    "calendar.month" -> Fixtures.ok("""{"days":[]}""")
                    "calendar.day" -> Fixtures.ok(
                        """{"entries":[{"entry_id":"m1","kind":"food","source":"manual","confirmed":true,""" +
                            """"occurred":{},"precision":"part_of_day","time_shape":"date_only",""" +
                            """"local_date":"2030-03-07"}],"drafts":[],"spans":[],"stays":[]}""",
                    )
                    "diary.save_meal" -> save(args)
                    "diary.retract_meal" -> retract
                    else -> Fixtures.ok("{}")
                },
            )
        }

        fun of(op: String) = calls.filter { it.first == op }.map { it.second }
    }

    private val dayTime = """{"shape":"date_only","local_date":"2030-03-07","basis":"logical_day",""" +
        """"rollover_hour":4,"tz":"UTC"}"""

    @Test
    fun aDatedEntryShowsItsDayAndNeverTheEnvelopesClockTime() {
        val entry = parseEntry(json(dated))!!

        assertEquals(day, entry.occurred.localDate)
        assertEquals("2030-03-07 · time not recorded", describeOccurred(entry.occurred))
        assertEquals("2030-03-07 · time not recorded", describeOccurred(entry.occurred, FOOD_KIND))
        assertNull(partOfDayFor(entry.occurred, zone()))
        // The chosen day holds in any zone, though the envelope starts on another day there.
        assertEquals(day, entry.occurred.day(ZoneId.of("Pacific/Honolulu"), 3))
        assertEquals("Dish 1 (2030-03-07 · time not recorded)", describeMeal(entry))
    }

    @Test
    fun aDraftedDayComesBackAsADay() {
        val choice = WhenChoice.DateOnly(day)
        assertEquals(choice, decodeWhenChoice(encodeWhenChoice(choice)))
    }

    @Test
    fun aMealFromTheCalendarKeepsItsDayAndOnlyWhatWasEntered() {
        val engine = Fake()
        val model = FormViewModel(engine, FOOD_KIND, null, zone, clock, date = day)
        assertEquals(WhenChoice.DateOnly(day), model.state.value.choice)
        assertNull(model.state.value.whenError)
        assertFalse("an empty form saves nothing", model.state.value.canSave)

        model.addFoodItem("Dish 1")
        assertTrue(model.state.value.canSave)
        model.save()

        assertTrue(model.state.value.saved)
        val args = engine.of("diary.save_meal").single()
        assertEquals(json(dayTime), args["time"])
        assertNull(args["occurred"])
        assertEquals(json("""{"items":["Dish 1"]}"""), args["payload"])
        assertEquals(JsonPrimitive(true), args["backfilled"])
        assertTrue(engine.of("store.record").isEmpty())
    }

    @Test
    fun aDayThatHasNotBegunCannotBeSaved() {
        clockNow = Instant.parse("2030-03-09T03:59:00Z")
        val model = FormViewModel(Fake(), FOOD_KIND, null, zone, clock, date = LocalDate.of(2030, 3, 9))
        model.addFoodItem("Dish 1")
        assertFalse(model.state.value.canSave)

        model.setWhen(WhenChoice.DateOnly(LocalDate.of(2030, 3, 8)))
        assertTrue(model.state.value.canSave)
    }

    @Test
    fun tryingAgainAfterALostAnswerSendsTheSameCommand() {
        val engine = Fake()
        val store = MemoryPendingDiaryActionStore()
        engine.save = { Fixtures.error("internal", "lost") }
        val model = FormViewModel(engine, FOOD_KIND, null, zone, clock, pendingActionStore = store)
        model.addFoodItem("Dish 1")
        model.save()
        assertEquals("Not saved: lost", model.state.value.error)
        assertEquals(1, store.loadAll().size)

        clockNow = now.plusSeconds(600)
        engine.save = { ack() }
        model.save()

        val (first, second) = engine.of("diary.save_meal")
        assertEquals(first, second)
        assertTrue(model.state.value.saved)
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun aChangedMealAfterARefusalIsANewCommand() {
        val engine = Fake()
        engine.save = { Fixtures.error("invalid_payload", "too long", "items") }
        val model = FormViewModel(engine, FOOD_KIND, null, zone, clock)
        model.addFoodItem("Dish 1")
        model.save()
        engine.save = { ack() }
        model.addFoodItem("Dish 2")
        model.save()

        val ids = engine.of("diary.save_meal").map { it["action_id"] }
        assertNotEquals(ids[0], ids[1])
    }

    @Test
    fun aRestoredDatabaseAsksForReviewInsteadOfReplaying() {
        val engine = Fake()
        engine.save = { Fixtures.error("internal", "lost") }
        val model = FormViewModel(engine, FOOD_KIND, null, zone, clock)
        model.addFoodItem("Dish 1")
        model.save()
        engine.dbId = "db-2"
        model.save()

        assertEquals(MEAL_DB_CHANGED, model.state.value.error)
        assertEquals(1, engine.of("diary.save_meal").size)
        engine.save = { ack() }
        model.save()
        assertEquals(JsonPrimitive("db-2"), engine.of("diary.save_meal").last()["instance"])
        assertTrue(model.state.value.saved)
    }

    @Test
    fun editingADatedMealKeepsItsDayUnlessHePicksATime() {
        val engine = Fake()
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock)
        assertTrue(model.state.value.offersDateOnly)
        // The pickers start from the clock, not from the 04:00 edge of the envelope.
        assertEquals(LocalDateTime.of(2030, 3, 7, 10, 0), model.state.value.reference)
        model.change("portion") { it.withValue("portion", JsonPrimitive("usual")) }
        model.save()

        val kept = engine.of("diary.save_meal").single()
        assertNull(kept["time"])
        assertNull(kept["occurred"])

        val timed = FormViewModel(engine, FOOD_KIND, "m1", zone, clock)
        timed.setWhen(WhenChoice.Exact(LocalDateTime.of(2030, 3, 7, 13, 20)))
        timed.save()
        val sent = engine.of("diary.save_meal").last()
        assertNull(sent["time"])
        assertNotNull(sent["occurred"])
    }

    @Test
    fun anUnfinishedDatedEditComesBackWithItsDay() {
        val engine = Fake()
        val store = MemoryPendingDiaryActionStore()
        engine.save = { Fixtures.error("internal", "lost") }
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock, pendingActionStore = store)
        model.setWhen(WhenChoice.DateOnly(LocalDate.of(2030, 3, 6)))
        model.save()

        val stored = store.loadAll().single()
        assertEquals("2030-03-06", stored.localDate)
        assertEquals(stored, decodePendingDiaryAction(encodePendingDiaryAction(stored)))
        engine.save = { ack(version = 2) }
        val again = FormViewModel(engine, FOOD_KIND, "m1", zone, clock, pendingActionStore = store)
        assertEquals(WhenChoice.DateOnly(LocalDate.of(2030, 3, 6)), again.state.value.choice)
        again.save()
        val (first, second) = engine.of("diary.save_meal")
        assertEquals(first, second)
    }

    @Test
    fun anUnreadableStoredDayIsNeverReadAsATime() {
        val stored = PendingDiaryAction(
            actionKey = "k", instance = "db-1", actionId = "a", intent = "ate",
            occurredStart = "2030-03-07T04:00:00Z", occurredEnd = "2030-03-08T04:00:00Z",
            precision = "part_of_day", tz = "UTC", localDate = "not a day", rolloverHour = 4,
        )
        assertNull(pendingOccurred(stored))
    }

    @Test
    fun aRecapRowNeedsOnlyItsItems() {
        val engine = Fake()
        val model = RecapViewModel(engine, zone, clock)
        model.setDate(day)
        model.setRow(RecapRow(0, "Dish 1, Dish 2"))
        assertTrue(model.state.value.canSave)
        model.save()

        val args = engine.of("diary.save_meal").single()
        assertEquals(json(dayTime), args["time"])
        assertEquals(json("""{"items":["Dish 1","Dish 2"]}"""), args["payload"])
        assertTrue(model.state.value.saved)
    }

    @Test
    fun anUnfinishedDatedRecapMealIsShownAndFinishedAsStored() {
        val engine = Fake()
        val store = MemoryPendingDiaryActionStore()
        engine.save = { Fixtures.error("internal", "lost") }
        RecapViewModel(engine, zone, clock, pendingActionStore = store).run {
            setDate(day)
            setRow(RecapRow(0, "Dish 1"))
            save()
        }
        engine.save = { ack() }
        val again = RecapViewModel(engine, zone, clock, pendingActionStore = store)
        val card = again.state.value.unfinished.single()
        assertNull(card.portion)
        assertEquals("2030-03-07 · time not recorded", describeOccurred(card.occurred))
        again.finishUnfinished(card.actionKey)

        val (first, second) = engine.of("diary.save_meal")
        assertEquals(first, second)
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun aDatedRecapMealFromAnotherDatabaseIsEnteredAgainForItsOwnDay() {
        val engine = Fake()
        val store = MemoryPendingDiaryActionStore()
        engine.save = { Fixtures.error("internal", "lost") }
        RecapViewModel(engine, zone, clock, pendingActionStore = store).run {
            setDate(day)
            setRow(RecapRow(0, "Dish 1"))
            save()
        }
        engine.dbId = "db-2"
        val again = RecapViewModel(engine, zone, clock, pendingActionStore = store)
        again.enterAgain(again.state.value.unfinished.single().actionKey)

        assertEquals(day, again.state.value.date)
        val row = again.state.value.rows.single()
        assertNull(row.time)
        assertNull(row.part)
        assertNull(row.portion)
    }

    @Test
    fun theDaySheetSavesAMealForThatDayAndCanUndoIt() {
        val engine = Fake()
        val store = MemoryPendingDiaryActionStore()
        val model = CalendarViewModel(engine, zone, LocalDate.of(2030, 3, 9), clock, store)
        model.open(day)
        assertEquals("Food · you · time not recorded", entryLabel(model.state.value.sheet!!.entries.single()))
        model.saveMealForDay()

        val args = engine.of("diary.save_meal").single()
        assertEquals(json(dayTime), args["time"])
        assertEquals(json("{}"), args["payload"])
        assertEquals("Meal saved for 2030-03-07. Time not recorded.", model.state.value.mealMessage)

        model.undoSavedMeal()
        val undo = engine.of("diary.retract_meal").single()
        assertEquals(JsonPrimitive("m1"), undo["entry_id"])
        assertEquals(JsonPrimitive(1), undo["expected_version"])
        assertNull(model.state.value.savedMeal)
        assertEquals("Meal removed.", model.state.value.mealMessage)
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun aFailedDaySheetSaveIsRetriedOnceAndAFutureDayIsNotSent() {
        val engine = Fake()
        engine.save = { Fixtures.error("internal", "lost") }
        val model = CalendarViewModel(engine, zone, LocalDate.of(2030, 3, 9), clock)
        model.open(day)
        model.saveMealForDay()
        assertEquals("Not saved: lost", model.state.value.sheetError)
        assertNull(model.state.value.savedMeal)
        engine.save = { ack() }
        model.saveMealForDay()
        val (first, second) = engine.of("diary.save_meal")
        assertEquals(first, second)

        model.open(LocalDate.of(2030, 3, 10))
        model.saveMealForDay()
        assertEquals(2, engine.of("diary.save_meal").size)
        assertEquals("That day is in the future", model.state.value.sheetError)
    }

    @Test
    fun searchAndBackupShowTheDayOnly() {
        val row = """{"entry_id":"m1","version":1,"kind":"food","occurred":{"start":"2030-03-07T04:00:00Z",""" +
            """"end":"2030-03-08T04:00:00Z","precision":"part_of_day","tz":"UTC"},""" +
            """"logged_at":"2030-03-08T09:00:00Z","time_shape":"date_only","local_date":"2030-03-07"}"""
        val (items, _) = parseDiarySearchResponse(json("""{"total":1,"results":[$row]}"""))!!
        assertEquals("2030-03-07 · time not recorded", describeOccurred(items.single().occurred))

        assertEquals("Newest meal without a time: 2030-03-07.", newestText(null, day))
        assertEquals("No entries.", newestText(null, null))
    }

    @Test
    fun aDayWithOnlyOneFamilyOfMindSignsGetsNoPoint() {
        fun entry(kind: String, payload: String) =
            parseEntry(json(Fixtures.entry(kind = kind, payload = payload)))!!
        val driven = entry("mind", """{"racing":2}""")
        val heavy = entry("low_signs", """{"fog":1}""")

        assertTrue(buildTernaryDays(listOf(driven), zone(), 3).isEmpty())
        assertTrue(buildTernaryDays(listOf(heavy), zone(), 3).isEmpty())
        assertEquals(1, buildTernaryDays(listOf(driven, heavy), zone(), 3).size)
    }
}
