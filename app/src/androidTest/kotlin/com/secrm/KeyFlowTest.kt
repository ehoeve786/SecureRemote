package com.secrm

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.secrm.TestEnv.clickText
import com.secrm.core.ssh.KeyKind
import com.secrm.core.ssh.SshAuth
import com.secrm.core.ssh.shellQuote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A key generated on the Keys tab signs in to a real OpenSSH host (Android's crypto providers, not the JVM's). */
@RunWith(AndroidJUnit4::class)
class KeyFlowTest {
    @get:Rule(order = 0) val clean = TestEnv.cleanStoreRule()
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val dump = TestEnv.dumpOnFailure { ui }

    @Test fun aGeneratedEd25519KeySignsIn() = generateAndSignIn(KeyKind.ED25519.label, "ssh-ed25519")

    @Test fun aGeneratedRsaKeySignsIn() = generateAndSignIn(KeyKind.RSA_4096.label, "ssh-rsa")

    private fun generateAndSignIn(type: String, algorithm: String) {
        ui.onNode(hasText("Keys") and isSelectable()).performClick()
        ui.clickText("Generate key")
        ui.clickText(type)
        ui.clickText("Generate")
        TestEnv.waitFor("saved key", 120_000) { TestEnv.app.keys.list().size == 1 }
        val key = TestEnv.app.keys.list().single()
        assertEquals(algorithm, key.algorithm)
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(key.publicKey)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Copy").performClick()

        TestEnv.ssh(TestEnv.portA) {
            val r = it.execResult("mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo ${shellQuote(key.publicKey)} >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys")
            assertEquals(r.stderr, 0, r.exitCode)
        }
        val pem = requireNotNull(TestEnv.app.keys.privateKey(key.id))
        assertTrue(TestEnv.ssh(TestEnv.portA, SshAuth.Key(pem, null)) { it.execOnce("echo signed-in") }.contains("signed-in"))
    }
}
