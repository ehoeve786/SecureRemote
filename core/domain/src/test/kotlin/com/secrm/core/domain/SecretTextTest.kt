package com.secrm.core.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class SecretTextTest {
    @Test fun scrubsPassphraseAssignmentsInBothPaths() {
        assertEquals("passphrase=[REDACTED]", SecretText.scrub("passphrase=hunter2"))
        assertEquals("passphrase=[REDACTED]", SecretText.scrubForAudit("passphrase=hunter2"))
    }

    @Test fun scrubsPemAndBearer() {
        val pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----"
        assertEquals("k [REDACTED]", SecretText.scrub("k $pem"))
        assertEquals("Authorization: Bearer [REDACTED]", SecretText.scrubForAudit("Authorization: bearer abc.def"))
    }

    @Test fun longRunsAreScrubbedOnlyForTheAudit() {
        val sha = "0123456789abcdef0123456789abcdef01234567"
        assertEquals("commit $sha", SecretText.scrub("commit $sha"))
        assertEquals("commit [REDACTED]", SecretText.scrubForAudit("commit $sha"))
    }
}
