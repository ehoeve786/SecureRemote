package com.secrm

import android.os.Bundle
import androidx.activity.compose.setContent
import android.graphics.Color
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.fragment.app.FragmentActivity
import com.secrm.design.SecrmTheme
import com.secrm.design.isDark
import com.secrm.ui.KeystoreRecoveryPrompt
import com.secrm.ui.SecrmNavHost
import com.secrm.ui.applyScreenshotPolicy

/** FragmentActivity: required by BiometricPrompt. */
class MainActivity : FragmentActivity() {
    override fun onStart() {
        super.onStart()
        (application as SecureRemoteApp).sessions.onForeground()
    }

    override fun onStop() {
        super.onStop()
        // A rotation stops and starts the activity at once; that is not leaving the app.
        if (!isChangingConfigurations) (application as SecureRemoteApp).sessions.onBackground()
    }

    /** The owner tapped "Start" on the "AI client tried to connect" notice: the same as their Start in Settings. */
    private fun startIfAsked(i: android.content.Intent?) {
        if (i?.action == com.secrm.service.McpServerService.ACTION_START_FROM_NOTICE) {
            com.secrm.service.McpServerService.start(this)
            i.action = null // not again on recreate
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        startIfAsked(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A foreground service keeps the tailnet's network alive in the background (and serves Funnel). Only on a
        // fresh start, not a rotation, and not after the owner or the idle timer stopped it.
        // Start-on-boot is a separate setting (BootReceiver) and does not go through this flag.
        if (savedInstanceState == null) com.secrm.service.McpServerService.resume(this)
        startIfAsked(intent)
        val app = application as SecureRemoteApp
        setContent {
            // Keeps tokens, keys, the audit log and terminal output out of screenshots, screen recordings and the
            // recent-apps preview, unless the owner allowed screenshots in Settings.
            val allowShots = app.ui.allowScreenshots
            SideEffect { window.applyScreenshotPolicy(allowShots) }
            val dark = isDark(app.ui.mode)
            // Transparent system bars, with icons that stay readable on the chosen theme.
            DisposableEffect(dark) {
                val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                onDispose {}
            }
            SecrmTheme(app.ui.mode, app.ui.dynamicColor) {
                SecrmNavHost(app)
                KeystoreRecoveryPrompt(app)
            }
        }
    }
}
