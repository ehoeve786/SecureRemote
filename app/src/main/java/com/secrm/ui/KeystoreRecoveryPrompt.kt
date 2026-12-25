package com.secrm.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.secrm.SecureRemoteApp

/**
 * Shown when the Keystore key that protects saved data is unusable. The owner chooses whether to
 * reset: nothing is wiped without their confirmation, and saves are dropped until they do.
 */
@Composable
fun KeystoreRecoveryPrompt(app: SecureRemoteApp) {
    var open by remember { mutableStateOf(app.config.keystoreLost) }
    val dropped by app.droppedWrites.collectAsState()
    // Saves dropped before this screen (start-up housekeeping) are not the owner's; later ones are.
    val atStart = remember { dropped }
    val ownerChangeLost = dropped > atStart
    // A save dropped after "Not now" opens the prompt again, so the owner is never left thinking it worked.
    LaunchedEffect(dropped) { if (ownerChangeLost) open = true }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(if (ownerChangeLost) "Change not saved" else "Saved data can't be opened") },
        text = {
            Text(
                (if (ownerChangeLost) "Your last change was not saved. " else "") +
                    "The key that protects your saved SSH hosts, keys and MCP settings is no longer usable. " +
                    "Reset to continue; you'll need to re-enter them. Until then, nothing new is saved."
            )
        },
        confirmButton = {
            TextButton({
                // Reset ends every grant and MCP session too: Claude, Grok and Gemini connections are not kept.
                app.resetStorage()
                open = false
            }) { Text("Reset") }
        },
        dismissButton = { TextButton({ open = false }) { Text("Not now") } },
    )
}
