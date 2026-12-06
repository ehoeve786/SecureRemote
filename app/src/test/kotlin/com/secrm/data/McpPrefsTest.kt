package com.secrm.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpPrefsTest {
    @Test fun bootStartDefaultsOffAndAppOpenResumeDefaultsOn() {
        val prefs = McpPrefs(MapStore())
        assertFalse(prefs.startOnBoot)
        assertTrue(prefs.autoStart)
        assertEquals(30, prefs.idleMinutes)
        assertFalse(prefs.lockOnScreenOff)
    }

    @Test fun ownerStopIdleAndScreenOffDoNotClearBootStart() {
        val store = MapStore()
        val prefs = McpPrefs(store)
        prefs.chooseStartOnBoot(true)
        prefs.chooseAutoStart(true)
        // Owner Stop, the idle timeout, and screen-off clear app-open resume only.
        prefs.chooseAutoStart(false)
        prefs.chooseIdleMinutes(15)
        prefs.chooseLockOnScreenOff(true)

        assertTrue(prefs.startOnBoot)
        assertFalse(prefs.autoStart)
        val again = McpPrefs(store)
        assertTrue(again.startOnBoot)
        assertFalse(again.autoStart)
        assertEquals(15, again.idleMinutes)
        assertTrue(again.lockOnScreenOff)
    }

    @Test fun turningBootStartOffLeavesAppOpenResume() {
        val prefs = McpPrefs(MapStore())
        prefs.chooseAutoStart(true)
        prefs.chooseStartOnBoot(true)
        prefs.chooseStartOnBoot(false)
        assertFalse(prefs.startOnBoot)
        assertTrue(prefs.autoStart)
    }

    private class MapStore : McpPrefs.Store {
        private val map = mutableMapOf<String, Any>()
        override fun getBoolean(key: String, def: Boolean) = map[key] as? Boolean ?: def
        override fun getInt(key: String, def: Int) = map[key] as? Int ?: def
        override fun putBoolean(key: String, value: Boolean) { map[key] = value }
        override fun putInt(key: String, value: Int) { map[key] = value }
    }
}
