package com.secrm

import androidx.compose.ui.test.hasSetTextAction
import com.secrm.TestEnv.clickText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.secrm.TestEnv.reveal
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Snippets and jobs added in the UI are saved, and still there after the activity is recreated. */
@RunWith(AndroidJUnit4::class)
class PersistenceTest {
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val dump = TestEnv.dumpOnFailure { ui }

    @Before fun clean() = TestEnv.clearStore()

    private fun field(label: String, value: String) =
        ui.reveal(hasSetTextAction() and hasText(label)).performTextInput(value)

    private fun tab(label: String) = ui.onNode(hasText(label) and androidx.compose.ui.test.isSelectable()).performClick()

    @Test fun jobSurvivesRecreate() {
        TestEnv.savedHost("hostA", TestEnv.portA)
        ui.activityRule.scenario.recreate() // pick up the seeded host
        tab("Settings")
        ui.reveal(hasText("Scheduled jobs and health checks")).performClick()
        field("Name", "disk check")
        ui.reveal(hasText("hostA")).performClick()
        field("Command", "df -h /")
        ui.reveal(hasText("Add job")).performClick()
        TestEnv.waitFor("job saved") { TestEnv.app.jobs.list().any { it.name == "disk check" } }

        ui.activityRule.scenario.recreate()
        tab("Settings")
        ui.reveal(hasText("Scheduled jobs and health checks")).performClick()
        ui.onNodeWithText("disk check").assertExists()
        assertEquals(listOf("df -h /"), TestEnv.app.jobs.list().map { it.command })
    }

    @Test fun snippetSurvivesRecreate() {
        TestEnv.connect(TestEnv.savedHost("hostA", TestEnv.portA))
        tab("Terminal")
        ui.clickText("Snippets")
        field("Name", "free mem")
        field("Command", "free -m")
        ui.reveal(hasText("Save snippet")).performClick()
        TestEnv.waitFor("snippet saved") { TestEnv.app.snippets.list().any { it.name == "free mem" } }

        ui.activityRule.scenario.recreate()
        tab("Terminal")
        ui.clickText("Snippets")
        ui.onNodeWithText("free mem").assertExists()
        assertEquals(listOf("free -m"), TestEnv.app.snippets.list().map { it.command })
    }
}
