package com.secrm.core.tunnel

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TunnelUsersTest {
    private var stops = 0

    private fun TestScope.users() = TunnelUsers(Any(), backgroundScope, GRACE_MS) { stops++ }

    /** Moves virtual time on by [ms] and runs whatever became due. */
    private fun TestScope.after(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test fun theTunnelStopsAGraceAfterTheLastConnectionEnds() = runTest {
        val users = users()
        users.acquire()
        users.acquire()
        users.release()
        after(GRACE_MS * 2)
        assertEquals("one connection still uses it", 0, stops)
        assertTrue(users.inUse)

        users.release()
        assertFalse(users.inUse)
        after(GRACE_MS - 1)
        assertEquals("not before the grace period", 0, stops)
        after(1)
        assertEquals(1, stops)
    }

    @Test fun aConnectWithinTheGraceKeepsTheTunnelUp() = runTest {
        val users = users()
        users.acquire()
        users.release()
        after(GRACE_MS / 2)
        users.acquire()
        after(GRACE_MS * 2)
        assertEquals(0, stops)

        users.release()
        after(GRACE_MS)
        assertEquals("one stop, from the newest release only", 1, stops)
    }

    @Test fun extraReleasesAreIgnored() = runTest {
        val users = users()
        users.release()
        users.acquire()
        users.release()
        users.release()
        after(GRACE_MS)
        assertEquals(1, stops)
        users.acquire()
        assertTrue("the count did not go negative", users.inUse)
    }

    private companion object { const val GRACE_MS = 60_000L }
}
