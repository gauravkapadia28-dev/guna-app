package app.guna.tracker.settings

import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The export file (ADR-001 section 4): ASCII `GUNAEXP1`, salt, nonce, then the AES-256-GCM
 * ciphertext with its tag. `tools/decrypt_export.py` reads the same layout. The key is
 * PBKDF2-HMAC-SHA256 of the passphrase (Unicode NFC, UTF-8). Nothing here is stored.
 */
object ExportCrypto {
    private val MAGIC = "GUNAEXP1".toByteArray(Charsets.US_ASCII)
    private const val ITERATIONS = 600_000
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128

    fun encrypt(plain: ByteArray, passphrase: String, random: SecureRandom = SecureRandom()): ByteArray {
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        return seal(plain, passphrase, salt, nonce)
    }

    /** Only [encrypt] and the tests call this: a salt and nonce are never used twice. */
    internal fun seal(plain: ByteArray, passphrase: String, salt: ByteArray, nonce: ByteArray): ByteArray {
        require(salt.size == SALT_BYTES && nonce.size == NONCE_BYTES)
        val cipher = cipher(Cipher.ENCRYPT_MODE, passphrase, salt, nonce)
        return MAGIC + salt + nonce + cipher.doFinal(plain)
    }

    /**
     * Throws [IllegalArgumentException] for a file of another kind, and
     * [javax.crypto.AEADBadTagException] for a wrong passphrase or a damaged file.
     */
    fun decrypt(blob: ByteArray, passphrase: String): ByteArray {
        val header = MAGIC.size + SALT_BYTES + NONCE_BYTES
        require(
            blob.size >= header + TAG_BITS / 8 && blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC),
        ) { "Not a Guna export file" }
        val salt = blob.copyOfRange(MAGIC.size, MAGIC.size + SALT_BYTES)
        val nonce = blob.copyOfRange(MAGIC.size + SALT_BYTES, header)
        return cipher(Cipher.DECRYPT_MODE, passphrase, salt, nonce)
            .doFinal(blob, header, blob.size - header)
    }

    private fun cipher(mode: Int, passphrase: String, salt: ByteArray, nonce: ByteArray): Cipher {
        val chars = Normalizer.normalize(passphrase, Normalizer.Form.NFC).toCharArray()
        val spec = PBEKeySpec(chars, salt, ITERATIONS, KEY_BITS)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        }
    }
}
