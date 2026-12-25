package com.secrm.core.server.http

import com.secrm.core.domain.sha256Hex
import com.secrm.core.domain.sha256
import com.secrm.core.domain.constantTimeEquals
import java.net.URI
import java.security.SecureRandom
import java.util.Base64

/**
 * Minimal OAuth 2.1 server so claude.ai, Grok, and Gemini can add the MCP endpoint as a custom connector (they
 * cannot send a static bearer token). Dynamic client registration, authorization code with PKCE (S256
 * only) and rotating refresh tokens, after PocketPilot's AuthorizationServer. Approval is the
 * pairing code the app shows: only someone holding the phone can connect. Only Claude's, Grok's, and Gemini's
 * redirect URIs are accepted, and every token remembers which of them it was issued to (see
 * [clientName]). Tokens are kept as SHA-256 hashes through [load]/[save].
 *
 * Every token belongs to a family. Replaying a rotated refresh token revokes its whole family,
 * so a stolen refresh token ends the session instead of quietly coexisting with the live one.
 */
class McpOAuth(
    load: () -> String?,
    private val save: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val random = SecureRandom()

    /**
     * kind: 'a' access, 'r' live refresh, 'c' consumed refresh (kept to detect reuse). [client] is the
     * display name of the app the token was issued to, from its redirect URI (see [clientName]).
     */
    private data class Entry(val kind: Char, val expires: Long, val family: String, val client: String = CLAUDE)

    /**
     * Token hash → entry. Persisted as "hash kind expires family client" lines; the client name is the rest
     * of the line. Lines from before the client field were all issued to Claude, the only client allowed then.
     */
    private val tokens = HashMap<String, Entry>().apply {
        // A malformed line is skipped rather than failing construction, which runs at app start.
        load().orEmpty().lines().forEach { l ->
            runCatching {
                val f = l.split(' ')
                when {
                    f.size >= 5 -> put(f[0], Entry(f[1].single(), f[2].toLong(), f[3], f.drop(4).joinToString(" ")))
                    f.size == 4 -> put(f[0], Entry(f[1].single(), f[2].toLong(), f[3]))
                    f.size == 3 -> put(f[0], Entry(f[1].single(), f[2].toLong(), f[0])) // older format: no family
                }
            }
        }
    }

    private class Code(val challenge: String, val redirect: String, val expires: Long)
    private val codes = HashMap<String, Code>()

    private var pairing: String? = null
    private var pairingExpires = 0L

    /**
     * A new single-use pairing code, valid for 10 minutes. Guessing is bounded by the route's rate limit
     * (about 100 tries in that time against 31^8 codes), not a wrong-try lockout, which anyone who has
     * the public URL could trip to cancel the owner's code.
     */
    @Synchronized
    fun newPairingCode(): String =
        (1..8).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
            .also { pairing = it; pairingExpires = now() + 10 * MINUTE }

    @Synchronized
    fun isValid(token: String) = clientOf(token) != null

    /** The display name of the client a live access token was issued to ("Claude", "Grok", "Gemini"), or null if it is not valid. */
    @Synchronized
    fun clientOf(token: String): String? = clientOfHash(sha(token))

    /** [clientOf] for a token already hashed with `sha256Hex`, so one request hashes its bearer once. */
    @Synchronized
    fun clientOfHash(hash: String): String? = tokens[hash]?.takeIf { it.kind == 'a' && it.expires > now() }?.client

    /** Display names of the clients that are connected now (hold a live access or refresh token), sorted. */
    @Synchronized
    fun connectedClients(): List<String> =
        tokens.values.filter { (it.kind == 'a' || it.kind == 'r') && it.expires > now() }.map { it.client }.distinct().sorted()

    /** Disconnects every client. */
    @Synchronized
    fun revokeAll() { tokens.clear(); codes.clear(); persist() }

    /** Exchanges a correct pairing code for an authorization code, or returns null. */
    @Synchronized
    fun authorize(code: String, challenge: String, redirect: String): String? {
        codes.values.removeAll { it.expires < now() }
        val p = pairing
        if (p == null || now() > pairingExpires || !constantTimeEquals(code.trim().uppercase(), p)) return null
        pairing = null
        return token().also { codes[it] = Code(challenge, redirect, now() + MINUTE) }
    }

    /** The token endpoint. Returns (access, refresh), or null for invalid_grant. */
    @Synchronized
    fun token(params: Map<String, String?>): Pair<String, String>? {
        var family = token()
        var client: String
        var refreshedFrom: String? = null
        when (params["grant_type"]) {
            "authorization_code" -> {
                val c = params["code"]?.let(codes::remove) ?: return null
                val verifier = params["code_verifier"] ?: return null
                // RFC 7636 4.1: 43 to 128 characters.
                if (verifier.length !in 43..128) return null
                // RFC 6749 4.1.3: redirect_uri is required here when the authorize request sent one.
                if (c.expires < now() || params["redirect_uri"] != c.redirect) return null
                if (!constantTimeEquals(b64(sha256(verifier.toByteArray())), c.challenge)) return null
                client = clientName(c.redirect)
            }
            "refresh_token" -> {
                // Rotating: each refresh token works once. A consumed one coming back means it leaked,
                // so the whole family is revoked. Access tokens are not refresh tokens and never match here.
                val key = sha(params["refresh_token"] ?: return null)
                val r = tokens[key] ?: return null
                if (r.kind == 'c') {
                    // A retry just after a successful refresh (its response was lost) gets the next pair; a later reuse is a theft.
                    val consumed = consumedAt[key]
                    if (consumed == null || now() - consumed > REUSE_GRACE_MS) {
                        tokens.values.removeAll { it.family == r.family }
                        persist()
                        return null
                    }
                    // Only one pair may stay live: the one this retry gets. The first pair's access token goes, and its
                    // refresh token is marked used, so if both copies were real (one stolen) the other's next refresh
                    // revokes the family.
                    reissued.remove(key)?.let { (a, rf) ->
                        tokens.remove(a)
                        tokens[rf]?.let { tokens[rf] = it.copy(kind = 'c'); consumedAt.remove(rf) }
                    }
                } else {
                    if (r.kind != 'r' || r.expires < now()) return null
                    tokens[key] = r.copy(kind = 'c')
                    consumedAt[key] = now()
                }
                family = r.family
                client = r.client
                refreshedFrom = key
            }
            else -> return null
        }
        val access = token()
        val refresh = token()
        tokens.values.removeAll { it.expires < now() }
        consumedAt.values.removeAll { now() - it > REUSE_GRACE_MS }
        reissued.keys.retainAll(consumedAt.keys)
        tokens[sha(access)] = Entry('a', now() + HOUR, family, client)
        tokens[sha(refresh)] = Entry('r', now() + 30 * DAY, family, client)
        refreshedFrom?.let { reissued[it] = sha(access) to sha(refresh) }
        persist()
        return access to refresh
    }

    /** When each consumed refresh token was used. Not persisted: after a restart a reuse is treated as theft. */
    private val consumedAt = HashMap<String, Long>()

    /** Consumed refresh token hash to the (access, refresh) hashes its use issued, while a retry is still allowed. */
    private val reissued = HashMap<String, Pair<String, String>>()

    private fun persist() = save(tokens.entries.joinToString("\n") { "${it.key} ${it.value.kind} ${it.value.expires} ${it.value.family} ${it.value.client}" })
    private fun token() = b64(ByteArray(32).also(random::nextBytes))
    private fun sha(s: String) = sha256Hex(s)

    companion object {
        /** How long after a refresh a retry of the same refresh token is treated as a lost response, not a theft. */
        const val REUSE_GRACE_MS = 30_000L
        const val ACCESS_SECONDS = 3600
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
        private const val DAY = 24 * HOUR
        private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

        const val CLAUDE = "Claude"
        const val GROK = "Grok"
        const val GEMINI = "Gemini"
        /** Shown for a client whose redirect is neither in [CALLBACKS] nor Gemini's callback. */
        const val OTHER_CLIENT = "MCP client"

        private const val CLAUDE_CALLBACK_PATH = "/api/mcp/auth_callback"
        private const val GROK_CALLBACK_PATH = "/connectors-oauth-exchange-code"
        private const val GEMINI_CALLBACK_HOST = "oauth-redirect.googleusercontent.com"
        private const val GEMINI_CALLBACK_PREFIX = "/r/user_bound_custom-mcp-"
        private val GEMINI_CALLBACK_SUFFIX = Regex("[A-Za-z0-9._-]+")

        /**
         * The https callbacks that may receive a code, by host, with the client each one belongs to. Host and path
         * must match exactly; no query or fragment. Grok (web) sends its callback with a trailing slash
         * (https://grok.com/connectors-oauth-exchange-code/), so both forms are listed.
         */
        private val CALLBACKS: Map<String, Pair<String, Set<String>>> = mapOf(
            "claude.ai" to (CLAUDE to setOf(CLAUDE_CALLBACK_PATH)),
            "claude.com" to (CLAUDE to setOf(CLAUDE_CALLBACK_PATH)),
            "grok.com" to (GROK to setOf(GROK_CALLBACK_PATH, "$GROK_CALLBACK_PATH/")),
        )

        private fun isGeminiCallback(host: String?, path: String?): Boolean {
            if (host != GEMINI_CALLBACK_HOST || path == null || !path.startsWith(GEMINI_CALLBACK_PREFIX)) return false
            val suffix = path.removePrefix(GEMINI_CALLBACK_PREFIX)
            return suffix.isNotEmpty() && ".." !in suffix && GEMINI_CALLBACK_SUFFIX.matches(suffix)
        }

        private fun callback(uri: String?) = runCatching { URI(uri) }.getOrNull()?.takeIf {
            it.scheme == "https" && it.rawUserInfo == null && it.port == -1 && it.rawQuery == null && it.rawFragment == null
        }?.let { u ->
            val host = u.host?.lowercase()
            when {
                isGeminiCallback(host, u.path) -> GEMINI
                else -> CALLBACKS[host]?.takeIf { (_, paths) -> u.path in paths }?.first
            }
        }

        /** Claude's, Grok's, and Gemini's OAuth callbacks only. */
        fun allowedRedirect(uri: String?) = callback(uri) != null

        /** The display name of the app behind a redirect URI: "Claude", "Grok", "Gemini", or [OTHER_CLIENT]. */
        fun clientName(redirect: String?) = callback(redirect) ?: OTHER_CLIENT
    }
}
