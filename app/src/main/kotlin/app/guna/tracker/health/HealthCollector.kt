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

    fun dirtyRange(signal: Signal): Pair<Instant, Instant>? = null
    fun setDirtyRange(signal: Signal, range: Pair<Instant, Instant>?) {}
    fun lastSyncedAt(signal: Signal): Instant? = null
    fun setLastSyncedAt(signal: Signal, at: Instant?) {}
    fun boundDatabaseId(): String? = null
    fun setBoundDatabaseId(id: String?) {}

    fun replaceSignal(signal: Signal, records: List<RecordProvenance>) {
        this.records(signal).forEach { remove(signal, it.id) }
        records.forEach { put(it) }
    }

    fun clearAll() {
        Signal.entries.forEach {
            replaceSignal(it, emptyList())
            setDirtyRange(it, null)
            setLastSyncedAt(it, null)
        }
        setLastPriority(emptyList())
        setBoundDatabaseId(null)
    }
}

class MemoryProvenanceStore : ProvenanceStore {
    private val map = mutableMapOf<Signal, MutableMap<String, RecordProvenance>>()
    private val dirty = mutableMapOf<Signal, Pair<Instant, Instant>>()
    private val synced = mutableMapOf<Signal, Instant>()
    private var dbId: String? = null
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

    override fun dirtyRange(signal: Signal): Pair<Instant, Instant>? = dirty[signal]

    override fun setDirtyRange(signal: Signal, range: Pair<Instant, Instant>?) {
        if (range == null) dirty.remove(signal) else dirty[signal] = range
    }

    override fun lastSyncedAt(signal: Signal): Instant? = synced[signal]

    override fun setLastSyncedAt(signal: Signal, at: Instant?) {
        if (at == null) synced.remove(signal) else synced[signal] = at
    }

    override fun boundDatabaseId(): String? = dbId

    override fun setBoundDatabaseId(id: String?) {
        dbId = id
    }

    override fun clearAll() {
        map.clear()
        dirty.clear()
        synced.clear()
        priority = emptyList()
        dbId = null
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
 *
 * Ranks overlapping passive writes by [priority] package order. Draft event signals
 * (`SLEEP`, `EXERCISE`, `SEXUAL_ACTIVITY`) are NEVER deduplicated so sleep sources stay side
 * by side (ADR-009). Half-open overlap handles partial step intervals when daily aggregates
 * are unavailable; point readings collide at the same instant.
 */
internal fun reconcilePassiveWrites(
    signal: Signal,
    records: List<HcRecord>,
    priority: List<String>,
    zone: ZoneId,
): List<Pair<HcRecord, PassiveWrite>> {
    if (signal.draft) {
        return records.flatMap { record -> passiveWrites(signal, record, zone).map { record to it } }
    }
    fun rank(origin: String?): Int {
        if (origin == null) return priority.size + 1
        val idx = priority.indexOf(origin)
        return if (idx >= 0) idx else priority.size
    }
    fun collides(a: Pair<Instant, Instant>, b: Pair<Instant, Instant>): Boolean {
        val aPoint = !a.second.isAfter(a.first)
        val bPoint = !b.second.isAfter(b.first)
        return when {
            aPoint && bPoint -> a.first == b.first
            aPoint -> !a.first.isBefore(b.first) && a.first.isBefore(b.second)
            bPoint -> !b.first.isBefore(a.first) && b.first.isBefore(a.second)
            else -> a.first.isBefore(b.second) && b.first.isBefore(a.second)
        }
    }
    val claimed = mutableListOf<Pair<Instant, Instant>>()
    val out = mutableListOf<Pair<HcRecord, PassiveWrite>>()
    for (record in records.sortedBy { rank(it.origin) }) {
        for (write in passiveWrites(signal, record, zone)) {
            val occurred = write.args["occurred"] as? JsonObject
            val start = (occurred?.get("start") as? JsonPrimitive)?.content
                ?.let { runCatching { Instant.parse(it) }.getOrNull() }
            val end = (occurred?.get("end") as? JsonPrimitive)?.content
                ?.let { runCatching { Instant.parse(it) }.getOrNull() }
            if (start == null || end == null) {
                out += record to write
                continue
            }
            val window = start to end
            if (claimed.none { collides(it, window) }) {
                claimed += window
                out += record to write
            }
        }
    }
    return out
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
        // Bind cached provenance and cursors to the active database instance (E3-1).
        val activeDbId = ((engine.call("engine.info") as? EngineResult.Ok)?.result as? JsonObject)
            ?.get("db_id")?.let { (it as? JsonPrimitive)?.content }
        if (activeDbId != null && activeDbId != provenance.boundDatabaseId()) {
            provenance.clearAll()
            Signal.entries.forEach { tokens.set(it, null) }
            provenance.setBoundDatabaseId(activeDbId)
        }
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
                provenance.setDirtyRange(signal, null)
                SignalStatus.NO_PERMISSION
            } else if (!source.supported(signal)) {
                tokens.set(signal, null)
                provenance.setDirtyRange(signal, null)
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

    // A token advances only after its writes, retractions and reconciliation succeed, and any
    // dirty interval is persisted before returning so an interruption retries cleanly (E3-1).
    private suspend fun sync(signal: Signal) {
        val now = clock()
        var token = tokens.get(signal)
        var dirty = provenance.dirtyRange(signal)
        var touchedFrom: Instant? = dirty?.first
        var touchedTo: Instant? = dirty?.second
        fun touch(start: Instant, end: Instant) {
            val nextFrom = touchedFrom?.let { minOf(it, start) } ?: start
            val nextTo = touchedTo?.let { maxOf(it, end) } ?: end
            touchedFrom = nextFrom
            touchedTo = nextTo
            dirty = nextFrom to nextTo
        }
        while (token != null) {
            val page = source.changes(signal, token)
            if (page.expired) break
            val draftUpserts = mutableListOf<HcRecord>()
            val deletions = mutableListOf<String>()
            for (change in page.changes) {
                when (change) {
                    is HcChange.Upsert -> {
                        val record = change.record
                        if (signal.draft) {
                            draftUpserts += record
                        } else {
                            val old = provenance.records(signal).firstOrNull { it.id == record.id }
                            if (old != null) touch(old.start, old.end)
                            val (start, end) = record.span()
                            touch(start, end)
                        }
                    }
                    is HcChange.Delete -> {
                        deletions += change.id
                        if (!signal.draft) {
                            val old = provenance.records(signal).firstOrNull { it.id == change.id }
                            if (signal == Signal.STEPS || old == null) {
                                // Raw STEPS deletes don't match "day:$day" provenance keys; an
                                // unknown id may also have shadowed another origin.
                                touch(now.minus(FIRST_READ), now)
                            } else {
                                touch(old.start, old.end)
                            }
                        }
                    }
                }
            }
            if (!signal.draft && dirty != null) {
                provenance.setDirtyRange(signal, dirty)
            }
            if (draftUpserts.isNotEmpty()) {
                discover(draftUpserts)
                draftUpserts.forEach { upsertDraft(signal, it) }
            }
            for (id in deletions) {
                retract(externalRef(signal, id), emptyList())
                provenance.remove(signal, id)
            }
            if (!page.hasMore) {
                if (touchedFrom != null && touchedTo != null && !signal.draft) {
                    if (signal == Signal.STEPS) {
                        // Steps totals come from daily aggregates; recompute the loaded window.
                        reconcile(signal, minOf(touchedFrom!!, now.minus(FIRST_READ)), maxOf(touchedTo!!, now), now)
                    } else {
                        reconcile(signal, touchedFrom!!, touchedTo!!, now)
                    }
                    provenance.setDirtyRange(signal, null)
                }
                tokens.set(signal, page.nextToken)
                provenance.setLastSyncedAt(signal, now)
                return
            }
            tokens.set(signal, page.nextToken)
            token = page.nextToken
        }
        // First run, or the token expired. The new token is taken before reading, so nothing slips between.
        val next = source.changesToken(signal)
        val from = now.minus(FIRST_READ)
        val read = source.read(signal, from, now)
        discover(read)
        if (signal.draft) {
            read.forEach { upsertDraft(signal, it) }
        } else {
            val fullFrom = touchedFrom?.let { minOf(it, from) } ?: from
            val fullTo = touchedTo?.let { maxOf(it, now) } ?: now
            writeReconciled(signal, read, fullFrom, fullTo, now)
            provenance.setDirtyRange(signal, null)
        }
        tokens.set(signal, next)
        provenance.setLastSyncedAt(signal, now)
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

    private suspend fun writeReconciled(
        signal: Signal,
        records: List<HcRecord>,
        from: Instant,
        to: Instant,
        now: Instant,
    ) {
        if (signal == Signal.STEPS && writeStepAggregates(signal, records, from, to, now)) return
        writeChosen(signal, reconcilePassiveWrites(signal, records, sourcePriority(), zone()), from, to)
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
        val totals = if (origin == null) {
            emptyMap()
        } else {
            runCatching { source.dailyStepTotals(origin, from, to, zone) }
                .getOrDefault(emptyMap())
        }
        if (totals.isEmpty()) return false
        val activeDays = records
            .filter { it.origin == origin }
            .flatMap { record ->
                val (recStart, recEnd) = record.span()
                val firstDay = recStart.atZone(zone).toLocalDate()
                val effectiveEnd = if (recEnd.isAfter(recStart)) recEnd.minusNanos(1) else recStart
                val lastDay = effectiveEnd.atZone(zone).toLocalDate()
                generateSequence(firstDay) { day -> if (day.isBefore(lastDay)) day.plusDays(1) else null }.toList()
            }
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
            val start = maxOf(day.atStartOfDay(zone).toInstant(), from)
            val end = minOf(day.plusDays(1).atStartOfDay(zone).toInstant(), to)
            if (!end.isAfter(start)) continue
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
                put("origin", origin)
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
