package com.secrm.core.domain

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BytesTest {
    @Test fun hexMatchesTheFormatItReplaced() {
        val b = byteArrayOf(0, 1, 0x7f, -1, -128, 0x2a)
        assertEquals(b.joinToString("") { "%02x".format(it) }, b.toHex())
        assertArrayEquals(b, b.toHex().hexToBytes())
    }

    @Test fun sha256HexIsTheKnownDigest() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex("abc"))
    }

    @Test fun randomHexHasTwoCharsPerByteAndVaries() {
        val a = randomHex(32)
        assertEquals(64, a.length)
        assertTrue(a.all { it in "0123456789abcdef" })
        assertFalse(a == randomHex(32))
    }

    @Test fun constantTimeEqualsComparesWholeStrings() {
        assertTrue(constantTimeEquals("token", "token"))
        assertFalse(constantTimeEquals("token", "tokem"))
        assertFalse(constantTimeEquals("token", "token2"))
    }
}
