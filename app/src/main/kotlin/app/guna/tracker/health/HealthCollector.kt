package app.guna.tracker.health

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

sealed interface HcChange {
    data class Upsert(val record: HcRecord) : HcChange
    data class Delete(val id: String) : HcChange
}

data class ChangesPage(
    val changes: List<HcChange>,
    val nextToken: String,
    val hasMore: Boolean,
    val expired: Boolean,
)

/** Health Connect as the collector sees it. */
interface HealthSource {
    fun available(): Boolean
    suspend fun granted(): Set<Signal>
    suspend fun grantedBackgroundRead(): Boolean = true
    suspend fun changesToken(signal: Signal): String
    suspend fun read(signal: Signal, from: Instant, to: Instant): List<HcRecord>
    suspend fun changes(signal: Signal, token: String): ChangesPage
}

/** Where the changes tokens are kept, one per signal. */
interface TokenStore {
    fun get(signal: Signal): String?
    fun set(signal: Signal, token: String?)
}

private val FIRST_READ: Duration = Duration.ofDays(30)

/** Codes that mean this one record can never be stored, so retrying is useless. */
private val BAD_RECORD = setOf("invalid_args", "invalid_payload")

/**
 * Copies Health Connect into the engine: measurements as passive rows, events as drafts.
 * Each signal is read on its own, so one refusal or failure never stops the others.
 */
/**
 * Deduplicates overlapping passive aggregate records by [priority] package order.
 * Draft event signals (`SLEEP`, `EXERCISE`, `SEXUAL_ACTIVITY`) are NEVER deduplicated
 * so sleep sources stay side by side (ADR-009).
 */
fun applySourcePriority(
    signal: Signal,
    records: List<HcRecord>,
    priority: List<String>,
): List<HcRecord> {
    if (signal.draft || priority.isEmpty() || records.size <= 1) return records
    fun rank(origin: String?): Int {
        if (origin == null) return priority.size + 1
        val idx = priority.indexOf(origin)
        return if (idx >= 0) idx else priority.size
    }
    fun windowKey(r: HcRecord): Pair<Long, Long>? = when (r) {
        is HcRecord.Steps -> r.start.epochSecond to r.end.epochSecond
        is HcRecord.Hrv -> r.at.epochSecond to r.at.epochSecond
        is HcRecord.Spo2 -> r.at.epochSecond to r.at.epochSecond
        else -> null
    }
    val ranked = records.sortedBy { rank(it.origin) }
    val seen = mutableSetOf<Pair<Long, Long>>()
    return ranked.filter { record ->
        val key = windowKey(record) ?: return@filter true
        seen.add(key)
    }
}

class HealthCollector(
    private val source: HealthSource,
    private val engine: Engine,
    private val tokens: TokenStore,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
    private val syncEnabled: () -> Boolean = { true },
    private val sourcePriority: () -> List<String> = { emptyList() },
    private val onOriginsDiscovered: (Set<String>) -> Unit = {},
) {
    private val running = Mutex()

    /** One run. Returns each signal's [SignalStatus], for the heartbeat (issue #27). */
    suspend fun collect(): Map<Signal, String> = running.withLock {
        if (!syncEnabled()) return@withLock Signal.entries.associateWith { SignalStatus.NO_SOURCE }
        if (!source.available()) return@withLock Signal.entries.associateWith { SignalStatus.NO_SOURCE }
        val granted = attempt { source.granted() }
            ?: return@withLock Signal.entries.associateWith { SignalStatus.ERROR }
        Signal.entries.associateWith { signal ->
            if (signal !in granted) {
                // A later grant starts with a full read again.
                tokens.set(signal, null)
                SignalStatus.NO_PERMISSION
            } else {
                try {
                    sync(signal)
                    SignalStatus.OK
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    // For example a background run without the background permission.
                    SignalStatus.NO_PERMISSION
                } catch (e: Exception) {
                    SignalStatus.ERROR
                }
            }
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    // A token is saved only after its records are stored; storing them twice changes nothing.
    private suspend fun sync(signal: Signal) {
        var token = tokens.get(signal)
        while (token != null) {
            val page = source.changes(signal, token)
            if (page.expired) break
            for (change in page.changes) {
                when (change) {
                    is HcChange.Upsert -> upsert(signal, change.record, changed = true)
                    is HcChange.Delete -> retract(externalRef(signal, change.id), emptyList())
                }
            }
            tokens.set(signal, page.nextToken)
            if (!page.hasMore) return
            token = page.nextToken
        }
        // First run, or the token expired. The new token is taken before reading, so nothing slips between.
        val next = source.changesToken(signal)
        val now = clock()
        val read = source.read(signal, now.minus(FIRST_READ), now)
        val origins = read.mapNotNull { it.origin }.toSet()
        if (origins.isNotEmpty()) onOriginsDiscovered(origins)
        applySourcePriority(signal, read, sourcePriority()).forEach { upsert(signal, it, changed = false) }
        tokens.set(signal, next)
    }

    private suspend fun upsert(signal: Signal, record: HcRecord, changed: Boolean) {
        val writes = passiveWrites(signal, record, zone())
        // A changed record may no longer cover a bucket it used to.
        if (changed && (signal == Signal.HEART_RATE || signal == Signal.SKIN_TEMP)) {
            retract(externalRef(signal, record.id), writes.map { it.externalRef })
        }
        for (write in writes) {
            val answer = engine.call("store.record_passive", write.args)
            if (answer is EngineResult.Err && answer.code !in BAD_RECORD) error(answer.message)
        }
    }

    private suspend fun retract(ref: String, keep: List<String>) {
        val args: JsonObject = buildJsonObject {
            put("external_ref", ref)
            put("keep", JsonArray(keep.map { JsonPrimitive(it) }))
        }
        val answer = engine.call("store.retract_external", args)
        if (answer is EngineResult.Err) error(answer.message)
    }
}
