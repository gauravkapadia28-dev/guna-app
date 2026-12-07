package app.guna.tracker.entry

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Local hours of each part of a day; a part that ends before it starts runs into the next day. */
enum class DayPart(val from: LocalTime, val to: LocalTime) {
    MORNING(LocalTime.of(5, 0), LocalTime.of(12, 0)),
    MIDDAY(LocalTime.of(12, 0), LocalTime.of(16, 0)),
    EVENING(LocalTime.of(16, 0), LocalTime.of(21, 0)),
    NIGHT(LocalTime.of(21, 0), LocalTime.of(5, 0)),
}

/** What the "when" control holds (hard rule 4: when it happened, with a precision). */
sealed interface WhenChoice {
    /** Editing only: leave the stored time as it is. */
    data object Unchanged : WhenChoice
    data object Now : WhenChoice
    data class Exact(val at: LocalDateTime) : WhenChoice
    data class Around(val at: LocalDateTime) : WhenChoice
    data class Part(val date: LocalDate, val part: DayPart) : WhenChoice
}

/** The `occurred` object of ADR-001: UTC instants, a precision and the IANA zone. */
data class Occurred(val start: Instant, val end: Instant, val precision: String, val tz: String) {
    fun toJson(): JsonObject = buildJsonObject {
        put("start", start.toString())
        put("end", end.toString())
        put("precision", precision)
        put("tz", tz)
    }
}

/** Turns [choice], read as local time in [zone], into an [Occurred]; null for Unchanged. */
fun occurred(choice: WhenChoice, zone: ZoneId, now: Instant): Occurred? {
    fun instant(at: LocalDateTime) = at.atZone(zone).toInstant()
    return when (choice) {
        WhenChoice.Unchanged -> null
        WhenChoice.Now -> now.truncatedTo(ChronoUnit.SECONDS)
            .let { Occurred(it, it, "exact", zone.id) }
        is WhenChoice.Exact -> instant(choice.at)
            .let { Occurred(it, it, "exact", zone.id) }
        is WhenChoice.Around -> instant(choice.at).let {
            Occurred(it.minusSeconds(15 * 60), it.plusSeconds(15 * 60), "within_30min", zone.id)
        }
        is WhenChoice.Part -> {
            val part = choice.part
            val endDate = if (part.to < part.from) choice.date.plusDays(1) else choice.date
            Occurred(
                instant(choice.date.atTime(part.from)),
                instant(endDate.atTime(part.to)),
                "part_of_day",
                zone.id,
            )
        }
    }
}

/** True if [choice] names a moment that hasn't begun yet. */
fun isInFuture(choice: WhenChoice, zone: ZoneId, now: Instant): Boolean = when (choice) {
    WhenChoice.Unchanged, WhenChoice.Now -> false
    is WhenChoice.Exact -> choice.at.atZone(zone).toInstant() > now
    is WhenChoice.Around -> choice.at.atZone(zone).toInstant() > now
    is WhenChoice.Part -> choice.date.atTime(choice.part.from).atZone(zone).toInstant() > now
}
