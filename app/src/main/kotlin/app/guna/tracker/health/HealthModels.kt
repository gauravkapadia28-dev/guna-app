package app.guna.tracker.health

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The data types the collector reads, each on its own (ADR-003 section 2). */
enum class Signal(val kind: String, val draft: Boolean, val label: String, val why: String) {
    SLEEP("sleep", true, "Sleep", "A recorded sleep becomes a draft for you to confirm."),
    EXERCISE("exercise", true, "Exercise", "A recorded workout becomes a draft for you to confirm."),
    SEXUAL_ACTIVITY(
        "sexual_activity", true, "Sexual activity", "A record becomes a draft for you to confirm.",
    ),
    STEPS("steps", false, "Steps", "Step counts show how much you moved."),
    HEART_RATE("heart_rate", false, "Heart rate", "Kept as lowest, average and highest per 15 minutes."),
    HRV("hrv", false, "Heart rate variability", "A body signal for later estimates."),
    SKIN_TEMP("skin_temp_delta", false, "Skin temperature", "Change from your baseline, per 15 minutes."),
    SPO2("spo2", false, "Blood oxygen", "Each reading kept as a percentage."),
}

/** What a heartbeat says about one signal (ADR-003 section 3). */
object SignalStatus {
    const val OK = "ok"
    const val NO_PERMISSION = "no_permission"
    const val NO_SENSOR = "no_sensor"
    const val NO_SOURCE = "no_source"
    const val ERROR = "error"
}

/** Sleep stage kind retained from Health Connect, so light/deep/REM totals stay possible. */
enum class SleepStage(val label: String) {
    AWAKE("awake"),
    SLEEPING("asleep"),
    LIGHT("light"),
    DEEP("deep"),
    REM("rem"),
    UNKNOWN("unknown"),
}

/**
 * A stage of a sleep session: awake (true), asleep (false) or not saying (null), plus its
 * end boundary and finer stage kind when Health Connect supplied them.
 */
data class HcStage(
    val start: Instant,
    val awake: Boolean?,
    val end: Instant? = null,
    val stage: SleepStage = when (awake) {
        true -> SleepStage.AWAKE
        false -> SleepStage.SLEEPING
        null -> SleepStage.UNKNOWN
    },
)

/** Descriptive totals for one sleep window: covered, gaps, awake and optional stage minutes. */
data class SleepStageSummary(
    val coveredMinutes: Long,
    val gapMinutes: Long,
    val awakeMinutes: Long,
    val lightMinutes: Long,
    val deepMinutes: Long,
    val remMinutes: Long,
    val otherSleepMinutes: Long,
    val unknownMinutes: Long,
)

private fun stagePrecedence(stage: SleepStage): Int = when (stage) {
    SleepStage.AWAKE -> 5
    SleepStage.REM -> 4
    SleepStage.DEEP -> 3
    SleepStage.LIGHT -> 2
    SleepStage.SLEEPING -> 1
    SleepStage.UNKNOWN -> 0
}

/**
 * Totals from valid stage boundaries inside [start, end]. Stages with no end or an end not
 * after their start are ignored (unknown, never zero). Uses an exact boundary sweep-line so
 * nested stages (e.g. AWAKE inside LIGHT) are counted instead of dropped, overlaps count once
 * (highest precedence: AWAKE over asleep over UNKNOWN), and sub-minute spans accumulate before
 * rounding down to whole minutes (E3-2).
 */
fun sleepStageSummary(stages: List<HcStage>, start: Instant, end: Instant): SleepStageSummary {
    if (!end.isAfter(start)) {
        return SleepStageSummary(0, 0, 0, 0, 0, 0, 0, 0)
    }
    data class Span(val from: Instant, val to: Instant, val stage: SleepStage)
    val spans = stages.mapNotNull { stage ->
        val stageEnd = stage.end ?: return@mapNotNull null
        if (!stageEnd.isAfter(stage.start)) return@mapNotNull null
        val from = maxOf(stage.start, start)
        val to = minOf(stageEnd, end)
        if (!to.isAfter(from)) null else Span(from, to, stage.stage)
    }
    if (spans.isEmpty()) {
        val totalMin = java.time.Duration.between(start, end).toMinutes()
        return SleepStageSummary(0, totalMin, 0, 0, 0, 0, 0, 0)
    }
    val boundaries = sortedSetOf<Instant>().apply {
        add(start)
        add(end)
        spans.forEach {
            add(it.from)
            add(it.to)
        }
    }.toList()
    val totals = mutableMapOf<SleepStage, java.time.Duration>()
    var covered = java.time.Duration.ZERO
    for (i in 0 until boundaries.lastIndex) {
        val segFrom = boundaries[i]
        val segTo = boundaries[i + 1]
        if (!segTo.isAfter(segFrom)) continue
        val winning = spans
            .filter { !it.from.isAfter(segFrom) && !it.to.isBefore(segTo) }
            .maxByOrNull { stagePrecedence(it.stage) }
            ?: continue
        val duration = java.time.Duration.between(segFrom, segTo)
        totals[winning.stage] = (totals[winning.stage] ?: java.time.Duration.ZERO).plus(duration)
        covered = covered.plus(duration)
    }
    val total = java.time.Duration.between(start, end)
    val gap = total.minus(covered).let { if (it.isNegative) java.time.Duration.ZERO else it }
    return SleepStageSummary(
        coveredMinutes = covered.toMinutes(),
        gapMinutes = gap.toMinutes(),
        awakeMinutes = (totals[SleepStage.AWAKE] ?: java.time.Duration.ZERO).toMinutes(),
        lightMinutes = (totals[SleepStage.LIGHT] ?: java.time.Duration.ZERO).toMinutes(),
        deepMinutes = (totals[SleepStage.DEEP] ?: java.time.Duration.ZERO).toMinutes(),
        remMinutes = (totals[SleepStage.REM] ?: java.time.Duration.ZERO).toMinutes(),
        otherSleepMinutes = (totals[SleepStage.SLEEPING] ?: java.time.Duration.ZERO).toMinutes(),
        unknownMinutes = (totals[SleepStage.UNKNOWN] ?: java.time.Duration.ZERO).toMinutes(),
    )
}

enum class ExerciseType(val value: String) {
    WALK("walk"), RUN("run"), CYCLE("cycle"), YOGA("yoga"), STRENGTH("strength"), SPORT("sport"), OTHER("other"),
}

/** A Health Connect record reduced to what the app keeps. No Android types, so mapping tests on the JVM. */
sealed interface HcRecord {
    val id: String
    val modified: Instant
    val origin: String?

    data class Sleep(
        override val id: String,
        override val modified: Instant,
        val start: Instant,
        val end: Instant,
        val stages: List<HcStage> = emptyList(),
        override val origin: String? = null,
    ) : HcRecord

    data class Exercise(
        override val id: String,
        override val modified: Instant,
        val start: Instant,
        val end: Instant,
        val type: ExerciseType,
        override val origin: String? = null,
    ) : HcRecord

    data class SexualActivity(
        override val id: String,
        override val modified: Instant,
        val at: Instant,
        override val origin: String? = null,
    ) : HcRecord

    data class Steps(
        override val id: String,
        override val modified: Instant,
        val start: Instant,
        val end: Instant,
        val count: Long,
        override val origin: String? = null,
    ) : HcRecord

    data class HeartRate(
        override val id: String,
        override val modified: Instant,
        val samples: List<Pair<Instant, Long>>,
        override val origin: String? = null,
    ) : HcRecord

    data class Hrv(
        override val id: String,
        override val modified: Instant,
        val at: Instant,
        val rmssdMs: Double,
        override val origin: String? = null,
    ) : HcRecord

    data class SkinTemperature(
        override val id: String,
        override val modified: Instant,
        val deltas: List<Pair<Instant, Double>>,
        override val origin: String? = null,
    ) : HcRecord

    data class Spo2(
        override val id: String,
        override val modified: Instant,
        val at: Instant,
        val percent: Double,
        override val origin: String? = null,
    ) : HcRecord
}

/** The `external_ref` of a record (ADR-001 section 5). */
fun externalRef(signal: Signal, id: String): String = "hc:${signal.kind}:$id"

/** The arguments of one `store.record_passive` call. */
data class PassiveWrite(val externalRef: String, val args: JsonObject)

private const val BUCKET_SECONDS = 900L
private const val MAX_AWAKENINGS = 20
private const val MAX_WAKE_BOUTS = 40

/**
 * Awake spells with sleep on both sides, or null when the stages can't say: unknown, not zero
 * (ADR-003 section 3).
 */
fun awakenings(stages: List<HcStage>): Int? {
    val known = stages.sortedBy { it.start }.mapNotNull { it.awake }
    if (false !in known) return null
    val inside = known.subList(known.indexOf(false), known.lastIndexOf(false) + 1)
    return inside.zipWithNext().count { (before, after) -> !before && after }.coerceAtMost(MAX_AWAKENINGS)
}

/**
 * Awake runs with a sleep stage before and after, as (start, end) pairs, or null when the
 * stages can't say: unknown, not zero (ADR-003 section 3, ADR-009 section 3).
 *
 * Adjacent awake stages merge into one run, which ends at the next stage's start. Returns an
 * empty list when the stages are known and no run is inside; at most [MAX_WAKE_BOUTS] runs.
 */
fun wakeBouts(
    stages: List<HcStage>,
    within: Pair<Instant, Instant>? = null,
): List<Pair<Instant, Instant>>? {
    val known = stages.sortedBy { it.start }.filter { it.awake != null }
    val firstAsleep = known.indexOfFirst { it.awake == false }
    if (firstAsleep < 0) return null
    val inside = known.subList(firstAsleep, known.indexOfLast { it.awake == false } + 1)
    val bouts = mutableListOf<Pair<Instant, Instant>>()
    var i = 0
    while (i < inside.size) {
        if (inside[i].awake == true) {
            var last = i
            while (last + 1 < inside.size && inside[last + 1].awake == true) last++
            // Cap by the next asleep stage start so an overlapping awake end never runs into sleep.
            val nextStart = inside[last + 1].start
            val boutEnd = inside[last].end
                ?.takeIf { it.isAfter(inside[i].start) }
                ?.let { minOf(it, nextStart) }
                ?: nextStart
            bouts += inside[i].start to boutEnd
            i = last + 1
        } else {
            i++
        }
    }
    // Whole seconds, clipped to the record's own time, empty runs dropped: the store
    // refuses a bout outside the entry or one that doesn't end after it starts.
    return bouts
        .map { (a, b) -> a.truncatedTo(ChronoUnit.SECONDS) to b.truncatedTo(ChronoUnit.SECONDS) }
        .map { (a, b) ->
            if (within == null) {
                a to b
            } else {
                maxOf(a, within.first.truncatedTo(ChronoUnit.SECONDS)) to
                    minOf(b, within.second.truncatedTo(ChronoUnit.SECONDS))
            }
        }
        .filter { (a, b) -> a < b }
        .take(MAX_WAKE_BOUTS)
}

/** The writes one record turns into; [signal] must match the record's type. */
fun passiveWrites(signal: Signal, record: HcRecord, zone: ZoneId): List<PassiveWrite> {
    val ref = externalRef(signal, record.id)

    fun write(
        externalRef: String,
        start: Instant,
        end: Instant,
        payload: JsonObject,
        incomplete: Boolean = false,
    ) = PassiveWrite(
        externalRef,
        buildJsonObject {
            put("kind", signal.kind)
            put("payload", payload)
            put(
                "occurred",
                buildJsonObject {
                    put("start", start.toString())
                    put("end", end.toString())
                    put("tz", zone.id)
                },
            )
            put("external_ref", externalRef)
            put("modified_at", record.modified.toString())
            put("source", if (signal.draft) "draft" else "passive")
            record.origin?.let { put("origin", it) }
            if (incomplete) put("incomplete", true)
        },
    )

    fun <T> buckets(samples: List<Pair<Instant, T>>, payload: (List<T>) -> JsonObject) =
        samples.groupBy { Math.floorDiv(it.first.epochSecond, BUCKET_SECONDS) * BUCKET_SECONDS }
            .toSortedMap()
            .map { (from, inBucket) ->
                write(
                    "$ref:$from",
                    Instant.ofEpochSecond(from),
                    Instant.ofEpochSecond(from + BUCKET_SECONDS),
                    payload(inBucket.map { it.second }),
                )
            }

    return when (record) {
        is HcRecord.Sleep -> listOf(
            write(
                ref, record.start, record.end,
                buildJsonObject {
                    awakenings(record.stages)?.let { put("awakenings", it) }
                    wakeBouts(record.stages, record.start to record.end)?.let { bouts ->
                        put(
                            "wake_bouts",
                            buildJsonArray {
                                for ((start, end) in bouts) {
                                    add(
                                        buildJsonObject {
                                            put("start", start.toString())
                                            put("end", end.toString())
                                            put("from", "health_connect")
                                        },
                                    )
                                }
                            },
                        )
                    }
                },
            ),
        )
        is HcRecord.Exercise -> listOf(
            write(
                ref, record.start, record.end,
                buildJsonObject { put("type", record.type.value) },
                // Health Connect gives no effort: leave it incomplete and ask once on confirm.
                incomplete = true,
            ),
        )
        is HcRecord.SexualActivity -> listOf(write(ref, record.at, record.at, JsonObject(emptyMap())))
        is HcRecord.Steps -> listOf(
            write(ref, record.start, record.end, buildJsonObject { put("count", record.count) }),
        )
        is HcRecord.HeartRate -> buckets(record.samples) { bpm ->
            buildJsonObject {
                put("bpm_min", bpm.min())
                put("bpm_avg", Math.round(bpm.average()))
                put("bpm_max", bpm.max())
                put("samples", bpm.size)
            }
        }
        is HcRecord.Hrv -> listOf(
            write(ref, record.at, record.at, buildJsonObject { put("rmssd_ms", record.rmssdMs) }),
        )
        is HcRecord.SkinTemperature -> buckets(record.deltas) { deltas ->
            buildJsonObject { put("celsius", deltas.average()) }
        }
        is HcRecord.Spo2 -> listOf(
            write(ref, record.at, record.at, buildJsonObject { put("percent", record.percent) }),
        )
    }
}
