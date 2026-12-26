package app.guna.tracker.health

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.entry.Fixtures
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Disk-backed Robolectric tests for single-file atomic health sync checkpoints (de06204 #1). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HealthSyncPersistenceTest {
    private val zone = ZoneId.of("UTC")
    private val t0 = Instant.parse("2026-01-02T01:00:00Z")
    private val t1 = Instant.parse("2026-01-02T02:00:00Z")

    @Test
    fun checkpointPersistsTokenDirtyRangeAndProvenanceAtomicallyAcrossFreshStoreInstances() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = PreferenceProvenanceStore(context)
        first.clearAll()

        val record = RecordProvenance("r1", Signal.HRV, "com.watch", t0, t1)
        first.commitCheckpoint(
            signal = Signal.HRV,
            token = "tok-page-1",
            dirtyRange = t0 to t1,
            lastSyncedAt = t1,
            updateLastSyncedAt = true,
            records = listOf(record),
        )

        // Fresh store instance simulating process restart after synchronous commit().
        val reopened = PreferenceProvenanceStore(context)
        assertEquals("tok-page-1", reopened.get(Signal.HRV))
        assertEquals(t0 to t1, reopened.dirtyRange(Signal.HRV))
        assertEquals(t1, reopened.lastSyncedAt(Signal.HRV))
        assertEquals(listOf(record), reopened.records(Signal.HRV))

        // PreferenceTokenStore reads the same unified prefs file.
        assertEquals("tok-page-1", PreferenceTokenStore(context).get(Signal.HRV))
    }

    @Test
    fun multiPageCrashBetweenPagesPreservesTokenAndDirtyRangeOnDisk() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = PreferenceProvenanceStore(context)
        store.clearAll()
        store.setBoundDatabaseId("db-1")
        store.set(Signal.HRV, "t0")

        val hrv1 = HcRecord.Hrv("r1", t1, t0, 50.0, origin = "com.watch")
        val hrv2 = HcRecord.Hrv("r2", t1, t1, 55.0, origin = "com.watch")
        val source = object : HealthSource {
            override fun available() = true
            override suspend fun granted() = setOf(Signal.HRV)
            override suspend fun changesToken(signal: Signal) = "t-init"
            override suspend fun read(signal: Signal, from: Instant, to: Instant) = listOf(hrv1, hrv2)
            override suspend fun changes(signal: Signal, token: String): ChangesPage = when (token) {
                "t0" -> ChangesPage(listOf(HcChange.Upsert(hrv1)), "t1", hasMore = true, expired = false)
                "t1" -> error("simulated process death on page 2")
                else -> ChangesPage(emptyList(), "t2", hasMore = false, expired = false)
            }
        }
        val engine = EngineFake(
            mapOf(
                "engine.info" to Fixtures.ok("""{"db_id":"db-1"}"""),
                "store.record_passive" to Fixtures.ok("""{"status":"added","entry_id":"e1","version":1,"retracted":false}"""),
                "store.retract_external" to Fixtures.ok("""{"retracted":0}"""),
            ),
        )
        val firstStatus = HealthCollector(
            source, engine, store, { zone }, { t1 }, provenance = store,
        ).collect()
        assertEquals("error", firstStatus[Signal.HRV])

        // Reopen fresh instance from disk: token and dirty range stayed paired.
        val afterRestart = PreferenceProvenanceStore(context)
        assertEquals("t1", afterRestart.get(Signal.HRV))
        assertEquals(t0 to t0, afterRestart.dirtyRange(Signal.HRV))

        // Recovery succeeds and clears dirty range together with final token.
        val recoverSource = object : HealthSource {
            override fun available() = true
            override suspend fun granted() = setOf(Signal.HRV)
            override suspend fun changesToken(signal: Signal) = "t-init"
            override suspend fun read(signal: Signal, from: Instant, to: Instant) = listOf(hrv1, hrv2)
            override suspend fun changes(signal: Signal, token: String): ChangesPage =
                ChangesPage(listOf(HcChange.Upsert(hrv2)), "t2", hasMore = false, expired = false)
        }
        val recovered = HealthCollector(
            recoverSource, engine, afterRestart, { zone }, { t1 }, provenance = afterRestart,
        ).collect()
        assertEquals("ok", recovered[Signal.HRV])

        val finalStore = PreferenceProvenanceStore(context)
        assertEquals("t2", finalStore.get(Signal.HRV))
        assertNull(finalStore.dirtyRange(Signal.HRV))
        val refs = engine.calls.filter { it.first == "store.record_passive" }
            .map { (it.second["external_ref"] as JsonPrimitive).content }
            .toSet()
        assertTrue(setOf("hc:hrv:r1", "hc:hrv:r2") == refs)
    }

    @Test
    fun legacyHealthConnectTokenIsReadOnceAndMigratedOnCommit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = PreferenceProvenanceStore(context)
        store.clearAll()
        context.getSharedPreferences(PreferenceTokenStore.LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(Signal.SLEEP.kind, "legacy-tok").commit()

        assertEquals("legacy-tok", store.get(Signal.SLEEP))
        store.commitCheckpoint(Signal.SLEEP, "new-tok", dirtyRange = null)
        assertEquals("new-tok", PreferenceProvenanceStore(context).get(Signal.SLEEP))
        assertNull(
            context.getSharedPreferences(PreferenceTokenStore.LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
                .getString(Signal.SLEEP.kind, null),
        )
    }
}
