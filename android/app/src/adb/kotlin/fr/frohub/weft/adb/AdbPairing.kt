package fr.frohub.weft.adb

import android.net.ssl.SSLSockets
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLSocket

/** adbd refused the pairing code: the keys derived from it do not match. */
internal class WrongCodeException : IOException("wrong pairing code")

/**
 * `adb pair` (packages/modules/adb, pairing_connection and pairing_auth): over TLS 1.3, both
 * sides run SPAKE2 on the code plus 64 bytes exported from the TLS session, then swap their
 * public keys encrypted with AES-128-GCM under the shared key. adbd then trusts [key].
 */
@RequiresApi(Build.VERSION_CODES.S)
internal fun pair(host: String, port: Int, code: String, key: AdbKey) {
    (key.sslContext().socketFactory.createSocket() as SSLSocket).use { socket ->
        socket.connect(InetSocketAddress(host, port), TIMEOUT_MILLIS)
        socket.soTimeout = TIMEOUT_MILLIS
        socket.enabledProtocols = arrayOf("TLSv1.3")
        socket.startHandshake()
        // The label's own terminating zero is part of it, as adbd passes sizeof("adb-label").
        val exported = SSLSockets.exportKeyingMaterial(socket, "adb-label\u0000", null, 64)
            ?: throw IOException("no keying material")
        val spake = Spake2(alice = true, CLIENT_NAME, SERVER_NAME, code.toByteArray() + exported)
        val input = DataInputStream(socket.inputStream)
        val output = socket.outputStream

        writePacket(output, TYPE_SPAKE2_MSG, spake.message)
        val shared = spake.finish(readPacket(input, TYPE_SPAKE2_MSG)) ?: throw IOException("bad SPAKE2 message")
        val cipher = PairingCipher(shared)

        val peerInfo = ByteArray(PEER_INFO_SIZE)
        peerInfo[0] = PEER_INFO_RSA_PUB_KEY
        key.adbPublicKey.toByteArray().copyInto(peerInfo, 1)
        writePacket(output, TYPE_PEER_INFO, cipher.encrypt(peerInfo))
        // A wrong code: adbd cannot decrypt ours, and hangs up.
        val theirs = try {
            readPacket(input, TYPE_PEER_INFO)
        } catch (e: SocketTimeoutException) {
            throw e
        } catch (_: IOException) {
            throw WrongCodeException()
        }
        cipher.decrypt(theirs)
    }
}

/** AES-128-GCM keyed by HKDF-SHA256 of the SPAKE2 key; the nonce counts messages each way. */
internal class PairingCipher(sharedKey: ByteArray) {
    private val key = SecretKeySpec(hkdfSha256(sharedKey, "adb pairing_auth aes-128-gcm key".toByteArray(), 16), "AES")
    private var sent = 0L
    private var received = 0L

    fun encrypt(data: ByteArray): ByteArray = run(Cipher.ENCRYPT_MODE, sent++, data)

    fun decrypt(data: ByteArray): ByteArray = try {
        run(Cipher.DECRYPT_MODE, received++, data)
    } catch (_: AEADBadTagException) {
        throw WrongCodeException()
    }

    private fun run(mode: Int, sequence: Long, data: ByteArray): ByteArray {
        val nonce = ByteArray(12).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putLong(sequence) }
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, key, GCMParameterSpec(128, nonce))
            doFinal(data)
        }
    }
}

/** RFC 5869 with no salt, for at most one block of output. */
internal fun hkdfSha256(secret: ByteArray, info: ByteArray, size: Int): ByteArray {
    require(size <= 32)
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
    val prk = mac.doFinal(secret)
    mac.init(SecretKeySpec(prk, "HmacSHA256"))
    return mac.doFinal(info + 1.toByte()).copyOf(size)
}

/** Header: version 1, type, payload size (big-endian), then the payload. */
private fun writePacket(output: OutputStream, type: Int, payload: ByteArray) {
    output.write(ByteBuffer.allocate(6).put(1).put(type.toByte()).putInt(payload.size).array() + payload)
    output.flush()
}

private fun readPacket(input: DataInputStream, type: Int): ByteArray {
    val version = input.readUnsignedByte()
    val actual = input.readUnsignedByte()
    val size = input.readInt()
    if (version != 1 || actual != type || size <= 0 || size > 2 * PEER_INFO_SIZE) throw IOException("unexpected pairing packet")
    return ByteArray(size).also(input::readFully)
}

/** Both names keep their terminating zero, as adbd hashes sizeof() of them. */
private val CLIENT_NAME = "adb pair client\u0000".toByteArray()
private val SERVER_NAME = "adb pair server\u0000".toByteArray()
private const val TYPE_SPAKE2_MSG = 0
private const val TYPE_PEER_INFO = 1
private const val PEER_INFO_SIZE = 8192
private const val PEER_INFO_RSA_PUB_KEY: Byte = 0
internal const val TIMEOUT_MILLIS = 10_000
