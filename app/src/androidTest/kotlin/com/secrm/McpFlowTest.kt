package com.secrm

import android.Manifest
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.secrm.TestEnv.reveal
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.secrm.service.McpServerService
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The MCP server on the phone's own port (7823): an agent opens a port forward, the owner rotates the token or revokes
 * an agent in Settings, and the forward closes at once. The audit log shows the calls with the command redacted.
 */
@RunWith(AndroidJUnit4::class)
class McpFlowTest {
    @get:Rule(order = -1) val clean = TestEnv.cleanStoreRule()
    @get:Rule(order = 0) val notifications: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val dump = TestEnv.dumpOnFailure { ui }

    private val ctx get() = TestEnv.app
    private var id = 0

    @Before fun setUp() {
        TestEnv.clearStore()
        TestEnv.savedHost("hostA", TestEnv.portA, mcp = true)
        McpServerService.start(ctx)
        TestEnv.waitFor("MCP server up") { McpServerService.running.value }
        rpc("initialize", """{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"it","version":"1"}}""")
    }

    @After fun tearDown() = McpServerService.stop(ctx)

    /** One JSON-RPC call to the local MCP port with the local token; returns the result object. */
    private fun rpc(method: String, params: String): JsonObject {
        val (code, body) = TestEnv.rawHttp(
            "127.0.0.1", 7823, "POST", "/mcp",
            """{"jsonrpc":"2.0","id":${++id},"method":"$method","params":$params}""",
            mapOf("Accept" to "application/json, text/event-stream", "Authorization" to "Bearer ${ctx.config.mcpLocalToken}"),
        )
        check(code == 200) { "MCP $method: HTTP $code" }
        val json = body.lineSequence().map { it.removePrefix("data:").trim() }.first { it.startsWith("{") }
        return Json.parseToJsonElement(json).jsonObject["result"]!!.jsonObject
    }

    private fun tool(name: String, args: String) = rpc("tools/call", """{"name":"$name","arguments":$args}""")

    private fun forward(localPort: Int) {
        val r = tool("ssh.forward_port", """{"connection":"hostA","local_port":$localPort,"host":"127.0.0.1","port":2222}""")
        assertFalse("forward failed: $r", r["isError"]?.jsonPrimitive?.content == "true")
        TestEnv.waitFor("forward $localPort listening") { listening(localPort) }
    }

    private fun listening(port: Int) = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) } }.isSuccess

    private fun openSettings() {
        ui.onNode(hasText("Settings") and isSelectable()).performClick()
    }

    @Test fun rotateAndRevokeCloseForwardsAndAuditRedacts() {
        tool("ssh.exec", """{"connection":"hostA","command":"echo passphrase=abc123"}""")

        forward(18022)
        openSettings()
        ui.reveal(hasText("Show")).performClick()
        ui.reveal(hasText("Rotate token")).performClick()
        ui.onNodeWithText("Rotate").performClick()
        TestEnv.waitFor("forward closed after rotate", 10_000) { !listening(18022) }

        forward(18023)
        ui.reveal(hasSetTextAction() and hasText("Agent name")).performTextInput("it-agent")
        ui.reveal(hasText("Create")).performClick()
        ui.reveal(hasText("Revoke")).performClick()
        TestEnv.waitFor("forward closed after revoke", 10_000) { !listening(18023) }

        ui.reveal(hasText("View audit log")).performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(hasText("ssh.forward_port", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val audit = ui.onAllNodes(hasText("ssh.exec", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("ssh.exec audited", audit.isNotEmpty())
        assertTrue("command redacted", ui.onAllNodes(hasText("[redacted", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue("no secret in audit", ui.onAllNodes(hasText("abc123", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }
}
