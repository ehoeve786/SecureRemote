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
    private const val EXTRA_CLIENT = "client"
    private const val CODE_LIFETIME_MS = 10 * 60_000L

    fun show(ctx: Context, client: String, redirect: String) {
        ctx.ensureChannel(CHANNEL, "AI app pairing", NotificationManager.IMPORTANCE_HIGH)
        val copy = Intent(ctx, CopyCodeReceiver::class.java).putExtra(EXTRA_CLIENT, client)
        val tap = PendingIntent.getBroadcast(ctx, 0, copy, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, base(ctx, "$client wants to connect")
            .setContentText("Tap Copy code, then paste it on the approval page.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Tap Copy code, then paste it on the approval page. Only approve if you started this.\nCallback: $redirect"))
            .addAction(0, "Copy code", tap)
            .build())
    }

    private fun copied(ctx: Context, client: String, code: String): Notification =
        base(ctx, "Pairing code copied for $client")
            .setContentText("$code · paste it on the approval page (10 min, single use)")
            .setOnlyAlertOnce(true)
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
        .setTimeoutAfter(CODE_LIFETIME_MS)

    /** The "Copy code" action (not exported; see the manifest). */
    class CopyCodeReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val client = intent.getStringExtra(EXTRA_CLIENT) ?: return
            val code = (ctx.applicationContext as SecureRemoteApp).oauth.newPairingCode()
            ctx.copyToClipboard("Pairing code", code)
            ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, copied(ctx, client, code))
        }
    }
}
