package com.secrm

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.secrm.TestEnv.reveal
import com.secrm.core.ssh.SftpClient
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Files screen labels (owner request): the save action reads "Save to phone", not "Download". */
@RunWith(AndroidJUnit4::class)
class FilesUiTest {
    @get:Rule(order = 0) val clean = TestEnv.cleanStoreRule()
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val dump = TestEnv.dumpOnFailure { ui }

    @Test fun theSaveActionReadsSaveToPhone() {
        val name = "ui-label-check.txt"
        TestEnv.sftp(TestEnv.portA) { c -> c.upload("hi".byteInputStream(), SftpClient.join(c.home(), name)) }
        TestEnv.connect(TestEnv.savedHost("hostA", TestEnv.portA))
        ui.onNode(hasText("Files") and isSelectable()).performClick()
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(name), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

        // Selecting a file shows the selection bar.
        ui.reveal(hasText(name)).performTouchInput { longClick() }
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("Save to phone"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("old label still shown", ui.onAllNodes(hasText("Download"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }
}
