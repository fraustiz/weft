package fr.frohub.weft.adb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Weft sends adbd to pair and to run its one command (packages/modules/adb). */
class AdbProtocolTest {
    private val key = AdbKey()

    @Test
    fun hkdfMatchesRfc5869() {
        // RFC 5869, test case 3 (no salt, no info), first 32 bytes.
        assertArrayEquals(
            hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d"),
            hkdfSha256(ByteArray(22) { 0x0b }, ByteArray(0), 32),
        )
    }

    @Test
    fun pairingCipherCountsNoncesAndRefusesAnotherKey() {
        val shared = ByteArray(64) { it.toByte() }
        val ours = PairingCipher(shared)
        val theirs = PairingCipher(shared)
        repeat(2) {
            val sealed = ours.encrypt("peer info $it".toByteArray())
            assertEquals("peer info $it", theirs.decrypt(sealed).decodeToString())
        }
        val stranger = PairingCipher(ByteArray(64))
        assertThrowsWrongCode { stranger.decrypt(ours.encrypt(ByteArray(8))) }
    }

    @Test
    fun publicKeyIsAdbdsStructure() {
        val text = key.adbPublicKey
        assertTrue(text.endsWith(" weft@Weft"))
        val bytes = Base64.getDecoder().decode(text.substringBefore(' '))
        assertEquals(4 + 4 + 256 + 256 + 4, bytes.size)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, buffer.int)
        val n0inv = buffer.int.toLong() and 0xffffffffL
        val rsa = key.certificate.publicKey as RSAPublicKey
        val n = rsa.modulus
        assertEquals(n, fromLittleEndian(bytes.copyOfRange(8, 264)))
        // n0inv * n ≡ -1 (mod 2^32).
        val r32 = BigInteger.ONE.shiftLeft(32)
        assertEquals(r32 - BigInteger.ONE, (BigInteger.valueOf(n0inv) * n).mod(r32))
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(n), fromLittleEndian(bytes.copyOfRange(264, 520)))
        assertEquals(rsa.publicExponent, fromLittleEndian(bytes.copyOfRange(520, 524)))
    }

    @Test
    fun certificateIsSelfSignedForTheKey() {
        val certificate = key.certificate
        certificate.verify(certificate.publicKey)
        certificate.checkValidity()
        assertEquals(2048, (certificate.publicKey as RSAPublicKey).modulus.bitLength())
    }

    @Test
    fun messagesRoundTripWithTheirMagic() {
        val out = ByteArrayOutputStream()
        writeMessage(out, AdbMessage(A_OPEN, 1, 0, "shell:id\u0000".toByteArray()))
        val bytes = out.toByteArray()
        assertEquals(24 + 9, bytes.size)
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(A_OPEN, header.getInt(0))
        assertEquals(A_OPEN.inv(), header.getInt(20))
        val back = readMessage(ByteArrayInputStream(bytes))
        assertEquals(A_OPEN, back.command)
        assertEquals(1, back.arg0)
        assertEquals("shell:id\u0000", back.payload.decodeToString())

        bytes[20] = 0
        try {
            readMessage(ByteArrayInputStream(bytes))
            throw AssertionError("a bad magic was read")
        } catch (_: IOException) {
        }
    }

    private fun assertThrowsWrongCode(block: () -> Unit) {
        try {
            block()
            throw AssertionError("decrypted with another key")
        } catch (_: WrongCodeException) {
        }
    }
}
