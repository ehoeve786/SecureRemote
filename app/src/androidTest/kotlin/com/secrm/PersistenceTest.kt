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
    @get:Rule(order = 0) val clean = TestEnv.cleanStoreRule()
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val dump = TestEnv.dumpOnFailure { ui }


    private fun field(label: String, value: String) =
        ui.reveal(hasSetTextAction() and hasText(label)).performTextInput(value)

    private fun tab(label: String) = ui.onNode(hasText(label) and androidx.compose.ui.test.isSelectable()).performClick()

    /** Opens Scheduled jobs from Settings, unless recreate already restored that screen. */
    private fun openJobs() {
        ui.waitForIdle()
        if (ui.onAllNodes(hasText("Scheduled jobs")).fetchSemanticsNodes().isNotEmpty()) return
        tab("Settings")
        ui.reveal(hasText("Scheduled jobs and health checks")).performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(hasText("Scheduled jobs")).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Opens the snippet sheet on the Terminal tab; its toolbar is hidden while the keyboard is up. */
    private fun openSnippets() {
        tab("Terminal")
        ui.waitForIdle()
        TestEnv.hideKeyboard(ui.activity)
        ui.waitUntil(10_000) { ui.onAllNodes(hasText("Snippets"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        ui.clickText("Snippets")
    }

    @Test fun jobSurvivesRecreate() {
        TestEnv.savedHost("hostA", TestEnv.portA)
        ui.activityRule.scenario.recreate() // pick up the seeded host
        openJobs()
        field("Name", "disk check")
        ui.reveal(hasText("hostA")).performClick()
        field("Command", "df -h /")
        ui.reveal(hasText("Add job")).performClick()
        TestEnv.waitFor("job saved") { TestEnv.app.jobs.list().any { it.name == "disk check" } }

        ui.activityRule.scenario.recreate()
        openJobs()
        ui.reveal(hasText("disk check")).assertExists()
        assertEquals(listOf("df -h /"), TestEnv.app.jobs.list().map { it.command })
    }

    @Test fun snippetSurvivesRecreate() {
        TestEnv.connect(TestEnv.savedHost("hostA", TestEnv.portA))
        openSnippets()
        field("Name", "free mem")
        field("Command", "free -m")
        ui.reveal(hasText("Save snippet")).performClick()
        TestEnv.waitFor("snippet saved") { TestEnv.app.snippets.list().any { it.name == "free mem" } }

        ui.activityRule.scenario.recreate()
        openSnippets()
        ui.reveal(hasText("free mem")).assertExists()
        assertEquals(listOf("free -m"), TestEnv.app.snippets.list().map { it.command })
    }
}
