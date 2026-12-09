package com.secrm.ui.terminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import com.secrm.SecureRemoteApp
import com.secrm.core.ssh.tools.fillSnippet
import com.secrm.core.ssh.tools.placeholdersOf
import com.secrm.data.Snippet
import com.secrm.design.*

/** Lists the saved snippets; tapping one types it into the terminal without pressing Enter. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnippetSheet(app: SecureRemoteApp, onInsert: (String) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var snippets by remember { mutableStateOf(app.snippets.list()) }
    var name by remember { mutableStateOf("") }
    var command by remember { mutableStateOf("") }
    // The snippet being filled in, and its variable values; null when none is picked.
    var filling by remember { mutableStateOf<Snippet?>(null) }
    var values by remember { mutableStateOf(mapOf<String, String>()) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            Modifier.fillMaxWidth().padding(horizontal = Space.screenPadding),
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            item { Text("Snippets", style = MaterialTheme.typography.titleLarge) }
            filling?.let { s ->
                item {
                    Text(s.name, style = MaterialTheme.typography.labelLarge)
                    // Variables often hold passwords, so they start masked. Show reveals them for checking.
                    var revealed by remember { mutableStateOf(false) }
                    placeholdersOf(s.command).forEach { v ->
                        OutlinedTextField(value = values[v].orEmpty(), onValueChange = { values = values + (v to it) },
                            singleLine = true, label = { Text(v) },
                            visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = { TextButton(onClick = { revealed = !revealed }) { Text(if (revealed) "Hide" else "Show") } },
                            modifier = Modifier.fillMaxWidth())
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        PillButton("Cancel", PillStyle.Ghost, Modifier.weight(1f), onClick = { filling = null })
                        PillButton("Insert", PillStyle.Primary, Modifier.weight(1f), onClick = {
                            onInsert(fillSnippet(s.command, values))
                        })
                    }
                    HorizontalDivider()
                }
            }
            if (snippets.isEmpty()) item {
                Text("No snippets yet. Add one below.", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(snippets, key = { it.id }) { s -> SnippetRow(s, onInsert = { cmd ->
                // A snippet with {variables} asks for them first; the rest are typed in directly.
                if (placeholdersOf(s.command).isEmpty()) onInsert(cmd)
                else { filling = s; values = emptyMap() }
            }, onDelete = {
                if (!app.snippets.delete(s.id)) Toast.makeText(ctx, NOT_SAVED, Toast.LENGTH_LONG).show()
                snippets = app.snippets.list()
            }) }
            item {
                HorizontalDivider()
                Text("New snippet", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = command, onValueChange = { command = it },
                    label = { Text("Command") }, modifier = Modifier.fillMaxWidth())
                PillButton("Save snippet", PillStyle.Primary, enabled = name.isNotBlank() && command.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(), onClick = {
                        // Kept in the form when not saved, so nothing typed is lost.
                        if (app.snippets.add(name, command)) { name = ""; command = "" }
                        else Toast.makeText(ctx, NOT_SAVED, Toast.LENGTH_LONG).show()
                        snippets = app.snippets.list()
                    })
            }
            item { Spacer(Modifier.height(Space.xxl)) }
        }
    }
}

@Composable
private fun SnippetRow(s: Snippet, onInsert: (String) -> Unit, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 4.dp).tappable { onInsert(s.command) }) {
            Text(s.name, style = MaterialTheme.typography.bodyLarge)
            Text(s.command, style = MaterialTheme.mono, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
    }
}

private const val NOT_SAVED = "Not saved: the stored snippets can't be read, or storage needs a reset"
