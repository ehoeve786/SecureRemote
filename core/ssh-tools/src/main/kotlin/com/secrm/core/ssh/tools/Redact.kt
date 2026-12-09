package com.secrm.core.ssh.tools

import com.secrm.core.domain.SecretText
import com.secrm.core.ssh.SshAuth

/**
 * Removes credentials from text an agent is about to read: the connection's own secrets wherever they
 * appear, then the shared [SecretText] patterns (PEM private keys, `password=`-style assignments, bearer values).
 */
object Redact {
    private const val MARK = SecretText.MARK
    // Every non-empty secret is scrubbed, however short. A short password can match common text; that is accepted.
    private const val MIN_SECRET = 1

    /** Every secret the connection carries, for [text] to be scrubbed of. */
    fun secretsOf(auth: SshAuth): List<String> = when (auth) {
        is SshAuth.Password -> listOf(auth.password)
        is SshAuth.Key -> listOfNotNull(auth.pem, auth.passphrase)
    }

    fun text(text: String, secrets: Collection<String>): String {
        var s = text
        // Longest first, so a secret that contains a shorter one is removed whole.
        secrets.filter { it.length >= MIN_SECRET }.sortedByDescending { it.length }
            .forEach { s = s.replace(it, MARK) }
        return SecretText.scrub(s)
    }
}
