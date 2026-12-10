package com.secrm.core.tunnel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TunnelUsersTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private val stops = AtomicInteger()
    private val users = TunnelUsers(lock, scope, GRACE_MS) { stops.incrementAndGet() }

    @After fun tearDown() = scope.cancel()

    @Test fun theTunnelStopsAGraceAfterTheLastConnectionEnds() {
        users.acquire()
        users.acquire()
        users.release()
        Thread.sleep(GRACE_MS * 3)
        assertEquals("one connection still uses it", 0, stops.get())
        assertTrue(users.inUse)

        users.release()
        assertFalse(users.inUse)
        assertEquals("not before the grace period", 0, stops.get())
        Thread.sleep(GRACE_MS * 3)
        assertEquals(1, stops.get())
    }

    @Test fun aConnectWithinTheGraceKeepsTheTunnelUp() {
        users.acquire()
        users.release()
        Thread.sleep(GRACE_MS / 3)
        users.acquire()
        Thread.sleep(GRACE_MS * 3)
        assertEquals(0, stops.get())

        users.release()
        Thread.sleep(GRACE_MS * 3)
        assertEquals("one stop, from the newest release only", 1, stops.get())
    }

    @Test fun extraReleasesAreIgnored() {
        users.release()
        users.acquire()
        users.release()
        users.release()
        Thread.sleep(GRACE_MS * 3)
        assertEquals(1, stops.get())
        users.acquire()
        assertTrue("the count did not go negative", users.inUse)
    }

    private companion object { const val GRACE_MS = 200L }
}
