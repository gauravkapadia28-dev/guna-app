package app.guna.tracker.intake

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.entry.Fixtures
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        private val mutable = MutableStateFlow(IntakeCapability(false, false))
        override val capability = mutable
        override var enabled: Boolean
            get() = mutable.value.enabled
            set(value) {
                mutable.value = mutable.value.copy(enabled = value)
            }
        override var optInAcknowledged: Boolean
            get() = mutable.value.optInAcknowledged
            set(value) {
                mutable.value = mutable.value.copy(optInAcknowledged = value)
            }
        var cleared = 0
        override fun clearTransient() {
            cleared++
        }
    }

    private val validated = Fixtures.ok(
        """
        {"db_id":"db-1","proposals":[
          {"temp_id":"m1","kind":"meal","payload":{"items":["dal"]},"event_status":"actual",
           "committable":true,"requires_local_confirmation":false,"ready_to_commit":true,
           "uncertain_fields":[],"missing_fields":[],"unresolved_refs":[],
           "spans":[{"start":0,"end":4,"text":"Lunc"}],
           "resolved_time":{"precision":"part_of_day","start":"2026-01-05T12:00:00Z",
                            "end":"2026-01-05T16:00:00Z","tz":"UTC"}},
          {"temp_id":"b1","kind":"belly","payload":{"level":3},"event_status":"actual",
           "committable":true,"requires_local_confirmation":false,"ready_to_commit":true,
           "uncertain_fields":[],"missing_fields":[],"unresolved_refs":[],
           "spans":[{"start":18,"end":22,"text":"walk"}],
           "resolved_time":{"precision":"part_of_day","start":"2026-01-05T12:00:00Z",
                            "end":"2026-01-05T16:00:00Z","tz":"UTC"}}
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

    @Test
    fun evidenceSliceUsesUnicodeCodePointsAndParsesReviewDetails() {
        val source = "😀 Cafe\u0301 at lunch: rice"
        val needle = "Cafe\u0301 at lunch: rice"
        val total = source.codePointCount(0, source.length)
        assertEquals(needle, evidenceSlice(source, 2, total))
        assertNull(evidenceSlice(source, 0, 999))
        assertNull(evidenceSlice(source, -1, 2))
        // A UTF-16 offset after the emoji does not yield the same evidence.
        assertTrue(evidenceSlice(source, 3, total) != needle)

        val parsed = parseIntakeValidation(
            Json.parseToJsonElement(
                """
                {"db_id":"db-9","proposals":[
                  {"temp_id":"m1","kind":"food","payload":{"items":["dal"]},"event_status":"completed",
                   "committable":true,"requires_local_confirmation":false,"ready_to_commit":true,
                   "uncertain_fields":[],"missing_fields":[],"unresolved_refs":[],
                   "spans":[{"start":2,"end":4,"text":"it"}],
                   "resolved_time":{"precision":"part_of_day","start":"2026-01-05T12:00:00Z",
                                    "end":"2026-01-05T16:00:00Z","tz":"UTC"}},
                  {"temp_id":"m2","kind":"food_after","payload":{"meal":"${'$'}temp:m1"},
                   "event_status":"completed","committable":true,
                   "requires_local_confirmation":false,"ready_to_commit":false,
                   "uncertain_fields":[],"missing_fields":[],"unresolved_refs":["meal"],
                   "spans":[{"start":0,"end":1,"text":"x"}],
                   "resolved_time":{"precision":"exact","start":"2026-01-05T12:00:00Z",
                                    "end":"2026-01-05T12:00:00Z","tz":"UTC"}},
                  {"temp_id":"m3","kind":"food","payload":{"items":["dal"]},"event_status":"completed",
                   "committable":true,"requires_local_confirmation":false,"ready_to_commit":false,
                   "uncertain_fields":[],"missing_fields":["portion"],"unresolved_refs":[],
                   "spans":[],"resolved_time":{"precision":"part_of_day","start":"2026-01-05T12:00:00Z",
                                              "end":"2026-01-05T16:00:00Z","tz":"UTC"}},
                  {"temp_id":"m4","kind":"food","payload":{"items":["dal"]},"event_status":"completed",
                   "committable":true,"requires_local_confirmation":false,"ready_to_commit":false,
                   "uncertain_fields":[],"missing_fields":[],"unresolved_refs":[],
                   "spans":[],"resolved_time":{"precision":"unresolved","date":"2026-01-05"}}
                ],"unassigned_fragments":[],"sensitive_hints":[]}
                """.trimIndent(),
            ),
        )!!
        assertEquals("db-9", parsed.dbId)
        val (m1, m2, m3, m4) = parsed.proposals
        assertTrue(m1.selectable)
        assertEquals(2, m1.spans.single().start)
        assertEquals(
            "2026-01-05T12:00:00Z to 2026-01-05T16:00:00Z (part of day, UTC)",
            describeResolvedTime(m1.resolvedTime!!),
        )
        assertTrue(m2.selectable)
        assertEquals(listOf("m1"), m2.dependencies)
        assertFalse(m3.selectable)
        assertFalse(m4.selectable)
        assertEquals("Needs a clearer time", describeResolvedTime(m4.resolvedTime!!))
    }

    @Test
    fun previewMatchesFakeTransportByteForByteAndLocalOnlyIsClear() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        val transport = FakeTransport()
        val model = IntakeViewModel(engine(), settings, transport)
        model.setText("Lunch was dal and walked")
        model.buildPreview()
        val preview = model.state.value.preview!!
        assertEquals(buildIntakePayload("Lunch was dal and walked", schemaJson), preview)
        assertEquals("Test helper (synthetic)", model.state.value.destination)
        model.send()
        assertEquals(preview, transport.sent.single())

        val local = IntakeViewModel(engine(), settings, NoIntakeTransport())
        local.setText("Lunch was dal")
        local.buildPreview()
        assertFalse(local.state.value.helperAvailable)
        assertTrue(local.state.value.message.orEmpty().contains("No helper is installed"))
    }

    @Test
    fun sharedSettingsDisableClearsComposerAndRejectsLateRepliesEvenAfterReenable() {
        val settings = FakeSettings()
        val settingsModel = IntakeSettingsViewModel(settings)
        val gate = CompletableDeferred<String>()
        val transport = FakeTransport(gate = gate)
        val fake = engine()
        val composer = IntakeViewModel(fake, settings, transport)
        settingsModel.requestEnable()
        assertFalse(settingsModel.state.value.enabled)
        settingsModel.acknowledge()
        assertTrue(composer.state.value.enabled)

        composer.setText("Lunch was dal and walked")
        composer.buildPreview()
        composer.send()
        assertTrue(composer.state.value.sending)
        assertEquals(1, transport.sent.size)

        settingsModel.disable()
        assertFalse(settingsModel.state.value.enabled)
        assertFalse(composer.state.value.enabled)
        assertTrue(composer.state.value.text.isEmpty())
        assertNull(composer.state.value.preview)
        assertFalse(composer.state.value.sending)
        assertTrue(settings.cleared >= 1)

        gate.complete("""{"title":"late"}""")
        dispatcher.scheduler.runCurrent()
        assertTrue(composer.state.value.proposals.isEmpty())
        assertTrue(fake.calls.none { it.first == "intake.validate" })

        // Re-enabling does not resurrect the stale reply or the cleared preview.
        settingsModel.requestEnable()
        dispatcher.scheduler.runCurrent()
        assertTrue(composer.state.value.enabled)
        assertTrue(composer.state.value.proposals.isEmpty())
        assertNull(composer.state.value.preview)
    }

    @Test
    fun commitUsesFrozenReviewedContextAndStaleReviewNeedsFreshReview() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        var now = Instant.parse("2030-01-05T23:55:00Z")
        var tz = "UTC"
        var rollover = 3
        val fake = engine()
        val model = IntakeViewModel(
            fake, settings, FakeTransport(),
            zone = { ZoneId.of(tz) }, clock = { now }, rolloverHour = { rollover },
            newActionId = { "act-1" },
        )
        model.setText("Lunch was dal and walked")
        model.buildPreview()
        model.send()
        val validateArgs = fake.calls.first { it.first == "intake.validate" }.second

        // Clock, zone and rollover change between review and commit; commit stays frozen.
        now = Instant.parse("2030-01-06T04:30:00Z")
        tz = "Asia/Kolkata"
        rollover = 4
        model.toggleSelected("m1")
        model.commitSelected()
        val commitArgs = fake.calls.last { it.first == "intake.commit" }.second
        assertEquals(validateArgs["now"], commitArgs["now"])
        assertEquals(validateArgs["tz"], commitArgs["tz"])
        assertEquals(validateArgs["rollover_hour"], commitArgs["rollover_hour"])
        assertEquals("db-1", commitArgs["reviewed_db_id"]?.jsonPrimitive?.content)

        // A restore (db_id change) rejects the stale review and requires fresh review.
        val stale = EngineFake(
            mapOf(
                "intake.schema" to Fixtures.ok(schemaJson),
                "intake.hints" to Fixtures.ok("""{"hints":[]}"""),
                "intake.validate" to validated,
                "intake.commit" to
                    """{"v":1,"id":"1","ok":false,"error":{"code":"intake_rejected",""" +
                    """"message":"the database changed","detail":{"code":"stale_review"}}}""",
            ),
        )
        val staleModel = IntakeViewModel(stale, settings, FakeTransport(), newActionId = { "act-2" })
        staleModel.setText("Lunch was dal and walked")
        staleModel.buildPreview()
        staleModel.send()
        staleModel.toggleSelected("m1")
        staleModel.commitSelected()
        assertTrue(staleModel.state.value.error.orEmpty().contains("Preview and review again"))
        assertTrue(staleModel.state.value.proposals.isEmpty())
        assertTrue(staleModel.state.value.selected.isEmpty())
        assertNull(staleModel.state.value.preview)
        assertEquals("Lunch was dal and walked", staleModel.state.value.text)
    }

    @Test
    fun previewRechecksAuthorityAfterSuspendAndInvalidSelectionsAreIgnored() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        val gate = CompletableDeferred<String>()
        val base = engine()
        val gated = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult =
                if (op == "intake.schema") {
                    EngineResult.Ok(Json.parseToJsonElement(gate.await()))
                } else {
                    base.call(op, args)
                }
        }
        val model = IntakeViewModel(gated, settings, FakeTransport())
        model.setText("Lunch was dal")
        model.buildPreview()
        model.disable()
        gate.complete(schemaJson)
        dispatcher.scheduler.runCurrent()
        assertNull(model.state.value.preview)
        assertTrue(base.calls.none { it.first == "intake.validate" || it.first == "intake.hints" })

        val invalid = EngineFake(
            mapOf(
                "intake.schema" to Fixtures.ok(schemaJson),
                "intake.hints" to Fixtures.ok("""{"hints":[]}"""),
                "intake.validate" to Fixtures.ok(
                    """{"proposals":[{"temp_id":"m1","kind":"food","payload":{"items":["dal"]},""" +
                        """"event_status":"completed","committable":true,""" +
                        """"requires_local_confirmation":false,"ready_to_commit":false,""" +
                        """"uncertain_fields":[],"missing_fields":["portion"],"unresolved_refs":[],""" +
                        """"spans":[],"resolved_time":{"precision":"part_of_day",""" +
                        """"start":"2026-01-05T12:00:00Z","end":"2026-01-05T16:00:00Z","tz":"UTC"}}],""" +
                        """"unassigned_fragments":[],"sensitive_hints":[]}""",
                ),
            ),
        )
        val review = IntakeViewModel(invalid, settings, FakeTransport())
        review.setText("Lunch was dal")
        review.buildPreview()
        review.send()
        review.toggleSelected("m1")
        assertTrue(review.state.value.selected.isEmpty())
    }

    @Test
    fun disableDuringAnAlreadyDispatchedCommitKeepsTheOutcomeVisible() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        val gate = CompletableDeferred<EngineResult>()
        val base = engine()
        val gated = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult =
                if (op == "intake.commit") gate.await() else base.call(op, args)
        }
        val model = IntakeViewModel(gated, settings, FakeTransport(), newActionId = { "act-1" })
        model.setText("Lunch was dal and walked")
        model.buildPreview()
        model.send()
        model.toggleSelected("m1")
        model.commitSelected()
        assertTrue(base.calls.none { it.first == "intake.commit" })
        model.disable()
        gate.complete(EngineResult.Ok(Json.parseToJsonElement("""{"count":1,"entry_ids":{"m1":"e1"}}""")))
        dispatcher.scheduler.runCurrent()
        assertEquals(1, model.state.value.committedCount)
        assertTrue(model.state.value.message.orEmpty().contains("already saved"))
        assertFalse(model.state.value.enabled)
        assertTrue(model.state.value.text.isEmpty())
    }

    @Test
    fun editDuringDelayedSchemaOrHintsRejectsStalePreviewWithoutWipingNewText() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        val schemaGate = CompletableDeferred<String>()
        val hintsGate = CompletableDeferred<String>()
        val base = engine()
        val gatedSchema = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult =
                when (op) {
                    "intake.schema" -> EngineResult.Ok(Json.parseToJsonElement(schemaGate.await()))
                    "intake.hints" -> EngineResult.Ok(Json.parseToJsonElement(hintsGate.await()))
                    else -> base.call(op, args)
                }
        }
        val model = IntakeViewModel(gatedSchema, settings, FakeTransport())
        model.setText("Old text A")
        model.buildPreview()
        // Edit to B while schema is suspended.
        model.setText("New text B")
        schemaGate.complete(schemaJson)
        hintsGate.complete("""{"hints":["medicine"]}""")
        dispatcher.scheduler.runCurrent()
        assertEquals("New text B", model.state.value.text)
        assertNull(model.state.value.preview)
        assertNull(model.state.value.previewSnapshot)
        assertTrue(model.state.value.sensitiveHints.isEmpty())

        // Delayed hints after editing A -> B also rejected.
        val hintsGate2 = CompletableDeferred<String>()
        val gatedHints = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult =
                if (op == "intake.hints") {
                    EngineResult.Ok(Json.parseToJsonElement(hintsGate2.await()))
                } else {
                    base.call(op, args)
                }
        }
        val model2 = IntakeViewModel(gatedHints, settings, FakeTransport())
        model2.setText("Meal A")
        model2.buildPreview()
        model2.setText("Meal B")
        hintsGate2.complete("""{"hints":["health"]}""")
        dispatcher.scheduler.runCurrent()
        assertEquals("Meal B", model2.state.value.text)
        assertNull(model2.state.value.preview)
        assertTrue(model2.state.value.sensitiveHints.isEmpty())
    }

    @Test
    fun editCancelAndSaveAsNoteInvalidateSendAndValidateAndBlockRepeatSend() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        val transportGate = CompletableDeferred<String>()
        val transport = FakeTransport(gate = transportGate)
        val validateGate = CompletableDeferred<EngineResult>()
        val base = engine("store.record" to Fixtures.ok("""{"entry_id":"n1","version":1}"""))
        val gated = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult =
                if (op == "intake.validate") validateGate.await() else base.call(op, args)
        }
        val model = IntakeViewModel(gated, settings, transport)
        model.setText("Text A")
        model.buildPreview()
        model.send()
        // Repeat send while waiting is ignored.
        model.send()
        assertEquals(1, transport.sent.size)

        // Edit to B before transport replies: stale reply is dropped and B stays intact.
        model.setText("Text B")
        transportGate.complete("""{"late":"reply"}""")
        dispatcher.scheduler.runCurrent()
        assertEquals("Text B", model.state.value.text)
        assertTrue(model.state.value.proposals.isEmpty())
        assertTrue(base.calls.none { it.first == "intake.validate" })

        // Delayed validate reply after cancelSend is dropped.
        val fastTransport = FakeTransport()
        val model2 = IntakeViewModel(gated, settings, fastTransport)
        model2.setText("Text C")
        model2.buildPreview()
        model2.send()
        model2.cancelSend()
        validateGate.complete(EngineResult.Ok(Json.parseToJsonElement(validated).jsonObject.getValue("result")))
        dispatcher.scheduler.runCurrent()
        assertTrue(model2.state.value.proposals.isEmpty())
        assertEquals("Text C", model2.state.value.text)

        // Repeat send during review is ignored.
        val reviewTransport = FakeTransport()
        val reviewModel = IntakeViewModel(engine(), settings, reviewTransport)
        reviewModel.setText("Lunch was dal")
        reviewModel.buildPreview()
        reviewModel.send()
        assertTrue(reviewModel.state.value.proposals.isNotEmpty())
        reviewModel.send()
        assertEquals(1, reviewTransport.sent.size)

        // Save as note cancels in-flight preview.
        val schemaGate = CompletableDeferred<String>()
        val noteBase = engine("store.record" to Fixtures.ok("""{"entry_id":"n2","version":1}"""))
        val noteGated = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult =
                if (op == "intake.schema") {
                    EngineResult.Ok(Json.parseToJsonElement(schemaGate.await()))
                } else {
                    noteBase.call(op, args)
                }
        }
        val noteModel = IntakeViewModel(noteGated, settings, FakeTransport())
        noteModel.setText("Save locally")
        noteModel.buildPreview()
        noteModel.saveAsNote()
        schemaGate.complete(schemaJson)
        dispatcher.scheduler.runCurrent()
        assertNull(noteModel.state.value.preview)
        assertTrue(noteModel.state.value.text.isEmpty())
    }

    @Test
    fun inlinePortionCorrectionSavesManuallyWithoutSecondModelCallAndFormatsLocalReview() {
        val settings = FakeSettings().apply { enabled = true; optInAcknowledged = true }
        val transport = FakeTransport()
        val fake = engine(
            "intake.validate" to Fixtures.ok(
                """
                {"db_id":"db-1","proposals":[
                  {"temp_id":"m1","kind":"food","payload":{"items":["dal"]},"event_status":"completed",
                   "committable":true,"requires_local_confirmation":false,"ready_to_commit":false,
                   "uncertain_fields":[],"missing_fields":["portion"],"unresolved_refs":[],
                   "spans":[{"start":0,"end":3,"text":"dal"}],
                   "resolved_time":{"precision":"part_of_day","start":"2026-01-05T06:30:00Z",
                                    "end":"2026-01-05T10:30:00Z","tz":"Asia/Kolkata"}},
                  {"temp_id":"a1","kind":"food_after","payload":{"meal":"${'$'}temp:m1","effects":["heavy"]},
                   "event_status":"completed","committable":true,
                   "requires_local_confirmation":false,"ready_to_commit":false,
                   "uncertain_fields":[],"missing_fields":[],"unresolved_refs":["meal"],
                   "spans":[],"resolved_time":{"precision":"part_of_day","start":"2026-01-05T06:30:00Z",
                                              "end":"2026-01-05T10:30:00Z","tz":"Asia/Kolkata"}},
                  {"temp_id":"med1","kind":"medicine","payload":{"taken":true},"event_status":"completed",
                   "committable":true,"requires_local_confirmation":true,"ready_to_commit":false,
                   "uncertain_fields":[],"missing_fields":[],"unresolved_refs":[],
                   "spans":[],"resolved_time":{"precision":"exact","start":"2026-01-05T06:30:00Z",
                                              "end":"2026-01-05T06:30:00Z","tz":"Asia/Kolkata"}}
                ],"unassigned_fragments":[],"sensitive_hints":[]}
                """.trimIndent(),
            ),
            "store.record" to Fixtures.ok("""{"entry_id":"meal-saved","version":1}"""),
        )
        val model = IntakeViewModel(fake, settings, transport)
        model.setText("dal at lunch")
        model.buildPreview()
        model.send()

        val (m1, a1, med1) = model.state.value.proposals
        // Human-readable local time (+05:30 -> 12:00 to 16:00) without UTC 'Z'.
        val localTime = describeResolvedTimeLocal(m1.resolvedTime!!)
        assertEquals("2026-01-05 12:00 to 16:00 (part of day)", localTime)
        assertFalse(localTime.contains("Z"))

        // Recognisable meal link instead of raw $temp:m1.
        val afterLines = describeProposalLines(a1, model.state.value.proposals)
        assertTrue(afterLines.any { it.startsWith("Meal: dal (2026-01-05 12:00 to 16:00") })
        assertTrue(afterLines.none { it.contains("\$temp:") })

        // Medicine stays manual-only even if portion override is attempted.
        model.setProposalPortion(med1.tempId, "usual")
        model.toggleSelected(med1.tempId)
        assertTrue(model.state.value.selected.isEmpty())

        // Picking missing portion makes m1 selectable with no second transport call.
        assertFalse(model.state.value.isSelectable(m1))
        model.setProposalPortion("m1", "usual")
        assertTrue(model.state.value.isSelectable(m1))
        model.toggleSelected("m1")
        model.toggleSelected("a1")
        model.commitSelected()

        assertEquals(1, transport.sent.size)
        val recorded = fake.calls.filter { it.first == "store.record" }
        assertEquals(2, recorded.size)
        assertEquals("food", recorded[0].second["kind"]?.jsonPrimitive?.content)
        assertEquals(
            "usual",
            (recorded[0].second["payload"] as JsonObject)["portion"]?.jsonPrimitive?.content,
        )
        assertEquals("food_after", recorded[1].second["kind"]?.jsonPrimitive?.content)
        assertEquals(
            "meal-saved",
            (recorded[1].second["payload"] as JsonObject)["meal"]?.jsonPrimitive?.content,
        )
        assertEquals(2, model.state.value.committedCount)
    }
}
