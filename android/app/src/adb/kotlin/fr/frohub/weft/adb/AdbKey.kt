package fr.frohub.weft.adb

import android.annotation.SuppressLint
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.Socket
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLContext
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * The RSA 2048 key Weft pairs with the phone's adbd, and the self-signed certificate that carries
 * it in TLS: adbd knows a client by the public key of its TLS certificate. Made fresh for each
 * attempt and kept only in memory: it serves a single command.
 */
internal class AdbKey(private val pair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()) {
    val certificate: X509Certificate = selfSigned(pair)

    /**
     * The public key as `adb` writes it (adb_keys, pairing): adbd's RSAPublicKey structure in
     * base64, then a name. Settings lists the phone's paired computers by that name.
     */
    val adbPublicKey: String
        get() = Base64.getEncoder().encodeToString(androidPublicKey(pair.public as RSAPublicKey)) + " weft@Weft"

    /**
     * TLS 1.3 presenting [certificate]. adbd's certificate is self-signed, and so is checked by
     * nothing (neither does `adb`): the connection only goes to this phone, on 127.0.0.1.
     */
    fun sslContext(): SSLContext = SSLContext.getInstance("TLSv1.3").apply {
        init(arrayOf(KeyManager(pair.private, certificate)), arrayOf(AnyServer), null)
    }

    private class KeyManager(private val key: PrivateKey, private val certificate: X509Certificate) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = key
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object AnyServer : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        const val ALIAS = "adb"
    }
}

/** adbd's `RSAPublicKey` (libcrypto_utils/android_pubkey.cpp): little-endian words and bytes. */
internal fun androidPublicKey(key: RSAPublicKey): ByteArray {
    val n = key.modulus
    require(n.bitLength() <= 2048)
    val r32 = BigInteger.ONE.shiftLeft(32)
    val n0inv = r32 - n.mod(r32).modInverse(r32)
    val rr = BigInteger.ONE.shiftLeft(4096).mod(n)
    return littleEndian(BigInteger.valueOf(64), 4) +
        littleEndian(n0inv, 4) +
        littleEndian(n, 256) +
        littleEndian(rr, 256) +
        littleEndian(key.publicExponent, 4)
}

/** An X.509 v1 certificate for [pair], valid from yesterday for ten years: all adbd reads is the key. */
private fun selfSigned(pair: KeyPair): X509Certificate {
    val sha256WithRsa = der(0x30, der(0x06, hex("2a864886f70d01010b")) + der(0x05))
    val name = der(0x30, der(0x31, der(0x30, der(0x06, hex("550403")) + der(0x0c, "Weft".toByteArray()))))
    val day = 24L * 60 * 60 * 1000
    val now = System.currentTimeMillis()
    val validity = der(0x30, utcTime(Date(now - day)) + utcTime(Date(now + 3650 * day)))
    val tbs = der(0x30, der(0x02, BigInteger.valueOf(now).toByteArray()) + sha256WithRsa + name + validity + name + pair.public.encoded)
    val signature = Signature.getInstance("SHA256withRSA").run {
        initSign(pair.private)
        update(tbs)
        sign()
    }
    val certificate = der(0x30, tbs + sha256WithRsa + der(0x03, byteArrayOf(0) + signature))
    return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certificate)) as X509Certificate
}

private fun utcTime(date: Date): ByteArray {
    val format = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
    return der(0x17, format.format(date).toByteArray())
}

/** One DER element: [tag], its length, [content]. */
private fun der(tag: Int, content: ByteArray = ByteArray(0)): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(tag)
    val size = content.size
    when {
        size < 0x80 -> out.write(size)
        size < 0x100 -> { out.write(0x81); out.write(size) }
        else -> { out.write(0x82); out.write(size shr 8); out.write(size and 0xff) }
    }
    out.write(content)
    return out.toByteArray()
}
