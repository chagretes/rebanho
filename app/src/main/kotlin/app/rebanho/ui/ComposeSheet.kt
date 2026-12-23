package app.rebanho.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.RebanhoApp
import app.rebanho.term.SlashCommand
import app.rebanho.term.SlashCommands

/** What the compose sheet does with its buttons. */
class ComposeActions(
    val onDraft: (String) -> Unit,
    val onGallery: () -> Unit,
    val onCamera: () -> Unit,
    val onSend: () -> Unit,
    val onDismiss: () -> Unit,
    /** "Send when it finishes": queues the text for an agent; null hides the button. */
    val onQueue: (() -> Unit)? = null,
    val onRemoveQueued: (Int) -> Unit = {},
)

/** What the sheet shows besides the text: messages waiting for the agent, the `/` commands it takes. */
class ComposeExtras(
    val queued: List<String> = emptyList(),
    val commands: List<SlashCommand> = emptyList(),
    /** Opened from the mic key: start dictating at once. */
    val dictate: Boolean = false,
)

/** Whether the phone has speech recognition to dictate with (most do; some de-Googled ones don't). */
fun canDictate(context: Context) =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(context.packageManager) != null

/**
 * A text box for the terminal, with the phone's own keyboard (suggestions, paste, dictation): what the
 * terminal can't do while keys go straight into it. Send pastes it and presses Enter (herdr's
 * terminal.send). The image button puts the picture beside the terminal and its path into the text.
 * Saved prompts fill it with one tap; typing `/` lists the agent's commands; for an agent, "later"
 * queues it to go in when the agent finishes what it's doing.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ComposeSheet(draft: String, busy: Boolean, actions: ComposeActions, extras: ComposeExtras = ComposeExtras()) {
    val context = LocalContext.current
    val settings = RebanhoApp.instance.settings
    val focus = remember { FocusRequester() }
    var attachMenu by remember { mutableStateOf(false) }
    var prompts by remember { mutableStateOf(settings.prompts) }
    val current by rememberUpdatedState(draft)
    val dictation = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val said = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (r.resultCode == Activity.RESULT_OK && !said.isNullOrBlank()) {
            actions.onDraft(listOf(current.trimEnd(), said).filter { it.isNotEmpty() }.joinToString(" "))
        }
    }
    val dictateAvailable = remember { canDictate(context) }
    fun dictate() {
        runCatching {
            dictation.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, L10n.tag())
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, L10n.str(R.string.more_dictate_prompt)),
            )
        }
    }
    LaunchedEffect(extras.dictate) { if (extras.dictate && dictateAvailable) dictate() }

    ModalBottomSheet(onDismissRequest = actions.onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp).imePadding()) {
            if (extras.queued.isNotEmpty()) {
                Text(stringResource(R.string.more_queue_title, extras.queued.size), color = Palette.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                extras.queued.forEachIndexed { i, text ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Schedule, null, tint = Palette.muted, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.padding(start = 6.dp))
                        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        IconButton(onClick = { actions.onRemoveQueued(i) }) { Icon(Icons.Default.Close, stringResource(R.string.more_queue_remove), tint = Palette.muted) }
                    }
                }
                Spacer(Modifier.padding(top = 4.dp))
            }

            // Saved prompts: a tap puts one in the box (added to what's there); a long press removes it.
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                prompts.forEachIndexed { i, p ->
                    Box {
                        var menu by remember(p) { mutableStateOf(false) }
                        Text(
                            p, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 220.dp).clip(rounded(16)).background(Palette.surface2)
                                .combinedClickable(
                                    onClick = { actions.onDraft(if (current.isBlank()) p else current.trimEnd() + " " + p) },
                                    onLongClick = { menu = true },
                                )
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.more_prompt_remove)) }, onClick = {
                                menu = false
                                prompts = prompts.filterIndexed { j, _ -> j != i }
                                settings.prompts = prompts
                            })
                        }
                    }
                }
                val canSave = draft.isNotBlank() && draft.trim() !in prompts
                Text(
                    "＋ " + stringResource(R.string.more_prompt_save), fontSize = 13.sp, maxLines = 1,
                    color = if (canSave) Palette.accent else Palette.muted,
                    modifier = Modifier.clip(rounded(16)).border(1.dp, Palette.line, rounded(16))
                        .clickable(enabled = canSave) { prompts = prompts + draft.trim(); settings.prompts = prompts }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }

            OutlinedTextField(
                value = draft, onValueChange = actions.onDraft,
                placeholder = { Text(stringResource(R.string.compose_hint)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = true),
                minLines = 3, maxLines = 10,
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).focusRequester(focus),
            )

            // `/co…`: the agent's commands that start that way, its own and the person's.
            val typed = draft.trimStart()
            if (typed.startsWith("/") && typed.none { it.isWhitespace() } && extras.commands.isNotEmpty()) {
                val found = SlashCommands.matches(typed, extras.commands).take(6)
                Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    found.forEach { c ->
                        Row(
                            Modifier.fillMaxWidth().clip(rounded(8)).clickable { actions.onDraft(c.name + " ") }.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(c.name, fontFamily = Mono, fontSize = 14.sp, color = Palette.accent)
                            if (c.description.isNotBlank()) {
                                Spacer(Modifier.padding(start = 8.dp))
                                Text(c.description, fontSize = 12.sp, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.padding(top = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
                if (dictateAvailable) IconButton(onClick = ::dictate) { Icon(Icons.Default.Mic, stringResource(R.string.more_dictate)) }
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.weight(1f))
                actions.onQueue?.let { q ->
                    OutlinedButton(onClick = q, enabled = draft.isNotBlank() && !busy) {
                        Icon(Icons.Default.Schedule, null, Modifier.size(18.dp))
                        Spacer(Modifier.padding(start = 6.dp))
                        Text(stringResource(R.string.more_queue_later))
                    }
                }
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
