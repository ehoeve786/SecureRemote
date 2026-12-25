package com.secrm.core.server.http

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class McpOAuthTest {
    private val verifier = "verifier-with-enough-entropy-0123456789abcdef"
    private val challenge = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    private val redirect = "https://claude.ai/api/mcp/auth_callback"

    private class Clock(var t: Long = System.currentTimeMillis()) { fun now() = t }

    private fun newOAuth(store: Array<String?> = arrayOfNulls(1), clock: Clock = Clock()) =
        McpOAuth({ store[0] }, { store[0] = it }, clock::now)

    /** Runs the pairing step and returns the authorization code, or null. */
    private fun pair(oauth: McpOAuth, code: String, ch: String = challenge) = oauth.authorize(code, ch, redirect)

    private fun exchange(oauth: McpOAuth, code: String, v: String = verifier) =
        oauth.token(mapOf("grant_type" to "authorization_code", "code" to code, "code_verifier" to v, "redirect_uri" to redirect))

    @Test fun fullPkceFlowIssuesUsableTokens() {
        val oauth = newOAuth()
        val pairing = oauth.newPairingCode()
        val code = requireNotNull(pair(oauth, pairing))
        val (access, refresh) = requireNotNull(exchange(oauth, code))
        assertTrue(oauth.isValid(access))
        assertFalse("refresh token must not work as an access token", oauth.isValid(refresh))
    }

    @Test fun pairingCodeIsSingleUse() {
        val oauth = newOAuth()
        val pairing = oauth.newPairingCode()
        requireNotNull(pair(oauth, pairing))
        assertNull(pair(oauth, pairing))
    }

    @Test fun wrongGuessesDoNotCancelThePairingCode() {
        val oauth = newOAuth()
        val pairing = oauth.newPairingCode()
        repeat(5) { assertNull(pair(oauth, "WRONG")) }
        requireNotNull(pair(oauth, pairing))
    }

    @Test fun pairingCodeIsCaseAndWhitespaceTolerant() {
        val oauth = newOAuth()
        val pairing = oauth.newPairingCode()
        requireNotNull(pair(oauth, "  ${pairing.lowercase()} "))
    }

    @Test fun pairingCodeExpiresAfterTenMinutes() {
        val clock = Clock()
        val oauth = newOAuth(clock = clock)
        val pairing = oauth.newPairingCode()
        clock.t += 10 * 60_000L + 1
        assertNull(pair(oauth, pairing))
    }

    @Test fun authorizationCodeExpiresAfterAMinute() {
        val clock = Clock()
        val oauth = newOAuth(clock = clock)
        val code = requireNotNull(pair(oauth, oauth.newPairingCode()))
        clock.t += 60_001L
        assertNull(exchange(oauth, code))
    }

    @Test fun wrongVerifierFailsAndBurnsTheCode() {
        val oauth = newOAuth()
        val code = requireNotNull(pair(oauth, oauth.newPairingCode()))
        assertNull(exchange(oauth, code, v = "not-the-verifier"))
        assertNull(exchange(oauth, code))
    }

    @Test fun redirectMismatchIsRejected() {
        val oauth = newOAuth()
        val code = requireNotNull(pair(oauth, oauth.newPairingCode()))
        assertNull(oauth.token(mapOf("grant_type" to "authorization_code", "code" to code,
            "code_verifier" to verifier, "redirect_uri" to "https://claude.com/other")))
    }

    @Test fun refreshTokenRotatesAndOldOneStopsWorking() {
        val clock = Clock()
        val oauth = newOAuth(clock = clock)
        val (_, refresh1) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        val (access2, refresh2) = requireNotNull(oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh1)))
        assertTrue(oauth.isValid(access2))
        clock.t += 31_000
        assertNull("a refresh token is single-use", oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh1)))
        assertFalse("replaying a rotated token after the grace window revokes its whole family", oauth.isValid(access2))
        assertNull("the live refresh token dies with its family", oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh2)))
    }

    @Test fun retryWithinGraceWindowGetsTheNextPair() {
        val oauth = newOAuth(clock = Clock())
        val (_, refresh1) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        requireNotNull(oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh1)))
        // The first response was lost, so the client sends the same refresh token again.
        val (access3, _) = requireNotNull(oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh1)))
        assertTrue("a benign retry keeps the session", oauth.isValid(access3))
    }

    @Test fun retryWithinGraceWindowLeavesOnlyOnePairLive() {
        val oauth = newOAuth(clock = Clock())
        val (_, refresh1) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        val (access2, refresh2) = requireNotNull(oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh1)))
        // A stolen copy of refresh1 is replayed within the grace window.
        val (access3, _) = requireNotNull(oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh1)))
        assertFalse("the first pair's access token is gone", oauth.isValid(access2))
        assertNull("its refresh token no longer works", oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh2)))
        assertFalse("using it is treated as theft and revokes the family", oauth.isValid(access3))
    }

    @Test fun omittedRedirectUriIsRejectedWhenAuthorizeSentOne() {
        val oauth = newOAuth()
        val code = requireNotNull(pair(oauth, oauth.newPairingCode()))
        assertNull(oauth.token(mapOf("grant_type" to "authorization_code", "code" to code, "code_verifier" to verifier)))
    }

    @Test fun replayedRefreshTokenRevokesFamilyEvenAfterRotationChain() {
        val clock = Clock()
        val oauth = newOAuth(clock = clock)
        val (_, r1) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        val (_, r2) = requireNotNull(oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to r1)))
        val (a3, _) = requireNotNull(oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to r2)))
        clock.t += 31_000
        oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to r1)) // stolen copy replayed after the grace window
        assertFalse(oauth.isValid(a3))
    }

    @Test fun separateSessionsHaveSeparateFamilies() {
        val oauth = newOAuth()
        val (_, r1) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        val (a2, _) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to r1))
        oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to r1))
        assertTrue("another client's session is untouched", oauth.isValid(a2))
    }

    @Test fun presentingAccessTokenAsRefreshDoesNotRevokeIt() {
        val oauth = newOAuth()
        val (access, _) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        assertNull(oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to access)))
        assertTrue("access token must survive a misused refresh request", oauth.isValid(access))
    }

    @Test fun accessTokenExpiresAfterAnHour() {
        val clock = Clock()
        val oauth = newOAuth(clock = clock)
        val (access, _) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        clock.t += 60 * 60_000L + 1
        assertFalse(oauth.isValid(access))
    }

    @Test fun unknownGrantAndMissingParamsAreRejected() {
        val oauth = newOAuth()
        assertNull(oauth.token(mapOf("grant_type" to "password")))
        assertNull(oauth.token(mapOf("grant_type" to "refresh_token")))
        assertNull(oauth.token(emptyMap()))
    }

    @Test fun tokensPersistAsHashesOnly() {
        val store = arrayOfNulls<String>(1)
        val oauth = newOAuth(store)
        val (access, refresh) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        val saved = requireNotNull(store[0])
        assertFalse("raw access token must not be stored", saved.contains(access))
        assertFalse("raw refresh token must not be stored", saved.contains(refresh))

        val reloaded = McpOAuth({ saved }, { store[0] = it })
        assertTrue("tokens survive a restart", reloaded.isValid(access))
    }

    @Test fun revokeAllDisconnectsEveryClient() {
        val store = arrayOfNulls<String>(1)
        val oauth = newOAuth(store)
        val (access, _) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        oauth.revokeAll()
        assertFalse(oauth.isValid(access))
        assertEquals("", store[0])
    }

    @Test fun onlyKnownAppRedirectsAreAllowed() {
        listOf(
            "https://claude.ai/api/mcp/auth_callback",
            "https://claude.com/api/mcp/auth_callback",
            "https://grok.com/connectors-oauth-exchange-code/",
            "https://grok.com/connectors-oauth-exchange-code",
            "https://GROK.com/connectors-oauth-exchange-code/",
            "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc123",
            "https://OAUTH-REDIRECT.GOOGLEUSERCONTENT.COM/r/user_bound_custom-mcp-f07df11e5ce5c79a3112e9a3",
            "https://oauth-redirect.googleusercontent.com/a/user_bound_custom-mcp-f07df11e5ce5c79a3112e9a3",
            "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-f07df11e5ce5c79a3112e9a3-phone_tail1_ts_net",
        ).forEach { assertTrue(it, McpOAuth.allowedRedirect(it)) }
        listOf(
            "http://grok.com/connectors-oauth-exchange-code/",
            "https://grok.com.evil.com/connectors-oauth-exchange-code/",
            "https://evilgrok.com/connectors-oauth-exchange-code/",
            "https://x.grok.com/connectors-oauth-exchange-code/",
            "https://grok.com/connectors-oauth-exchange-code/evil",
            "https://grok.com/connectors-oauth-exchange-code//",
            "https://grok.com/api/mcp/auth_callback",
            "https://claude.ai/connectors-oauth-exchange-code/",
            "https://grok.com/connectors-oauth-exchange-code/?next=https://evil.com",
            "https://grok.com/connectors-oauth-exchange-code/#x",
            "https://evil.com@grok.com/connectors-oauth-exchange-code/",
            "https://grok.com:8443/connectors-oauth-exchange-code/",
            "https://grok.com/connectors-oauth-exchange-code/../api",
            "https://claude.ai/api/mcp/auth_callback/",
            "http://claude.ai/callback",
            "https://claude.ai.evil.com/callback",
            "https://evil.com/?https://claude.ai",
            "http://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc123",
            "https://oauth-redirect.googleusercontent.com.evil.com/r/user_bound_custom-mcp-abc123",
            "https://x.oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc123",
            "https://evil.com@oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc123",
            "https://oauth-redirect.googleusercontent.com:8443/r/user_bound_custom-mcp-abc123",
            "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-",
            "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc/extra",
            "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc..def",
            "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc%20def",
            "https://oauth-redirect.googleusercontent.com/r/other-abc123",
            "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-my_connector.v1",
            "https://oauth-redirect.googleusercontent.com/x/user_bound_custom-mcp-abc123",
            "https://oauth-redirect.googleusercontent.com/r/x-user_bound_custom-mcp-abc123",
            "https://oauth-redirect.googleusercontent.com/r/..%2Fuser_bound_custom-mcp-abc123",
            "https://evil.googleusercontent.com/r/user_bound_custom-mcp-abc123",
            "https://oauth-redirect-sandbox.googleusercontent.com/r/user_bound_custom-mcp-f07df11e5ce5c79a3112e9a3",
            "https://oauth-redirect-test.googleusercontent.com/a/user_bound_custom-mcp-f07df11e5ce5c79a3112e9a3",
            "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc123?next=https://evil.com",
            "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc123#x",
            "https://grok.com/r/user_bound_custom-mcp-abc123",
            "not a uri",
        ).forEach { assertFalse(it, McpOAuth.allowedRedirect(it)) }
        assertFalse(McpOAuth.allowedRedirect(null))
    }

    @Test fun currentOrNewPairingCodeKeepsALiveCodeUntilItExpiresOrIsUsed() {
        val clock = Clock()
        val oauth = newOAuth(clock = clock)
        val first = oauth.currentOrNewPairingCode()
        assertEquals("a second tap keeps the code in use", first, oauth.currentOrNewPairingCode())
        clock.t += 11 * 60_000L
        val second = oauth.currentOrNewPairingCode()
        assertTrue("an expired code is replaced", second != first)
        assertTrue(pair(oauth, second) != null)
        assertTrue("a used code is replaced", oauth.currentOrNewPairingCode() != second)
    }

    @Test fun geminiSandboxAndTestRelaysRegisterButNeverGetACode() {
        val test = "https://oauth-redirect-test.googleusercontent.com/r/user_bound_custom-mcp-f07df11e5ce5c79a3112e9a3"
        assertTrue(McpOAuth.registrable(test))
        assertFalse(McpOAuth.allowedRedirect(test))
        assertEquals(McpOAuth.OTHER_CLIENT, McpOAuth.clientName(test))
        assertFalse(McpOAuth.registrable("https://oauth-redirect-test.googleusercontent.com/r/other"))
    }

    @Test fun clientNameComesFromTheRedirectHost() {
        assertEquals("Claude", McpOAuth.clientName("https://claude.ai/api/mcp/auth_callback"))
        assertEquals("Claude", McpOAuth.clientName("https://claude.com/api/mcp/auth_callback"))
        assertEquals("Grok", McpOAuth.clientName("https://grok.com/connectors-oauth-exchange-code/"))
        assertEquals("Grok", McpOAuth.clientName("https://grok.com/connectors-oauth-exchange-code"))
        assertEquals("Gemini", McpOAuth.clientName("https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc123"))
        assertEquals(McpOAuth.OTHER_CLIENT, McpOAuth.clientName("https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-"))
        assertEquals(McpOAuth.OTHER_CLIENT, McpOAuth.clientName("https://evil.com/cb"))
        assertEquals(McpOAuth.OTHER_CLIENT, McpOAuth.clientName(null))
    }

    @Test fun tokensRememberWhichClientTheyWereIssuedTo() {
        val grok = "https://grok.com/connectors-oauth-exchange-code/"
        val gemini = "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-abc123"
        val store = arrayOfNulls<String>(1)
        val oauth = newOAuth(store)
        val (claudeAccess, _) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        val grokCode = requireNotNull(oauth.authorize(oauth.newPairingCode(), challenge, grok))
        val (grokAccess, grokRefresh) = requireNotNull(oauth.token(mapOf(
            "grant_type" to "authorization_code", "code" to grokCode, "code_verifier" to verifier, "redirect_uri" to grok)))
        val geminiCode = requireNotNull(oauth.authorize(oauth.newPairingCode(), challenge, gemini))
        val (geminiAccess, _) = requireNotNull(oauth.token(mapOf(
            "grant_type" to "authorization_code", "code" to geminiCode, "code_verifier" to verifier, "redirect_uri" to gemini)))
        assertEquals("Claude", oauth.clientOf(claudeAccess))
        assertEquals("Grok", oauth.clientOf(grokAccess))
        assertEquals("Gemini", oauth.clientOf(geminiAccess))
        assertNull("refresh token is not an access token", oauth.clientOf(grokRefresh))
        assertNull(oauth.clientOf("not-a-token"))
        assertEquals(listOf("Claude", "Gemini", "Grok"), oauth.connectedClients())

        // A refresh keeps the client, and so does a restart (the name is persisted with the token).
        val (refreshed, _) = requireNotNull(oauth.token(mapOf("grant_type" to "refresh_token", "refresh_token" to grokRefresh)))
        assertEquals("Grok", oauth.clientOf(refreshed))
        val reloaded = newOAuth(store)
        assertEquals("Grok", reloaded.clientOf(refreshed))
        assertEquals("Claude", reloaded.clientOf(claudeAccess))

        oauth.revokeAll()
        assertEquals(emptyList<String>(), oauth.connectedClients())
    }

    @Test fun tokensStoredBeforeTheClientFieldAreClaude() {
        val store = arrayOfNulls<String>(1)
        val oauth = newOAuth(store)
        val (access, _) = requireNotNull(exchange(oauth, requireNotNull(pair(oauth, oauth.newPairingCode()))))
        // Rewrite the store in the older four-field format: "hash kind expires family".
        store[0] = store[0]!!.lines().joinToString("\n") { it.split(' ').take(4).joinToString(" ") }
        assertEquals("Claude", newOAuth(store).clientOf(access))
    }

    @Test fun malformedStoredLinesAreSkippedAtStartup() {
        val oauth = McpOAuth({ "junk\nh1  123 f\nh2 a notanumber f\n" }, {})
        assertFalse(oauth.isValid("anything"))
    }
}
