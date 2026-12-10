package app.guna.tracker.debug

import java.io.File
import java.time.Instant

/** How many crash records are kept. */
const val KEPT_CRASHES = 3

private const val MAX_TRACE = 20_000

/**
 * Stack traces of uncaught exceptions, kept in the app's own files so one can be reported
 * without a cable. Nothing is sent anywhere (hard rule 1); he copies it himself.
 */
class CrashLog(
    private val folder: File,
    private val build: () -> String,
    private val clock: () -> Instant = Instant::now,
) {
    // Newest first.
    private val files = (0 until KEPT_CRASHES).map {
        File(folder, if (it == 0) "last.txt" else "earlier-$it.txt")
    }

    /** Writes [error], dropping the oldest record beyond [KEPT_CRASHES]. */
    fun record(error: Throwable) {
        folder.mkdirs()
        files.last().delete()
        for (i in files.lastIndex downTo 1) files[i - 1].renameTo(files[i])
        val installed = runCatching(build).getOrDefault("unknown")
        files.first().writeText(
            "Time: ${clock()}\nBuild: $installed\n\n${error.stackTraceToString().take(MAX_TRACE)}",
        )
    }

    /** The newest record, or null if there is none. */
    fun latest(): String? = runCatching { files.first().takeIf { it.exists() }?.readText() }.getOrNull()

    /** Removes every record. */
    fun clear() {
        files.forEach { it.delete() }
    }

    /** Records every uncaught exception, then hands it to whatever handled it before. */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // A failure to write must not hide the crash itself.
            runCatching { record(error) }
            previous?.uncaughtException(thread, error)
        }
    }
}
