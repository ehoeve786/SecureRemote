package com.secrm.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

/** Creates the notification channel [id] if it is missing; Android keeps the owner's changes to an existing one. */
fun Context.ensureChannel(id: String, name: String, importance: Int) =
    getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(id, name, importance))
