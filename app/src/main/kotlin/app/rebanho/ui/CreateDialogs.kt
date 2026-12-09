package app.rebanho.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.R
import kotlinx.coroutines.launch

/** Programs offered as a tap; anything else goes in "Other…". Empty means the machine's shell. */
private val PRESETS = listOf("", "claude", "codex")

/**
 * Asks for a name, optionally a folder, and what the first terminal runs, then makes it.
 * [create] returns the new terminal's address (or null when it shows up later); [onCreated] opens it.
 */
@Composable
fun CreateDialog(
    title: String,
    askFolder: Boolean,
    onDismiss: () -> Unit,
    create: suspend (name: String, folder: String, command: String) -> String?,
    onCreated: (String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf("") }
    var preset by rememberSaveable { mutableStateOf("") }
    var other by rememberSaveable { mutableStateOf(false) }
    var command by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    name, { name = it },
                    label = { Text(stringResource(if (askFolder) R.string.main_name_label else R.string.main_name_optional)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                if (askFolder) OutlinedTextField(
                    folder, { folder = it },
                    label = { Text(stringResource(R.string.main_folder_label)) },
                    placeholder = { Text("~/code/app") },
                    singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Mono, fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.main_starts_with), color = Palette.muted, fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PRESETS.forEach { p ->
                        Chip(if (p.isEmpty()) stringResource(R.string.main_shell) else p, !other && preset == p) { other = false; preset = p }
                    }
                    Chip(stringResource(R.string.main_other_command), other) { other = true }
                }
                if (other) OutlinedTextField(
                    command, { command = it },
                    label = { Text(stringResource(R.string.main_command_label)) },
                    singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Mono, fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (busy) Text(stringResource(R.string.main_creating), color = Palette.muted, fontSize = 13.sp)
                error?.let { Text(stringResource(R.string.main_create_failed, it), color = Palette.error, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && (!askFolder || name.isNotBlank()) && (!other || command.isNotBlank()),
                onClick = {
                    busy = true; error = null
                    scope.launch {
                        runCatching { create(name, folder, if (other) command else preset) }
                            .onSuccess { busy = false; onCreated(it) }
                            .onFailure { busy = false; error = it.message ?: it.javaClass.simpleName }
                    }
                },
            ) { Text(stringResource(R.string.main_create)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.main_cancel)) } },
    )
}

@Composable
private fun Chip(text: String, on: Boolean, onClick: () -> Unit) {
    Text(
        text, color = if (on) Palette.accent else Palette.text, fontSize = 13.sp, maxLines = 1,
        modifier = Modifier.clip(rounded(8))
            .background(if (on) Palette.accent.copy(alpha = 0.18f) else Palette.surface2)
            .border(1.dp, if (on) Palette.accent else Palette.line, rounded(8))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}
