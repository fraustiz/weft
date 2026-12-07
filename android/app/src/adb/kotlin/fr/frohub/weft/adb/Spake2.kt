package fr.frohub.weft.adb

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/*
 * SPAKE2 over edwards25519, exactly as BoringSSL's crypto/curve25519/spake25519.cc (Apache-2.0,
 * Copyright 2016 The BoringSSL Authors), which adbd uses to check the pairing code. A plain
 * BigInteger port: it runs once per pairing, so speed and constant time do not matter here, and
 * Android exposes no SPAKE2. The point formulas are the ones of RFC 8032, section 6.
 */

private val P: BigInteger = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)

/** Order of the prime-order subgroup. */
internal val ORDER: BigInteger = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")

private val TWO: BigInteger = BigInteger.valueOf(2)
private val D: BigInteger = (BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(P)).mod(P)
private val SQRT_M1: BigInteger = TWO.modPow((P - BigInteger.ONE).shiftRight(2), P)

/** A point of edwards25519 in extended coordinates (x = X/Z, y = Y/Z, xy = T/Z). */
internal class EdPoint(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger) {
    operator fun plus(q: EdPoint): EdPoint {
        val a = ((y - x) * (q.y - q.x)).mod(P)
        val b = ((y + x) * (q.y + q.x)).mod(P)
        val c = (TWO * t * q.t * D).mod(P)
        val d = (TWO * z * q.z).mod(P)
        val e = b - a
        val f = d - c
        val g = d + c
        val h = b + a
        return EdPoint((e * f).mod(P), (g * h).mod(P), (f * g).mod(P), (e * h).mod(P))
    }

    operator fun unaryMinus() = EdPoint(P - x, y, z, P - t)

    operator fun minus(q: EdPoint) = this + -q

    /** [s] times this point, for any non-negative [s]. */
    fun times(s: BigInteger): EdPoint {
        var result = IDENTITY
        var addend = this
        for (i in 0 until s.bitLength()) {
            if (s.testBit(i)) result += addend
            addend += addend
        }
        return result
    }

    /** 32 bytes: y little-endian, the sign of x in the top bit. */
    fun encode(): ByteArray {
        val zInv = z.modInverse(P)
        val ax = (x * zInv).mod(P)
        val ay = (y * zInv).mod(P)
        val bytes = littleEndian(ay, 32)
        if (ax.testBit(0)) bytes[31] = (bytes[31].toInt() or 0x80).toByte()
        return bytes
    }

    companion object {
        val IDENTITY = EdPoint(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

        val BASE: EdPoint = decode(hex("5866666666666666666666666666666666666666666666666666666666666666"))!!

        /** Null when [bytes] is not a point of the curve. */
        fun decode(bytes: ByteArray): EdPoint? {
            require(bytes.size == 32)
            val sign = (bytes[31].toInt() and 0x80) != 0
            val y = fromLittleEndian(bytes.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() })
            if (y >= P) return null
            val x2 = ((y * y - BigInteger.ONE) * (D * y * y + BigInteger.ONE).modInverse(P)).mod(P)
            var x = x2.modPow((P + BigInteger.valueOf(3)).shiftRight(3), P)
            if ((x * x - x2).mod(P).signum() != 0) x = (x * SQRT_M1).mod(P)
            if ((x * x - x2).mod(P).signum() != 0) return null
            if (x.signum() == 0 && sign) return null
            if (x.testBit(0) != sign) x = P - x
            return EdPoint(x, y, BigInteger.ONE, (x * y).mod(P))
        }
    }
}

/**
 * The two fixed points of the protocol, made by hashing the seeds
 * "edwards25519 point generation seed (M)" and "(N)" (checked by Spake2Test).
 */
internal val POINT_M: EdPoint = EdPoint.decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))!!
internal val POINT_N: EdPoint = EdPoint.decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))!!

/**
 * One side of a SPAKE2 exchange. Alice is the `adb pair` client, Bob the phone. [message] goes
 * to the other side; [finish] turns its message into the 64-byte shared key, which matches only
 * if both sides used the same [password].
 */
internal class Spake2(
    private val alice: Boolean,
    private val myName: ByteArray,
    private val theirName: ByteArray,
    password: ByteArray,
    random: SecureRandom = SecureRandom(),
) {
    private val passwordHash = MessageDigest.getInstance("SHA-512").digest(password)

    /** h(password) mod l, plus the multiple of l that makes it a multiple of 8, as BoringSSL does. */
    private val passwordScalar: BigInteger = run {
        val reduced = fromLittleEndian(passwordHash).mod(ORDER)
        (0L..7L).map { reduced + ORDER * BigInteger.valueOf(it) }.first { !it.testBit(0) && !it.testBit(1) && !it.testBit(2) }
    }

    /** Random, times the cofactor 8 so the peer's small-order components vanish. */
    private val privateKey: BigInteger = fromLittleEndian(ByteArray(64).also(random::nextBytes)).mod(ORDER).shiftLeft(3)

    val message: ByteArray = (EdPoint.BASE.times(privateKey) + (if (alice) POINT_M else POINT_N).times(passwordScalar)).encode()

    /** Null when [theirMessage] is not a point. */
    fun finish(theirMessage: ByteArray): ByteArray? {
        if (theirMessage.size != 32) return null
        val theirs = EdPoint.decode(theirMessage) ?: return null
        val unmasked = theirs - (if (alice) POINT_N else POINT_M).times(passwordScalar)
        val shared = unmasked.times(privateKey).encode()
        val sha = MessageDigest.getInstance("SHA-512")
        fun add(data: ByteArray) {
            sha.update(littleEndian(BigInteger.valueOf(data.size.toLong()), 8))
            sha.update(data)
        }
        val (aliceName, bobName) = if (alice) myName to theirName else theirName to myName
        val (aliceMessage, bobMessage) = if (alice) message to theirMessage else theirMessage to message
        for (part in listOf(aliceName, bobName, aliceMessage, bobMessage, shared, passwordHash)) add(part)
        return sha.digest()
    }
}

internal fun fromLittleEndian(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

/** [value] (non-negative, fitting) as [size] little-endian bytes. */
internal fun littleEndian(value: BigInteger, size: Int): ByteArray {
    val big = value.toByteArray().dropWhile { it == 0.toByte() }
    require(big.size <= size)
    return ByteArray(size).also { out -> big.reversed().forEachIndexed { i, b -> out[i] = b } }
}

internal fun hex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
