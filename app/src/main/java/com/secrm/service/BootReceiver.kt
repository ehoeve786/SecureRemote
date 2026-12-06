package com.secrm.service

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log

/**
 * Starts the MCP server after the first unlock, and again after an app update.
 * Not direct-boot aware: the encrypted store is unavailable until the user unlocks.
 * The manifest entry stays disabled until the owner turns on start-on-boot, so a reboot
 * does not start the process for everyone.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!BootStart.handles(intent?.action)) {
            Log.i(TAG, "Ignoring ${intent?.action}")
            return
        }
        try {
            McpServerService.startFromBoot(context)
        } catch (e: Exception) {
            // A refused foreground start must not crash the process; Android would retry the broadcast.
            Log.w(TAG, "Boot receiver failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "BootReceiver"

        /** Manifest default is off. [PackageManager.DONT_KILL_APP] so toggling it does not kill MCP. */
        fun setComponentEnabled(ctx: Context, on: Boolean) {
            val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            ctx.packageManager.setComponentEnabledSetting(
                ComponentName(ctx, BootReceiver::class.java),
                state,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}

/** Which broadcasts may start MCP, and when they actually should. Kept free of Android types so tests can call it. */
internal object BootStart {
    const val BOOT_COMPLETED = "android.intent.action.BOOT_COMPLETED"
    const val QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON"
    const val HTC_QUICKBOOT = "com.htc.intent.action.QUICKBOOT_POWERON"
    const val MY_PACKAGE_REPLACED = "android.intent.action.MY_PACKAGE_REPLACED"

    val ACTIONS: Set<String> = setOf(BOOT_COMPLETED, QUICKBOOT, HTC_QUICKBOOT, MY_PACKAGE_REPLACED)

    fun handles(action: String?): Boolean = action in ACTIONS

    /** Owner opted in, Tailscale is turned on, and the server is not already up. */
    fun shouldLaunch(startOnBoot: Boolean, tailscaleEnabled: Boolean, alreadyRunning: Boolean): Boolean =
        startOnBoot && tailscaleEnabled && !alreadyRunning
}
