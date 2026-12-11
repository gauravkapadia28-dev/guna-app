package app.guna.tracker.claims

import app.guna.tracker.engine.EngineFake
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
class ClaimsViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun ok(result: String) = """{"v":1,"id":"1","ok":true,"result":$result}"""

    private fun claim(
        state: String,
        tier: String = "B",
        n: Int = 14,
        mapping: String = "ours",
    ) = """{"claim_id":"$state-1","state":"$state","tier":"$tier","n":$n,"estimate":null,""" +
        """"basis":null,"source":null,"mapping":"$mapping","text":"Synthetic rule $state"}"""

    private fun answer(vararg claims: String) = ok("""{"claims":[${claims.joinToString(",")}]}""")

    private fun engine(envelope: String) = EngineFake(mapOf("claims.list" to envelope))

    @Test
    fun groupsHoldingThenReversedThenOpen() {
        val model = ClaimsViewModel(
            engine(answer(claim("open"), claim("holding"), claim("reversed"))),
        ) { true }

        model.refresh()

        val shown = model.state.value as ClaimsState.Shown
        assertEquals(
            listOf("Holding for you so far", "Reversed for you", "Still open"),
            shown.groups.map { it.heading },
        )
    }

    @Test
    fun tierCountAndOurMappingLine() {
        val model = ClaimsViewModel(engine(answer(claim("holding", "B", 14, "ours")))) { true }

        model.refresh()

        val shown = model.state.value as ClaimsState.Shown
        assertEquals("Tier B · n = 14 · our mapping", claimDetail(shown.groups[0].claims[0]))
    }

    @Test
    fun classicalMappingLine() {
        val model = ClaimsViewModel(engine(answer(claim("holding", "B", 14, "classical")))) { true }

        model.refresh()

        val shown = model.state.value as ClaimsState.Shown
        assertEquals("Tier B · n = 14 · classical mapping", claimDetail(shown.groups[0].claims[0]))
    }

    @Test
    fun unknownStateLandsUnderOtherLast() {
        val model = ClaimsViewModel(engine(answer(claim("mystery"), claim("holding")))) { true }

        model.refresh()

        val shown = model.state.value as ClaimsState.Shown
        assertEquals(
            listOf("Holding for you so far", OTHER_HEADING),
            shown.groups.map { it.heading },
        )
    }

    @Test
    fun emptyListShowsTheEmptyState() {
        val model = ClaimsViewModel(engine(answer())) { true }

        model.refresh()

        assertEquals(ClaimsState.Empty, model.state.value)
        assertEquals("No claims yet. They appear after the monthly check.", NO_CLAIMS)
    }

    @Test
    fun anErrorShowsItsLine() {
        val error = """{"v":1,"id":"1","ok":false,"error":{"code":"internal","message":"boom"}}"""
        val model = ClaimsViewModel(engine(error)) { true }

        model.refresh()

        assertEquals(ClaimsState.Failed("Claims aren't available: boom"), model.state.value)
    }

    @Test
    fun asksNothingBeforeTheEngineIsReady() {
        val fake = engine(answer())

        ClaimsViewModel(fake) { false }.refresh()

        assertTrue(fake.calls.isEmpty())
    }

    @Test
    fun appStringsNeverCallAClaimProvenOrEstablished() {
        val model = ClaimsViewModel(
            engine(answer(claim("holding"), claim("open"), claim("mystery"))),
        ) { true }
        model.refresh()
        val shown = model.state.value as ClaimsState.Shown
        val strings = shown.groups.map { it.heading } +
            shown.groups.flatMap { g -> g.claims.map { claimDetail(it) } } +
            listOf(NO_CLAIMS, "Claims aren't available: x", "What the data says")
        for (text in strings) {
            assertFalse(text, text.contains("proven", ignoreCase = true))
            assertFalse(text, text.contains("established", ignoreCase = true))
        }
    }
}
