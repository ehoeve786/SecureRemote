package com.secrm.core.ssh

import java.net.Inet4Address
import java.net.NetworkInterface

/** 10/8, 172.16/12 or 192.168/16. */
fun isPrivateIpv4(ip: String): Boolean {
    val p = ip.split('.').map { it.toIntOrNull() ?: return false }
    return p.size == 4 && (p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31))
}

/**
 * The phone's IPv4 addresses on interfaces that are up and not loopback. With [skipTunnels], VPN and tunnel
 * interfaces are left out, since their addresses say nothing about the network the phone is on.
 */
fun localIpv4Addresses(skipTunnels: Boolean = false): List<Inet4Address> =
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) && !(skipTunnels && isTunnel(it.name)) }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()

private fun isTunnel(name: String) = name.startsWith("tun") || name.startsWith("wg") || name.startsWith("tailscale")
