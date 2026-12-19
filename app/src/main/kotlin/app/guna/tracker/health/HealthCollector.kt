package app.guna.tracker.health

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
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
    /** Feature support before requesting a permission (W3-3). */
    fun supported(signal: Signal): Boolean = true
    fun backgroundSupported(): Boolean = true
    suspend fun changesToken(signal: Signal): String
    suspend fun read(signal: Signal, from: Instant, to: Instant): List<HcRecord>
    suspend fun changes(signal: Signal, token: String): ChangesPage
    /** Daily step totals from source aggregates for one origin; empty when unavailable. */
    suspend fun dailyStepTotals(
        origin: String?,
        from: Instant,
        to: Instant,
        zone: ZoneId,
    ): Map<LocalDate, Long> = emptyMap()
}

/** Where the changes tokens are kept, one per signal. */
interface TokenStore {
    fun get(signal: Signal): String?
    fun set(signal: Signal, token: String?)
}

/** Minimal local provenance: which source record wrote what interval (G-RULE-1). */
data class RecordProvenance(
    val id: String,
    val signal: Signal,
    val origin: String?,
    val start: Instant,
    val end: Instant,
)

/** Local, non-personal provenance store; persists only ids, package names and intervals. */
interface ProvenanceStore {
    fun records(signal: Signal): List<RecordProvenance>
    fun put(record: RecordProvenance)
    fun remove(signal: Signal, id: String)
    fun lastPriority(): List<String>
    fun setLastPriority(priority: List<String>)

    fun replaceSignal(signal: Signal, records: List<RecordProvenance>) {
        this.records(signal).forEach { remove(signal, it.id) }
        records.forEach { put(it) }
    }
}

class MemoryProvenanceStore : ProvenanceStore {
    private val map = mutableMapOf<Signal, MutableMap<String, RecordProvenance>>()
    private var priority: List<String> = emptyList()

    override fun records(signal: Signal): List<RecordProvenance> =
        map[signal].orEmpty().values.toList()

    override fun put(record: RecordProvenance) {
        map.getOrPut(record.signal) { mutableMapOf() }[record.id] = record
    }

    override fun remove(signal: Signal, id: String) {
        map[signal]?.remove(id)
    }

    override fun lastPriority(): List<String> = priority

    override fun setLastPriority(priority: List<String>) {
        this.priority = priority
    }
}

/** The interval a source record covers, for provenance and reconciliation. */
fun HcRecord.span(): Pair<Instant, Instant> = when (this) {
    is HcRecord.Sleep -> start to end
    is HcRecord.Exercise -> start to end
    is HcRecord.SexualActivity -> at to at
    is HcRecord.Steps -> start to end
    is HcRecord.HeartRate -> (samples.minOfOrNull { it.first } ?: modified) to
        (samples.maxOfOrNull { it.first } ?: modified)
    is HcRecord.Hrv -> at to at
    is HcRecord.SkinTemperature -> (deltas.minOfOrNull { it.first } ?: modified) to
        (deltas.maxOfOrNull { it.first } ?: modified)
    is HcRecord.Spo2 -> at to at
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
    private val provenance: ProvenanceStore = MemoryProvenanceStore(),
) {
    private val running = Mutex()

    /** One run. Returns each signal's [SignalStatus], for the heartbeat (issue #27). */
    suspend fun collect(): Map<Signal, String> = running.withLock {
        if (!syncEnabled()) return@withLock Signal.entries.associateWith { SignalStatus.NO_SOURCE }
        if (!source.available()) return@withLock Signal.entries.associateWith { SignalStatus.NO_SOURCE }
        val granted = attempt { source.granted() }
            ?: return@withLock Signal.entries.associateWith { SignalStatus.ERROR }
        // A changed source priority re-reads everything so the new order is reconciled.
        val priority = sourcePriority()
        if (priority != provenance.lastPriority()) {
            provenance.setLastPriority(priority)
            Signal.entries.forEach { tokens.set(it, null) }
        }
        Signal.entries.associateWith { signal ->
            if (signal !in granted) {
                // A later grant starts with a full read again.
                tokens.set(signal, null)
                SignalStatus.NO_PERMISSION
            } else if (!source.supported(signal)) {
                tokens.set(signal, null)
                SignalStatus.NO_SENSOR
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
        var touchedFrom: Instant? = null
        var touchedTo: Instant? = null
        fun touch(start: Instant, end: Instant) {
            touchedFrom = touchedFrom?.let { minOf(it, start) } ?: start
            touchedTo = touchedTo?.let { maxOf(it, end) } ?: end
        }
        while (token != null) {
            val page = source.changes(signal, token)
            if (page.expired) break
            for (change in page.changes) {
                when (change) {
                    is HcChange.Upsert -> {
                        val record = change.record
                        if (signal.draft) {
                            upsertDraft(signal, record)
                        } else {
                            val (start, end) = record.span()
                            touch(start, end)
                        }
                    }
                    is HcChange.Delete -> {
                        val old = provenance.records(signal).firstOrNull { it.id == change.id }
                        provenance.remove(signal, change.id)
                        retract(externalRef(signal, change.id), emptyList())
                        if (old != null) touch(old.start, old.end)
                    }
                }
            }
            tokens.set(signal, page.nextToken)
            if (!page.hasMore) {
                if (touchedFrom != null && touchedTo != null && !signal.draft) {
                    val now = clock()
                    if (signal == Signal.STEPS) {
                        // Steps totals come from daily aggregates; recompute the loaded window.
                        reconcile(signal, now.minus(FIRST_READ), now, now)
                    } else {
                        reconcile(signal, touchedFrom!!, touchedTo!!, now)
                    }
                }
                return
            }
            token = page.nextToken
        }
        // First run, or the token expired. The new token is taken before reading, so nothing slips between.
        val next = source.changesToken(signal)
        val now = clock()
        val from = now.minus(FIRST_READ)
        val read = source.read(signal, from, now)
        discover(read)
        if (signal.draft) {
            read.forEach { upsertDraft(signal, it) }
        } else {
            writeReconciled(signal, read, from, now, now)
        }
        tokens.set(signal, next)
    }

    private fun discover(records: List<HcRecord>) {
        val origins = records.mapNotNull { it.origin }.toSet()
        if (origins.isNotEmpty()) onOriginsDiscovered(origins)
    }

    private suspend fun reconcile(signal: Signal, from: Instant, to: Instant, now: Instant) {
        val read = source.read(signal, from, to)
        discover(read)
        writeReconciled(signal, read, from, to, now)
    }

    private fun overlaps(record: RecordProvenance, from: Instant, to: Instant): Boolean =
        !record.end.isBefore(from) && !record.start.isAfter(to)

    /** Writes the reconciled chosen records, retracting previously written ones no longer chosen. */
    private suspend fun writeChosen(
        signal: Signal,
        chosen: List<Pair<HcRecord, PassiveWrite>>,
        from: Instant,
        to: Instant,
    ) {
        val chosenIds = chosen.map { it.first.id }.toSet()
        val knownIds = provenance.records(signal).map { it.id }.toSet()
        for (old in provenance.records(signal)) {
            if (old.id !in chosenIds && overlaps(old, from, to)) {
                retract(externalRef(signal, old.id), emptyList())
                provenance.remove(signal, old.id)
            }
        }
        val byId = linkedMapOf<String, Pair<HcRecord, MutableList<PassiveWrite>>>()
        for ((record, write) in chosen) {
            byId.getOrPut(record.id) { record to mutableListOf() }.second.add(write)
        }
        for ((id, pair) in byId) {
            val (record, writes) = pair
            // A changed record may no longer cover a bucket it used to.
            if (id in knownIds) retract(externalRef(signal, id), writes.map { it.externalRef })
            for (write in writes) {
                val answer = engine.call("store.record_passive", write.args)
                if (answer is EngineResult.Err && answer.code !in BAD_RECORD) error(answer.message)
            }
            val (start, end) = record.span()
            provenance.put(RecordProvenance(id, signal, record.origin, start, end))
        }
    }

    /** Rank records by origin priority, then drop only writes colliding on the same window. */
    private fun reconcileWrites(
        signal: Signal,
        records: List<HcRecord>,
        priority: List<String>,
        zone: ZoneId,
    ): List<Pair<HcRecord, PassiveWrite>> {
        fun rank(origin: String?): Int {
            if (origin == null) return priority.size + 1
            val idx = priority.indexOf(origin)
            return if (idx >= 0) idx else priority.size
        }
        val seen = mutableSetOf<Pair<String, String>>()
        val out = mutableListOf<Pair<HcRecord, PassiveWrite>>()
        for (record in records.sortedBy { rank(it.origin) }) {
            for (write in passiveWrites(signal, record, zone)) {
                val occurred = write.args["occurred"] as? JsonObject
                val key = (occurred?.get("start") as? JsonPrimitive)?.content.orEmpty() to
                    (occurred?.get("end") as? JsonPrimitive)?.content.orEmpty()
                if (seen.add(key)) out += record to write
            }
        }
        return out
    }

    private suspend fun writeReconciled(
        signal: Signal,
        records: List<HcRecord>,
        from: Instant,
        to: Instant,
        now: Instant,
    ) {
        if (signal == Signal.STEPS && writeStepAggregates(signal, records, from, to, now)) return
        writeChosen(signal, reconcileWrites(signal, records, sourcePriority(), zone()), from, to)
    }

    /**
     * Daily steps come from Health Connect aggregates for one authoritative origin, never
     * summed with raw records. Days with no record stay absent (unknown, not zero).
     */
    private suspend fun writeStepAggregates(
        signal: Signal,
        records: List<HcRecord>,
        from: Instant,
        to: Instant,
        now: Instant,
    ): Boolean {
        val zone = zone()
        val origins = records.mapNotNull { it.origin }.toSet()
        val origin = sourcePriority().firstOrNull { it in origins } ?: origins.minOrNull()
        val totals = runCatching { source.dailyStepTotals(origin, from, to, zone) }
            .getOrDefault(emptyMap())
        if (totals.isEmpty()) return false
        val activeDays = records
            .filter { origin == null || it.origin == origin }
            .map { it.span().first.atZone(zone).toLocalDate() }
            .toSet()
        val chosen = totals.filterKeys { it in activeDays }
        val chosenIds = chosen.keys.map { "day:$it" }.toSet()
        for (old in provenance.records(signal)) {
            if (old.id !in chosenIds && overlaps(old, from, to)) {
                retract(externalRef(signal, old.id), emptyList())
                provenance.remove(signal, old.id)
            }
        }
        for ((day, total) in chosen) {
            val id = "day:$day"
            val ref = externalRef(signal, id)
            val start = day.atStartOfDay(zone).toInstant()
            val end = day.plusDays(1).atStartOfDay(zone).toInstant()
            val args = buildJsonObject {
                put("kind", signal.kind)
                put("payload", buildJsonObject { put("count", total) })
                put(
                    "occurred",
                    buildJsonObject {
                        put("start", start.toString())
                        put("end", end.toString())
                        put("tz", zone.id)
                    },
                )
                put("external_ref", ref)
                put("modified_at", now.toString())
                put("source", "passive")
                origin?.let { put("origin", it) }
            }
            val answer = engine.call("store.record_passive", args)
            if (answer is EngineResult.Err && answer.code !in BAD_RECORD) error(answer.message)
            provenance.put(RecordProvenance(id, signal, origin, start, end))
        }
        return true
    }

    private suspend fun upsertDraft(signal: Signal, record: HcRecord) {
        val writes = passiveWrites(signal, record, zone())
        for (write in writes) {
            val answer = engine.call("store.record_passive", write.args)
            if (answer is EngineResult.Err && answer.code !in BAD_RECORD) error(answer.message)
        }
        val (start, end) = record.span()
        provenance.put(RecordProvenance(record.id, signal, record.origin, start, end))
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

