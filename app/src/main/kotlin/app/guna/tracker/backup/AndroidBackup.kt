package app.guna.tracker.backup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val PREFERENCES = "backup"
private const val WRAP_ALIAS = "guna-backup-wrap"
private const val KEYSTORE = "AndroidKeyStore"

/** The folder, the wrapped key and the launch record, in app preferences. */
class BackupPreferences(private val context: Context) : KeyVault, LaunchRecord {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /** The picked folder, kept readable across restarts. */
    var folderUri: Uri?
        get() = preferences.getString("folder", null)?.let(Uri::parse)
        set(value) {
            if (value != null) {
                context.contentResolver.takePersistableUriPermission(
                    value,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            preferences.edit().putString("folder", value?.toString()).apply()
        }

    fun folder(): BackupFolder? = folderUri?.let { SafFolder(context.contentResolver, it) }

    override var install: String?
        get() = preferences.getString("install", null)
        set(value) {
            preferences.edit().putString("install", value).apply()
        }

    override var error: String?
        get() = preferences.getString("error", null)
        set(value) {
            preferences.edit().putString("error", value).apply()
        }

    var schedule: BackupSchedule
        get() = BackupSchedule.fromKey(preferences.getString("schedule", null))
        set(value) {
            preferences.edit().putString("schedule", value.key).apply()
        }

    // A key that can't be unwrapped (a lost Keystore entry) reads as no key.
    override fun load(): MasterKey? = runCatching {
        fun bytes(name: String) = Base64.decode(preferences.getString(name, null)!!, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, bytes("key_iv")))
        MasterKey(bytes("key_salt"), cipher.doFinal(bytes("key_wrapped")))
    }.getOrNull()

    override fun save(key: MasterKey) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        val wrapped = cipher.doFinal(key.key)
        fun text(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
        preferences.edit()
            .putString("key_salt", text(key.salt))
            .putString("key_iv", text(cipher.iv))
            .putString("key_wrapped", text(wrapped))
            .apply()
    }

    /** The Keystore key that wraps the master key; it never leaves the Keystore. */
    private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(WRAP_ALIAS, purposes)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }
}

/** A folder picked with `ACTION_OPEN_DOCUMENT_TREE`. */
class SafFolder(private val resolver: ContentResolver, private val tree: Uri) : BackupFolder {
    private fun children(): Map<String, Uri> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        val cursor = resolver.query(query, columns, null, null, null)
            ?: throw IOException("The folder could not be read")
        return cursor.use {
            buildMap {
                while (it.moveToNext()) {
                    val name = it.getString(1) ?: continue
                    put(name, DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)))
                }
            }
        }
    }

    private fun document(name: String): Uri =
        children()[name] ?: throw IOException("$name is no longer in the folder")

    override fun names(): List<String> = children().keys.toList()

    override fun read(name: String): ByteArray =
        resolver.openInputStream(document(name))?.use { it.readBytes() }
            ?: throw IOException("The file could not be opened")

    override fun write(name: String, bytes: ByteArray) {
        val folder = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
        val file = DocumentsContract.createDocument(resolver, folder, "application/octet-stream", name)
            ?: throw IOException("The file could not be created")
        val output = resolver.openOutputStream(file, "wt") ?: throw IOException("The file could not be opened")
        output.use { it.write(bytes) }
    }

    override fun delete(name: String) {
        children()[name]?.let { DocumentsContract.deleteDocument(resolver, it) }
    }

    override fun rename(from: String, to: String) {
        DocumentsContract.renameDocument(resolver, document(from), to)
            ?: throw IOException("This folder does not allow renaming")
    }
}
