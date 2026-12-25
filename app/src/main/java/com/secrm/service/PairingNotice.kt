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
 * The code is made only on the owner's tap, and the lock screen shows neither the code nor the callback.
 */
object PairingNotice {
    private const val CHANNEL = "secrm_pairing"
    private const val NOTIF_ID = 7303
    private const val ACTION_COPY = "com.secrm.action.COPY_PAIRING_CODE"
    private const val EXTRA_CLIENT = "client"
    private const val EXTRA_REDIRECT = "redirect"
    private const val CODE_LIFETIME_MS = 10 * 60_000L

    fun show(ctx: Context, client: String, redirect: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        ctx.ensureChannel(CHANNEL, "AI app pairing", NotificationManager.IMPORTANCE_HIGH)
        val copy = Intent(ctx, CopyCodeReceiver::class.java).setAction(ACTION_COPY)
            .putExtra(EXTRA_CLIENT, client).putExtra(EXTRA_REDIRECT, redirect)
        val tap = PendingIntent.getBroadcast(ctx, 0, copy, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(NOTIF_ID, base(ctx, "$client wants to connect")
            .setContentText("Tap Copy code, then paste it on the approval page.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Tap Copy code, then paste it on the approval page. Only approve if you started this.\nCallback: $redirect"))
            .addAction(0, "Copy code", tap)
            .setTimeoutAfter(CODE_LIFETIME_MS)
            .build())
    }

    private fun copied(ctx: Context, client: String, code: String, redirect: String): Notification =
        base(ctx, "Pairing code copied for $client")
            .setContentText("$code · paste it on the approval page (10 min, single use)")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "$code\nPaste it on the approval page. Valid 10 minutes, single use.\nCallback: $redirect"))
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(CODE_LIFETIME_MS)
            .build()

    private fun base(ctx: Context, title: String) = NotificationCompat.Builder(ctx, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_secrm)
        .setContentTitle(title)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_secrm).setContentTitle("AI app pairing request").build())
        .setAutoCancel(true)

    /** The "Copy code" action. Not exported: only this app's own PendingIntent reaches it. */
    class CopyCodeReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != ACTION_COPY) return
            val client = intent.getStringExtra(EXTRA_CLIENT) ?: return
            val redirect = intent.getStringExtra(EXTRA_REDIRECT).orEmpty()
            val code = (ctx.applicationContext as SecureRemoteApp).oauth.newPairingCode()
            ctx.copyToClipboard("Pairing code", code)
            ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, copied(ctx, client, code, redirect))
        }
    }
}
