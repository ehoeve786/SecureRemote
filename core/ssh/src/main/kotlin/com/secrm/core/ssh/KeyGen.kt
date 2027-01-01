package com.secrm.core.ssh

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * Key types the app can make. Ed25519 is the default; RSA 4096 is for servers that refuse Ed25519. The server must take
 * rsa-sha2 signatures (OpenSSH 7.2+): SHA-1 `ssh-rsa` is not offered.
 */
enum class KeyKind(val algorithm: String, val label: String, val shortName: String, internal val jschType: Int, internal val bits: Int) {
    ED25519("ssh-ed25519", "Ed25519 (recommended)", "ed25519", KeyPair.ED25519, 256),
    RSA_4096("ssh-rsa", "RSA 4096 (if a server refuses Ed25519)", "rsa", KeyPair.RSA, 4096),
}

/** A new key pair: the OpenSSH private key (not encrypted; the key store encrypts it) and the authorized_keys line. */
class GeneratedKey(val privatePem: String, val publicKey: String, val algorithm: String)

object KeyGen {
    /** Makes a key pair. RSA 4096 takes seconds on a phone: call off the main thread. */
    fun generate(kind: KeyKind, comment: String): GeneratedKey {
        val pair = KeyPair.genKeyPair(JSch(), kind.jschType, kind.bits)
        try {
            val private = ByteArrayOutputStream().also { pair.writeOpenSSHv1PrivateKey(it, null) }
                .toString(Charsets.US_ASCII.name())
            val blob = Base64.getEncoder().encodeToString(pair.publicKeyBlob)
            // The comment must stay on the key's one line.
            val public = "${kind.algorithm} $blob ${comment.replace(Regex("\\s+"), " ").trim()}".trim()
            return GeneratedKey(private, public, kind.algorithm)
        } finally {
            pair.dispose()
        }
    }

    /** The fingerprint `ssh-keygen -l` and GitHub show for an authorized_keys line, or null if it is not one. */
    fun fingerprint(publicKey: String): String? = runCatching {
        hostKeyFingerprint(publicKey.trim().split(Regex("\\s+"))[1])
    }.getOrNull()
}
