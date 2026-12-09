package com.secrm.core.ssh.tools

import com.secrm.core.ssh.SshAuth
import com.secrm.core.ssh.SshClientManager
import com.secrm.core.ssh.SshConfig
import kotlinx.serialization.Serializable

@Serializable
data class SavedConnection(
    val name: String,
    val host: String,
    val port: Int = 22,
    val user: String,
    val authMethod: AuthMethod = AuthMethod.PASSWORD,
    val password: String = "",
    val keyId: String? = null,
    /** Private network to route through ("tailscale" or "wireguard"), or null for direct. */
    val via: String? = null,
    /**
     * Tried when a direct connection (via == null) cannot reach the host: the private network to route through.
     * Lets one saved host work both on the home LAN and away from it.
     */
    val fallbackVia: String? = null,
    /** The route that last worked on each private network, keyed by its /24 (see [currentNetworkKey]); "direct" or a route name. */
    val routeByNetwork: Map<String, String> = emptyMap(),
    /** Host key (base64) trusted on first connect; also how the device is found if its IP changes. */
    val hostKey: String? = null,
    /** Opt-in: a connection is not reachable over MCP until its owner enables it. */
    val allowMcpExec: Boolean = false,
    val allowMcpRead: Boolean = false,
    /** Opt-in: lets an MCP connect search the phone's networks for this host if its address changed (pinned key only). */
    val allowMcpRediscover: Boolean = false,
    /** Seconds between keepalive probes. 5 for a server that drops quiet clients fast (ClientAliveInterval 10); longer saves battery. */
    val keepaliveSeconds: Int = DEFAULT_KEEPALIVE_SECONDS,
)

/** Keepalive interval for hosts saved before the setting existed, and for new ones. */
const val DEFAULT_KEEPALIVE_SECONDS = 15

/** The choices the host editor offers. */
val KEEPALIVE_CHOICES = listOf(5, 15, 30, 60)

interface SavedConnections {
    fun list(): List<SavedConnection>
    fun save(connection: SavedConnection)
    fun find(name: String): SavedConnection?

    /**
     * Applies [change] to the record named [name] as one read-modify-write. Implementations that can be called
     * from several threads should make this atomic; the default is not.
     */
    fun update(name: String, change: (SavedConnection) -> SavedConnection) {
        val current = find(name) ?: return
        val next = change(current)
        if (next != current) save(next)
    }

    /**
     * Return the private key PEM for a saved key id, or null. Implemented by
     * the app module's KeyRepository; ssh-tools only needs the string.
     */
    fun privateKeyFor(keyId: String): String?

    /** Passphrase for a saved key id, or empty. */
    fun keyPassphraseFor(keyId: String): String?
}

/**
 * The credentials [conn] signs in with: its password, or its saved key and passphrase. Null when its key is not
 * assigned or no longer in the store. The app, jobs, the plugin and MCP all build credentials here.
 */
fun SavedConnections.authFor(conn: SavedConnection): SshAuth? = when (conn.authMethod) {
    AuthMethod.PASSWORD -> SshAuth.Password(conn.password)
    AuthMethod.SAVED_KEY -> conn.keyId?.let { id ->
        privateKeyFor(id)?.let { SshAuth.Key(it, keyPassphraseFor(id)?.takeIf(String::isNotBlank)) }
    }
}

/**
 * The routes a connect to this host tries, in order; a null entry is direct. Host-key scans use the same list,
 * so a host the app can connect to is also one it can scan. [netKey] is the phone's current network.
 */
fun SavedConnection.routes(netKey: String? = currentNetworkKey()): List<String?> =
    orderRoutes(via, fallbackVia, onLocalNetwork(host), netKey?.let { routeByNetwork[it] })

/**
 * Connects to a saved connection, pinned to its host key. A host with no key yet is pinned only to
 * [approvedKey], the key the owner checked in the app; any other key is refused. With [allowRediscover],
 * a failed direct connect follows the device to its new address by host key and saves it.
 */
suspend fun SshClientManager.connectSaved(
    conn: SavedConnection,
    auth: SshAuth,
    saved: SavedConnections,
    /** On for the owner's app and plugin; MCP passes the connection's [SavedConnection.allowMcpRediscover], off by default. */
    allowRediscover: Boolean = true,
    approvedKey: String? = null,
): Boolean {
    val netKey = currentNetworkKey()
    for (route in conn.routes(netKey)) {
        // Only the direct attempt may search for a moved host; a tunnel attempt never probes the network.
        if (connectOn(conn, route, auth, saved, allowRediscover && route == null, approvedKey)) {
            rememberRoute(conn, netKey, route, saved)
            return true
        }
    }
    return false
}

/** Records the route that worked on this network, read from the latest saved record so no other change is lost. */
internal fun rememberRoute(conn: SavedConnection, netKey: String?, route: String?, saved: SavedConnections) {
    if (netKey == null || conn.via != null) return
    val key = route ?: DIRECT
    saved.update(conn.name) { latest ->
        if (latest.routeByNetwork[netKey] == key) latest else latest.copy(routeByNetwork = latest.routeByNetwork + (netKey to key))
    }
}

private suspend fun SshClientManager.connectOn(
    conn: SavedConnection,
    via: String?,
    auth: SshAuth,
    saved: SavedConnections,
    allowRediscover: Boolean,
    approvedKey: String?,
): Boolean {
    fun cfg(host: String, key: String) = SshConfig(
        host = host, port = conn.port, username = conn.user, auth = auth, via = via, hostKey = key,
        keepaliveMs = conn.keepaliveSeconds.coerceIn(5, 300) * 1000,
    )
    val pinned = conn.hostKey ?: run {
        val seen = scanHostKey(conn.host, conn.port, via) ?: return false
        if (seen != approvedKey) return false
        seen
    }
    if (connect(cfg(conn.host, pinned))) {
        // On the latest record, not the copy taken before the connect, so an owner edit made meanwhile is kept.
        if (conn.hostKey == null) saved.update(conn.name) { it.copy(hostKey = it.hostKey ?: pinned) }
        return true
    }
    val moved = (if (allowRediscover && via == null) rediscover(conn.host, conn.port, pinned) else null)
        ?: return false
    saved.update(conn.name) { it.copy(host = moved) }
    return connect(cfg(moved, pinned))
}
