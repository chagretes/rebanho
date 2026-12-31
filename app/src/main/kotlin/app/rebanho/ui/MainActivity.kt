package app.rebanho.ui

import androidx.lifecycle.repeatOnLifecycle
import app.rebanho.L10n

import android.Manifest
import android.content.Intent
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.rebanho.R
import app.rebanho.RebanhoApp
import app.rebanho.data.AgentRestart
import app.rebanho.tools.MachineTools
import app.rebanho.data.LinkState
import app.rebanho.data.keyAddress
import app.rebanho.data.keyServer
import app.rebanho.data.termKey
import app.rebanho.protocol.Terminal
import app.rebanho.service.Notifier
import app.rebanho.term.GamepadMap
import app.rebanho.term.PadAction
import app.rebanho.term.StickReader
import app.rebanho.voice.VoiceClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private val app get() = RebanhoApp.instance

    // Screen state the activity also drives (gamepad, intents).
    /** The terminal on screen, as a [termKey]: computer and address. */
    private var selected by mutableStateOf<String?>(null)
    /** A mobile mod shown where the terminal goes ("computer/name"), or null for the terminal. */
    private var openMod by mutableStateOf<String?>(null)
    /** The computer a new mod is being made on. */
    private var newModOn by mutableStateOf<String?>(null)
    /** The mod being changed ("computer/name"). */
    private var editingMod by mutableStateOf<String?>(null)
    private var showDashboardNarrow by mutableStateOf(true)
    private var showSetup by mutableStateOf(false)
    private var showAppearance by mutableStateOf(false)
    /** Settings opened from "Add server": it starts on a blank server. */
    private var setupNew by mutableStateOf(false)
    /** The create dialog: on which computer, and the space that gets a tab (null: a new space). */
    private var creating by mutableStateOf<Pair<String, String?>?>(null)
    /** A terminal just made, to open once it's in the list. */
    private var pendingOpen by mutableStateOf<String?>(null)
    /** A tool open in the terminal's place: for which terminal ([termKey]) and which. */
    private var tool by mutableStateOf<Pair<String, Tool>?>(null)
    /** An agent to restart, after the person confirms: its [termKey] and whether with a handoff. */
    private var restarting by mutableStateOf<Pair<String, Boolean>?>(null)
    private var paletteOpen by mutableStateOf(false)
    private var padHelp by mutableStateOf(false)
    private var padCursor by mutableStateOf<String?>(null)
    private var showSpaces by mutableStateOf(true)
    private var gamepadConnected by mutableStateOf(false)
    private var fullScreen by mutableStateOf(false)
    private var pendingImage by mutableStateOf<Uri?>(null)
    private var pendingText by mutableStateOf<String?>(null)
    private var wide = false
    /** Behind the fingerprint or PIN (when turned on) until the person unlocks. */
    private var locked by mutableStateOf(false)
    private var unlocking = false
    private var leftAt = 0L
    private val handle = TerminalHandle()
    /** A second terminal beside the first (a wide screen), and whether the keyboard goes to it. */
    private var beside by mutableStateOf<String?>(null)
    private val handleBeside = TerminalHandle()
    private var focusBeside by mutableStateOf(false)
    private var besideShown = false
    /** The split's layout: the second terminal shown first, the first pane's share, stacked or side by side. */
    private var besideFirst by mutableStateOf(false)
    private var besideShare by mutableFloatStateOf(0.5f)
    private var besideStacked by mutableStateOf(false)
    /** The terminal the keyboard and the gamepad talk to. */
    private val active get() = if (focusBeside && besideShown) handleBeside else handle
    private val stick = StickReader(onAction = { onPad(it) }, onScroll = { active.sink?.scroll(it) })

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("showSetup", showSetup)
        outState.putBoolean("showAppearance", showAppearance)
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(L10n.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Survive recreate() after a language change, which happens on the settings screen.
        savedInstanceState?.let { showSetup = it.getBoolean("showSetup"); showAppearance = it.getBoolean("showAppearance") }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        fullScreen = app.settings.immersive
        showSpaces = app.settings.showSpaces
        besideShare = app.settings.besideShare
        besideStacked = app.settings.besideStacked
        applyImmersive()
        selected = app.settings.lastTerminal
        gamepadConnected = hasGamepad()
        getSystemService(InputManager::class.java).registerInputDeviceListener(object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) {
                val was = gamepadConnected
                gamepadConnected = hasGamepad()
                if (!was && gamepadConnected) padHelp = true
            }
            override fun onInputDeviceRemoved(deviceId: Int) { gamepadConnected = hasGamepad() }
            override fun onInputDeviceChanged(deviceId: Int) { gamepadConnected = hasGamepad() }
        }, null)
        handleIntent(intent)

        setContent { RebanhoTheme { AppBackdrop { Root() } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        intent.getStringExtra(Notifier.EXTRA_TERMINAL)?.let { open(it) }
        if (intent.action == Intent.ACTION_SEND) {
            if (intent.type?.startsWith("image/") == true) {
                @Suppress("DEPRECATION")
                val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (uri != null) {
                    pendingImage = uri
                    if (selected == null) Toast.makeText(this, getString(R.string.main_pick_terminal_for_image), Toast.LENGTH_LONG).show()
                    else showDashboardNarrow = false
                }
            } else {
                intent.getStringExtra(Intent.EXTRA_TEXT)?.let {
                    pendingText = it
                    if (selected != null) showDashboardNarrow = false
                }
            }
        }
    }

    /** Opens a terminal by [termKey]; a bare address (an older notification) means the active server. */
    private fun open(key: String) {
        val address = if ('/' in key) key else termKey(app.repo.activeServer.value, key)
        openMod = null
        selected = address
        padCursor = address
        app.settings.lastTerminal = address
        showDashboardNarrow = false
        paletteOpen = false
    }

    private fun hasGamepad(): Boolean = InputDevice.getDeviceIds().any { id ->
        val d = InputDevice.getDevice(id) ?: return@any false
        val s = d.sources
        !d.isVirtual && ((s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD || (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK)
    }

    private fun applyImmersive() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        if (fullScreen) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private val terminalOnScreen get() = selected != null && openMod == null && (wide || !showDashboardNarrow) && !showSetup && !showAppearance

    // ---- gamepad ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (GamepadMap.isGamepad(event)) {
            val action = GamepadMap.buttons[event.keyCode]
            if (action != null) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    // Arrows repeat while held; buttons fire once.
                    val repeatOk = action in setOf(PadAction.UP, PadAction.DOWN, PadAction.LEFT, PadAction.RIGHT, PadAction.PAGE_UP, PadAction.PAGE_DOWN)
                    if (event.repeatCount == 0 || repeatOk) onPad(action)
                }
                return true
            }
        }
        // A terminal on screen owns the keyboard: keys must never click app buttons that happen
        // to hold Compose focus (Enter on a focused list row would open another terminal).
        val term = active.view
        if (terminalOnScreen && !paletteOpen && term != null && term.isAttachedToWindow && !event.isSystemNavKey()) {
            if (!term.hasFocus()) term.requestFocus()
            return when (event.action) {
                KeyEvent.ACTION_DOWN -> term.onKeyDown(event.keyCode, event)
                KeyEvent.ACTION_UP -> term.onKeyUp(event.keyCode, event)
                KeyEvent.ACTION_MULTIPLE -> term.onKeyMultiple(event.keyCode, event.repeatCount, event)
                else -> super.dispatchKeyEvent(event)
            } || super.dispatchKeyEvent(event)
        }
        return super.dispatchKeyEvent(event)
    }

    /** Back, home and volume stay with the system. */
    private fun KeyEvent.isSystemNavKey() = keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_HOME ||
        keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
        keyCode == KeyEvent.KEYCODE_APP_SWITCH || keyCode == KeyEvent.KEYCODE_POWER

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (GamepadMap.isJoystick(event)) return stick.onMotion(event)
        return super.dispatchGenericMotionEvent(event)
    }

    private fun onPad(action: PadAction) {
        if (padHelp) { padHelp = false; return }
        if (showSetup) return
        when (action) {
            PadAction.PALETTE -> if (terminalOnScreen) { paletteOpen = !paletteOpen; return }
            PadAction.DASHBOARD -> {
                paletteOpen = false
                if (!wide) showDashboardNarrow = !showDashboardNarrow || selected == null
                padCursor = selected ?: padOrder().firstOrNull()
                dashboardFocus = !dashboardFocus || !wide
                return
            }
            PadAction.PREV_TERMINAL, PadAction.NEXT_TERMINAL -> {
                val order = padOrder()
                if (order.isEmpty()) return
                val i = order.indexOf(selected)
                val next = if (action == PadAction.NEXT_TERMINAL) (i + 1).mod(order.size) else (i - 1).mod(order.size)
                open(order[next])
                dashboardFocus = false
                return
            }
            PadAction.ESC -> if (paletteOpen) { paletteOpen = false; return }
            else -> {}
        }
        if (dashboardActive()) {
            onPadDashboard(action)
        } else if (terminalOnScreen) {
            handlePadInTerminal(action, active, paletteOpen)
        }
    }

    /** In two-pane mode, Select moves the pad between the list and the terminal. */
    private var dashboardFocus by mutableStateOf(false)

    private fun dashboardActive(): Boolean =
        !showSetup && !showAppearance && ((!wide && (showDashboardNarrow || selected == null)) || (wide && (dashboardFocus || selected == null)))

    /** The gamepad walks the spaces tree, or the agents list when the tree is hidden. */
    private fun padOrder(): List<String> = app.repo.herd.value.let { h -> if (showSpaces) h.ordered else h.agents.map { (m, t) -> m.key(t) } }

    private fun onPadDashboard(action: PadAction) {
        val order = padOrder()
        if (order.isEmpty()) return
        val i = order.indexOf(padCursor).let { if (it < 0) 0 else it }
        when (action) {
            PadAction.UP -> padCursor = order[(i - 1).coerceAtLeast(0)]
            PadAction.DOWN -> padCursor = order[(i + 1).coerceAtMost(order.size - 1)]
            PadAction.ENTER, PadAction.RIGHT -> { open(order[i]); dashboardFocus = false }
            else -> {}
        }
    }

    override fun onStart() {
        super.onStart()
        if (app.settings.appLock && AppLock.available(this) && (leftAt == 0L || System.currentTimeMillis() - leftAt > AppLock.GRACE_MS)) locked = true
    }

    override fun onStop() {
        super.onStop()
        // The prompt itself can stop the activity (Android 9's PIN screen): that isn't leaving.
        if (!locked) leftAt = System.currentTimeMillis()
    }

    @Deprecated("Android 9's PIN screen answers here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        AppLock.onActivityResult(requestCode, resultCode)
    }

    private fun unlock() {
        if (unlocking) return
        unlocking = true
        AppLock.prompt(this) { ok ->
            unlocking = false
            if (ok) { locked = false; leftAt = System.currentTimeMillis() }
        }
    }

    override fun onPause() {
        super.onPause()
        stick.stop()
        handle.remote?.focus(false)
    }

    override fun onResume() {
        super.onResume()
        handle.remote?.focus(true)
    }

    // ---- UI ----

    @Composable
    private fun Root() {
        if (locked) {
            LockScreen(onUnlock = ::unlock)
            return
        }
        val link by app.repo.link.collectAsState()
        val herd by app.repo.herd.collectAsState()
        // Up here, not in the dashboard: the keyboard can switch layouts and rebuild the dashboard.
        creating?.let { (server, spaceId) ->
            val createdLater = stringResource(R.string.main_created_no_terminal)
            val machine = herd.machine(server)
            val done: (String?) -> Unit = { address ->
                creating = null
                if (address != null) pendingOpen = termKey(server, address)
                else Toast.makeText(this, createdLater, Toast.LENGTH_SHORT).show()
            }
            val space = machine?.fleet?.spaces?.firstOrNull { it.id == spaceId }
            val on = machine?.label?.takeIf { herd.machines.size > 1 }
            when {
                machine?.connection == null -> creating = null
                spaceId == null -> CreateDialog(
                    if (on != null) stringResource(R.string.main_new_space_on, on) else stringResource(R.string.main_new_space), askFolder = true, onDismiss = { creating = null },
                    create = { n, f, c -> app.repo.newSpace(server, n, f, c) }, onCreated = done)
                space != null -> CreateDialog(stringResource(R.string.main_new_tab_in, space.name), askFolder = false, onDismiss = { creating = null },
                    create = { n, _, c -> app.repo.newTab(server, space, n, c) }, onCreated = done)
                else -> creating = null
            }
        }
        LaunchedEffect(herd, pendingOpen) {
            val want = pendingOpen ?: return@LaunchedEffect
            if (herd.find(want) != null) { pendingOpen = null; open(want) }
        }

        // New or changed mods (an agent finishing one on a computer) show up within 30 s, while
        // the app is on screen: in the background nobody sees them, and each look is an SSH call.
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        LaunchedEffect(lifecycleOwner) {
            var first = true
            lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                if (!first) app.repo.refreshMods()
                first = false
                while (true) {
                    kotlinx.coroutines.delay(30_000)
                    app.repo.refreshMods()
                }
            }
        }

        // Android 13+ asks before showing notifications (the Note 8 on Android 9 never asks).
        val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        LaunchedEffect(Unit) {
            if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) pendingImage = uri }
        var photoUri by remember { mutableStateOf<Uri?>(null) }
        val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) pendingImage = photoUri }

        // Light themes need dark status and navigation bar icons.
        val dark = Palette.dark
        val barColor = Palette.bg.toArgb()
        SideEffect {
            window.statusBarColor = barColor
            window.navigationBarColor = barColor
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        if (showAppearance) {
            AppearanceScreen(onBack = { showAppearance = false })
            BackHandler { showAppearance = false }
            return
        }
        if (link is LinkState.NotConfigured || showSetup) {
            SetupScreen(onBack = if (link is LinkState.NotConfigured) null else ({ showSetup = false; setupNew = false }), startNew = setupNew)
            BackHandler(enabled = showSetup) { showSetup = false; setupNew = false }
            return
        }

        val found = herd.find(selected)
        val current: Terminal? = found?.second
        val connection = found?.first?.connection

        BoxWithConstraints(Modifier.fillMaxSize()) {
            wide = maxWidth >= 700.dp
            val compact = maxHeight < 500.dp
            val listWidth = if (maxWidth > 1100.dp) 360.dp else 300.dp
            val roomForSidebar = maxWidth >= 1100.dp
            // Out of full screen, room for the bars even when the window still thinks they're hidden
            // (started full screen, then left it): otherwise the top bar sits under the status bar.
            val padded = if (fullScreen) Modifier.fillMaxSize().imePadding()
            else Modifier.fillMaxSize().windowInsetsPadding(barsAndCutout()).imePadding()

            val dashboard: @Composable (Modifier) -> Unit = { m ->
                Box(m) {
                    DashboardScreen(
                        herd = herd, selected = selected,
                        padCursor = if (gamepadConnected && dashboardActive()) padCursor else null,
                        compact = compact, gamepadConnected = gamepadConnected,
                        showSpaces = showSpaces, split = app.settings.spacesSplit,
                        onShowSpaces = { showSpaces = it; app.settings.showSpaces = it },
                        onSplit = { app.settings.spacesSplit = it },
                        onOpen = { open(it) },
                        onInterrupt = { m, t ->
                            val api = m.connection?.api ?: return@DashboardScreen
                            app.scope.launch(Dispatchers.IO) { runCatching { api.interrupt(t.address) } }
                        },
                        onSettings = { showSetup = true },
                        onAppearance = { showAppearance = true },
                        onShowPadHelp = { padHelp = true },
                        openMod = openMod,
                        onOpenMod = { m, mod ->
                            openMod = m.key(mod.name)
                            showDashboardNarrow = false
                            app.repo.refreshMods(m.id)
                        },
                        onNewMod = { m -> newModOn = m.id; app.repo.refreshMods(m.id) },
                        onEditServer = { app.repo.setActive(it); showSetup = true },
                        onAddServer = { setupNew = true; showSetup = true },
                        onRetry = { app.repo.retryNow(it) },
                        onNewSpace = { m -> creating = m.id to null },
                        onNewTab = { m, spaceId -> creating = m.id to spaceId },
                        onRestart = { m, t, handoff -> restarting = m.key(t) to handoff },
                        onOpenBeside = if (wide) ({ k -> if (selected == null) open(k) else { beside = k; focusBeside = true } }) else null,
                    )
                }
            }
            val modMachine = openMod?.let { herd.machine(keyServer(it)) }
            val mod = modMachine?.mods?.find { it.name == openMod?.let(::keyAddress) }
            val terminalPane: @Composable (Modifier, Boolean) -> Unit = { m, showBack ->
                Box(m) {
                    if (mod != null && modMachine != null) {
                        ModScreen(
                            mod = mod,
                            connection = modMachine.connection,
                            // The mod gets the terminal last open on its own computer.
                            terminal = selected?.takeIf { keyServer(it) == modMachine.id }?.let(::keyAddress),
                            onBack = if (showBack) ({ showDashboardNarrow = true }) else ({ openMod = null }),
                            onOpenTerminal = { open(modMachine.key(it)) },
                            onEdit = { editingMod = modMachine.key(mod.name) },
                        )
                    } else if (tool != null && tool?.first == selected && found != null && connection != null) {
                        val (_, which) = tool!!
                        val back = { tool = null }
                        BackHandler(onBack = back)
                        when (which) {
                            Tool.CHANGES -> ChangesScreen(connection.ssh, current!!.foreground?.cwd?.ifBlank { null } ?: current.cwd, onBack = back)
                            Tool.USAGE -> {
                                val m = found.first
                                // Projects named after what runs there: Claude Code names its folders after the path.
                                val names = m.fleet.terminals.associate { t ->
                                    val cwd = t.foreground?.cwd?.ifBlank { null } ?: t.cwd
                                    MachineTools.projectDir(cwd) to cwd.replace(Regex("^/(Users|home)/[^/]+"), "~")
                                }
                                UsageScreen(connection.ssh, m.label, names, onBack = back)
                            }
                        }
                    } else if (current == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                stringResource(if (selected == null) R.string.main_choose_terminal else R.string.main_terminal_gone),
                                color = Palette.muted,
                            )
                        }
                    } else {
                        TerminalPane(
                            terminal = current,
                            key = selected!!,
                            connection = connection,
                            voiceServer = found?.first?.takeIf { m -> VoiceClient.voiceMachine(herd, m.id) != null }?.id,
                            compact = compact,
                            immersive = fullScreen,
                            handle = handle,
                            paletteOpen = paletteOpen,
                            onPaletteClose = { paletteOpen = false },
                            onBack = when {
                                showBack -> ({ showDashboardNarrow = true })
                                // Split with no sidebar: back closes the second pane and the list returns.
                                besideShown && !roomForSidebar -> ({ beside = null; focusBeside = false })
                                else -> null
                            },
                            onToggleImmersive = {
                                fullScreen = !fullScreen
                                app.settings.immersive = fullScreen
                                applyImmersive()
                            },
                            onPickImage = { pickImage.launch("image/*") },
                            onTakePhoto = {
                                val dir = File(cacheDir, "camera").apply { mkdirs() }
                                val f = File(dir, "foto-${System.currentTimeMillis()}.jpg")
                                photoUri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", f)
                                takePhoto.launch(photoUri!!)
                            },
                            onTool = { tool = selected!! to it },
                            pendingImage = pendingImage,
                            onImageHandled = { pendingImage = null },
                        )
                        // Text shared from another app goes in as a paste, without Enter.
                        LaunchedEffect(pendingText, handle.remote) {
                            val text = pendingText ?: return@LaunchedEffect
                            handle.remote?.let { it.paste(text); pendingText = null }
                        }
                    }
                }
            }

            val besideFound = beside?.takeIf { it != selected }?.let { herd.find(it) }
            Box(padded) {
                if (wide && fullScreen && (current != null || mod != null)) {
                    besideShown = false
                    // Full screen: the sidebar steps aside and the terminal takes all of it.
                    terminalPane(Modifier.fillMaxSize(), false)
                } else if (wide && besideFound != null && (current != null || mod != null)) {
                    // Two terminals side by side; the sidebar too when there's room for it.
                    besideShown = true
                    Row(Modifier.fillMaxSize()) {
                        if (roomForSidebar) {
                            dashboard(Modifier.width(listWidth).fillMaxHeight())
                            Spacer(Modifier.width(1.dp).fillMaxHeight().background(Palette.line))
                        }
                        val main: @Composable (Modifier) -> Unit = { m -> terminalPane(m.tapFocus { focusBeside = false }, false) }
                        val other: @Composable (Modifier) -> Unit = { m ->
                            Box(m.tapFocus { focusBeside = true }) {
                                val (bm, bt) = besideFound
                                TerminalPane(
                                    terminal = bt, key = beside!!, connection = bm.connection, voiceServer = null,
                                    compact = compact, immersive = false, handle = handleBeside,
                                    paletteOpen = false, onPaletteClose = {},
                                    onBack = { beside = null; focusBeside = false },
                                    onToggleImmersive = {}, onPickImage = {}, onTakePhoto = {},
                                    pendingImage = null, onImageHandled = {},
                                )
                            }
                        }
                        SplitPanes(
                            stacked = besideStacked,
                            share = besideShare,
                            swapped = besideFirst,
                            focusA = !focusBeside,
                            onShare = { besideShare = it },
                            onShareDone = { app.settings.besideShare = besideShare },
                            // Each terminal keeps its size when they trade places.
                            onSwap = {
                                besideFirst = !besideFirst
                                besideShare = 1f - besideShare
                                app.settings.besideShare = besideShare
                            },
                            onToggleStacked = {
                                besideStacked = !besideStacked
                                app.settings.besideStacked = besideStacked
                            },
                            a = main,
                            b = other,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                } else if (wide) {
                    besideShown = false
                    Row(Modifier.fillMaxSize()) {
                        // Note 8 landscape / DeX: list and terminal side by side.
                        dashboard(Modifier.width(listWidth).fillMaxHeight())
                        Spacer(Modifier.width(1.dp).fillMaxHeight().background(Palette.line))
                        terminalPane(Modifier.weight(1f).fillMaxHeight(), false)
                    }
                } else {
                    besideShown = false
                    if (showDashboardNarrow || (selected == null && mod == null)) dashboard(Modifier.fillMaxSize())
                    else terminalPane(Modifier.fillMaxSize(), true)
                    BackHandler(enabled = !showDashboardNarrow && (selected != null || mod != null)) {
                        if (paletteOpen) paletteOpen = false else showDashboardNarrow = true
                    }
                }
            }
        }

        newModOn?.let { herd.machine(it) }?.let { m ->
            NewModDialog(
                listing = m.modsHome,
                connection = m.connection,
                onDismiss = { newModOn = null },
                onOpenTerminal = { open(m.key(it)) },
                onOpenMod = { name ->
                    openMod = m.key(name)
                    showDashboardNarrow = false
                },
                onChanged = { app.repo.refreshMods(m.id) },
            )
        }
        editingMod?.let { key ->
            val m = herd.machine(keyServer(key))
            EditModDialog(
                slug = keyAddress(key),
                title = m?.mods?.find { it.name == keyAddress(key) }?.title ?: keyAddress(key),
                listing = m?.modsHome,
                connection = m?.connection,
                onDismiss = { editingMod = null },
                onOpenTerminal = { a -> m?.let { open(it.key(a)) } },
            )
        }

        restarting?.let { (key, handoff) ->
            val target = herd.find(key)
            if (target == null) { restarting = null; return@let }
            AlertDialog(
                onDismissRequest = { restarting = null },
                title = { Text(stringResource(if (handoff) R.string.more_restart_handoff else R.string.more_restart)) },
                text = { Text(stringResource(if (handoff) R.string.more_restart_handoff_body else R.string.more_restart_body, target.second.displayName)) },
                confirmButton = {
                    TextButton(onClick = {
                        restarting = null
                        val api = target.first.connection?.api ?: return@TextButton
                        val ctx = this@MainActivity
                        app.scope.launch {
                            try {
                                val address = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    AgentRestart.restart(api, target.second, handoff) { step ->
                                        app.scope.launch { Toast.makeText(ctx, step, Toast.LENGTH_SHORT).show() }
                                    }
                                }
                                pendingOpen = termKey(target.first.id, address)
                            } catch (e: Exception) {
                                Toast.makeText(ctx, getString(R.string.more_restart_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                            }
                        }
                    }) { Text(stringResource(R.string.more_restart_confirm)) }
                },
                dismissButton = { TextButton(onClick = { restarting = null }) { Text(stringResource(R.string.more_cancel)) } },
            )
        }

        // A computer asking about its key, one at a time.
        herd.machines.firstOrNull { it.link is LinkState.NeedsHostKey || it.link is LinkState.HostKeyChanged }?.let { m ->
            HostKeyDialogs(m.id, m.link, m.label.takeIf { herd.machines.size > 1 })
        }
        if (padHelp) PadHelp { padHelp = false }
    }
}

@Composable
private fun PadHelp(onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.main_pad_title)) },
        text = {
            Column {
                listOf(
                    "A" to "Enter",
                    "B" to "Esc",
                    "X" to "Tab",
                    "Y" to stringResource(R.string.main_pad_shift_tab),
                    stringResource(R.string.main_pad_dpad) to stringResource(R.string.main_pad_arrows),
                    stringResource(R.string.main_pad_right_stick) to stringResource(R.string.main_pad_scroll),
                    "L1 / R1" to stringResource(R.string.main_pad_prev_next),
                    "L3" to "Ctrl+C",
                    "R3" to stringResource(R.string.main_pad_bottom),
                    "Start" to stringResource(R.string.main_pad_palette),
                    "Select" to stringResource(R.string.main_pad_select),
                ).forEach { (b, what) ->
                    Row(Modifier.padding(vertical = 3.dp)) {
                        Text(b, fontFamily = Mono, color = Palette.accent, modifier = Modifier.width(170.dp), fontSize = 13.sp)
                        Text(what, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.main_pad_any_button), color = Palette.muted, fontSize = 12.sp, modifier = Modifier.clip(rounded(4)))
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.main_got_it)) } },
    )
}

/** Notes which pane a touch went to, without taking the touch from it. */
private fun Modifier.tapFocus(onTouch: () -> Unit) = this.then(
    Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                if (e.changes.any { it.pressed }) onTouch()
            }
        }
    }
)

@OptIn(ExperimentalLayoutApi::class)
@androidx.compose.runtime.Composable
private fun barsAndCutout(): WindowInsets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
