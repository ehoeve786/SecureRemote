package com.secrm.core.ssh

/** Single-quotes [s] for a POSIX shell, so a path or value can never add a command. The one quoting rule in the app. */
fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
