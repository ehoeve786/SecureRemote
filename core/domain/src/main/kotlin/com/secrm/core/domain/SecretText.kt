package com.secrm.core.domain

/**
 * Credential patterns scrubbed from tool output agents read (`Redact`) and from the MCP audit log (`McpAuditLog`).
 * One list, so the two cannot drift apart.
 */
object SecretText {
    const val MARK = "[REDACTED]"

    private val pem = Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----")
    private val assignment = Regex("(?i)\\b(pass(word)?|passphrase|secret|token|api[_-]?key)(\\s*[:=]\\s*)\\S+")
    private val bearer = Regex("(?i)bearer\\s+[A-Za-z0-9._~+/-]+=*")
    // Audit only: tool output keeps long runs, because agents need the git SHAs and checksums they look like.
    private val longBlob = Regex("[A-Za-z0-9+/]{40,}={0,2}")

    /** PEM private keys, `password=`/`token:`-style assignments (the name is kept), and bearer values. */
    fun scrub(text: String): String {
        val s = assignment.replace(pem.replace(text, MARK)) { "${it.groupValues[1]}${it.groupValues[3]}$MARK" }
        return bearer.replace(s, "Bearer $MARK")
    }

    /** [scrub], plus any 40+ character base64 or hex run: in tool arguments those are keys and tokens. */
    fun scrubForAudit(text: String): String = longBlob.replace(scrub(text), MARK)
}
