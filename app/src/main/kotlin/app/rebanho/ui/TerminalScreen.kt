package app.rebanho.ui

import app.rebanho.data.describeSshMessage
import android.graphics.Typeface
import android.net.Uri
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.RebanhoApp
import app.rebanho.data.Connection
import app.rebanho.protocol.Terminal
import app.rebanho.term.GamepadMap
import app.rebanho.term.ImageSender
import app.rebanho.term.KeySink
import app.rebanho.term.PadAction
import app.rebanho.term.Profile
import app.rebanho.term.RemoteTerminal
import app.rebanho.term.SlashCommand
import app.rebanho.term.SlashCommands
import app.rebanho.term.SmartKey
import app.rebanho.data.keyServer
import app.rebanho.term.SmartKeys
import app.rebanho.voice.VoiceEngine
import app.rebanho.voice.MuteKey
import app.rebanho.voice.VoiceKey
import app.rebanho.voice.VoiceStrip
import com.termux.terminal.KeyHandler
import com.termux.view.TerminalView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Off screen this long, a terminal lets go of its stream (see [RemoteTerminal.detach]). */
private const val DETACH_AFTER_MS = 20_000L

/** What the terminal's tools menu opens in the terminal's place. */
enum class Tool { CHANGES, USAGE }

/** Lets the activity (gamepad, share intents) reach the terminal on screen. */
class TerminalHandle {
    var sink: KeySink? = null
    var view: TerminalView? = null
    var remote: RemoteTerminal? = null
    var connection: Connection? = null
    var bottom: () -> Unit = {}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TerminalPane(
    terminal: Terminal,
    /** The terminal across computers ([app.rebanho.data.termKey]). */
    key: String,
    connection: Connection?,
    /** The terminal's computer when a connected computer (it or another) has a voice mod: the bar gets a mic. */
    voiceServer: String?,
    compact: Boolean,
    immersive: Boolean,
    handle: TerminalHandle,
    paletteOpen: Boolean,
    onPaletteClose: () -> Unit,
    onBack: (() -> Unit)?,
    onToggleImmersive: () -> Unit,
    onPickImage: () -> Unit,
    onTakePhoto: () -> Unit,
    /** The terminal's tools menu: its repository's changes, or Claude's usage on its computer. */
    onTool: (Tool) -> Unit = {},
    pendingImage: Uri?,
    onImageHandled: () -> Unit,
) {
    val app = RebanhoApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fontSize by remember { mutableIntStateOf(app.settings.fontSize) }
    var modsVersion by remember { mutableIntStateOf(0) }
    val modifiers = remember { Modifiers().apply { onChange = { modsVersion++ } } }
    var sending by remember { mutableStateOf(false) }
    var imageMenu by remember { mutableStateOf(false) }
    var toolsMenu by remember { mutableStateOf(false) }
    var portsOpen by remember { mutableStateOf(false) }
    if (portsOpen) connection?.ssh?.let { PortsDialog(it, onDismiss = { portsOpen = false }) }
    val voice = remember(voiceServer, terminal.address) { voiceServer?.let { VoiceEngine.of(context, it, terminal.address) } }
    // A single turn ends with the screen; a call goes on in the background (its own service).
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(voice, lifecycle) {
        val stopTurn = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP && voice?.inCall == false) voice.hangUp()
        }
        lifecycle.addObserver(stopTurn)
        onDispose {
            lifecycle.removeObserver(stopTurn)
            if (voice?.inCall == false) voice.hangUp()
        }
    }
    val focus = remember { FocusRequester() }

    // An image path tapped in the terminal, shown full screen (read from the Mac over SSH).
    var viewing by remember { mutableStateOf<String?>(null) }
    val client = remember {
        TermClient(
            context, modifiers, onFontSize = { fontSize = it; app.settings.fontSize = it }, fontSize = { fontSize },
            onOpenImage = { viewing = it },
        )
    }
    val currentTerminal by rememberUpdatedState(terminal)
    val currentConnection by rememberUpdatedState(connection)
    viewing?.let { tapped ->
        // Relative paths are from the folder the program is in (Claude Code's cwd, say).
        val folder = currentTerminal.foreground?.cwd?.ifBlank { null } ?: currentTerminal.cwd
        val path = when {
            tapped.startsWith("/") || tapped.startsWith("~/") -> tapped
            folder.isBlank() -> tapped
            else -> folder.trimEnd('/') + "/" + tapped.removePrefix("./")
        }
        ImageViewer(
            path = path,
            load = {
                val ssh = currentConnection?.ssh ?: throw java.io.IOException(L10n.str(R.string.main_error_no_connection))
                ssh.readFile(path)
            },
            onClose = { viewing = null },
        )
    }

    // A new emulator per (terminal, connection, return to the screen): the core's first paint
    // redraws the screen.
    var reattach by remember { mutableIntStateOf(0) }
    val remote = remember(terminal.address, connection?.generation, reattach) {
        connection?.let { RemoteTerminal(terminal.address, it, client, app.scope) }
    }
    // Off screen for a while (the app kept in the background for notifications): let go of the
    // stream, and take a fresh one when the app comes back. A quick look elsewhere keeps it.
    val currentRemote by rememberUpdatedState(remote)
    DisposableEffect(lifecycle) {
        var pause: kotlinx.coroutines.Job? = null
        var paused = false
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    pause?.cancel()
                    pause = app.scope.launch {
                        delay(DETACH_AFTER_MS)
                        currentRemote?.detach()
                        paused = true
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    pause?.cancel()
                    if (paused) { paused = false; reattach++ }
                }
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            pause?.cancel()
        }
    }
    DisposableEffect(remote) {
        handle.remote = remote
        handle.connection = connection
        onDispose { remote?.close() }
    }
    val state = remote?.state?.collectAsState()

    val sink = remember(remote) {
        object : KeySink {
            override fun key(keyCode: Int, mods: Int) {
                val v = client.view ?: return
                if (v.mEmulator == null) return
                var m = mods
                if (modifiers.readCtrl()) m = m or KeyHandler.KEYMOD_CTRL
                if (modifiers.readAlt()) m = m or KeyHandler.KEYMOD_ALT
                v.handleKeyCode(keyCode, m)
            }
            override fun ctrl(c: Char) {
                val v = client.view ?: return
                if (v.mEmulator == null) return
                v.inputCodePoint(c.code, true, modifiers.readAlt())
            }
            override fun text(s: String) {
                val v = client.view ?: return
                if (v.mEmulator == null) return
                val ctrl = modifiers.readCtrl()
                val alt = modifiers.readAlt()
                s.codePoints().forEach { cp -> v.inputCodePoint(cp, ctrl, alt) }
            }
            override fun scroll(rows: Int) { client.view?.scrollRows(rows) }
        }
    }
    LaunchedEffect(sink) {
        handle.sink = sink
        handle.bottom = { client.view?.scrollToBottom() }
    }

    var composeOpen by remember(terminal.address) { mutableStateOf(false) }
    var composeDictate by remember(terminal.address) { mutableStateOf(false) }
    var draft by remember(terminal.address) { mutableStateOf("") }
    val queued = app.queue.items.collectAsState().value[key].orEmpty()
    // The agent's `/` commands, read from its computer the first time the box opens.
    var commands by remember(key) { mutableStateOf(emptyList<SlashCommand>()) }
    LaunchedEffect(key, composeOpen, connection) {
        if (!composeOpen) return@LaunchedEffect
        val p = Profile.of(currentTerminal)
        if (p != Profile.CLAUDE && p != Profile.CODEX && p != Profile.AGENT) return@LaunchedEffect
        val api = connection?.api ?: return@LaunchedEffect
        val own = withContext(Dispatchers.IO) { SlashCommands.custom(api, keyServer(key), currentTerminal) }
        commands = (SlashCommands.builtIn(p) + own).distinctBy { it.name }
    }

    fun sendImage(uri: Uri) {
        val conn = connection ?: return
        sending = true
        scope.launch {
            try {
                val path = withContext(Dispatchers.IO) {
                    val prepared = ImageSender.prepare(context.contentResolver, uri)
                    ImageSender.send(conn.api, terminal.address, prepared)
                }
                // Writing a message: the path goes into it; otherwise straight into the terminal.
                if (composeOpen) draft = listOf(draft.trimEnd(), path).filter { it.isNotEmpty() }.joinToString(" ") + " "
                else remote?.paste("$path ")
                Toast.makeText(context, L10n.str(R.string.main_image_sent), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, L10n.str(R.string.main_send_failed, e.message?.let(::describeSshMessage) ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
            } finally {
                sending = false
            }
        }
    }
    fun sendDraft() {
        val api = connection?.api ?: return
        val text = draft.trim()
        if (text.isEmpty()) return
        sending = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { api.send(terminal.address, text) }
                draft = ""
                composeOpen = false
            } catch (e: Exception) {
                Toast.makeText(context, L10n.str(R.string.main_send_failed, e.message?.let(::describeSshMessage) ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
            } finally {
                sending = false
            }
        }
    }
    if (composeOpen) {
        val isAgent = Profile.of(terminal).let { it == Profile.CLAUDE || it == Profile.CODEX || it == Profile.AGENT }
        ComposeSheet(
            draft, sending,
            ComposeActions(
                onDraft = { draft = it }, onGallery = onPickImage, onCamera = onTakePhoto,
                onSend = ::sendDraft, onDismiss = { composeOpen = false; composeDictate = false },
                onQueue = if (!isAgent) null else ({
                    app.queue.add(key, draft)
                    draft = ""
                    composeOpen = false
                    composeDictate = false
                    Toast.makeText(context, L10n.str(R.string.more_queue_added), Toast.LENGTH_SHORT).show()
                }),
                onRemoveQueued = { app.queue.remove(key, it) },
            ),
            ComposeExtras(queued = queued, commands = commands, dictate = composeDictate),
        )
    }

    LaunchedEffect(pendingImage, remote, state?.value) {
        val uri = pendingImage ?: return@LaunchedEffect
        if (state?.value == RemoteTerminal.State.Live) {
            sendImage(uri)
            onImageHandled()
        }
    }

    val profile = Profile.of(terminal)
    val uses = remember(terminal.address, profile) { app.settings.keyUses(profile.id) }
    val contextKeys = SmartKeys.contextKeys(terminal, uses)
    val press: (SmartKey) -> Unit = { key ->
        key.press(sink)
        app.settings.countKeyUse(profile.id, key.id)
    }

    val look = Looks.state.value
    Column(Modifier.fillMaxSize()) {
        // Full screen: the terminal alone, with only the shortcut bar (its ⛶ key comes back from here).
        if (!immersive) {
            val actions = TopBarActions(
                onBack = onBack,
                onToggleImmersive = onToggleImmersive,
                onImage = { imageMenu = true },
                onTools = { toolsMenu = true },
                onKeyboard = {
                    val v = client.view ?: return@TopBarActions
                    v.requestFocus()
                    context.getSystemService(InputMethodManager::class.java).toggleSoftInput(InputMethodManager.SHOW_IMPLICIT, 0)
                },
            )
            TopBar(terminal, profile, compact, immersive, sending, queued.size, actions, tools = {
                DropdownMenu(toolsMenu, { toolsMenu = false }) {
                    // A terminal relayed from another computer has its folder there, not on this link.
                    if ('/' !in terminal.address) DropdownMenuItem(
                        text = { Text(stringResource(R.string.more_git_title)) }, leadingIcon = { Icon(Icons.Default.Difference, null) },
                        onClick = { toolsMenu = false; onTool(Tool.CHANGES) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.more_ports_title)) }, leadingIcon = { Icon(Icons.Default.Language, null) },
                        onClick = { toolsMenu = false; portsOpen = true },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.more_usage_title)) }, leadingIcon = { Icon(Icons.Default.BarChart, null) },
                        onClick = { toolsMenu = false; onTool(Tool.USAGE) },
                    )
                }
            }) {
                DropdownMenu(imageMenu, { imageMenu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.main_gallery)) }, leadingIcon = { Icon(Icons.Default.PhotoLibrary, null) }, onClick = { imageMenu = false; onPickImage() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.main_camera)) }, leadingIcon = { Icon(Icons.Default.PhotoCamera, null) }, onClick = { imageMenu = false; onTakePhoto() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.main_paste_image)) }, leadingIcon = { Icon(Icons.Default.ContentPaste, null) }, onClick = {
                        imageMenu = false
                        val clip = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
                        val uri = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
                        if (uri != null) sendImage(uri) else Toast.makeText(context, L10n.str(R.string.main_no_copied_image), Toast.LENGTH_SHORT).show()
                    })
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { ctx ->
                    TerminalView(ctx, null).apply {
                        setTerminalViewClient(client)
                        setTextSize(fontSize)
                        setTypeface(Looks.typeface())
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setBackgroundColor(Palette.termBg.copy(alpha = look.termOpacity).toArgb())
                        client.view = this
                        handle.view = this
                        client.awake()
                    }
                },
                update = { v ->
                    if (remote != null && v.currentSession !== remote.session) {
                        v.attachSession(remote.session)
                        v.requestFocus()
                    }
                    v.setTextSize(fontSize)
                    // The look: background (see-through over the app's backdrop), font, colors, cursor.
                    v.setBackgroundColor(Palette.termBg.copy(alpha = look.termOpacity).toArgb())
                    v.setTypeface(Looks.typeface(look.font))
                    v.currentSession?.emulator?.let { emu ->
                        emu.mColors.reset()
                        emu.setCursorStyle()
                    }
                    v.setTerminalCursorBlinkerRate(if (look.cursorBlink) 600 else 0)
                    v.setTerminalCursorBlinkerState(look.cursorBlink, true)
                    v.invalidate()
                },
                modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp).focusRequester(focus),
            )
            // Compose keeps focus in its own tree unless asked: hand it to the terminal view.
            LaunchedEffect(remote, immersive) {
                runCatching { focus.requestFocus() }
                client.view?.requestFocus()
            }
            when (val s = state?.value) {
                null -> Overlay(stringResource(R.string.main_overlay_no_connection), progress = true)
                RemoteTerminal.State.Waiting, RemoteTerminal.State.Attaching -> Overlay(stringResource(R.string.main_opening_terminal), progress = true)
                is RemoteTerminal.State.Ended -> if (!s.lineDropped) EndedBanner(s.message)
                else -> {}
            }
            if (paletteOpen) ShortcutPalette(contextKeys + SmartKeys.base, onPress = { press(it) }, onClose = onPaletteClose)
        }

        voice?.let { VoiceStrip(it) }

        Row(Modifier.fillMaxWidth().background(Palette.surface), verticalAlignment = Alignment.CenterVertically) {
            // Takes what its keys need (scrolling when they don't fit), so the bar's own keys follow them.
            Box(Modifier.weight(1f, fill = false)) {
                KeyBar(
                    compact = compact,
                    base = SmartKeys.base,
                    context = contextKeys,
                    modifiers = modifiers,
                    modsVersion = modsVersion,
                    onPress = press,
                )
            }
            BarKeys(
                voice, compact, immersive, onToggleImmersive, onCompose = { composeOpen = true },
                // No voice mod anywhere: the mic dictates with the phone's own recognizer, into the box.
                onDictate = if (voice == null && remember { canDictate(context) }) ({ composeDictate = true; composeOpen = true }) else null,
            )
        }
    }
}

/** Keys at the end of the shortcut bar, as tall as its rows: the mic (with a voice mod) and full screen. */
@Composable
private fun BarKeys(voice: VoiceEngine?, compact: Boolean, fullScreen: Boolean, onToggleFullScreen: () -> Unit, onCompose: () -> Unit, onDictate: (() -> Unit)?) {
    val row = Looks.state.value.keyHeight
    val height = if (compact) (row * 0.86f).dp else (row * 2 + 3).dp
    Row(Modifier.padding(end = 3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        when {
            voice == null -> if (onDictate != null) DictateKey(height, onDictate)
            // In a call on a two-row bar: mute over hang-up in the mic's column, so full screen keeps its key.
            voice.inCall && !compact -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                MuteKey(voice, row.dp)
                VoiceKey(voice, row.dp)
            }
            voice.inCall -> { VoiceKey(voice, height); MuteKey(voice, height) }
            else -> VoiceKey(voice, height)
        }
        // Two rows: write over full screen, so the column stays as wide as one key.
        if (compact) {
            ComposeKey(height, onCompose)
            FullScreenKey(fullScreen, height, onToggleFullScreen)
        } else Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            ComposeKey(row.dp, onCompose)
            FullScreenKey(fullScreen, row.dp, onToggleFullScreen)
        }
    }
}

@Composable
private fun DictateKey(height: androidx.compose.ui.unit.Dp, onDictate: () -> Unit) {
    Box(
        Modifier.height(height).clip(rounded(7)).background(Palette.surface2)
            .pointerInput(Unit) { detectTapGestures(onTap = { onDictate() }) }.padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Default.Mic, stringResource(R.string.more_dictate), tint = Palette.text, modifier = Modifier.size(20.dp)) }
}

@Composable
private fun ComposeKey(height: androidx.compose.ui.unit.Dp, onCompose: () -> Unit) {
    Box(
        Modifier.height(height).clip(rounded(7)).background(Palette.surface2)
            .pointerInput(Unit) { detectTapGestures(onTap = { onCompose() }) }.padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Default.Edit, stringResource(R.string.compose_open), tint = Palette.text, modifier = Modifier.size(20.dp)) }
}

@Composable
private fun FullScreenKey(fullScreen: Boolean, height: androidx.compose.ui.unit.Dp, onToggle: () -> Unit) {
    Box(
        Modifier.height(height).clip(rounded(7)).background(if (fullScreen) Palette.accent.copy(alpha = 0.35f) else Palette.surface2)
            .pointerInput(Unit) { detectTapGestures(onTap = { onToggle() }) }.padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (fullScreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
            stringResource(R.string.main_cd_fullscreen), tint = Palette.text, modifier = Modifier.size(20.dp),
        )
    }
}

/** What the terminal's top bar buttons do; a null one hides its button. */
private class TopBarActions(
    val onBack: (() -> Unit)?,
    val onToggleImmersive: () -> Unit,
    val onImage: () -> Unit,
    val onTools: () -> Unit,
    val onKeyboard: () -> Unit,
)

@Composable
private fun TopBar(
    t: Terminal,
    profile: Profile,
    compact: Boolean,
    immersive: Boolean,
    sending: Boolean,
    queued: Int,
    actions: TopBarActions,
    tools: @Composable () -> Unit,
    menus: @Composable () -> Unit,
) {
    // A narrow pane (one side of a split): the name keeps its room, image and full screen step aside.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val narrow = maxWidth < 360.dp
    Row(
        Modifier.fillMaxWidth().height(if (compact) 40.dp else 52.dp).background(Palette.surface).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (actions.onBack != null) IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.main_cd_dashboard)) }
        else Spacer(Modifier.width(8.dp))
        StatusDot(t.statusWord)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(t.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, fontSize = if (compact) 14.sp else 15.sp)
            if (!compact) {
                Text(
                    listOfNotNull(
                        profile.title, statusLabel(t),
                        if (queued > 0) L10n.plural(R.plurals.more_queue_count, queued) else null,
                        (t.foreground?.cwd ?: t.cwd).replace(Regex("^/Users/[^/]+"), "~"),
                    ).joinToString(" · "),
                    color = Palette.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box {
            if (sending) CircularProgressIndicator(Modifier.padding(12.dp).width(20.dp).height(20.dp), strokeWidth = 2.dp)
            else if (!narrow) IconButton(onClick = actions.onImage) { Icon(Icons.Default.Image, stringResource(R.string.main_cd_send_image)) }
            menus()
        }
        IconButton(onClick = actions.onKeyboard) { Icon(Icons.Default.Keyboard, stringResource(R.string.main_cd_keyboard)) }
        Box {
            IconButton(onClick = actions.onTools) { Icon(Icons.Default.MoreVert, stringResource(R.string.more_tools)) }
            tools()
        }
        if (!narrow) IconButton(onClick = actions.onToggleImmersive) {
            Icon(if (immersive) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, stringResource(R.string.main_cd_fullscreen))
        }
    }
    }
}

@Composable
private fun Overlay(text: String, progress: Boolean) {
    Box(Modifier.fillMaxSize().background(Palette.bg.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (progress) CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(text, color = Palette.muted)
        }
    }
}

@Composable
private fun EndedBanner(text: String) {
    Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.BottomCenter) {
        Text(
            text, color = Palette.text,
            modifier = Modifier.clip(rounded(8)).background(Palette.surface3).padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

/**
 * Two rows on a tall screen (Note 8 portrait): the fixed keys a phone keyboard lacks, then the
 * context keys for the program in front. One scrolling row when height is scarce (landscape).
 */
@Composable
private fun KeyBar(
    compact: Boolean,
    base: List<SmartKey>,
    context: List<SmartKey>,
    modifiers: Modifiers,
    modsVersion: Int,
    onPress: (SmartKey) -> Unit,
) {
    @Suppress("UNUSED_EXPRESSION") modsVersion // recompose on modifier change
    val keyHeight = (if (compact) Looks.state.value.keyHeight * 0.86f else Looks.state.value.keyHeight.toFloat()).dp
    Column((if (compact) Modifier else Modifier.fillMaxWidth()).background(Palette.surface).padding(vertical = 3.dp)) {
        if (!compact) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                ModKey("Ctrl", modifiers.ctrl, keyHeight, Modifier.weight(1f)) { modifiers.tapCtrl() }
                ModKey("Alt", modifiers.alt, keyHeight, Modifier.weight(1f)) { modifiers.tapAlt() }
                base.forEach { k -> Key(k, keyHeight, Modifier.weight(1f), onPress) }
            }
            Spacer(Modifier.height(3.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                context.forEach { k -> Key(k, keyHeight, Modifier.widthIn(min = 52.dp), onPress) }
            }
        } else {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                ModKey("Ctrl", modifiers.ctrl, keyHeight, Modifier.widthIn(min = 52.dp)) { modifiers.tapCtrl() }
                ModKey("Alt", modifiers.alt, keyHeight, Modifier.widthIn(min = 48.dp)) { modifiers.tapAlt() }
                base.forEach { k -> Key(k, keyHeight, Modifier.widthIn(min = 48.dp), onPress) }
                Box(Modifier.width(1.dp).height(keyHeight).background(Palette.line))
                context.forEach { k -> Key(k, keyHeight, Modifier.widthIn(min = 52.dp), onPress) }
            }
        }
    }
}

@Composable
private fun Key(k: SmartKey, height: androidx.compose.ui.unit.Dp, modifier: Modifier, onPress: (SmartKey) -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val bg = when {
        pressed -> Palette.surface3
        k.emphasis -> Palette.blocked.copy(alpha = 0.22f)
        else -> Palette.surface2
    }
    Box(
        modifier
            .height(height)
            .clip(rounded(7))
            .background(bg)
            .pointerInput(k.id) {
                detectTapGestures(onPress = {
                    pressed = true
                    onPress(k)
                    val repeater = if (k.repeatable) scope.launch {
                        delay(380)
                        while (true) { onPress(k); delay(55) }
                    } else null
                    tryAwaitRelease()
                    repeater?.cancel()
                    pressed = false
                })
            }
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(k.label, fontFamily = Mono, fontSize = 14.sp, color = if (k.emphasis) Palette.blocked else Palette.text, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ModKey(label: String, mode: Modifiers.Mode, height: androidx.compose.ui.unit.Dp, modifier: Modifier, onTap: () -> Unit) {
    val (bg, fg) = when (mode) {
        Modifiers.Mode.OFF -> Palette.surface2 to Palette.text
        Modifiers.Mode.ONCE -> Palette.accent.copy(alpha = 0.35f) to Palette.text
        Modifiers.Mode.LOCKED -> Palette.accent to Palette.onAccent
    }
    Box(
        modifier.height(height).clip(rounded(7)).background(bg)
            .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) }
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, fontFamily = Mono, fontSize = 14.sp, color = fg, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false) }
}

/**
 * Start on the controller: every shortcut in big buttons, walked with the D-pad and pressed with A.
 * The activity routes pad input here while it is open.
 */
object PaletteNav {
    var cursor by mutableIntStateOf(0)
    var count = 0
    var columns = 4
    var pressCurrent: () -> Unit = {}

    fun move(action: PadAction) {
        if (count == 0) return
        cursor = when (action) {
            PadAction.LEFT -> (cursor - 1).coerceAtLeast(0)
            PadAction.RIGHT -> (cursor + 1).coerceAtMost(count - 1)
            PadAction.UP -> (cursor - columns).coerceAtLeast(0)
            PadAction.DOWN -> (cursor + columns).coerceAtMost(count - 1)
            else -> cursor
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShortcutPalette(keys: List<SmartKey>, onPress: (SmartKey) -> Unit, onClose: () -> Unit) {
    val distinct = keys.distinctBy { it.id }
    LaunchedEffect(distinct) {
        PaletteNav.count = distinct.size
        PaletteNav.cursor = PaletteNav.cursor.coerceIn(0, maxOf(0, distinct.size - 1))
    }
    PaletteNav.pressCurrent = { distinct.getOrNull(PaletteNav.cursor)?.let(onPress) }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).pointerInput(Unit) { detectTapGestures { onClose() } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 720.dp).padding(16.dp).clip(rounded(14)).background(Palette.surface).padding(14.dp)
        ) {
            Text(stringResource(R.string.main_shortcuts), fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.main_shortcuts_hint), color = Palette.muted, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            // The D-pad moves by the real number of columns on screen.
            androidx.compose.foundation.layout.BoxWithConstraints {
                val cols = maxOf(1, ((maxWidth + 8.dp) / 158.dp).toInt())
                LaunchedEffect(cols) { PaletteNav.columns = cols }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = PaletteNav.columns) {
                distinct.forEachIndexed { i, k ->
                    val focused = i == PaletteNav.cursor
                    Column(
                        Modifier
                            .width(150.dp)
                            .heightIn(min = 56.dp)
                            .clip(rounded(10))
                            .background(if (k.emphasis) Palette.blocked.copy(alpha = 0.2f) else Palette.surface2)
                            .then(if (focused) Modifier.border(2.dp, Palette.accent, rounded(10)) else Modifier)
                            .pointerInput(k.id) { detectTapGestures { onPress(k); onClose() } }
                            .padding(10.dp),
                    ) {
                        Text(k.label, fontFamily = Mono, fontSize = 16.sp, color = if (k.emphasis) Palette.blocked else Palette.text)
                        if (k.hint.isNotBlank()) Text(k.hint, color = Palette.muted, fontSize = 11.sp, maxLines = 2)
                    }
                }
            }
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.main_close)) }
        }
    }
}

/** Gamepad input while a terminal is on screen. Returns true when handled. */
fun handlePadInTerminal(action: PadAction, handle: TerminalHandle, paletteOpen: Boolean): Boolean {
    if (paletteOpen) {
        when (action) {
            PadAction.UP, PadAction.DOWN, PadAction.LEFT, PadAction.RIGHT -> PaletteNav.move(action)
            PadAction.ENTER -> PaletteNav.pressCurrent()
            else -> return false
        }
        return true
    }
    if (action == PadAction.BOTTOM) { handle.bottom(); return true }
    val sink = handle.sink ?: return false
    return GamepadMap.sendToTerminal(action, sink)
}

