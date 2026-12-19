package app.rebanho.voice

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.rebanho.R
import app.rebanho.RebanhoApp
import app.rebanho.ui.Palette
import app.rebanho.voice.VoiceEngine.Phase
import kotlinx.coroutines.delay

/**
 * The mic key in the terminal's shortcut bar. Tap: start a call (or hang up). Hold: a small menu with
 * mute (in a call), one turn and the language spoken.
 */
@Composable
fun VoiceKey(engine: VoiceEngine, height: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) pending?.invoke() else Toast.makeText(context, context.getString(R.string.voice_no_permission), Toast.LENGTH_LONG).show()
        pending = null
    }
    fun withMic(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) action()
        else { pending = action; askMic.launch(Manifest.permission.RECORD_AUDIO) }
    }
    val start = { withMic { engine.warm(); engine.startCall() } }
    Box(modifier) {
        // One key, call or not: during a call the mute key stacks over it (see BarKeys), so the bar keeps its width.
        BarButton(
            callLook(engine.inCall), height,
            onTap = { if (engine.inCall) engine.hangUp() else start() }, onLongPress = { menu = true },
        )
        VoiceMenu(engine, menu, onDismiss = { menu = false }, onCall = start, onOnce = { withMic { engine.warm(); engine.once() } })
    }
}

/** The mute key: stacked over the hang-up key while a call is on. */
@Composable
fun MuteKey(engine: VoiceEngine, height: Dp) {
    BarButton(muteLook(engine.muted), height, onTap = engine::toggleMute, onLongPress = engine::toggleMute)
}

/** How a key in the shortcut bar looks. */
private class KeyLook(val icon: ImageVector, val label: String, val background: Color, val tint: Color)

@Composable
private fun muteLook(muted: Boolean) = KeyLook(
    if (muted) Icons.Default.MicOff else Icons.Default.Mic,
    stringResource(if (muted) R.string.voice_unmute else R.string.voice_mute),
    if (muted) Palette.blocked.copy(alpha = 0.8f) else Palette.surface2,
    if (muted) Palette.onAccent else Palette.text,
)

@Composable
private fun callLook(inCall: Boolean) = KeyLook(
    if (inCall) Icons.Default.CallEnd else Icons.Default.Mic,
    stringResource(if (inCall) R.string.voice_hang_up else R.string.voice_cd_mic),
    if (inCall) Palette.error.copy(alpha = 0.85f) else Palette.surface2,
    if (inCall) Palette.onAccent else Palette.text,
)

@Composable
private fun BarButton(look: KeyLook, height: Dp, onTap: () -> Unit, onLongPress: () -> Unit) {
    Box(
        Modifier.height(height).clip(RoundedCornerShape(7.dp)).background(look.background)
            .pointerInput(onTap) { detectTapGestures(onTap = { onTap() }, onLongPress = { onLongPress() }) }
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Icon(look.icon, look.label, tint = look.tint, modifier = Modifier.size(20.dp)) }
}

/** The long-press popup: mute and hang up during a call; call, one turn and the language otherwise. */
@Composable
private fun VoiceMenu(engine: VoiceEngine, expanded: Boolean, onDismiss: () -> Unit, onCall: () -> Unit, onOnce: () -> Unit) {
    DropdownMenu(expanded, onDismiss) {
        if (engine.inCall) {
            val look = muteLook(engine.muted)
            DropdownMenuItem(text = { Text(look.label) }, leadingIcon = { Icon(look.icon, null) }, onClick = { onDismiss(); engine.toggleMute() })
            DropdownMenuItem(
                text = { Text(stringResource(R.string.voice_hang_up)) }, leadingIcon = { Icon(Icons.Default.CallEnd, null) },
                onClick = { onDismiss(); engine.hangUp() },
            )
        } else {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.voice_call)) }, leadingIcon = { Icon(Icons.Default.Call, null) },
                onClick = { onDismiss(); onCall() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.voice_once)) }, leadingIcon = { Icon(Icons.Default.Mic, null) },
                onClick = { onDismiss(); onOnce() },
            )
        }
        LangItem()
        PauseItem(engine)
        AudioItems(engine, onDismiss)
    }
}

/** "Áudio: X"; tapping it lists the choices available now (Bluetooth and wired only when present). */
@Composable
private fun AudioItems(engine: VoiceEngine, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val current = engine.audioMode
    DropdownMenuItem(
        text = { Text(stringResource(R.string.voice_audio, stringResource(audioLabel(current)))) },
        onClick = { open = !open },
    )
    if (open) CallAudio.available(context).forEach { mode ->
        DropdownMenuItem(
            text = { Text((if (mode == current) "✓  " else "     ") + stringResource(audioLabel(mode)), fontSize = 14.sp) },
            onClick = { onDismiss(); engine.chooseAudio(mode) },
        )
    }
}

private fun audioLabel(mode: AudioMode) = when (mode) {
    AudioMode.INTERNAL -> R.string.voice_audio_internal
    AudioMode.BLUETOOTH -> R.string.voice_audio_bluetooth
    AudioMode.AUTO -> R.string.voice_audio_auto
}

@Composable
private fun PauseItem(engine: VoiceEngine) {
    val settings = RebanhoApp.instance.settings
    var pause by remember { mutableStateOf(settings.voicePauseMs) }
    val label = stringResource(
        when (pause) { 1_200 -> R.string.voice_pause_short; 3_000 -> R.string.voice_pause_long; else -> R.string.voice_pause_normal },
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.voice_pause, label)) },
        onClick = {
            pause = PAUSES[(PAUSES.indexOf(pause) + 1).mod(PAUSES.size)]
            settings.voicePauseMs = pause
            engine.pauseChanged()
        },
    )
}

private val PAUSES = listOf(1_200, 2_000, 3_000)

@Composable
private fun LangItem() {
    val settings = RebanhoApp.instance.settings
    var lang by remember { mutableStateOf(settings.voiceLang) }
    DropdownMenuItem(
        text = { Text(stringResource(R.string.voice_language, if (lang == "en") "English" else "Português")) },
        onClick = { lang = if (lang == "en") "pt" else "en"; settings.voiceLang = lang },
    )
}

/**
 * A thin line above the shortcut bar while voice is on: what it is doing and the last short answer.
 * Tapping it shows the whole answer. Nothing is drawn when voice is off.
 */
@Composable
fun VoiceStrip(engine: VoiceEngine) {
    var showHistory by remember { mutableStateOf(false) }
    val error = engine.error
    LaunchedEffect(error) { if (error != null) { delay(5_000); engine.clearError() } }
    LaunchedEffect(engine.notice) { if (engine.notice != null) { delay(4_000); engine.clearNotice() } }
    val visible = engine.inCall || engine.phase != Phase.IDLE || error != null
    if (!visible) return
    Row(
        Modifier.fillMaxWidth().height(28.dp).background(Palette.surface)
            .pointerInput(engine) {
                // While it speaks: skip. Otherwise: the last replies, to read or hear again.
                detectTapGestures(onTap = {
                    if (engine.phase == Phase.SPEAKING) engine.skip() else if (engine.history.isNotEmpty()) showHistory = true
                })
            }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (engine.muted) Palette.blocked else dotColor(engine.phase, error != null)))
        Spacer(Modifier.width(8.dp))
        Text(
            if (error == null && engine.notice == VoiceEngine.MERGED) stringResource(R.string.voice_merged) else statusText(engine.phase, error, engine.muted),
            fontSize = 12.sp, color = if (engine.muted) Palette.blocked else Palette.muted, maxLines = 1,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            engine.last?.short.orEmpty(), fontSize = 12.sp, color = Palette.text, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
    }
    if (showHistory) HistoryDialog(engine.history, onReplay = engine::replay, onDismiss = { showHistory = false })
}

@Composable
private fun HistoryDialog(replies: List<VoiceReply>, onReplay: (VoiceReply) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.voice_history), fontSize = 16.sp) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.voice_close)) } },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(replies) { reply -> HistoryItem(reply, onReplay) }
            }
        },
    )
}

@Composable
private fun HistoryItem(reply: VoiceReply, onReplay: (VoiceReply) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val asked = reply.transcript.ifBlank { if (reply.status == "news") stringResource(R.string.voice_news) else "" }
        if (asked.isNotBlank()) Text(if (reply.transcript.isBlank()) asked else "“$asked”", color = Palette.muted, fontSize = 12.sp)
        Text(reply.short, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        if (reply.full.isNotBlank() && reply.full.trim() != reply.short.trim()) {
            SelectionContainer { Text(reply.full, fontSize = 12.sp, color = Palette.text, maxLines = 8, overflow = TextOverflow.Ellipsis) }
        }
        if (reply.audio.isNotEmpty()) {
            TextButton(onClick = { onReplay(reply) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                Icon(Icons.Default.Replay, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.voice_replay), fontSize = 12.sp)
            }
        }
    }
}

private fun dotColor(phase: Phase, failed: Boolean): Color = when {
    failed -> Palette.error
    phase == Phase.LISTENING -> Palette.done
    phase == Phase.THINKING -> Palette.working
    phase == Phase.SPEAKING -> Palette.accent
    else -> Palette.muted
}

@Composable
private fun statusText(phase: Phase, error: String?, muted: Boolean): String = when {
    muted && phase != Phase.SPEAKING -> stringResource(R.string.voice_muted)
    error == VoiceEngine.NOT_HEARD -> stringResource(R.string.voice_not_heard)
    error == VoiceEngine.NO_VOICE -> stringResource(R.string.voice_no_mod)
    error != null -> stringResource(R.string.voice_failed, error)
    phase == Phase.LISTENING -> stringResource(R.string.voice_listening)
    phase == Phase.THINKING -> stringResource(R.string.voice_thinking)
    phase == Phase.SPEAKING -> stringResource(R.string.voice_speaking_skip)
    else -> stringResource(R.string.voice_call_on)
}
