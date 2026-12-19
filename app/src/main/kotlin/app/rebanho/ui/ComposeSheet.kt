package app.rebanho.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.rebanho.R

/** What the compose sheet does with its buttons. */
class ComposeActions(
    val onDraft: (String) -> Unit,
    val onGallery: () -> Unit,
    val onCamera: () -> Unit,
    val onSend: () -> Unit,
    val onDismiss: () -> Unit,
)

/**
 * A text box for the terminal, with the phone's own keyboard (suggestions, paste, dictation): what the
 * terminal can't do while keys go straight into it. Send pastes it and presses Enter (herdr's
 * terminal.send). The image button puts the picture beside the terminal and its path into the text.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComposeSheet(draft: String, busy: Boolean, actions: ComposeActions) {
    val focus = remember { FocusRequester() }
    var attachMenu by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = actions.onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp).imePadding()) {
            OutlinedTextField(
                value = draft, onValueChange = actions.onDraft,
                placeholder = { Text(stringResource(R.string.compose_hint)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = true),
                minLines = 3, maxLines = 10,
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).focusRequester(focus),
            )
            Spacer(Modifier.padding(top = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = { attachMenu = true }) {
                    Icon(Icons.Default.AttachFile, stringResource(R.string.compose_attach))
                    DropdownMenu(attachMenu, { attachMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.main_gallery)) }, leadingIcon = { Icon(Icons.Default.PhotoLibrary, null) },
                            onClick = { attachMenu = false; actions.onGallery() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.main_camera)) }, leadingIcon = { Icon(Icons.Default.PhotoCamera, null) },
                            onClick = { attachMenu = false; actions.onCamera() },
                        )
                    }
                }
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.weight(1f))
                Button(onClick = actions.onSend, enabled = draft.isNotBlank() && !busy) {
                    Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp))
                    Spacer(Modifier.padding(start = 6.dp))
                    Text(stringResource(R.string.compose_send))
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}
