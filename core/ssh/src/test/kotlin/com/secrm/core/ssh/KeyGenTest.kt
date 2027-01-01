package com.secrm.core.ssh

import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.config.keys.AuthorizedKeyEntry
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.nio.file.Files
import java.security.PublicKey

/** Generated keys must sign in to a real SSH server. */
class KeyGenTest {
    private var server: SshServer? = null
    private val ssh = SshClientManager()

    @After fun stop() {
        ssh.shutdown()
        server?.stop(true)
    }

    private fun parse(line: String): PublicKey =
        AuthorizedKeyEntry.parseAuthorizedKeyEntry(line).resolvePublicKey(null, emptyMap(), null)

    /** Starts a server that accepts only [authorized] (an authorized_keys line) for user "tester". */
    private fun serve(authorized: String): Int {
        val allowed = parse(authorized)
        val port = ServerSocket(0).use { it.localPort }
        server = SshServer.setUpDefaultServer().apply {
            setPort(port)
            keyPairProvider = SimpleGeneratorHostKeyProvider(Files.createTempDirectory("keygen").resolve("host.ser"))
            publickeyAuthenticator = PublickeyAuthenticator { u, key, _ -> u == "tester" && KeyUtils.compareKeys(key, allowed) }
            start()
        }
        return port
    }

    private fun signsIn(key: GeneratedKey) = runBlocking {
        val port = serve(key.publicKey)
        ssh.connect(SshConfig(
            host = "127.0.0.1", port = port, username = "tester", auth = SshAuth.Key(key.privatePem, null),
            connectTimeoutMs = 5_000, hostKey = requireNotNull(ssh.scanHostKey("127.0.0.1", port)),
        ))
    }

    @Test fun anEd25519KeySignsIn() {
        val key = KeyGen.generate(KeyKind.ED25519, "phone ed25519")
        assertTrue(key.privatePem.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
        assertTrue(key.publicKey, key.publicKey.matches(Regex("ssh-ed25519 [A-Za-z0-9+/=]+ phone ed25519")))
        assertEquals(KeyUtils.getFingerPrint(parse(key.publicKey)),
            KeyGen.fingerprint(key.publicKey))
        assertTrue("connect failed: ${ssh.recentLog().take(800)}", signsIn(key))
    }

    @Test fun anRsa4096KeySignsIn() {
        val key = KeyGen.generate(KeyKind.RSA_4096, "old-server")
        assertEquals("ssh-rsa", key.algorithm)
        assertTrue(key.publicKey.startsWith("ssh-rsa AAAAB3NzaC1yc2E"))
        assertTrue("connect failed: ${ssh.recentLog().take(800)}", signsIn(key))
    }

    @Test fun theCommentStaysOnOneLineAndEachKeyIsNew() {
        val a = KeyGen.generate(KeyKind.ED25519, " two\nlines ")
        val b = KeyGen.generate(KeyKind.ED25519, "x")
        assertTrue(a.publicKey, a.publicKey.endsWith(" two lines"))
        assertNotEquals(KeyGen.fingerprint(a.publicKey), KeyGen.fingerprint(b.publicKey))
        assertNull(KeyGen.fingerprint("not a key"))
    }
}
