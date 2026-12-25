package com.secrm.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.secrm.R
import com.secrm.SecureRemoteApp
import com.secrm.ui.copyToClipboard

/**
 * Lets the owner pair an AI app without leaving its approval page: when that page opens, a heads-up notice names the
 * app and its callback; "Copy code" makes a fresh pairing code and puts it on the clipboard, marked sensitive.
 * The code is made only on the owner's tap (an unexpired one is reused) and is never shown on the notice; the lock
 * screen shows neither it nor the callback.
 */
object PairingNotice {
    private const val CHANNEL = "secrm_pairing"
    private const val NOTIF_ID = 7303
    private const val EXTRA_CLIENT = "client"
    private const val EXTRA_REDIRECT = "redirect"
    private const val CODE_LIFETIME_MS = 10 * 60_000L

    /** One notice per callback (tagged by it), so another caller's notice cannot replace the owner's. */
    fun show(ctx: Context, client: String, redirect: String) {
        ctx.ensureChannel(CHANNEL, "AI app pairing", NotificationManager.IMPORTANCE_HIGH)
        notify(ctx, redirect, base(ctx, client, redirect, "$client wants to connect")
            .setContentText("Tap Copy code, then paste it on the approval page.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Tap Copy code, then paste it on the approval page. Only approve if you started this.\nCallback: $redirect"))
            .build())
    }

    /** The code itself stays off the notice: apps with notification access could read it there. */
    private fun copied(ctx: Context, client: String, redirect: String): Notification =
        base(ctx, client, redirect, "Pairing code copied for $client")
            .setContentText("Paste it on the approval page. Valid 10 minutes, single use.")
            .build()

    private fun notify(ctx: Context, redirect: String, n: Notification) =
        ctx.getSystemService(NotificationManager::class.java).notify(redirect, NOTIF_ID, n)

    private fun base(ctx: Context, client: String, redirect: String, title: String) = NotificationCompat.Builder(ctx, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_secrm)
        .setContentTitle(title)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_secrm).setContentTitle("AI app pairing request").build())
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .setTimeoutAfter(CODE_LIFETIME_MS)
        .addAction(0, "Copy code", PendingIntent.getBroadcast(ctx, redirect.hashCode(),
            Intent(ctx, CopyCodeReceiver::class.java).putExtra(EXTRA_CLIENT, client).putExtra(EXTRA_REDIRECT, redirect),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))

    /** The "Copy code" action (not exported; see the manifest). */
    class CopyCodeReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val client = intent.getStringExtra(EXTRA_CLIENT) ?: return
            val redirect = intent.getStringExtra(EXTRA_REDIRECT) ?: return
            ctx.copyToClipboard("Pairing code", (ctx.applicationContext as SecureRemoteApp).oauth.currentOrNewPairingCode())
            notify(ctx, redirect, copied(ctx, client, redirect))
        }
    }
}
