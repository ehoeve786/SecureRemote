package com.secrm

import androidx.compose.ui.test.assertIsDisplayed
import com.secrm.TestEnv.clickText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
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
        // A connect opens the terminal; the host list shows the host as connected.
        ui.onNode(hasText("Hosts") and isSelectable()).performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(hasText("Connected")).fetchSemanticsNodes().isNotEmpty() }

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
}
