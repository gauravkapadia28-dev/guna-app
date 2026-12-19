package app.guna.tracker.intake

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IntakeViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val schemaJson: String by lazy {
        File("../engine/src/guna_engine/data/public_extraction_schema.json").readText()
    }

    private class FakeTransport(
        override val installed: Boolean = true,
        val gate: CompletableDeferred<String>? = null,
        val raw: String = """{"title":"Lunch"}""",
    ) : IntakeTransport {
        override val destination = "Test helper (synthetic)"
        val sent = mutableListOf<String>()
        override suspend fun send(payload: String): IntakeTransportResult {
            sent += payload
            return IntakeTransportResult.Ok(gate?.await() ?: raw)
        }
    }

    private class FakeSettings : IntakeSettings {
        override var enabled = false
        override var optInAcknowledged = false
        var cleared = 0
        override fun clearTransient() {
            cleared++
        }
    }

    private val validated = Fixtures.ok(
        """
        {"proposals":[
          {"temp_id":"m1","kind":"meal","payload":{"items":["dal"]},"event_status":"actual",
           "committable":true,"requires_local_confirmation":false,"ready_to_commit":true,
           "uncertain_fields":[],"missing_fields":[],"unresolved_refs":[]},
          {"temp_id":"b1","kind":"belly","payload":{"level":3},"event_status":"actual",
           "committable":true,"requires_local_confirmation":false,"ready_to_commit":true,
           "uncertain_fields":[],"missing_fields":[],"unresolved_refs":[]}
        ],"unassigned_fragments":[{"text":"and walked"}],"sensitive_hints":["medicine"]}
        """.trimIndent(),
    )
    private val committed = Fixtures.ok(
        """{"action_id":"act-1","entry_ids":{"m1":"e1"},"count":1,"replayed":false}""",
    )

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun engine(vararg extra: Pair<String, String>) = EngineFake(
        mapOf(
            "intake.schema" to Fixtures.ok(schemaJson),
            "intake.hints" to Fixtures.ok("""{"hints":["medicine"]}"""),
            "intake.validate" to validated,
            "intake.commit" to committed,
            *extra,
        ),
    )

    @Test
    fun offByDefaultAndFirstEnableNeedsExplicitOptIn() {
        val settings = FakeSettings()
        val transport = FakeTransport()
        val model = IntakeViewModel(engine(), settings, transport)
        assertFalse(model.state.value.enabled)
        assertTrue(model.state.value.helperAvailable)

        model.setText("note")
        model.send()
        assertTrue(model.state.value.error.orEmpty().contains("off"))
        assertTrue(transport.sent.isEmpty())

        model.requestEnable()
        assertTrue(model.state.value.showOptIn)
        assertFalse(model.state.value.enabled)
        assertFalse(settings.enabled)

        model.acknowledgeOptIn()
        assertTrue(model.state.value.enabled)
        assertFalse(model.state.value.showOptIn)
        assertTrue(settings.enabled)
    }

    @Test
    fun previewBuildsExactPayloadWithOnlyTextAndPublicSchema() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        val transport = FakeTransport()
        val fake = engine()
        val model = IntakeViewModel(fake, settings, transport)
        model.setText("Took 1 tablet of Med-A")

        model.buildPreview()
        val preview = model.state.value.preview
        assertNotNull(preview)
        assertTrue(preview!!.contains("\"schema_version\":1"))
        assertTrue(preview.contains("Took 1 tablet of Med-A"))
        assertTrue(preview.contains("\"public_schema\""))
        assertEquals(listOf("medicine"), model.state.value.sensitiveHints)
        assertEquals("Test helper (synthetic)", model.state.value.destination)
        assertTrue(transport.sent.isEmpty())
        assertFalse(preview.contains("entry_id"))
    }

    @Test
    fun reviewNeverAutoSelectsAndCommitUsesExplicitIdsWithOneActionId() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        val transport = FakeTransport()
        val fake = engine()
        val model = IntakeViewModel(fake, settings, transport, newActionId = { "act-1" })
        model.setText("Lunch was dal and walked")
        model.buildPreview()
        model.send()

        val state = model.state.value
        assertEquals(2, state.proposals.size)
        assertTrue(state.selected.isEmpty())
        assertEquals(listOf("and walked"), state.unassigned)
        assertEquals("act-1", state.actionId)
        assertTrue(transport.sent.single().contains("Lunch was dal and walked"))

        model.commitSelected()
        assertTrue(model.state.value.error.orEmpty().contains("Select at least"))
        assertTrue(fake.calls.none { it.first == "intake.commit" })

        model.toggleSelected("m1")
        model.toggleSelected("b1")
        model.toggleSelected("b1")
        assertEquals(setOf("m1"), model.state.value.selected)
        model.commitSelected()

        val commitArgs: JsonObject = fake.calls.last { it.first == "intake.commit" }.second
        assertEquals("act-1", commitArgs["action_id"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("m1"),
            commitArgs["selected_temp_ids"]?.jsonArray?.map { it.jsonPrimitive.content },
        )
        assertEquals(1, model.state.value.committedCount)
        assertTrue(model.state.value.proposals.isEmpty())
        assertTrue(model.state.value.text.isEmpty())
        assertEquals(1, settings.cleared)
    }

    @Test
    fun disableCancelsAndDiscardsALateResponse() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        val gate = CompletableDeferred<String>()
        val transport = FakeTransport(gate = gate)
        val fake = engine()
        val model = IntakeViewModel(fake, settings, transport)
        model.setText("Lunch was dal")
        model.buildPreview()
        model.send()
        assertTrue(model.state.value.sending)
        assertTrue(transport.sent.size == 1)

        model.disable()
        assertFalse(model.state.value.enabled)
        assertFalse(model.state.value.sending)
        assertTrue(model.state.value.text.isEmpty())
        assertTrue(model.state.value.preview == null)
        assertEquals(1, settings.cleared)
        gate.complete("""{"title":"late"}""")
        dispatcher.scheduler.runCurrent()
        assertTrue(model.state.value.proposals.isEmpty())
        assertTrue(model.state.value.error == null)
        assertTrue(fake.calls.none { it.first == "intake.validate" })
    }

    @Test
    fun saveAsNoteIsLocalAndNeedsNoHelper() {
        val settings = FakeSettings()
        val transport = FakeTransport()
        val fake = engine(
            "store.record" to Fixtures.ok("""{"entry_id":"n1","version":1}"""),
        )
        val model = IntakeViewModel(fake, settings, transport)
        model.setText("Plain local note")
        model.saveAsNote()

        val recordArgs = fake.calls.single { it.first == "store.record" }.second
        assertEquals("note", recordArgs["kind"]?.jsonPrimitive?.content)
        assertEquals(
            "Plain local note",
            (recordArgs["payload"] as JsonObject)["text"]?.jsonPrimitive?.content,
        )
        assertTrue(transport.sent.isEmpty())
        assertTrue(fake.calls.none { it.first.startsWith("intake.") })
        assertTrue(model.state.value.text.isEmpty())
        assertEquals("Saved as a local note.", model.state.value.message)
    }

    @Test
    fun withoutAHelperOnlyLocalNoteSavingIsAvailable() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        val fake = engine()
        val model = IntakeViewModel(fake, settings, NoIntakeTransport())
        assertFalse(model.state.value.helperAvailable)

        model.setText("Lunch was dal")
        model.buildPreview()
        assertNotNull(model.state.value.preview)
        assertTrue(model.state.value.message.orEmpty().contains("No helper is installed"))
        model.send()
        assertTrue(model.state.value.error.orEmpty().contains("No intake helper"))
        assertTrue(fake.calls.none { it.first == "intake.validate" })
    }
}
