package com.secrm.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BootStartTest {
    @Test fun handlesBootUpdateAndVendorQuickBootOnly() {
        assertTrue(BootStart.handles(BootStart.BOOT_COMPLETED))
        assertTrue(BootStart.handles(BootStart.QUICKBOOT))
        assertTrue(BootStart.handles(BootStart.HTC_QUICKBOOT))
        assertTrue(BootStart.handles(BootStart.MY_PACKAGE_REPLACED))
        assertFalse(BootStart.handles("android.intent.action.LOCKED_BOOT_COMPLETED"))
        assertFalse(BootStart.handles("android.intent.action.PACKAGE_REPLACED"))
        assertFalse(BootStart.handles("android.intent.action.USER_UNLOCKED"))
        assertFalse(BootStart.handles(null))
        assertFalse(BootStart.handles(""))
    }

    @Test fun launchesOnlyWhenOptedInTailscaleOnAndNotAlreadyRunning() {
        assertTrue(BootStart.shouldLaunch(startOnBoot = true, tailscaleEnabled = true, alreadyRunning = false))
        assertFalse(BootStart.shouldLaunch(startOnBoot = false, tailscaleEnabled = true, alreadyRunning = false))
        assertFalse(BootStart.shouldLaunch(startOnBoot = true, tailscaleEnabled = false, alreadyRunning = false))
        assertFalse(BootStart.shouldLaunch(startOnBoot = true, tailscaleEnabled = true, alreadyRunning = true))
        assertFalse(BootStart.shouldLaunch(startOnBoot = false, tailscaleEnabled = false, alreadyRunning = false))
    }

    @Test fun manifestRegistersThoseActionsAndNotDirectBoot() {
        val manifest = manifestText()
        for (action in BootStart.ACTIONS) assertTrue(action, manifest.contains("\"$action\""))
        assertTrue(manifest.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
        assertTrue(manifest.contains("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertTrue(manifest.contains(".service.BootReceiver"))
        assertTrue(manifest.contains("android:directBootAware=\"false\""))
        assertTrue(manifest.contains("android:enabled=\"false\""))
        // The comment may name the action; the receiver must not register it.
        assertFalse(manifest.contains("android.intent.action.LOCKED_BOOT_COMPLETED"))
    }

    private fun manifestText(): String {
        val candidates = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
        val file = candidates.firstOrNull { it.isFile }
            ?: error("AndroidManifest.xml not found from ${File(".").absolutePath}")
        return file.readText()
    }
}
