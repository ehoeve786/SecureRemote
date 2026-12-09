package com.secrm.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/** A clip the system keeps out of clipboard previews (Android 13+ reads the flag; older versions ignore it). */
fun sensitiveClip(label: String, text: String): ClipData =
    ClipData.newPlainText(label, text).apply {
        description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    }

/** Puts [text] on the clipboard, marked sensitive unless [sensitive] is false (only for public values). */
fun Context.copyToClipboard(label: String, text: String, sensitive: Boolean = true) =
    getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(if (sensitive) sensitiveClip(label, text) else ClipData.newPlainText(label, text))
