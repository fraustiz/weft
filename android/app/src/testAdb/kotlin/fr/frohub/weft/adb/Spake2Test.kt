package fr.frohub.weft.adb

import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The SPAKE2 adbd checks the pairing code with (BoringSSL spake25519.cc). */
class Spake2Test {
    private val client = "adb pair client\u0000".toByteArray()
    private val server = "adb pair server\u0000".toByteArray()

    /** BoringSSL's genpoint(): hash the seed until the digest decodes to a point. */
    private fun genpoint(seed: String): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        var v = sha.digest(seed.toByteArray())
        while (EdPoint.decode(v) == null) v = sha.digest(v)
        return v
    }

    @Test
    fun fixedPointsComeFromTheirSeeds() {
        assertArrayEquals(genpoint("edwards25519 point generation seed (M)"), POINT_M.encode())
        assertArrayEquals(genpoint("edwards25519 point generation seed (N)"), POINT_N.encode())
    }

    @Test
    fun baseMultiplicationMatchesEd25519() {
        // RFC 8032, section 7.1, test 1: the public key is the clamped hashed secret times B.
        val secret = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val h = MessageDigest.getInstance("SHA-512").digest(secret).copyOf(32)
        h[0] = (h[0].toInt() and 248).toByte()
        h[31] = (h[31].toInt() and 127 or 64).toByte()
        assertArrayEquals(
            hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"),
            EdPoint.BASE.times(fromLittleEndian(h)).encode(),
        )
        assertArrayEquals(EdPoint.IDENTITY.encode(), EdPoint.BASE.times(ORDER).encode())
    }

    @Test
    fun bothSidesAgreeOnlyWithTheSameCode() {
        val alice = Spake2(alice = true, client, server, "123456".toByteArray())
        val bob = Spake2(alice = false, server, client, "123456".toByteArray())
        val aliceKey = alice.finish(bob.message)
        assertNotNull(aliceKey)
        assertEquals(64, aliceKey!!.size)
        assertArrayEquals(aliceKey, bob.finish(alice.message))

        val wrong = Spake2(alice = false, server, client, "654321".toByteArray())
        val other = Spake2(alice = true, client, server, "123456".toByteArray())
        assertFalse(other.finish(wrong.message).contentEquals(wrong.finish(other.message)))
    }

    @Test
    fun aMessageOffTheCurveIsRefused() {
        val alice = Spake2(alice = true, client, server, "123456".toByteArray())
        // y = 2 has no x on edwards25519.
        assertNull(alice.finish(ByteArray(32).also { it[0] = 2 }))
        assertNull(alice.finish(ByteArray(31)))
    }
}
