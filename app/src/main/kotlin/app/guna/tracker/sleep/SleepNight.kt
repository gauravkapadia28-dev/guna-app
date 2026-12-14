package app.guna.tracker.sleep

import app.guna.tracker.engine.string
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The payload field that holds a sleep's wake bouts (ADR-009 section 3). */
const val WAKE_BOUTS_KEY = "wake_bouts"

/** The most bouts a sleep can hold (ADR-009 section 3). */
const val MAX_WAKE_BOUTS = 40

/** The phone's own source name in a bout's `from`. */
const val FROM_PHONE = "phone"

/**
 * One stretch awake inside a sleep; [from] is `phone`, `health_connect` or `manual`, or null
 * when the engine gave none (the phone's own bouts): unknown, not assumed (ADR-003).
 */
data class Bout(val start: Instant, val end: Instant, val from: String?) {
    fun toJson(): JsonObject = buildJsonObject {
        put("start", start.toString())
        put("end", end.toString())
        put("from", from)
    }
}

/** His entry, or the Health Connect record, as `sleep.night` gives it. */
data class SleepSource(
    val entryId: String,
    val start: Instant,
    val end: Instant,
    /** Null is unknown, never 0 (ADR-003). */
    val awakenings: Int?,
    val bouts: List<Bout>,
    val confirmed: Boolean,
)

/** What the phone's signals say about the night (ADR-009 section 2). */
data class PhoneNight(
    /** `bouts` or `no_phone_data`. */
    val status: String,
    val reason: String?,
    val bouts: List<Bout>,
    val awakenings: Int?,
    val unknownMinutes: Double?,
) {
    val hasBouts: Boolean get() = status == "bouts"
}

/** How two sources compare; nothing is averaged (ADR-009 section 4). */
data class Agreement(
    val pair: List<String>,
    val counts: List<Int?>,
    val wakeMinutes: List<Double?>,
    val overlapShare: Double?,
    val disagree: Boolean,
)

/** A `sleep.night` answer. */
data class SleepNight(
    val entry: SleepSource,
    val phone: PhoneNight,
    val healthConnect: SleepSource?,
    val agreement: List<Agreement>,
)

private fun instantOf(text: String?): Instant? = text?.let { runCatching { Instant.parse(it) }.getOrNull() }

private fun intOf(element: JsonElement?): Int? = (element as? JsonPrimitive)?.intOrNull

private fun doubleOf(element: JsonElement?): Double? = (element as? JsonPrimitive)?.doubleOrNull

/** The bouts of a `wake_bouts` list; a bout that can't be read is left out. */
fun parseBouts(element: JsonElement?): List<Bout> =
    (element as? JsonArray).orEmpty().mapNotNull { item ->
        val bout = item as? JsonObject ?: return@mapNotNull null
        val start = instantOf(bout.string("start")) ?: return@mapNotNull null
        val end = instantOf(bout.string("end")) ?: return@mapNotNull null
        Bout(start, end, bout.string("from"))
    }

private fun parseSource(element: JsonElement?): SleepSource? {
    val source = element as? JsonObject ?: return null
    return SleepSource(
        entryId = source.string("entry_id") ?: return null,
        start = instantOf(source.string("start")) ?: return null,
        end = instantOf(source.string("end")) ?: return null,
        awakenings = intOf(source["awakenings"]),
        bouts = parseBouts(source["wake_bouts"]),
        confirmed = (source["confirmed"] as? JsonPrimitive)?.booleanOrNull ?: false,
    )
}

private fun parsePhone(element: JsonElement?): PhoneNight? {
    val phone = element as? JsonObject ?: return null
    return PhoneNight(
        status = phone.string("status") ?: return null,
        reason = phone.string("reason"),
        // These came from the phone section, so their source is known.
        bouts = parseBouts(phone["bouts"]).map { it.copy(from = it.from ?: FROM_PHONE) },
        awakenings = intOf(phone["awakenings"]),
        unknownMinutes = doubleOf(phone["unknown_minutes"]),
    )
}

private fun parseAgreement(element: JsonElement): Agreement? {
    val item = element as? JsonObject ?: return null
    val pair = (item["pair"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
    if (pair == null || pair.size != 2) return null
    return Agreement(
        pair = pair,
        counts = (item["counts"] as? JsonArray).orEmpty().map { intOf(it) },
        wakeMinutes = (item["wake_minutes"] as? JsonArray).orEmpty().map { doubleOf(it) },
        overlapShare = doubleOf(item["overlap_share"]),
        disagree = (item["disagree"] as? JsonPrimitive)?.booleanOrNull ?: false,
    )
}

/** Reads a `sleep.night` result, or null if it doesn't have that shape. */
fun parseSleepNight(result: JsonElement): SleepNight? {
    val answer = result as? JsonObject ?: return null
    return SleepNight(
        entry = parseSource(answer["entry"]) ?: return null,
        phone = parsePhone(answer["phone"]) ?: return null,
        healthConnect = parseSource(answer["health_connect"]),
        agreement = (answer["agreement"] as? JsonArray).orEmpty().mapNotNull { parseAgreement(it) },
    )
}

/** What each source is called on the screen. */
fun sourceName(source: String): String = when (source) {
    "entry" -> "You"
    "phone" -> "Phone"
    "health_connect" -> "Watch"
    else -> source
}

/**
 * A plain note for a pair that disagrees, such as "Phone and you disagree on wake times";
 * null for a pair that agrees.
 */
fun disagreeNote(agreement: Agreement): String? {
    if (!agreement.disagree) return null
    val names = agreement.pair.map { sourceName(it) }
    // "You" reads best last.
    val ordered = names.filter { it != "You" } + names.filter { it == "You" }
    val second = if (ordered[1] == "You") "you" else ordered[1]
    return "${ordered[0]} and $second disagree on wake times"
}

/** Why there is no phone result, in plain words; null if there is one. */
fun phoneReasonText(phone: PhoneNight): String? {
    if (phone.hasBouts) return null
    return when (phone.reason) {
        "no_events" -> "No phone data: the phone was watched all night and showed no use. " +
            "That does not show you slept."
        "app_not_running" -> "No phone data: the app was not running during this sleep."
        "source_off" -> "No phone data: phone usage access was off."
        "no_data" -> "No phone data for this sleep."
        "not_logged" -> "No phone data: the phone did not record this time."
        else -> "No phone data"
    }
}

/** Why there is no watch record, in plain words. */
const val NO_WATCH_TEXT = "No watch record for this sleep"

private val dateTime: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val clock: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** `HH:mm` of [at] in [zone]. */
fun clockText(at: Instant, zone: ZoneId): String = clock.format(at.atZone(zone))

/** A sleep's interval, such as `2026-01-02 23:30 to 07:00`. */
fun describeInterval(start: Instant, end: Instant, zone: ZoneId): String {
    val from = start.atZone(zone)
    val to = end.atZone(zone)
    val until = if (from.toLocalDate() == to.toLocalDate()) clock else dateTime
    return "${dateTime.format(from)} to ${until.format(to)}"
}

/** Awakenings as text; null is "unknown", never 0. */
fun describeAwakenings(awakenings: Int?): String = awakenings?.toString() ?: "unknown"

/** One bout as `03:12 to 03:18`. */
fun describeBout(bout: Bout, zone: ZoneId): String =
    "${clockText(bout.start, zone)} to ${clockText(bout.end, zone)}"

/** Where a bout came from, as shown. */
fun fromName(from: String?): String = when (from) {
    null -> "source not given"
    "phone" -> "phone"
    "health_connect" -> "watch"
    "manual" -> "you"
    else -> from
}

/**
 * Moves [bout] inside [sleepStart]..[sleepEnd]. Null if nothing of it is left, that is, if its
 * start does not come before its end once clamped.
 */
fun clampBout(bout: Bout, sleepStart: Instant, sleepEnd: Instant): Bout? {
    val start = maxOf(bout.start, sleepStart)
    val end = minOf(bout.end, sleepEnd)
    return if (start < end) bout.copy(start = start, end = end) else null
}

/** What is wrong with [bouts], or null: too many, or two that overlap. They are sorted first. */
fun boutsProblem(bouts: List<Bout>): String? {
    if (bouts.size > MAX_WAKE_BOUTS) return "A sleep can hold at most $MAX_WAKE_BOUTS wake times"
    val sorted = bouts.sortedBy { it.start }
    for (i in 1 until sorted.size) {
        if (sorted[i].start < sorted[i - 1].end) return "Wake times can't overlap"
    }
    return null
}

/**
 * The `store.edit` arguments that write [bouts] as the sleep's wake bouts, each from the
 * phone (ADR-009 section 3). [payload] is the latest version's payload, so its other fields
 * are kept. The bouts are sorted by start.
 */
fun useWakeTimesArgs(entryId: String, payload: JsonObject, bouts: List<Bout>): JsonObject {
    val list = JsonArray(bouts.sortedBy { it.start }.map { it.copy(from = FROM_PHONE).toJson() })
    return buildJsonObject {
        put("entry_id", entryId)
        put(
            "changes",
            buildJsonObject {
                put("payload", JsonObject(payload + (WAKE_BOUTS_KEY to list)))
            },
        )
    }
}
