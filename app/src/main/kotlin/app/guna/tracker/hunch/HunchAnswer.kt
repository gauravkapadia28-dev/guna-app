package app.guna.tracker.hunch

import app.guna.tracker.engine.string
import app.guna.tracker.entry.EntryVersion
import java.time.LocalDate

/** The `target` of a hunch only he can judge. */
const val OTHER_SIGN = "other_sign"

/**
 * True if [hunch] is a live "something else" hunch whose check-by date is before [today]
 * (ADR-010 section 4). Nothing triggers this: it is read when he opens the hunch (hard rule 3).
 * A missing or unreadable date is unknown, so the question isn't offered.
 */
fun hunchAnswerDue(hunch: EntryVersion, today: LocalDate): Boolean {
    if (hunch.kind != HUNCH_KIND || hunch.retracted) return false
    if (hunch.payload.string("target") != OTHER_SIGN) return false
    val checkBy = hunch.payload.string("check_by")
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return false
    return today.isAfter(checkBy)
}
