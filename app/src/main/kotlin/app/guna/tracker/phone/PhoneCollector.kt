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

/** How far screen sessions and each kind of day total have been stored. */
interface Watermark {
    var screen: Instant?

    /** The last local date whose total of this kind was written. */
    fun day(signal: PhoneSignal): LocalDate?
    fun setDay(signal: PhoneSignal, date: LocalDate)
}

private val DAY_TOTALS =
    listOf(PhoneSignal.APP_USE, PhoneSignal.MEDIA, PhoneSignal.CALENDAR, PhoneSignal.CALLS)

/** Makes the next run read again as far back as it can, for a restored (older) database. */
fun Watermark.rewind() {
    screen = null
    DAY_TOTALS.forEach { setDay(it, LocalDate.ofEpochDay(0)) }
}

/** Missed days are filled in this far back; Android keeps usage events for about this long. */
private const val BACKFILL_DAYS = 7L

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
 * nothing. Day totals cover each finished day since the last one written, at most
 * [BACKFILL_DAYS] back, oldest first; the first run starts at yesterday.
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
        val statuses = mutableMapOf<String, String>()
        // Screen sessions and unlocks share one read window, so it is taken before either runs.
        val from = watermark.screen ?: now.minus(FIRST_SCREEN_READ)
        statuses.apply {
            put(PhoneSignal.SCREEN.kind, status { screen(from, now, zone) })
            put(PhoneSignal.UNLOCK.kind, status { unlock(from, now, zone) })
            val usage = usageTotals(today, zone)
            put(PhoneSignal.APP_USE.kind, usage)
            put(PhoneSignal.MEDIA.kind, usage)
            put(PhoneSignal.BAROMETER.kind, status { barometer(now, zone) })
            put(PhoneSignal.CALENDAR.kind, status { calendar(today, now, zone) })
            put(PhoneSignal.CALLS.kind, status { calls(today, zone) })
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

    private suspend fun screen(from: Instant, now: Instant, zone: ZoneId): String {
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

    /**
     * Unlocks are the strongest phone sign of being awake (ADR-009 section 1). Each is written
     * as its own exact instant; the store dedupes by external ref, so a re-read is harmless.
     */
    private suspend fun unlock(from: Instant, now: Instant, zone: ZoneId): String {
        if (!source.unlocksSupported) return SignalStatus.NO_SOURCE
        val events = when (val read = source.usage(from, now)) {
            is PhoneRead.Off -> return read.status
            is PhoneRead.Data -> read.value
        }
        for (at in unlocks(events)) {
            write(
                PhoneSignal.UNLOCK,
                "phone:${PhoneSignal.UNLOCK.kind}:${at.toEpochMilli()}",
                Span(at, at),
                modified = at,
                zone,
                buildJsonObject {},
            )
        }
        return SignalStatus.OK
    }

    /** The finished days still to be written for this kind, oldest first. */
    private fun pending(signal: PhoneSignal, today: LocalDate): List<LocalDate> {
        // A mark after today can only come from a wrong clock; it must not stop the totals.
        val last = watermark.day(signal)?.takeIf { it <= today }
        val first = last?.plusDays(1) ?: today.minusDays(1)
        return generateSequence(maxOf(first, today.minusDays(BACKFILL_DAYS))) { it.plusDays(1) }
            .takeWhile { it < today }
            .toList()
    }

    /** App use and media come from the same events, so they share a status. */
    private suspend fun usageTotals(today: LocalDate, zone: ZoneId): String = status {
        val use = pending(PhoneSignal.APP_USE, today)
        val media = pending(PhoneSignal.MEDIA, today)
        // With nothing to write, yesterday is still read, for the heartbeat's status.
        val dates = (use + media).distinct().sorted().ifEmpty { listOf(today.minusDays(1)) }
        for (date in dates) {
            val day = Day.of(date, zone)
            val events = when (val read = source.usage(day.span.start.minus(LEAD), day.span.end)) {
                is PhoneRead.Off -> return@status read.status
                is PhoneRead.Data -> read.value
            }
            // No events: unknown, not zero. Nothing is written and the mark stays.
            val total = appUse(events, day, source::category) ?: continue
            if (date in use) {
                writeDay(
                    PhoneSignal.APP_USE, day, day.span.end, zone,
                    buildJsonObject {
                        put("total_minutes", total.totalMinutes)
                        put(
                            "by_category",
                            buildJsonObject { total.byCategory.forEach { (k, v) -> put(k, v) } },
                        )
                        put("covered_minutes", total.coveredMinutes)
                    },
                )
                watermark.setDay(PhoneSignal.APP_USE, date)
            }
            if (date in media) {
                writeDay(
                    PhoneSignal.MEDIA, day, day.span.end, zone,
                    buildJsonObject {
                        put("minutes", total.mediaMinutes)
                        put("covered_minutes", total.coveredMinutes)
                    },
                )
                watermark.setDay(PhoneSignal.MEDIA, date)
            }
        }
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

    // Today's total follows the calendar; once a day is over, one last write settles it.
    private suspend fun calendar(today: LocalDate, now: Instant, zone: ZoneId): String {
        for (date in pending(PhoneSignal.CALENDAR, today) + today) {
            val day = Day.of(date, zone)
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
            if (date < today) watermark.setDay(PhoneSignal.CALENDAR, date)
        }
        return SignalStatus.OK
    }

    private suspend fun calls(today: LocalDate, zone: ZoneId): String {
        val pending = pending(PhoneSignal.CALLS, today)
        for (date in pending.ifEmpty { listOf(today.minusDays(1)) }) {
            val day = Day.of(date, zone)
            val rows = when (val read = source.calls(day.span.start, day.span.end)) {
                is PhoneRead.Off -> return read.status
                is PhoneRead.Data -> read.value
            }
            if (date !in pending) continue
            val total = callTotal(rows, day)
            writeDay(
                PhoneSignal.CALLS, day, day.span.end, zone,
                buildJsonObject {
                    put("calls", total.calls)
                    put("minutes", total.minutes)
                    put("covered_minutes", day.minutes)
                },
            )
            watermark.setDay(PhoneSignal.CALLS, date)
        }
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
