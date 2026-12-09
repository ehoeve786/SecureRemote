package com.secrm

import androidx.compose.ui.test.assertIsDisplayed
import com.secrm.TestEnv.clickText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.secrm.data.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Adding a host through the UI, trusting its key on first connect, and renaming it. */
@RunWith(AndroidJUnit4::class)
class HostFlowTest {
    @get:Rule(order = 0) val clean = TestEnv.cleanStoreRule()
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val dump = TestEnv.dumpOnFailure { ui }


    private fun field(label: String, value: String) {
        val node = ui.onNode(hasSetTextAction() and hasText(label))
        node.performScrollTo(); node.performTextClearance(); node.performTextInput(value)
    }

    @Test fun addHostTrustKeyConnectAndRename() {
        ui.clickText("Add host")
        field("Name", "hostA")
        field("Host", TestEnv.host)
        field("Port", TestEnv.portA.toString())
        field("Username", TestEnv.user)
        field("Password", TestEnv.password)
        ui.onNodeWithText("Save").performScrollTo().performClick()
        TestEnv.waitFor("saved host") { TestEnv.app.connections.find("hostA") != null }

        // First connect: the app shows the host key and connects only once the owner trusts it.
        ui.clickText("Connect")
        ui.waitUntil(15_000) { ui.onAllNodes(hasText("Trust ${TestEnv.host}?")).fetchSemanticsNodes().isNotEmpty() }
        ui.clickText("Trust and connect")
        TestEnv.waitFor("hostA connected") { TestEnv.app.sessions.connected.value.any { it.name == "hostA" } }
        assertNotNull("key pinned", TestEnv.app.connections.find("hostA")?.hostKey)
        // A connect stays on Hosts (owner request): the card shows the host as connected, with Terminal and Files to pick.
        ui.waitUntil(10_000) { ui.onAllNodes(hasText("Connected")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("Hosts") and isSelectable()).assertIsSelected()
        assertTrue(ui.onAllNodes(hasText("Terminal"), useUnmergedTree = true).fetchSemanticsNodes().size >= 2) // tab + card button
        assertTrue(ui.onAllNodes(hasText("Files"), useUnmergedTree = true).fetchSemanticsNodes().size >= 2)

        // A job on the host follows a rename.
        TestEnv.app.jobs.add("uptime", "hostA", "uptime", 15, false)
        ui.onNodeWithContentDescription("More").performClick()
        ui.onNodeWithText("Edit").performClick()
        field("Name", "hostRenamed")
        ui.onNodeWithText("Save").performScrollTo().performClick()
        TestEnv.waitFor("renamed") { TestEnv.app.connections.find("hostRenamed") != null }
        assertEquals(null, TestEnv.app.connections.find("hostA"))
        assertEquals(listOf("hostRenamed"), TestEnv.app.jobs.list().map(Job::connection))
    }

    /** Save with a missing credential says what is missing instead of doing nothing (owner report, check 3). */
    @Test fun saveWithoutACredentialSaysWhatIsMissing() {
        ui.clickText("Add host")
        field("Name", "GitHub")
        field("Host", "github.com")
        field("Username", "git")
        ui.onNodeWithText("Save").performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("Enter the password"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(hasText("Fix the fields marked in red to save."), useUnmergedTree = true).onFirst().assertExists()
        assertEquals(null, TestEnv.app.connections.find("GitHub"))

        // Key auth with no saved key: the message says how to fix it.
        ui.clickText("Key")
        ui.onNodeWithText("Save").performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("No saved keys", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(null, TestEnv.app.connections.find("GitHub"))

        // With a password it saves.
        ui.clickText("Password")
        field("Password", "dummy")
        ui.onNodeWithText("Save").performScrollTo().performClick()
        TestEnv.waitFor("saved host") { TestEnv.app.connections.find("GitHub") != null }
    }

    /** A refused login is shown on the Hosts screen, not just a card going back to Offline (owner report, check 3). */
    @Test fun aWrongPasswordSaysAuthenticationFailed() {
        val conn = TestEnv.savedHost("badpw", TestEnv.portA).copy(password = "not-the-password")
        TestEnv.app.connections.upsert(conn)
        ui.activityRule.scenario.recreate() // pick up the seeded host
        ui.clickText("Connect") // the key is already pinned, so no trust prompt
        ui.waitUntil(30_000) {
            ui.onAllNodes(hasText("Authentication failed for ${TestEnv.user}@${TestEnv.host}", substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }
}
