package app.rebanho.ui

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
import androidx.compose.foundation.layout.safeDrawingPadding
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.rebanho.R
import app.rebanho.RebanhoApp
import app.rebanho.data.LinkState
import app.rebanho.protocol.Terminal
import app.rebanho.service.Notifier
import app.rebanho.term.GamepadMap
import app.rebanho.term.PadAction
import app.rebanho.term.StickReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private val app get() = RebanhoApp.instance

    // Screen state the activity also drives (gamepad, intents).
    private var selected by mutableStateOf<String?>(null)
    /** A mobile mod shown where the terminal goes (its name), or null for the terminal. */
    private var openMod by mutableStateOf<String?>(null)
    private var newModOpen by mutableStateOf(false)
    private var editingMod by mutableStateOf<String?>(null)
    private var showDashboardNarrow by mutableStateOf(true)
    private var showSetup by mutableStateOf(false)
    private var showAppearance by mutableStateOf(false)
    /** Settings opened from "Add server": it starts on a blank server. */
    private var setupNew by mutableStateOf(false)
    /** The create dialog: "" for a new space, else the id of the space that gets a tab. */
    private var creating by mutableStateOf<String?>(null)
    /** A terminal just made, to open once it's in the list. */
    private var pendingOpen by mutableStateOf<String?>(null)
    private var paletteOpen by mutableStateOf(false)
    private var padHelp by mutableStateOf(false)
    private var padCursor by mutableStateOf<String?>(null)
    private var showSpaces by mutableStateOf(true)
    private var gamepadConnected by mutableStateOf(false)
    private var fullScreen by mutableStateOf(false)
    private var pendingImage by mutableStateOf<Uri?>(null)
    private var pendingText by mutableStateOf<String?>(null)
    private var wide = false
    private val handle = TerminalHandle()
    private val stick = StickReader(onAction = { onPad(it) }, onScroll = { handle.sink?.scroll(it) })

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

    private fun open(address: String) {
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
        val term = handle.view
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
                padCursor = selected ?: padOrder().firstOrNull()?.address
                dashboardFocus = !dashboardFocus || !wide
                return
            }
            PadAction.PREV_TERMINAL, PadAction.NEXT_TERMINAL -> {
                val order = padOrder()
                if (order.isEmpty()) return
                val i = order.indexOfFirst { it.address == selected }
                val next = if (action == PadAction.NEXT_TERMINAL) (i + 1).mod(order.size) else (i - 1).mod(order.size)
                open(order[next].address)
                dashboardFocus = false
                return
            }
            PadAction.ESC -> if (paletteOpen) { paletteOpen = false; return }
            else -> {}
        }
        if (dashboardActive()) {
            onPadDashboard(action)
        } else if (terminalOnScreen) {
            handlePadInTerminal(action, handle, paletteOpen)
        }
    }

    /** In two-pane mode, Select moves the pad between the list and the terminal. */
    private var dashboardFocus by mutableStateOf(false)

    private fun dashboardActive(): Boolean =
        !showSetup && !showAppearance && ((!wide && (showDashboardNarrow || selected == null)) || (wide && (dashboardFocus || selected == null)))

    /** The gamepad walks the spaces tree, or the agents list when the tree is hidden. */
    private fun padOrder() = app.repo.fleet.value.let { if (showSpaces) it.ordered else it.agents }

    private fun onPadDashboard(action: PadAction) {
        val order = padOrder()
        if (order.isEmpty()) return
        val i = order.indexOfFirst { it.address == padCursor }.let { if (it < 0) 0 else it }
        when (action) {
            PadAction.UP -> padCursor = order[(i - 1).coerceAtLeast(0)].address
            PadAction.DOWN -> padCursor = order[(i + 1).coerceAtMost(order.size - 1)].address
            PadAction.ENTER, PadAction.RIGHT -> { open(order[i].address); dashboardFocus = false }
            else -> {}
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
        val link by app.repo.link.collectAsState()
        val fleet by app.repo.fleet.collectAsState()
        val connection by app.repo.connection.collectAsState()
        val mods by app.repo.mods.collectAsState()
        val modsHome by app.repo.modsHome.collectAsState()
        val servers by app.repo.servers.collectAsState()
        val activeServer by app.repo.activeServer.collectAsState()
        // Up here, not in the dashboard: the keyboard can switch layouts and rebuild the dashboard.
        creating?.let { target ->
            val createdLater = stringResource(R.string.main_created_no_terminal)
            val done: (String?) -> Unit = { address ->
                creating = null
                if (address != null) pendingOpen = address
                else Toast.makeText(this, createdLater, Toast.LENGTH_SHORT).show()
            }
            val space = fleet.spaces.firstOrNull { it.id == target }
            when {
                connection == null -> creating = null
                target.isEmpty() -> CreateDialog(stringResource(R.string.main_new_space), askFolder = true, onDismiss = { creating = null },
                    create = { n, f, c -> app.repo.newSpace(n, f, c) }, onCreated = done)
                space != null -> CreateDialog(stringResource(R.string.main_new_tab_in, space.name), askFolder = false, onDismiss = { creating = null },
                    create = { n, _, c -> app.repo.newTab(space, n, c) }, onCreated = done)
                else -> creating = null
            }
        }
        LaunchedEffect(fleet, pendingOpen) {
            val want = pendingOpen ?: return@LaunchedEffect
            if (fleet.find(want) != null) { pendingOpen = null; open(want) }
        }

        // Another server: its terminals have other addresses, so pick up where that one was left.
        var seenServer by remember { mutableStateOf(activeServer) }
        LaunchedEffect(activeServer) {
            if (activeServer != seenServer) {
                seenServer = activeServer
                selected = app.settings.lastTerminal
                padCursor = null
                openMod = null
                showDashboardNarrow = true
            }
        }
        // New or changed mods (an agent finishing one on the Mac) show up within 30 s.
        LaunchedEffect(connection?.generation) {
            while (connection != null) {
                kotlinx.coroutines.delay(30_000)
                app.repo.refreshMods()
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

        val current: Terminal? = fleet.find(selected)

        BoxWithConstraints(Modifier.fillMaxSize()) {
            wide = maxWidth >= 700.dp
            val compact = maxHeight < 500.dp
            val listWidth = if (maxWidth > 1100.dp) 360.dp else 300.dp
            val padded = if (fullScreen) Modifier.fillMaxSize().imePadding() else Modifier.fillMaxSize().safeDrawingPadding().imePadding()

            val dashboard: @Composable (Modifier) -> Unit = { m ->
                Box(m) {
                    DashboardScreen(
                        fleet = fleet, link = link, selected = selected,
                        padCursor = if (gamepadConnected && dashboardActive()) padCursor else null,
                        compact = compact, gamepadConnected = gamepadConnected,
                        showSpaces = showSpaces, split = app.settings.spacesSplit,
                        onShowSpaces = { showSpaces = it; app.settings.showSpaces = it },
                        onSplit = { app.settings.spacesSplit = it },
                        onOpen = { open(it.address) },
                        onInterrupt = { t ->
                            val api = connection?.api ?: return@DashboardScreen
                            app.scope.launch(Dispatchers.IO) { runCatching { api.interrupt(t.address) } }
                        },
                        onSettings = { showSetup = true },
                        onAppearance = { showAppearance = true },
                        onShowPadHelp = { padHelp = true },
                        mods = mods,
                        openMod = openMod,
                        onOpenMod = {
                            openMod = it.name
                            showDashboardNarrow = false
                            app.repo.refreshMods()
                        },
                        canAddMods = connection != null && modsHome != null,
                        onNewMod = { newModOpen = true; app.repo.refreshMods() },
                        servers = servers,
                        activeServer = activeServer,
                        onSwitchServer = { app.repo.switchServer(it) },
                        onAddServer = { setupNew = true; showSetup = true },
                        onNewSpace = if (connection != null) ({ creating = "" }) else null,
                        onNewTab = if (connection != null) ({ creating = it }) else null,
                    )
                }
            }
            val mod = mods.find { it.name == openMod }
            val terminalPane: @Composable (Modifier, Boolean) -> Unit = { m, showBack ->
                Box(m) {
                    if (mod != null) {
                        ModScreen(
                            mod = mod,
                            connection = connection,
                            terminal = selected,
                            onBack = if (showBack) ({ showDashboardNarrow = true }) else ({ openMod = null }),
                            onOpenTerminal = { open(it) },
                            onEdit = { editingMod = mod.name },
                        )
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
                            connection = connection,
                            compact = compact,
                            immersive = fullScreen,
                            handle = handle,
                            paletteOpen = paletteOpen,
                            onPaletteClose = { paletteOpen = false },
                            onBack = if (showBack) ({ showDashboardNarrow = true }) else null,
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

            Box(padded) {
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        // Note 8 landscape / DeX: list and terminal side by side.
                        dashboard(Modifier.width(listWidth).fillMaxHeight())
                        Spacer(Modifier.width(1.dp).fillMaxHeight().background(Palette.line))
                        terminalPane(Modifier.weight(1f).fillMaxHeight(), false)
                    }
                } else {
                    if (showDashboardNarrow || (selected == null && mod == null)) dashboard(Modifier.fillMaxSize())
                    else terminalPane(Modifier.fillMaxSize(), true)
                    BackHandler(enabled = !showDashboardNarrow && (selected != null || mod != null)) {
                        if (paletteOpen) paletteOpen = false else showDashboardNarrow = true
                    }
                }
            }
        }

        if (newModOpen) NewModDialog(
            listing = modsHome,
            connection = connection,
            onDismiss = { newModOpen = false },
            onOpenTerminal = { open(it) },
            onOpenMod = { name ->
                openMod = name
                showDashboardNarrow = false
            },
            onChanged = { app.repo.refreshMods() },
        )
        editingMod?.let { name ->
            EditModDialog(
                slug = name,
                title = mods.find { it.name == name }?.title ?: name,
                listing = modsHome,
                connection = connection,
                onDismiss = { editingMod = null },
                onOpenTerminal = { open(it) },
            )
        }

        HostKeyDialogs(link)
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
