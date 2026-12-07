package app.guna.tracker.backup

import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupCryptoTest {
    // Synthetic, and the same as in engine/tests/test_decrypt_backup.py.
    private val passphrase = "synthetic passphrase é"
    private val plain = "synthetic database bytes".encodeToByteArray()
    private val key = BackupCrypto.derive(passphrase, ByteArray(16) { it.toByte() })

    @Test
    fun aBackupFileRoundTripsFromThePassphraseAlone() {
        val blob = BackupCrypto.encrypt(plain, key)
        val again = BackupCrypto.derive(passphrase, BackupCrypto.keySalt(blob))

        assertArrayEquals(plain, BackupCrypto.decrypt(blob, again))
    }

    @Test
    fun aWrongPassphraseFailsTheTagCheck() {
        val blob = BackupCrypto.encrypt(plain, key)
        val wrong = BackupCrypto.derive("wrong", BackupCrypto.keySalt(blob))

        assertThrows(AEADBadTagException::class.java) { BackupCrypto.decrypt(blob, wrong) }
    }

    @Test
    fun everyFileGetsItsOwnSaltAndNonce() {
        val one = BackupCrypto.encrypt(plain, key)
        val two = BackupCrypto.encrypt(plain, key)

        assertFalse(one.copyOfRange(24, 52).contentEquals(two.copyOfRange(24, 52)))
    }

    @Test
    fun anotherKindOfFileIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { BackupCrypto.keySalt(ByteArray(90)) }
    }

    /** The desktop script opens this fixture, so it opens what the app writes. */
    @Test
    fun theAppWritesExactlyTheFixtureTheDesktopScriptOpens() {
        val fixture = javaClass.getResourceAsStream("/backup/synthetic.gunabak")!!.use { it.readBytes() }
        val fileSalt = ByteArray(16) { (50 + it).toByte() }
        val nonce = ByteArray(12) { (100 + it).toByte() }

        assertArrayEquals(fixture, BackupCrypto.seal(plain, key, fileSalt, nonce))
    }
}
