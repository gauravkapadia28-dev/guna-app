package app.guna.tracker.entry

import app.guna.tracker.engine.string
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** "How strongly now?": a rating of an earlier entry, only ever started by him (ADR-010 §1). */
const val EFFECT_CHECK_KIND = "effect_check"

/** The kinds an effect check can rate; the catalogue's `ref_kinds` of `exposure` says the same. */
val EXPOSURE_KINDS = setOf("substance", "measure_log", "food", "exercise", "medicine_dose")

/** How far back the add list looks for an exposure to rate. */
val EXPOSURE_WINDOW: Duration = Duration.ofHours(24)

/** The four words of a 0 to 3 rating, by value. */
val RATING_WORDS = listOf("Not at all", "A little", "Clearly", "Strongly")

private const val MEASURE_LOG_KIND = "measure_log"

/** What a new `effect_check` form starts with: the exposure it rates. */
fun aboutExposure(entryId: String) = FormInput(values = mapOf("exposure" to JsonPrimitive(entryId)))

/** True if [entry] can be rated: a live entry of one of [kinds]; a measure only once done. */
fun isExposure(entry: EntryVersion, kinds: Set<String> = EXPOSURE_KINDS): Boolean =
    !entry.retracted && entry.kind in kinds &&
        (entry.kind != MEASURE_LOG_KIND || entry.payload.string("status") == "done")

/** An exposure he can pick in the add list, with the words that name it. */
data class ExposureChoice(val entryId: String, val label: String)

/**
 * The exposures of [kinds] that happened in the 24 hours up to [now], newest first. Each is
 * named with its catalogue label from [labels] (kind id to label) when there is one.
 */
fun recentExposures(
    entries: List<EntryVersion>,
    now: Instant,
    labels: Map<String, String> = emptyMap(),
    kinds: Set<String> = EXPOSURE_KINDS,
): List<ExposureChoice> {
    val since = now.minus(EXPOSURE_WINDOW)
    return entries.filter { isExposure(it, kinds) && !it.occurred.start.isBefore(since) }
        .sortedByDescending { it.occurred.start }
        .map { ExposureChoice(it.entryId, describeExposure(labels[it.kind], it)) }
}

/** An exposure in a few words: its kind, what it was where known, and when. */
fun describeExposure(label: String?, entry: EntryVersion): String {
    val what = when (entry.kind) {
        "food" -> (entry.payload["items"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.content }.joinToString(", ")
        "substance" -> entry.payload.string("substance")?.let { humanise(it) }
        "measure_log" -> entry.payload.string("measure_id")
        "exercise" -> entry.payload.string("type")?.let { humanise(it) }
        else -> null
    }
    // The catalogue's label for a measure log reads "Measure done or skipped".
    val kind = if (entry.kind == MEASURE_LOG_KIND) "Measure" else label ?: humanise(entry.kind)
    val named = if (what.isNullOrBlank()) kind else "$kind: $what"
    return "$named (${describeOccurred(entry.occurred)})"
}

/** One effect check on an exposure's detail screen; a rating he did not give is null. */
data class EffectCheckRow(
    val entryId: String,
    /** Time since the exposure, or null when either time is too coarse to say. */
    val elapsed: Duration?,
    val mind: Int?,
    val body: Int?,
    val wearingOff: Boolean,
) {
    /** `After 1 h 20 min · Mind: Clearly · Body: A little · Wearing off`. */
    fun describe(): String {
        val parts = mutableListOf(elapsed?.let { "After ${formatElapsed(it)}" } ?: "Time since: not known")
        mind?.let { parts += "Mind: ${ratingWord(it)}" }
        body?.let { parts += "Body: ${ratingWord(it)}" }
        if (wearingOff) parts += "Wearing off"
        return parts.joinToString(" · ")
    }
}

/** The word for a 0 to 3 rating; anything else is shown as its number. */
fun ratingWord(value: Int): String = RATING_WORDS.getOrNull(value) ?: value.toString()

/** `20 min`, `1 h`, `1 h 20 min`. */
fun formatElapsed(elapsed: Duration): String {
    val minutes = elapsed.toMinutes()
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours == 0L -> "$rest min"
        rest == 0L -> "$hours h"
        else -> "$hours h $rest min"
    }
}

/**
 * Time from the exposure to the check, known only when both times are exact or within 30
 * minutes (ADR-010 §1); a coarser time, or a check before the exposure, gives null. Each time
 * counts from its start, as in the engine.
 */
fun elapsedBetween(exposure: Occurred, check: Occurred): Duration? {
    val from = pointOf(exposure) ?: return null
    val to = pointOf(check) ?: return null
    val elapsed = Duration.between(from, to)
    return if (elapsed.isNegative) null else elapsed
}

// Both times count from their start, as the engine's elapsed_minutes does (ADR-010 §1).
private fun pointOf(occurred: Occurred): Instant? = when (occurred.precision) {
    "exact", "within_30min" -> occurred.start
    else -> null
}

/**
 * The live effect checks among [checks] that rate [exposure], oldest first. A check whose
 * payload names no valid rating still shows, with that rating left out.
 */
fun checksOf(exposure: EntryVersion, checks: List<EntryVersion>): List<EffectCheckRow> =
    checks.filter { !it.retracted && it.kind == EFFECT_CHECK_KIND && exposureOf(it) == exposure.entryId }
        .sortedBy { it.occurred.start }
        .map {
            EffectCheckRow(
                entryId = it.entryId,
                elapsed = elapsedBetween(exposure.occurred, it.occurred),
                mind = rating(it.payload, "mind"),
                body = rating(it.payload, "body"),
                wearingOff = (it.payload["wearing_off"] as? JsonPrimitive)?.booleanOrNull == true,
            )
        }

private fun exposureOf(check: EntryVersion): String? = check.payload.string("exposure")

private fun rating(payload: JsonObject, name: String): Int? =
    (payload[name] as? JsonPrimitive)?.intOrNull?.takeIf { it in RATING_WORDS.indices }
