package app.guna.tracker.phone

import java.time.Instant

/** The phone signals, named after the entry kinds they feed (the names used in heartbeats). */
enum class PhoneSignal(val kind: String) {
    SCREEN("screen_session"),
    UNLOCK("unlock"),
    APP_USE("app_use_day"),
    MEDIA("media_minutes_day"),
    BAROMETER("barometer"),
    CALENDAR("calendar_day"),
    CALLS("calls_day"),
}

/** What a usage event says; SHUTDOWN and STARTUP are the phone's own. */
enum class UsageType {
    SCREEN_ON, SCREEN_OFF, UNLOCK, RESUMED, PAUSED, SERVICE_START, SERVICE_STOP, SHUTDOWN, STARTUP,
}

/** One usage event. [pkg] is only used on the phone to find a category; it is never stored. */
data class UsageEvent(
    val at: Instant,
    val type: UsageType,
    val pkg: String = "",
    val component: String = "",
)

/** A calendar instance reduced to times and flags. No title, place or attendee is ever read. */
data class CalendarInstance(
    val begin: Instant,
    val end: Instant,
    val allDay: Boolean,
    val free: Boolean,
)

/** A call reduced to when and how long. No number or name is ever read. */
data class CallRow(val at: Instant, val seconds: Long)

/** What reading one source gave: its data, or why it can't be read (a heartbeat status). */
sealed interface PhoneRead<out T> {
    data class Data<T>(val value: T) : PhoneRead<T>
    data class Off(val status: String) : PhoneRead<Nothing>
}

/** The phone as the collector sees it, free of Android types so the collector tests on the JVM. */
interface PhoneSource {
    /** False when this Android version has no unlock events (below API 28). */
    val unlocksSupported: Boolean get() = true

    fun usage(from: Instant, to: Instant): PhoneRead<List<UsageEvent>>
    fun category(pkg: String): String
    fun calendar(from: Instant, to: Instant): PhoneRead<List<CalendarInstance>>
    fun calls(from: Instant, to: Instant): PhoneRead<List<CallRow>>

    /** One barometer reading in hPa; null data when the sensor gave nothing in time. */
    suspend fun pressure(): PhoneRead<Double?>
}
