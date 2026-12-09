package com.secrm

import com.secrm.core.ssh.tools.SavedConnection
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectFailureTest {
    private val conn = SavedConnection(name = "GitHub", host = "github.com", port = 22, user = "git")

    @Test fun aRefusedLoginNamesTheAccount() {
        val want = "Authentication failed for git@github.com. Check the password or key."
        assertEquals(want, connectFailure(conn, "Auth fail for methods 'publickey,password'"))
        assertEquals(want, connectFailure(conn, "Auth cancel"))
    }

    @Test fun otherErrorsPassThrough() {
        assertEquals("connection is closed by foreign host", connectFailure(conn, "connection is closed by foreign host"))
        assertEquals("SSH connect failed", connectFailure(conn, null))
    }
}
