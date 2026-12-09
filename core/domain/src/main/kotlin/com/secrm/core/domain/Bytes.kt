package com.secrm.core.domain

import java.security.MessageDigest
import java.security.SecureRandom

private val HEX = "0123456789abcdef".toCharArray()
private val random = SecureRandom()

/** Lower-case hex, two characters per byte. */
fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    forEachIndexed { i, b ->
        out[i * 2] = HEX[(b.toInt() shr 4) and 0xf]
        out[i * 2 + 1] = HEX[b.toInt() and 0xf]
    }
    return String(out)
}

/** The bytes of a hex string from [toHex]. */
fun String.hexToBytes(): ByteArray = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }

fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

/** SHA-256 of [s] (UTF-8) as hex: how tokens are stored and compared. */
fun sha256Hex(s: String): String = sha256(s.toByteArray()).toHex()

fun randomBytes(n: Int): ByteArray = ByteArray(n).also(random::nextBytes)

/** [bytes] random bytes as hex: the app's format for tokens and ids. */
fun randomHex(bytes: Int): String = randomBytes(bytes).toHex()

/** Compares secrets without leaking where they differ through timing. */
fun constantTimeEquals(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
