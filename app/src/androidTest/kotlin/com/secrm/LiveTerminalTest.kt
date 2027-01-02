package com.secrm

import android.content.ComponentName
import android.content.pm.ActivityInfo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.secrm.plugin.LiveCommands
import com.secrm.plugin.LiveOutput
import com.secrm.plugin.LiveTerminalActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** The floating terminal for a plugin command (found on the phone: full height, own screens behind, no reopening). */
@RunWith(AndroidJUnit4::class)
class LiveTerminalTest {
    private val id = "live-test"
    private val output = LiveOutput().also { LiveCommands.add(id, it) }

    @After fun end() { output.finish(); LiveCommands.remove(id) }

    private fun open() = ActivityScenario.launch<LiveTerminalActivity>(
        LiveTerminalActivity.intent(TestEnv.app, id, "hostA", overlay = true))

    private fun assertHalfTheScreen(s: ActivityScenario<LiveTerminalActivity>) {
        TestEnv.waitFor("half the screen") {
            var half = false; var seen = ""
            s.onActivity {
                val height = it.window.decorView.height
                val screen = it.resources.displayMetrics.heightPixels
                seen = "$height of $screen"; half = height in screen * 4 / 10..screen * 6 / 10
            }
            check(half) { "window is $seen" }
            true
        }
    }

    @Test fun itCoversTheTopHalfOpensAgainAndClosesWithTheCommand() {
        output.sink(red = false).write("tick 1\n".toByteArray())
        open().use { s ->
            assertHalfTheScreen(s)
            s.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            TestEnv.waitFor("landscape") {
                var wide = false
                s.onActivity { wide = it.resources.displayMetrics.run { widthPixels > heightPixels } }
                wide
            }
            assertHalfTheScreen(s)
        }
        // Closed part way: the command still runs, so the notification's tap must show it again.
        open().use { s ->
            assertEquals(Lifecycle.State.RESUMED, s.state)
            output.finish()
            TestEnv.waitFor("the terminal to close") { s.state == Lifecycle.State.DESTROYED }
        }
    }

    @Test fun itHasItsOwnTask() {
        val info = TestEnv.app.packageManager.getActivityInfo(ComponentName(TestEnv.app, LiveTerminalActivity::class.java), 0)
        assertNull(info.taskAffinity)
    }
}
