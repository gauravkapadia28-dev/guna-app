package app.guna.tracker.backup

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.parseLocalDate
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.crypto.AEADBadTagException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** How many of the newest backups are always kept. */
const val KEEP_NEWEST = 5

private val NAME = Regex("""guna-backup-(\d{8}T\d{9}Z)(-keep)?\.gunabak""")
private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS'Z'").withZone(ZoneOffset.UTC)

fun backupName(at: Instant, kept: Boolean = false): String =
    "guna-backup-${STAMP.format(at)}${if (kept) "-keep" else ""}.gunabak"

/** One backup in the folder. [kept] ones are never removed by the app. */
data class BackupFile(val name: String, val taken: Instant, val kept: Boolean)

/** The backups among [names], newest first. Other files are never listed, so never removed. */
fun backups(names: List<String>): List<BackupFile> = names.mapNotNull { name ->
    val match = NAME.matchEntire(name) ?: return@mapNotNull null
    val taken = runCatching { STAMP.parse(match.groupValues[1], Instant::from) }.getOrNull()
        ?: return@mapNotNull null
    BackupFile(name, taken, kept = match.groupValues[2].isNotEmpty())
}.sortedByDescending { it.taken }

/** The files to remove: all but the newest [KEEP_NEWEST] and those marked to keep. */
fun expired(names: List<String>): List<String> =
    backups(names).drop(KEEP_NEWEST).filterNot { it.kept }.map { it.name }

/** The folder he picked. All calls block and may throw. */
interface BackupFolder {
    fun names(): List<String>
    fun read(name: String): ByteArray
    fun write(name: String, bytes: ByteArray)
    fun delete(name: String)
    fun rename(from: String, to: String)
}

/** Where the master key is kept on this phone. */
interface KeyVault {
    fun load(): MasterKey?
    fun save(key: MasterKey)
}

/** What the launch-time backup remembers. */
interface LaunchRecord {
    /** Identifies the installed build that last had its database backed up. */
    var install: String?

    /** Why the last automatic backup failed, if it did. */
    var error: String?
}

class BackupException(message: String) : Exception(message)

/** A decrypted backup waiting for his yes, with what it holds. */
class Preview(
    val name: String,
    val entries: Int,
    val drafts: Int,
    val signals: Int,
    /** The latest entry that has a time. */
    val newestEntry: Instant?,
    /** The latest day among the meals saved without a time. */
    val newestDate: LocalDate? = null,
    internal val key: MasterKey,
)

sealed interface Opened {
    /** The key on this phone doesn't open this file; its passphrase is needed. */
    data object NeedsPassphrase : Opened
    data class Ready(val preview: Preview) : Opened
}

/**
 * Snapshots and restores (issue #35). Plain-text copies exist only in [staging], inside the
 * app's private storage, and only while one operation needs them.
 */
class BackupManager(
    private val engine: Engine,
    private val vault: KeyVault,
    private val folder: () -> BackupFolder?,
    private val staging: File,
    private val afterRestore: () -> Unit = {},
    private val clock: () -> Instant = Instant::now,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val random: SecureRandom = SecureRandom(),
) {
    private val running = Mutex()
    private val opened get() = File(staging, "restore.db")

    suspend fun hasKey(): Boolean = withContext(io) { vault.load() != null }

    suspend fun setPassphrase(passphrase: String) = withContext(io) {
        vault.save(BackupCrypto.newKey(passphrase, random))
    }

    suspend fun list(): List<BackupFile> = withContext(io) {
        folder()?.let { backups(it.names()) }.orEmpty()
    }

    suspend fun setKept(name: String, kept: Boolean) = running.withLock {
        withContext(io) {
            val stem = name.removeSuffix(".gunabak").removeSuffix("-keep")
            val target = if (kept) "$stem-keep.gunabak" else "$stem.gunabak"
            if (target != name) need().rename(name, target)
        }
    }

    /**
     * Writes a new snapshot and removes expired ones. [source] is the path of a database that
     * is not open yet; without it the open database is copied.
     */
    suspend fun backUp(source: String? = null): String = running.withLock { snapshot(source) }

    /**
     * The backup taken on the first launch of a new build, before the database is opened and so
     * before any migration. It never throws: a failure is noted and startup goes on.
     */
    suspend fun backUpBeforeUpdate(database: File, install: String, record: LaunchRecord) {
        if (record.install == install) return
        try {
            if (!database.exists()) {
                record.install = install
                return
            }
            // Not set up yet: nothing to do, and nothing to report.
            if (!hasKey() || withContext(io) { folder() } == null) return
            backUp(database.absolutePath)
            record.install = install
            record.error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            record.error = e.message ?: e.javaClass.simpleName
        }
    }

    /** Decrypts [name] and says what is in it. Nothing is replaced. */
    suspend fun open(name: String, passphrase: String? = null): Opened = running.withLock {
        val (plain, key) = withContext(io) {
            val blob = need().read(name)
            val salt = BackupCrypto.keySalt(blob)
            val stored = vault.load()?.takeIf { it.salt.contentEquals(salt) }
            val key = stored ?: passphrase?.let { BackupCrypto.derive(it, salt) }
                ?: return@withContext null
            try {
                BackupCrypto.decrypt(blob, key) to key
            } catch (e: AEADBadTagException) {
                throw BackupException("Wrong passphrase, or the file is damaged.")
            }
        } ?: return@withLock Opened.NeedsPassphrase
        withContext(io) {
            staging.mkdirs()
            opened.writeBytes(plain)
        }
        val found = try {
            call("backup.inspect", opened)
        } catch (e: BackupException) {
            discard()
            throw e
        }
        fun count(field: String) = (found[field] as? JsonPrimitive)?.intOrNull ?: 0
        Opened.Ready(
            Preview(
                name,
                entries = count("entries"),
                drafts = count("drafts"),
                signals = count("signals"),
                newestEntry = found.string("newest_entry")?.let(Instant::parse),
                newestDate = parseLocalDate(found.string("newest_date")),
                key = key,
            ),
        )
    }

    /** Throws away the decrypted copy of an opened backup. */
    fun discard() {
        opened.delete()
    }

    /**
     * Replaces the database with the opened backup. The current database is backed up first, and
     * if that fails nothing is replaced. Returns a note if the backup afterwards failed.
     */
    suspend fun restore(preview: Preview): String? = running.withLock {
        if (!opened.exists()) throw BackupException("Open the backup again.")
        // A new phone has no key yet: the passphrase he just gave becomes it.
        withContext(io) { if (vault.load() == null) vault.save(preview.key) }
        // Marked to keep: it may be the only copy of entries the restore replaces, so the
        // keep-newest rule must never remove it (hard rule 4: nothing silently deleted).
        snapshot(null, kept = true)
        try {
            call("backup.restore", opened)
        } finally {
            discard()
        }
        afterRestore()
        try {
            snapshot(null)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "The backup after restoring failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private suspend fun snapshot(source: String?, kept: Boolean = false): String {
        val (key, target) = withContext(io) {
            val key = vault.load() ?: throw BackupException("Set a backup passphrase first.")
            staging.mkdirs()
            key to need()
        }
        val copy = File(staging, "snapshot.db")
        try {
            call("backup.snapshot", copy, source)
            return withContext(io) {
                val name = backupName(clock(), kept)
                val blob = BackupCrypto.encrypt(copy.readBytes(), key, random)
                try {
                    target.write(name, blob)
                } catch (e: Exception) {
                    runCatching { target.delete(name) }
                    throw e
                }
                // The backup is written; failing to tidy old ones doesn't undo that.
                runCatching {
                    expired(target.names()).filter { it != name }.forEach(target::delete)
                }
                name
            }
        } finally {
            copy.delete()
        }
    }

    private fun need(): BackupFolder = folder() ?: throw IOException("Pick a backup folder first.")

    private suspend fun call(op: String, path: File, source: String? = null): JsonObject {
        val args = buildJsonObject {
            put("path", path.absolutePath)
            if (source != null) put("source", source)
        }
        return when (val answer = engine.call(op, args)) {
            is EngineResult.Err -> throw BackupException(answer.message)
            is EngineResult.Ok -> answer.result as? JsonObject
                ?: throw BackupException("The engine's answer could not be read")
        }
    }
}
