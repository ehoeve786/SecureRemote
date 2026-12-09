package com.secrm.core.ssh.tools

import com.secrm.core.ssh.isPrivateIpv4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkRoutesTest {
    @Test fun aFixedRouteIsTheOnlyOne() {
        assertEquals(listOf("tailscale"), orderRoutes("tailscale", null, onHostNetwork = false, remembered = null))
    }

    @Test fun offTheHostNetworkTheFallbackComesFirst() {
        assertEquals(listOf("wireguard", null), orderRoutes(null, "wireguard", onHostNetwork = false, remembered = null))
    }

    @Test fun onTheHostNetworkDirectComesFirst() {
        assertEquals(listOf(null, "wireguard"), orderRoutes(null, "wireguard", onHostNetwork = true, remembered = null))
    }

    @Test fun aRememberedRouteMovesToTheFront() {
        assertEquals(listOf("wireguard", null), orderRoutes(null, "wireguard", onHostNetwork = true, remembered = "wireguard"))
        assertEquals(listOf(null, "wireguard"), orderRoutes(null, "wireguard", onHostNetwork = false, remembered = DIRECT))
    }

    @Test fun aRememberedRouteNoLongerOfferedIsIgnored() {
        assertEquals(listOf(null, "wireguard"), orderRoutes(null, "wireguard", onHostNetwork = true, remembered = "tailscale"))
    }

    @Test fun withoutAFallbackOnlyDirectIsTried() {
        assertEquals(listOf<String?>(null), orderRoutes(null, null, onHostNetwork = true, remembered = null))
    }

    // Host-key scans and connects share SavedConnection.routes; a direct host with no fallback must still be tried.
    @Test fun aDirectOnlyHostIsTriedDirect() {
        val conn = SavedConnection(name = "nas", host = "203.0.113.7", user = "root")
        assertEquals(listOf<String?>(null), conn.routes(netKey = null))
        assertEquals(listOf<String?>(null), conn.routes(netKey = "192.168.8"))
    }

    @Test fun savedRoutesFollowTheConnectOrder() {
        val pinned = SavedConnection(name = "a", host = "203.0.113.7", user = "u", via = "tailscale", fallbackVia = "wireguard")
        assertEquals(listOf("tailscale"), pinned.routes(netKey = null))
        // 203.0.113.0/24 is never the phone's own network, so the fallback leads, then direct.
        val away = SavedConnection(name = "b", host = "203.0.113.7", user = "u", fallbackVia = "wireguard")
        assertEquals(listOf("wireguard", null), away.routes(netKey = null))
        val remembered = away.copy(routeByNetwork = mapOf("192.168.8" to DIRECT))
        assertEquals(listOf(null, "wireguard"), remembered.routes(netKey = "192.168.8"))
    }

    @Test fun privateAddressesAreRecognised() {
        assertTrue(isPrivateIpv4("192.168.8.1"))
        assertTrue(isPrivateIpv4("172.20.0.5"))
        assertFalse(isPrivateIpv4("8.8.8.8"))
        assertFalse(isPrivateIpv4("100.64.1.2"))
    }
}
