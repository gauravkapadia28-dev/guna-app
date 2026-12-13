package app.guna.tracker.health

import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** All records are fake and synthetic. */
class SamsungSkinTempTest {
    private val zone = ZoneId.of("UTC")
    private val start = Instant.parse("2026-01-02T01:00:00Z")
    private val end = Instant.parse("2026-01-02T01:10:00Z")
    private val modified = Instant.parse("2026-01-02T09:00:00Z")
    private val point = SkinPoint("u1", modified, listOf(SkinEntry(start, end, 33.4, 33.1, 33.8)))

    @Test
    fun aSeriesEntryBecomesOnePassiveRow() {
        val write = skinWrites(point, zone).single()

        assertEquals("sh:skin_temp:u1:${start.epochSecond}", write.externalRef)
        assertEquals(
            Json.parseToJsonElement(
                """{"kind":"skin_temp","payload":{"celsius":33.4,"celsius_min":33.1,"celsius_max":33.8},""" +
                    """"occurred":{"start":"2026-01-02T01:00:00Z","end":"2026-01-02T01:10:00Z","tz":"UTC"},""" +
                    """"external_ref":"sh:skin_temp:u1:${start.epochSecond}",""" +
                    """"modified_at":"2026-01-02T09:00:00Z","source":"passive"}""",
            ) as JsonObject,
            write.args,
        )
    }

    @Test
    fun theFirstRunReadsEveryPageAndLaterRunsReadChanges() = runTest {
        val source = FakeSkinSource(changed = listOf(SkinChange.Delete("u9")))
        source.points = listOf(point)
        val engine = engine()
        val watermark = Mark()

        assertEquals("ok", collector(source, engine, watermark).collect())
        assertEquals(listOf("store.record_passive"), engine.calls.map { it.first })
        assertEquals(end, watermark.at)

        assertEquals("ok", collector(source, engine, watermark).collect())
        val (op, args) = engine.calls.last()
        assertEquals("store.retract_external", op)
        assertEquals(JsonPrimitive("sh:skin_temp:u9"), args["external_ref"])
    }

    @Test
    fun aRefusedOrUnavailableSourceGivesItsStatusAndWritesNothing() = runTest {
        val engine = engine()
        val watermark = Mark().apply { at = start }

        val refused = FakeSkinSource(allowed = false)
        assertEquals("no_permission", collector(refused, engine, watermark).collect())
        assertNull(watermark.at)
        val missing = FakeSkinSource(present = false)
        assertEquals("no_source", collector(missing, engine, watermark).collect())
        val policy = FakeSkinSource(failure = SkinSourceException("no_permission"))
        assertEquals("no_permission", collector(policy, engine, watermark).collect())
        val broken = FakeSkinSource(failure = IllegalStateException("broken"))
        assertEquals("error", collector(broken, engine, watermark).collect())
        // Nothing reached the engine, so nothing Health Connect stored is touched.
        assertEquals(emptyList<String>(), engine.calls.map { it.first })
    }

    private fun collector(source: SkinTempSource, engine: EngineFake, watermark: SkinWatermark) =
        SkinTempCollector(source, engine, watermark, { zone }, { end })

    private fun engine() = EngineFake(
        mapOf(
            "store.record_passive" to Fixtures.ok("""{"status":"added","entry_id":"a1","version":1}"""),
            "store.retract_external" to Fixtures.ok("""{"retracted":1}"""),
        ),
    )

    private class Mark : SkinWatermark {
        override var at: Instant? = null
    }

    private class FakeSkinSource(
        private val present: Boolean = true,
        private val allowed: Boolean = true,
        private val failure: Exception? = null,
        private val changed: List<SkinChange> = emptyList(),
    ) : SkinTempSource {
        var points: List<SkinPoint> = emptyList()

        override fun available() = present

        override suspend fun granted(): Boolean {
            failure?.let { throw it }
            return allowed
        }

        // The points come on a second page, so paging is exercised.
        override suspend fun read(from: Instant, to: Instant, page: String?) =
            if (page == null) SkinPage<SkinPoint>(emptyList(), "p2") else SkinPage(points, null)

        override suspend fun changes(from: Instant, to: Instant, page: String?) = SkinPage(changed, null)
    }
}
