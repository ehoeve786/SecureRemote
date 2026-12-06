package com.secrm.ui.sftp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressGateTest {
    @Test fun passesTheFirstUpdateThenOnePerInterval() {
        val gate = ProgressGate(intervalNs = 100)
        assertTrue(gate.pass(nowNs = -5_000, last = false))
        assertFalse(gate.pass(nowNs = -4_950, last = false))
        assertFalse(gate.pass(nowNs = -4_901, last = false))
        assertTrue(gate.pass(nowNs = -4_900, last = false))
        assertFalse(gate.pass(nowNs = -4_850, last = false))
    }

    @Test fun alwaysPassesTheLastUpdate() {
        val gate = ProgressGate(intervalNs = 100)
        assertTrue(gate.pass(nowNs = 0, last = false))
        assertTrue(gate.pass(nowNs = 1, last = true))
        assertFalse(gate.pass(nowNs = 50, last = false))
    }
}
