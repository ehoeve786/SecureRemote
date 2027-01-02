package com.secrm.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

/** Creates the notification channel [id] if it is missing; Android keeps the owner's changes to an existing one. */
fun Context.ensureChannel(id: String, name: String, importance: Int) =
    getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(id, name, importance))

/** Fixed notification ids, kept together so that no two share a number. Job results use the job's hash instead. */
internal object NotificationIds {
    const val MCP_SERVER = 7301
    const val MCP_CALLED = 7302
    const val PAIRING = 7303
    const val PLUGIN_COMMAND = 7304
}
