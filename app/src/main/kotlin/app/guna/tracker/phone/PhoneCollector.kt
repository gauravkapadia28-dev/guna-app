package app.guna.tracker.phone

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.health.SignalStatus
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How far screen sessions have been stored. */
interface Watermark {
    var screen: Instant?
}

/** The first run looks this far back for screen sessions. */
private val FIRST_SCREEN_READ: Duration = Duration.ofDays(2)

/** Read before a day starts, so an app already in front at midnight is seen. */
private val LEAD: Duration = Duration.ofHours(12)

private const val BAROMETER_BUCKET_SECONDS = 900L

/** Codes that mean this one record can never be stored, so retrying is useless. */
private val BAD_RECORD = setOf("invalid_args", "invalid_payload")

/**
 * Copies phone signals into the engine as passive rows. Each signal is read on its own, so
 * one refusal or failure never stops the others, and a signal that can't be read writes
 * nothing. Day totals are for yesterday and are written once (the engine keeps the first).
 */
class PhoneCollector(
    private val source: PhoneSource,
    private val engine: Engine,
    private val watermark: Watermark,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
) {
    private val running = Mutex()

    /** One run. Returns each signal's status for the heartbeat, keyed by its kind. */
    suspend fun collect(): Map<String, String> = running.withLock {
        val now = clock()
        val zone = zone()
        val today = now.atZone(zone).toLocalDate()
        val yesterday = Day.of(today.minusDays(1), zone)
        val statuses = mutableMapOf<String, String>()
        statuses.apply {
            put(PhoneSignal.SCREEN.kind, status { screen(now, zone) })
            val usage = usageTotals(yesterday, zone)
            put(PhoneSignal.APP_USE.kind, usage)
            put(PhoneSignal.MEDIA.kind, usage)
            put(PhoneSignal.BAROMETER.kind, status { barometer(now, zone) })
            put(PhoneSignal.CALENDAR.kind, status { calendar(today, now, zone) })
            put(PhoneSignal.CALLS.kind, status { calls(yesterday, zone) })
        }
        statuses
    }

    private suspend fun status(block: suspend () -> String): String = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: SecurityException) {
        SignalStatus.NO_PERMISSION
    } catch (e: Exception) {
        SignalStatus.ERROR
    }

    private suspend fun screen(now: Instant, zone: ZoneId): String {
        val from = watermark.screen ?: now.minus(FIRST_SCREEN_READ)
        val events = when (val read = source.usage(from, now)) {
            is PhoneRead.Off -> return read.status
            is PhoneRead.Data -> read.value
        }
        val sessions = screenSessions(events)
        for (session in sessions.closed) {
            write(
                PhoneSignal.SCREEN,
                "phone:${PhoneSignal.SCREEN.kind}:${session.start.epochSecond}",
                session,
                modified = session.end,
                zone,
                buildJsonObject { put("seconds", Duration.between(session.start, session.end).seconds) },
            )
        }
        // Only after the writes. A session still running is read again from its start.
        val done = sessions.openSince ?: sessions.closed.lastOrNull()?.end
        if (done != null) watermark.screen = done
        return SignalStatus.OK
    }

    /** App use and media come from the same events, so they share a status. */
    private suspend fun usageTotals(day: Day, zone: ZoneId): String = status {
        val events = when (val read = source.usage(day.span.start.minus(LEAD), day.span.end)) {
            is PhoneRead.Off -> return@status read.status
            is PhoneRead.Data -> read.value
        }
        val use = appUse(events, day, source::category) ?: return@status SignalStatus.OK
        writeDay(
            PhoneSignal.APP_USE, day, day.span.end, zone,
            buildJsonObject {
                put("total_minutes", use.totalMinutes)
                put("by_category", buildJsonObject { use.byCategory.forEach { (k, v) -> put(k, v) } })
                put("covered_minutes", use.coveredMinutes)
            },
        )
        writeDay(
            PhoneSignal.MEDIA, day, day.span.end, zone,
            buildJsonObject {
                put("minutes", use.mediaMinutes)
                put("covered_minutes", use.coveredMinutes)
            },
        )
        SignalStatus.OK
    }

    private suspend fun barometer(now: Instant, zone: ZoneId): String {
        val hpa = when (val read = source.pressure()) {
            is PhoneRead.Off -> return read.status
            is PhoneRead.Data -> read.value ?: return SignalStatus.OK
        }
        val bucket = Math.floorDiv(now.epochSecond, BAROMETER_BUCKET_SECONDS)
        write(
            PhoneSignal.BAROMETER,
            "phone:${PhoneSignal.BAROMETER.kind}:$bucket",
            Span(now, now),
            modified = Instant.ofEpochSecond(bucket * BAROMETER_BUCKET_SECONDS),
            zone,
            buildJsonObject { put("hpa", hpa) },
        )
        return SignalStatus.OK
    }

    // Today's total follows the calendar; once the day is over, one last write settles it.
    private suspend fun calendar(today: LocalDate, now: Instant, zone: ZoneId): String {
        for (day in listOf(Day.of(today.minusDays(1), zone), Day.of(today, zone))) {
            val instances = when (val read = source.calendar(day.span.start, day.span.end)) {
                is PhoneRead.Off -> return read.status
                is PhoneRead.Data -> read.value
            }
            val total = calendarTotal(instances, day)
            writeDay(
                PhoneSignal.CALENDAR, day, minOf(now, day.span.end), zone,
                buildJsonObject {
                    put("events", total.events)
                    put("busy_minutes", total.busyMinutes)
                    put("covered_minutes", day.minutes)
                },
            )
        }
        return SignalStatus.OK
    }

    private suspend fun calls(day: Day, zone: ZoneId): String {
        val rows = when (val read = source.calls(day.span.start, day.span.end)) {
            is PhoneRead.Off -> return read.status
            is PhoneRead.Data -> read.value
        }
        val total = callTotal(rows, day)
        writeDay(
            PhoneSignal.CALLS, day, day.span.end, zone,
            buildJsonObject {
                put("calls", total.calls)
                put("minutes", total.minutes)
                put("covered_minutes", day.minutes)
            },
        )
        return SignalStatus.OK
    }

    private suspend fun writeDay(
        signal: PhoneSignal,
        day: Day,
        modified: Instant,
        zone: ZoneId,
        payload: JsonObject,
    ) = write(signal, "phone:${signal.kind}:${day.date}", day.span, modified, zone, payload)

    private suspend fun write(
        signal: PhoneSignal,
        ref: String,
        span: Span,
        modified: Instant,
        zone: ZoneId,
        payload: JsonObject,
    ) {
        val args = buildJsonObject {
            put("kind", signal.kind)
            put("payload", payload)
            put(
                "occurred",
                buildJsonObject {
                    put("start", span.start.toString())
                    put("end", span.end.toString())
                    put("tz", zone.id)
                },
            )
            put("external_ref", ref)
            put("modified_at", modified.toString())
        }
        val answer = engine.call("store.record_passive", args)
        if (answer is EngineResult.Err && answer.code !in BAD_RECORD) error(answer.message)
    }
}
