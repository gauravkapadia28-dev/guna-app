package app.guna.tracker.menu

import app.guna.tracker.engine.EngineFake
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SuggestionsViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val fixedNow = Instant.parse("2026-01-02T03:04:05Z")
    private val zone = ZoneId.of("UTC")

    private fun engine(vararg answers: Pair<String, String>) = EngineFake(answers.toMap())

    private fun model(fake: EngineFake) = SuggestionsViewModel(
        engine = fake,
        ready = { true },
        now = { fixedNow },
        zone = { zone },
    )

    private fun ok(result: String) = """{"v":1,"id":"1","ok":true,"result":$result}"""

    @Test
    fun parsesSetsInSlotOrderWithRoleLabels() {
        val fake = engine("menu.today" to ok(TWO_SETS))
        val model = model(fake)

        model.refresh()

        val menu = (model.state.value as SuggestionsState.Ready).menu
        assertEquals("Balanced today.", menu.stateText)
        assertEquals(listOf(1, 2), menu.sets.map { it.slot })
        assertEquals(listOf("Morning walk", "Warm water"), menu.sets[0].members.map { it.english })
        assertEquals(listOf("Main", "Support"), menu.sets[0].members.map { roleLabel(it.role) })
        assertEquals("Balances", roleLabel(menu.sets[1].members[0].role))
        // Dependencies and the purity line come per set; each dependency goes to the member it names.
        assertEquals(listOf("a dry morning"), menu.sets[0].members[0].dependencies.map { it.needs })
        assertEquals(emptyList<Dependency>(), menu.sets[0].members[1].dependencies)
        assertEquals("Nothing in this set is known to push a dosha up.", menu.sets[0].purityText)
    }

    @Test
    fun heldBackMeasuresAreParsedWithTheirReason() {
        val fake = engine("menu.today" to ok(HELD_BACK))
        val model = model(fake)

        model.refresh()

        val held = (model.state.value as SuggestionsState.Ready).menu.heldBack
        assertEquals(listOf("udvartana", "early_run"), held.map { it.measureId })
        assertEquals("lowers kapha, which reads as low", held[0].reason)
        assertEquals("lowers vāta, which reads as low", held[1].reason)
        assertEquals("early run", held[1].label)
    }

    @Test
    fun noHeldBackKeyGivesAnEmptyList() {
        val model = model(engine("menu.today" to ok(WATCH)))
        model.refresh()
        assertEquals(emptyList<HeldBack>(), (model.state.value as SuggestionsState.Ready).menu.heldBack)
    }

    @Test
    fun aWatchMemberCarriesItsDays() {
        val fake = engine("menu.today" to ok(WATCH))
        val model = model(fake)

        model.refresh()

        val member = (model.state.value as SuggestionsState.Ready).menu.sets[0].members[0]
        assertEquals(7, member.watchDays ?: 0)
        assertEquals("Afterwards, watch for signs of a high for 7 days.", watchLine(7))
    }

    @Test
    fun didItRecordsDone() {
        val fake = engine(
            "menu.today" to ok(TWO_SETS),
            "store.record" to ok("""{"entry_id":"e1"}"""),
        )
        val model = model(fake)
        model.refresh()

        model.log("m1", STATUS_DONE)

        val (op, args) = fake.calls.last()
        assertEquals("store.record", op)
        assertEquals("measure_log", args["kind"]?.jsonPrimitive?.content)
        assertEquals("manual", args["source"]?.jsonPrimitive?.content)
        val payload = args["payload"] as JsonObject
        assertEquals("m1", payload["measure_id"]?.jsonPrimitive?.content)
        assertEquals("done", payload["status"]?.jsonPrimitive?.content)
        val occurred = args["occurred"] as JsonObject
        assertEquals("exact", occurred["precision"]?.jsonPrimitive?.content)
        assertEquals("UTC", occurred["zone"]?.jsonPrimitive?.content)
        assertEquals("2026-01-02T03:04:05Z", occurred["at"]?.jsonPrimitive?.content)
        assertEquals("done", (model.state.value as SuggestionsState.Ready).logged["m1"])
    }

    @Test
    fun didNotDoItRecordsNotDone() {
        val fake = engine(
            "menu.today" to ok(TWO_SETS),
            "store.record" to ok("""{"entry_id":"e2"}"""),
        )
        val model = model(fake)
        model.refresh()

        model.log("m2", STATUS_NOT_DONE)

        val payload = fake.calls.last().second["payload"] as JsonObject
        assertEquals("m2", payload["measure_id"]?.jsonPrimitive?.content)
        assertEquals("not_done", payload["status"]?.jsonPrimitive?.content)
        assertEquals("not done", loggedLabel(STATUS_NOT_DONE))
    }

    @Test
    fun anEmptyMenuShowsNothingToSuggest() {
        val fake = engine(
            "menu.today" to ok(
                """{"state":{"text":"Nothing known yet."},"sets":[],""" +
                    """"input_report":{"missing":["menu_candidates:source_preference"]}}""",
            ),
        )
        val model = model(fake)

        model.refresh()

        val state = model.state.value as SuggestionsState.Ready
        assertTrue(state.menu.sets.isEmpty())
        assertEquals(listOf("menu_candidates:source_preference"), state.menu.missing)
    }

    @Test
    fun anEngineErrorShowsItsMessage() {
        val fake = engine("menu.today" to ERROR)
        val model = model(fake)

        model.refresh()

        assertEquals(SuggestionsState.Failed("boom"), model.state.value)
    }

    @Test
    fun asksNothingBeforeTheEngineIsReady() {
        val fake = engine("menu.today" to ok(TWO_SETS))
        val model = SuggestionsViewModel(fake, { false }, now = { fixedNow }, zone = { zone })

        model.refresh()

        assertTrue(fake.calls.isEmpty())
        assertEquals(SuggestionsState.Loading, model.state.value)
    }
}

private const val ERROR =
    """{"v":1,"id":"1","ok":false,"error":{"code":"internal","message":"boom"}}"""

private const val TWO_SETS = """
    {"state":{"text":"Balanced today."},
     "sets":[
       {"slot":2,"members":[
         {"id":"m3","english":"Evening walk","role":"compensator"}]},
       {"slot":1,"members":[
         {"id":"m1","english":"Morning walk","role":"anchor",
          "step_text":"Ten minutes, unhurried.",
          "note":"Moves the morning's heaviness.",
          "sources":[{"text":"Charaka Samhita","verse":"1.2.3","checked_against":"ours"}]
          },
         {"id":"m2","english":"Warm water","role":"support"}],
        "dependencies":[{"of":"m1","needs":"a dry morning","note":"not in the rains"}],
        "purity_text":"Nothing in this set is known to push a dosha up."}
     ],
     "input_report":{"missing":[]}}
"""

private const val WATCH = """
    {"state":{"text":"One thing to try."},
     "sets":[{"slot":1,"members":[
       {"id":"m1","english":"Early light","role":"anchor","watch_days":7}]}],
     "input_report":{"missing":[]}}
"""

private const val HELD_BACK = """
    {"state":{"text":"One thing to try."},
     "sets":[],
     "held_back":[
       {"measure_id":"udvartana","dosha":"kapha","reason":"kshaya"},
       {"measure_id":"early_run","dosha":"vata","reason":"kshaya"}],
     "input_report":{"missing":[]}}
"""
