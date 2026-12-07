package fr.frohub.weft.adb

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

/**
 * Runs `shell:[command]` on adbd at [host]:[port] once, as `adb -s … shell` does, and returns
 * what it printed. Wireless debugging always asks for TLS (`STLS`) right after the hello;
 * adbd then knows Weft by the key of [key]'s certificate, paired before.
 */
internal fun runShell(host: String, port: Int, key: AdbKey, command: String): String {
    return Socket().use { plain ->
        plain.connect(InetSocketAddress(host, port), TIMEOUT_MILLIS)
        plain.soTimeout = TIMEOUT_MILLIS
        writeMessage(plain.outputStream, AdbMessage(A_CNXN, A_VERSION, MAX_PAYLOAD, "host::\u0000".toByteArray()))
        val hello = readMessage(plain.inputStream)
        if (hello.command != A_STLS) throw IOException("adbd did not ask for TLS")
        writeMessage(plain.outputStream, AdbMessage(A_STLS, A_STLS_VERSION, 0))
        val tls = key.sslContext().socketFactory.createSocket(plain, host, port, true) as SSLSocket
        tls.use {
            tls.startHandshake()
            if (readMessage(tls.inputStream).command != A_CNXN) throw IOException("adbd did not connect")
            writeMessage(tls.outputStream, AdbMessage(A_OPEN, LOCAL_ID, 0, "shell:$command\u0000".toByteArray()))
            readStream(tls.inputStream, tls.outputStream)
        }
    }
}

/** What the open stream prints, acknowledging each write, until adbd closes it. */
private fun readStream(input: InputStream, output: OutputStream): String {
    val printed = StringBuilder()
    while (true) {
        val message = readMessage(input)
        when (message.command) {
            A_WRTE -> {
                printed.append(message.payload.decodeToString())
                writeMessage(output, AdbMessage(A_OKAY, LOCAL_ID, message.arg0))
            }
            A_CLSE -> {
                writeMessage(output, AdbMessage(A_CLSE, LOCAL_ID, message.arg0))
                return printed.toString()
            }
        }
    }
}

/** One message of the adb protocol (packages/modules/adb/protocol.txt). */
internal class AdbMessage(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray = ByteArray(0))

/** 24-byte little-endian header, then the payload. The checksum is still sent for old adbd. */
internal fun writeMessage(output: OutputStream, message: AdbMessage) {
    val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(message.command)
        .putInt(message.arg0)
        .putInt(message.arg1)
        .putInt(message.payload.size)
        .putInt(message.payload.sumOf { it.toInt() and 0xff })
        .putInt(message.command.inv())
    output.write(header.array() + message.payload)
    output.flush()
}

internal fun readMessage(input: InputStream): AdbMessage {
    val data = DataInputStream(input)
    val header = ByteBuffer.wrap(ByteArray(24).also(data::readFully)).order(ByteOrder.LITTLE_ENDIAN)
    val command = header.int
    val arg0 = header.int
    val arg1 = header.int
    val size = header.int
    header.int // checksum, no longer checked by adbd either
    if (header.int != command.inv() || size < 0 || size > MAX_PAYLOAD) throw IOException("bad adb message")
    return AdbMessage(command, arg0, arg1, ByteArray(size).also(data::readFully))
}

internal const val A_CNXN = 0x4e584e43
internal const val A_OPEN = 0x4e45504f
internal const val A_OKAY = 0x59414b4f
internal const val A_CLSE = 0x45534c43
internal const val A_WRTE = 0x45545257
internal const val A_STLS = 0x534c5453
private const val A_VERSION = 0x01000001
private const val A_STLS_VERSION = 0x01000000
private const val MAX_PAYLOAD = 1024 * 1024
private const val LOCAL_ID = 1
