package app.guna.tracker.settings

import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class ExportCryptoTest {
    // Synthetic, and the same as in engine/tests/test_decrypt_export.py.
    private val passphrase = "synthetic passphrase é"
    private val plain =
        "{\"format\":\"guna-export\",\"format_version\":1,\"note\":\"synthetic é\"}".encodeToByteArray()

    @Test
    fun encryptThenDecryptRoundTrips() {
        val blob = ExportCrypto.encrypt(plain, passphrase)

        assertArrayEquals(plain, ExportCrypto.decrypt(blob, passphrase))
    }

    @Test
    fun aWrongPassphraseFailsTheTagCheck() {
        val blob = ExportCrypto.encrypt(plain, passphrase)

        assertThrows(AEADBadTagException::class.java) { ExportCrypto.decrypt(blob, "wrong") }
    }

    @Test
    fun twoExportsOfTheSameDataDiffer() {
        val one = ExportCrypto.encrypt(plain, passphrase)
        val two = ExportCrypto.encrypt(plain, passphrase)

        assertFalse(one.contentEquals(two))
    }

    @Test
    fun anotherKindOfFileIsRefused() {
        assertThrows(IllegalArgumentException::class.java) {
            ExportCrypto.decrypt(ByteArray(80), passphrase)
        }
    }

    /** The desktop script opens this fixture, so it opens what the app writes. */
    @Test
    fun theAppWritesExactlyTheFixtureTheDesktopScriptOpens() {
        val fixture = javaClass.getResourceAsStream("/export/synthetic.gunaexp")!!.use { it.readBytes() }
        val salt = ByteArray(16) { it.toByte() }
        val nonce = ByteArray(12) { (100 + it).toByte() }

        assertArrayEquals(fixture, ExportCrypto.seal(plain, passphrase, salt, nonce))
    }
}
