package app.guna.tracker.backup

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private class FolderFake : BackupFolder {
    val files = mutableMapOf<String, ByteArray>()
    var failWrites = false

    override fun names() = files.keys.toList()
    override fun read(name: String) = files.getValue(name)
    override fun write(name: String, bytes: ByteArray) {
        if (failWrites) throw IOException("folder is full")
        files[name] = bytes
    }
    override fun delete(name: String) {
        files.remove(name)
    }
    override fun rename(from: String, to: String) {
        files[to] = files.remove(from)!!
    }
}

private class VaultFake : KeyVault {
    var key: MasterKey? = null
    override fun load() = key
    override fun save(key: MasterKey) {
        this.key = key
    }
}

private class RecordFake : LaunchRecord {
    override var install: String? = null
    override var error: String? = null
}

/** Writes and reads the snapshot files as the engine would. */
private class SnapshotEngine : Engine {
    var data = "current"
    val calls = mutableListOf<String>()
    var source: String? = null

    override suspend fun call(op: String, args: JsonObject): EngineResult {
        calls += op
        val file = File(args.string("path")!!)
        val result = when (op) {
            "backup.snapshot" -> {
                source = args.string("source")
                file.writeText(data)
                "{}"
            }
            "backup.inspect" ->
                """{"entries":3,"drafts":1,"signals":2,"newest_entry":"2030-01-02T08:00:00.000000Z"}"""
            "backup.restore" -> {
                data = file.readText()
                "{}"
            }
            else -> error("unexpected $op")
        }
        return EngineResult.Ok(Json.parseToJsonElement(result))
    }
}

class BackupManagerTest {
    private val staging = Files.createTempDirectory("staging").toFile()
    private val folder = FolderFake()
    private val vault = VaultFake()
    private val engine = SnapshotEngine()
    private var tick = 0L
    private var rereads = 0
    private val manager = BackupManager(
        engine,
        vault,
        { folder },
        staging,
        afterRestore = { rereads++ },
        clock = { Instant.parse("2030-01-02T08:00:00Z").plusSeconds(tick++) },
        io = Dispatchers.Unconfined,
    )

    @After
    fun tearDown() {
        staging.deleteRecursively()
    }

    private fun name(second: Int, kept: Boolean = false) =
        "guna-backup-20300102T0800%02d000Z%s.gunabak".format(second, if (kept) "-keep" else "")

    @Test
    fun onlyTheNewestFiveAndTheMarkedOnesStay() {
        val names = listOf(name(1, kept = true), "notes.txt") + (2..8).map { name(it) }

        assertEquals(listOf(name(3), name(2)), expired(names))
        assertEquals(backupName(Instant.parse("2030-01-02T08:00:07Z")), name(7))
    }

    @Test
    fun aBackupIsEncryptedPrunedAndLeavesNoPlainCopy() = runBlocking {
        manager.setPassphrase("synthetic")
        folder.files["notes.txt"] = byteArrayOf(1)
        val first = manager.backUp()
        manager.setKept(first, true)

        repeat(7) { manager.backUp() }

        assertEquals(7, folder.files.size) // five newest, the marked one, the other file
        assertEquals(6, manager.list().size)
        assertTrue(manager.list().last().kept)
        val newest = folder.files.getValue(manager.list().first().name)
        assertEquals("current", BackupCrypto.decrypt(newest, vault.key!!).decodeToString())
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test
    fun noPassphraseNoBackup() {
        assertThrows(BackupException::class.java) { runBlocking { manager.backUp() } }
        assertTrue(folder.files.isEmpty())
    }

    @Test
    fun aRestoreBacksUpFirstAndAfterwards() = runBlocking {
        manager.setPassphrase("synthetic")
        engine.data = "old"
        val old = manager.backUp()
        engine.data = "new"

        val preview = (manager.open(old) as Opened.Ready).preview
        assertEquals(3, preview.entries)
        assertEquals(Instant.parse("2030-01-02T08:00:00Z"), preview.newestEntry)
        assertEquals("new", engine.data)
        assertNull(manager.restore(preview))

        assertEquals("old", engine.data)
        assertEquals(1, rereads)
        val held = manager.list().map {
            BackupCrypto.decrypt(folder.files.getValue(it.name), vault.key!!).decodeToString()
        }
        assertEquals(listOf("old", "new", "old"), held)
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test
    fun theBackupTakenBeforeARestoreIsNeverRotatedAway() = runBlocking {
        manager.setPassphrase("synthetic")
        engine.data = "old"
        val old = manager.backUp()
        engine.data = "only here"
        manager.restore((manager.open(old) as Opened.Ready).preview)
        repeat(KEEP_NEWEST + 2) { manager.backUp() }

        val before = manager.list().filter { it.kept }
        assertEquals(1, before.size)
        assertEquals(
            "only here",
            BackupCrypto.decrypt(folder.files.getValue(before.single().name), vault.key!!).decodeToString(),
        )
    }

    @Test
    fun anotherPhoneNeedsThePassphraseAndThenKeepsTheKey() = runBlocking {
        manager.setPassphrase("synthetic")
        val file = manager.backUp()
        vault.key = null

        assertEquals(Opened.NeedsPassphrase, manager.open(file))
        assertThrows(BackupException::class.java) { runBlocking { manager.open(file, "wrong") } }
        val preview = (manager.open(file, "synthetic") as Opened.Ready).preview
        manager.restore(preview)

        assertTrue(vault.key != null)
    }

    @Test
    fun nothingIsReplacedIfTheCurrentDataCannotBeBackedUp() = runBlocking {
        manager.setPassphrase("synthetic")
        val file = manager.backUp()
        val preview = (manager.open(file) as Opened.Ready).preview
        folder.failWrites = true

        assertThrows(IOException::class.java) { runBlocking { manager.restore(preview) } }

        assertTrue("backup.restore" !in engine.calls)
    }

    @Test
    fun aNewBuildBacksUpTheUnopenedDatabaseOnce() = runBlocking {
        val database = File(staging, "../${staging.name}-live.db").apply { writeText("x") }
        val record = RecordFake()
        try {
            manager.backUpBeforeUpdate(database, "1:100", record)
            assertTrue(folder.files.isEmpty()) // not set up yet
            assertNull(record.install)

            manager.setPassphrase("synthetic")
            folder.failWrites = true
            manager.backUpBeforeUpdate(database, "1:100", record)
            assertEquals("folder is full", record.error)
            assertNull(record.install)

            folder.failWrites = false
            manager.backUpBeforeUpdate(database, "1:100", record)
            manager.backUpBeforeUpdate(database, "1:100", record)

            assertEquals(1, folder.files.size)
            assertEquals(database.absolutePath, engine.source)
            assertEquals("1:100", record.install)
            assertNull(record.error)
        } finally {
            database.delete()
        }
    }
}
