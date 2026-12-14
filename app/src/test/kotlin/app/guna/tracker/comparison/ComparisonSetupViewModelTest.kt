package app.guna.tracker.comparison

import app.guna.tracker.engine.EngineFake
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ComparisonSetupViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val today = LocalDate.of(2030, 1, 2)
    private val zone = ZoneId.of("UTC")

    private val measures = """
        {"measures":[
          {"id":"measure-a","english":"A walk after lunch","mechanism":"movement","gate":"G0"},
          {"id":"measure-b","english":"Warm oil massage","mechanism":"touch","gate":"G0"},
          {"id":"measure-c","english":"Early dinner","mechanism":"food","gate":"G0"}
        ]}
    """.trimIndent()

    private val washoutDefault =
        """{"hours":0,"basis":"default","tau_hours":null,"n":0,"arms_unlearned":["measure-a","measure-b"]}"""
    private val washoutLearned =
        """{"hours":30,"basis":"learned","tau_hours":10.0,"n":40,"arms_unlearned":[]}"""

    private fun ok(result: String) = """{"v":1,"id":"1","ok":true,"result":$result}"""

    private fun err(code: String, message: String, field: String? = null): String {
        val detail = field?.let { """{"field":"$it"}""" } ?: "null"
        return """{"v":1,"id":"1","ok":false,"error":{"code":"$code","message":"$message","detail":$detail}}"""
    }

    private fun fake(
        measures: String = this.measures,
        list: String = """{"comparisons":[]}""",
        get: String = """{"spec":{"arms":[]},"status":"active","version":1,"units":[]}""",
        washout: String = washoutDefault,
        register: String = """{"comparison_id":"c9"}""",
    ) = EngineFake(
        mapOf(
            "measures.list" to ok(measures),
            "comparison.list" to ok(list),
            "comparison.get" to ok(get),
            "comparison.propose_washout" to ok(washout),
            "comparison.register" to ok(register),
        ),
    )

    private fun model(engine: EngineFake) = ComparisonSetupViewModel(
        engine = engine,
        ready = { true },
        zone = zone,
        today = { today },
    )

    @Test
    fun loadsMeasuresGroupedByMechanism() {
        val state = model(fake()).state.value
        assertEquals(listOf("movement", "touch", "food"), state.groups.map { it.mechanism })
        assertEquals("A walk after lunch", state.groups[0].measures[0].english)
        assertEquals(LocalDate.of(2030, 1, 3), state.start)
        assertEquals("UTC", state.tz)
    }

    @Test
    fun armsChangeTriggersProposeWashout() {
        val engine = fake()
        val vm = model(engine)
        vm.toggleArm("measure-a")
        vm.toggleArm("measure-b")
        val call = engine.calls.last { it.first == "comparison.propose_washout" }
        val arms = (call.second["arms"] as JsonArray).map { it.jsonPrimitive.content }
        assertEquals(listOf("measure-a", "measure-b"), arms)
        assertEquals("day", (call.second["unit"] as JsonObject)["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun changingTheUnitAsksForAWashoutAgain() {
        val engine = fake()
        val vm = model(engine)
        vm.toggleArm("measure-a")
        vm.toggleArm("measure-b")
        val before = engine.calls.count { it.first == "comparison.propose_washout" }
        vm.setUnit(UNIT_BLOCK)
        val after = engine.calls.count { it.first == "comparison.propose_washout" }
        assertEquals(before + 1, after)
        val call = engine.calls.last { it.first == "comparison.propose_washout" }
        assertEquals("""{"type":"block","days":3}""", (call.second["unit"] as JsonObject).toString())
    }

    @Test
    fun oneArmDoesNotAskForAWashout() {
        val engine = fake()
        val vm = model(engine)
        vm.toggleArm("measure-a")
        assertTrue(engine.calls.none { it.first == "comparison.propose_washout" })
        assertNull(vm.state.value.washoutBasis)
    }

    @Test
    fun learnedWashoutIsShownWithItsBasis() {
        val vm = model(fake(washout = washoutLearned))
        vm.toggleArm("measure-a")
        vm.toggleArm("measure-b")
        val state = vm.state.value
        assertEquals(30, state.washoutHours)
        assertEquals("learned", state.washoutBasis)
        assertEquals("Suggested washout: 30 h", washoutSuggestion(state))
        assertEquals(
            "from what the app has learned about how long these last (n = 40)",
            washoutBasisText(state),
        )
    }

    @Test
    fun defaultWashoutSaysNothingLearned() {
        val vm = model(fake())
        vm.toggleArm("measure-a")
        vm.toggleArm("measure-b")
        val state = vm.state.value
        assertEquals("default", state.washoutBasis)
        assertEquals("a default, nothing learned yet", washoutBasisText(state))
        assertEquals(listOf("A walk after lunch", "Warm oil massage"), unlearnedNames(state))
    }

    @Test
    fun aMeasureInAnActiveComparisonIsDisabled() {
        val list = """{"comparisons":[{"comparison_id":"c1","status":"active"}]}"""
        val get = """{"spec":{"arms":["measure-a"]},"status":"active","version":1,"units":[]}"""
        val vm = model(fake(list = list, get = get))
        val option = vm.state.value.groups.flatMap { it.measures }.first { it.id == "measure-a" }
        assertTrue(option.inAnotherComparison)
        vm.toggleArm("measure-a")
        assertTrue(vm.state.value.arms.isEmpty())
    }

    @Test
    fun startCarriesTheExactSpec() {
        val engine = fake()
        val vm = model(engine)
        vm.toggleArm("measure-a")
        vm.toggleArm("measure-c")
        vm.setUnit(UNIT_BLOCK)
        vm.setBlockDays(4)
        vm.setWashoutHours(6)
        vm.setTargetBlocks(20)
        vm.setOutcomeRole(OutcomeRow.MOOD, ROLE_PRIMARY)
        vm.setOutcomeBetter(OutcomeRow.MOOD, BETTER_LOWER)
        vm.setOutcomeRole(OutcomeRow.SLEEP_QUALITY, ROLE_SECONDARY)
        vm.start()
        val call = engine.calls.last { it.first == "comparison.register" }
        val spec = call.second["spec"] as JsonObject
        assertEquals("""["measure-a","measure-c"]""", spec["arms"].toString())
        assertEquals("""{"type":"block","days":4}""", spec["unit"].toString())
        assertEquals(""""2030-01-03"""", spec["start"].toString())
        assertEquals(""""UTC"""", spec["tz"].toString())
        assertEquals("6", spec["washout_hours"].toString())
        assertEquals("20", spec["target_blocks"].toString())
        val outcomes = spec["outcomes"] as JsonArray
        assertEquals(2, outcomes.size)
        assertEquals(
            """{"kind":"mood_moment","field":"mood","better":"lower","role":"primary"}""",
            outcomes[0].toString(),
        )
        assertEquals(
            """{"kind":"sleep","field":"quality","better":"higher","role":"secondary"}""",
            outcomes[1].toString(),
        )
        assertEquals("c9", vm.state.value.startedId)
    }

    @Test
    fun anInvalidArgsErrorShowsNextToItsField() {
        val engine = EngineFake(
            mapOf(
                "measures.list" to ok(measures),
                "comparison.list" to ok("""{"comparisons":[]}"""),
                "comparison.propose_washout" to ok(washoutDefault),
                "comparison.register" to err(
                    "invalid_args",
                    "arms are two or three measures",
                    field = "arms",
                ),
            ),
        )
        val vm = model(engine)
        vm.toggleArm("measure-a")
        vm.toggleArm("measure-b")
        vm.setOutcomeRole(OutcomeRow.MOOD, ROLE_PRIMARY)
        vm.setOutcomeBetter(OutcomeRow.MOOD, BETTER_HIGHER)
        vm.start()
        val state = vm.state.value
        assertEquals("arms are two or three measures", state.fieldErrors["arms"])
        assertNull(state.startedId)
        assertFalse(state.starting)
    }

    @Test
    fun choosingAPrimaryClearsTheEarlierOne() {
        val vm = model(fake())
        vm.setOutcomeRole(OutcomeRow.MOOD, ROLE_PRIMARY)
        vm.setOutcomeRole(OutcomeRow.ENERGY, ROLE_PRIMARY)
        assertEquals(1, vm.state.value.primaryCount)
        assertEquals(ROLE_PRIMARY, vm.state.value.outcomes.first { it.row == OutcomeRow.ENERGY }.role)
        assertNull(vm.state.value.outcomes.first { it.row == OutcomeRow.MOOD }.role)
    }

    @Test
    fun moodWillNotStartWithoutADirection() {
        val vm = model(fake())
        vm.toggleArm("measure-a")
        vm.toggleArm("measure-b")
        vm.setOutcomeRole(OutcomeRow.MOOD, ROLE_PRIMARY)
        assertFalse(vm.state.value.canStart)
        assertEquals(listOf(OutcomeRow.MOOD), vm.state.value.missingBetter)
        vm.setOutcomeBetter(OutcomeRow.MOOD, BETTER_HIGHER)
        assertTrue(vm.state.value.canStart)
    }

    @Test
    fun washoutHoursAreClampedToTheAllowedRange() {
        val vm = model(fake())
        vm.setWashoutHours(99)
        assertEquals(MAX_WASHOUT_HOURS, vm.state.value.washoutHours)
        vm.setWashoutHours(-5)
        assertEquals(MIN_WASHOUT_HOURS, vm.state.value.washoutHours)
    }

    @Test
    fun targetBlocksAreClamped() {
        val vm = model(fake())
        vm.setTargetBlocks(2)
        assertEquals(MIN_TARGET_BLOCKS, vm.state.value.targetBlocks)
        vm.setTargetBlocks(99)
        assertEquals(MAX_TARGET_BLOCKS, vm.state.value.targetBlocks)
    }

    @Test
    fun aFailedMeasureListIsShown() {
        val engine = EngineFake(mapOf("measures.list" to err("internal", "boom")))
        val state = model(engine).state.value
        assertEquals("Measures aren't available: boom", state.loadError)
        assertFalse(state.canStart)
    }
}
