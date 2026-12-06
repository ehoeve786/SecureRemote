package com.secrm.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IdleWatchTest {
    @Test fun offWhenTheTimeoutIsZero() {
        assertNull(IdleWatch.leftMs(idleMinutes = 0, lastActivity = 0, now = 10_000_000))
    }

    @Test fun countsDownFromTheLastToolCall() {
        assertEquals(30 * 60_000L, IdleWatch.leftMs(idleMinutes = 30, lastActivity = 1_000, now = 1_000))
        assertEquals(60_000L, IdleWatch.leftMs(idleMinutes = 30, lastActivity = 1_000, now = 1_000 + 29 * 60_000L))
    }

    @Test fun dueOrOverdueIsNotPositive() {
        assertEquals(0L, IdleWatch.leftMs(idleMinutes = 15, lastActivity = 0, now = 15 * 60_000L))
        assertEquals(-5_000L, IdleWatch.leftMs(idleMinutes = 15, lastActivity = 0, now = 15 * 60_000L + 5_000))
    }
}
