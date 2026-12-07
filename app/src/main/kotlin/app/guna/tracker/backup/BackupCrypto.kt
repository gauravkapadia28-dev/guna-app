package app.guna.tracker.backup

import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The key derived from the backup passphrase, with the salt it was derived with. The app keeps
 * it (wrapped by Android Keystore), never the passphrase.
 */
class MasterKey(val salt: ByteArray, val key: ByteArray)

/**
 * The backup file: ASCII `GUNABAK1`, key salt, file salt, nonce, then the AES-256-GCM
 * ciphertext with its tag. `tools/decrypt_backup.py` reads the same layout.
 *
 * The master key is PBKDF2-HMAC-SHA256 of the passphrase as for exports (ADR-001 section 4).
 * Each file has its own key, HKDF-SHA256 of the master key with the file salt, so a snapshot
 * needs no passphrase while every file still gets a fresh key.
 */
object BackupCrypto {
    private val MAGIC = "GUNABAK1".toByteArray(Charsets.US_ASCII)
    private val INFO = "guna-backup-file".toByteArray(Charsets.US_ASCII)
    private const val ITERATIONS = 600_000
    const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128
    private val HEADER = MAGIC.size + 2 * SALT_BYTES + NONCE_BYTES

    fun derive(passphrase: String, salt: ByteArray): MasterKey {
        val chars = Normalizer.normalize(passphrase, Normalizer.Form.NFC).toCharArray()
        val spec = PBEKeySpec(chars, salt, ITERATIONS, KEY_BITS)
        return try {
            MasterKey(salt, SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    fun newKey(passphrase: String, random: SecureRandom = SecureRandom()): MasterKey =
        derive(passphrase, ByteArray(SALT_BYTES).also(random::nextBytes))

    fun encrypt(plain: ByteArray, master: MasterKey, random: SecureRandom = SecureRandom()): ByteArray {
        val fileSalt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        return seal(plain, master, fileSalt, nonce)
    }

    /** Only [encrypt] and the tests call this: a file salt and nonce are never used twice. */
    internal fun seal(plain: ByteArray, master: MasterKey, fileSalt: ByteArray, nonce: ByteArray): ByteArray {
        require(master.salt.size == SALT_BYTES && fileSalt.size == SALT_BYTES && nonce.size == NONCE_BYTES)
        val cipher = cipher(Cipher.ENCRYPT_MODE, master, fileSalt, nonce)
        return MAGIC + master.salt + fileSalt + nonce + cipher.doFinal(plain)
    }

    /** The salt the file's master key was derived with. [IllegalArgumentException] for other files. */
    fun keySalt(blob: ByteArray): ByteArray {
        require(
            blob.size >= HEADER + TAG_BITS / 8 && blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC),
        ) { "Not a Guna backup file" }
        return blob.copyOfRange(MAGIC.size, MAGIC.size + SALT_BYTES)
    }

    /** Throws [javax.crypto.AEADBadTagException] for a wrong key or a damaged file. */
    fun decrypt(blob: ByteArray, master: MasterKey): ByteArray {
        keySalt(blob)
        val fileSalt = blob.copyOfRange(MAGIC.size + SALT_BYTES, MAGIC.size + 2 * SALT_BYTES)
        val nonce = blob.copyOfRange(MAGIC.size + 2 * SALT_BYTES, HEADER)
        return cipher(Cipher.DECRYPT_MODE, master, fileSalt, nonce)
            .doFinal(blob, HEADER, blob.size - HEADER)
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    private fun cipher(mode: Int, master: MasterKey, fileSalt: ByteArray, nonce: ByteArray): Cipher {
        // HKDF (RFC 5869): extract, then one block of expand.
        val fileKey = hmac(hmac(fileSalt, master.key), INFO + 1.toByte())
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(fileKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        }
    }
}
