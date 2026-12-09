package com.secrm.core.ssh.tools

import com.secrm.core.ssh.isPrivateIpv4
import com.secrm.core.ssh.localIpv4Addresses

/** Stored in [SavedConnection.routeByNetwork] for a direct connection. */
internal const val DIRECT = "direct"

/** The phone's private IPv4 /24 on a physical interface, e.g. "192.168.8", or null if it has none. */
internal fun currentNetworkKey(): String? = localIpv4Addresses(skipTunnels = true)
    .map { it.hostAddress.orEmpty() }
    .filter(::isPrivateIpv4)
    .map { it.substringBeforeLast('.') }
    .sorted()
    .firstOrNull()

/** Whether this phone has an IPv4 address on the same /24 as [host]. Hostnames and other networks count as not local. */
internal fun onLocalNetwork(host: String): Boolean {
    val target = host.split('.').map { it.toIntOrNull() ?: return false }
    if (target.size != 4) return false
    return localIpv4Addresses()
        .any { a -> a.address.take(3).map { it.toInt() and 0xff } == target.take(3) }
}

/**
 * Routes to try, in order; a null entry is a direct connection. A host with a set [via] has only that route.
 * Otherwise the default order is direct then [fallback], or [fallback] first off the host's own network. The
 * route that worked on this network before ([remembered], or [DIRECT]) goes first when it is one of those.
 */
internal fun orderRoutes(via: String?, fallback: String?, onHostNetwork: Boolean, remembered: String?): List<String?> {
    if (via != null) return listOf(via)
    // A null entry is direct; listOfNotNull would drop it, so the lists are built with it kept.
    val defaults: List<String?> = when {
        fallback == null -> listOf(null)
        onHostNetwork -> listOf(null, fallback)
        else -> listOf(fallback, null)
    }
    val wanted: String? = remembered?.let { if (it == DIRECT) null else it }
    return if (remembered != null && defaults.contains(wanted)) listOf(wanted) + defaults.filterNot { it == wanted }
    else defaults
}
