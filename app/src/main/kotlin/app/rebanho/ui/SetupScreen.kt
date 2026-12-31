package app.rebanho.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.RebanhoApp
import app.rebanho.data.HostConfig
import app.rebanho.data.newServerId
import app.rebanho.data.SshDiscovery
import app.rebanho.data.describeSshMessage
import app.rebanho.ssh.HostKeySeen
import app.rebanho.ssh.UnknownHostKeyException
import app.rebanho.ssh.HostKeyMismatchException
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.width
import app.rebanho.data.LinkState
import app.rebanho.ssh.SshTarget

@Composable
fun SetupScreen(onBack: (() -> Unit)?, startNew: Boolean = false) {
    val app = RebanhoApp.instance
    val context = LocalContext.current
    val servers by app.repo.servers.collectAsState()
    val active by app.repo.activeServer.collectAsState()
    // The server being edited: the connected one, or a new one when asked for.
    var editing by rememberSaveable { mutableStateOf(if (startNew) newServerId() else app.settings.host.id) }
    val current = remember(editing, servers) { servers.firstOrNull { it.id == editing } ?: HostConfig(id = editing) }
    var name by remember(editing) { mutableStateOf(current.name) }
    var host by remember(editing) { mutableStateOf(current.host) }
    var port by remember(editing) { mutableStateOf(current.port.toString()) }
    var user by remember(editing) { mutableStateOf(current.user) }
    var command by remember(editing) { mutableStateOf(current.command) }
    var advanced by remember(editing) { mutableStateOf(current.command != SshTarget.DEFAULT_COMMAND) }
    var removing by remember { mutableStateOf<HostConfig?>(null) }
    var password by remember(editing) { mutableStateOf("") }
    var byHand by remember { mutableStateOf(false) }
    var authorizing by remember { mutableStateOf(false) }
    var authError by remember(editing) { mutableStateOf<String?>(null) }
    // A host key confirmed in this screen, for the address it belongs to: a retry after a wrong password doesn't ask again.
    var trustedNow by remember(editing) { mutableStateOf<Pair<String, HostKeySeen>?>(null) }
    var askTrust by remember { mutableStateOf<Pair<HostConfig, HostKeySeen>?>(null) }
    val scope = rememberCoroutineScope()
    // Computers on this network that take SSH logins, while this screen is open.
    val discovery = remember { SshDiscovery(context.applicationContext) }
    val found by discovery.found.collectAsState()
    DisposableEffect(Unit) { discovery.start(); onDispose { discovery.stop() } }
    var keepConnected by remember { mutableStateOf(app.settings.keepConnected) }
    val link by app.repo.link.collectAsState()
    val herd by app.repo.herd.collectAsState()
    // After Connect: back to the dashboard once the new connection is up. 1 = asked, 2 = saw it start.
    var leaving by remember { mutableStateOf(0) }
    LaunchedEffect(link, leaving) {
        when {
            leaving == 1 && link !is LinkState.Connected -> leaving = 2
            leaving == 2 && link is LinkState.Connected -> { leaving = 0; onBack?.invoke() }
            leaving == 2 && (link is LinkState.Failed || link is LinkState.HostKeyChanged) -> leaving = 0
        }
    }
    val pubKey = remember { app.settings.identity.authorizedKeysLine }
    val keyCommand = remember(pubKey) {
        "mkdir -p ~/.ssh && echo '$pubKey' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
    }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.main_back)) }
                Text(stringResource(R.string.main_setup_title), fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(stringResource(R.string.main_setup_intro), color = Palette.muted)

            // Every saved server; tap one to edit it, ＋ for another.
            if (servers.isNotEmpty()) {
                Text(stringResource(R.string.main_servers).uppercase(), color = Palette.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    servers.forEach { sv ->
                        val on = sv.id == editing
                        Row(
                            Modifier.clip(rounded(10))
                                .background(if (on) Palette.accent.copy(alpha = 0.2f) else Palette.surface2)
                                .clickable { editing = sv.id }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            herd.machine(sv.id)?.link?.let { l ->
                                StatusDot(when (l) { is LinkState.Connected -> "done"; is LinkState.Connecting -> "working"; else -> "error" }, 7.dp)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(sv.label, color = if (on) Palette.accent else Palette.text, fontSize = 14.sp, maxLines = 1)
                        }
                    }
                    val isNew = servers.none { it.id == editing }
                    Text(
                        "＋ " + stringResource(R.string.main_new_server), color = if (isNew) Palette.accent else Palette.muted, fontSize = 14.sp, maxLines = 1,
                        modifier = Modifier.clip(rounded(10)).border(1.dp, if (isNew) Palette.accent else Palette.line, rounded(10))
                            .clickable { if (!isNew) editing = newServerId() }.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            Step("1", stringResource(R.string.main_step1_title)) {
                Text(stringResource(R.string.main_step1_body), color = Palette.muted)
            }

            Step("2", stringResource(R.string.main_step3_title)) {
                // Macs with Remote Login on announce themselves on the network: one tap fills the address.
                Text(
                    stringResource(if (found.isEmpty()) R.string.main_searching_network else R.string.main_found_on_network),
                    color = Palette.muted, fontSize = 13.sp,
                )
                if (found.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    found.forEach { c ->
                        val on = host == c.host && port == c.port.toString()
                        Text(
                            c.name, color = if (on) Palette.accent else Palette.text, fontSize = 14.sp, maxLines = 1,
                            modifier = Modifier.clip(rounded(10))
                                .background(if (on) Palette.accent.copy(alpha = 0.2f) else Palette.surface2)
                                .clickable {
                                    host = c.host; port = c.port.toString()
                                    if (name.isBlank()) name = c.name
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
                OutlinedTextField(
                    name, { name = it },
                    label = { Text(stringResource(R.string.main_server_name_label)) },
                    placeholder = { Text(if (user.isNotBlank() && host.isNotBlank()) "$user@$host" else "") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    host, { host = it.trim() },
                    label = { Text(stringResource(R.string.main_host_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        user, { user = it.trim() },
                        label = { Text(stringResource(R.string.main_user_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        port, { port = it.filter(Char::isDigit).take(5) },
                        label = { Text(stringResource(R.string.main_port_label)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.widthIn(max = 110.dp),
                    )
                }
                TextButton(onClick = { advanced = !advanced }) { Text(stringResource(if (advanced) R.string.main_hide_advanced else R.string.main_advanced)) }
                if (advanced) {
                    OutlinedTextField(
                        command, { command = it },
                        label = { Text(stringResource(R.string.main_remote_command)) },
                        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Mono, fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(onClick = { command = SshTarget.DEFAULT_COMMAND }) { Text(stringResource(R.string.main_restore_default)) }
                }
            }

            Step("3", stringResource(R.string.main_step_authorize_title)) {
                OutlinedTextField(
                    password, { password = it },
                    label = { Text(stringResource(R.string.main_password_label)) },
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.main_password_help), color = Palette.muted, fontSize = 13.sp)
                TextButton(onClick = { byHand = !byHand }) { Text(stringResource(if (byHand) R.string.main_hide_by_hand else R.string.main_by_hand)) }
                if (byHand) {
                    Text(stringResource(R.string.main_by_hand_body), color = Palette.muted)
                    SelectionContainer {
                        Text(
                            keyCommand,
                            fontFamily = Mono,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(rounded(8))
                                .background(Palette.surface2)
                                .padding(10.dp),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { copy(context, "rebanho", keyCommand) }) {
                            Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.padding(4.dp)); Text(stringResource(R.string.main_copy_command))
                        }
                        OutlinedButton(onClick = { share(context, keyCommand) }) {
                            Icon(Icons.Default.Share, null); Spacer(Modifier.padding(4.dp)); Text(stringResource(R.string.main_send_command))
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.main_keep_connected_title))
                    Text(stringResource(R.string.main_keep_connected_body), color = Palette.muted, fontSize = 13.sp)
                }
                Switch(keepConnected, { keepConnected = it; app.settings.keepConnected = it })
            }

            var appLock by remember { mutableStateOf(app.settings.appLock) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.more_lock_setting))
                    Text(
                        stringResource(if (AppLock.available(context)) R.string.more_lock_setting_body else R.string.more_lock_no_screen_lock),
                        color = Palette.muted, fontSize = 13.sp,
                    )
                }
                Switch(appLock, { appLock = it; app.settings.appLock = it }, enabled = appLock || AppLock.available(context))
            }

            PushRow()

            LanguageRow()

            DiagnosticsRow()

            current.pinnedFingerprint?.let {
                Text(stringResource(R.string.main_trusted_key, it), color = Palette.muted, fontSize = 12.sp, fontFamily = Mono)
            }

            fun edited() = current.copy(name = name.trim(), host = host, port = port.toIntOrNull() ?: 22, user = user, command = command.ifBlank { SshTarget.DEFAULT_COMMAND })
            // With a password: log in with it once, add the key, then connect with the key.
            fun authorize(config: HostConfig, trusted: HostKeySeen?) {
                authorizing = true; authError = null
                scope.launch {
                    try {
                        val where = "${config.host}:${config.port}"
                        if (trusted != null) trustedNow = where to trusted
                        val pin = trusted ?: trustedNow?.takeIf { it.first == where }?.second
                            ?: current.pinnedHostKey?.takeIf { current.host == config.host && current.port == config.port }
                                ?.let { HostKeySeen("", current.pinnedFingerprint ?: "", it) }
                        val seen = app.repo.authorizeWithPassword(config.copy(pinnedHostKey = pin?.base64), password)
                        password = ""
                        app.repo.updateHost(config, trusted = seen)
                    } catch (e: UnknownHostKeyException) {
                        leaving = 1
                        askTrust = config to e.seen
                    } catch (e: HostKeyMismatchException) {
                        leaving = 0
                        authError = context.getString(R.string.main_link_key_changed)
                    } catch (e: Exception) {
                        leaving = 0
                        val msg = (e.cause?.message ?: e.message ?: e.javaClass.simpleName)
                        authError = if (msg.contains("Auth fail", true) || msg.contains("Auth cancel", true)) context.getString(R.string.main_password_refused)
                        else context.getString(R.string.main_authorize_failed, describeSshMessage(msg))
                    } finally {
                        authorizing = false
                    }
                }
            }

            Button(
                enabled = host.isNotBlank() && user.isNotBlank() && !authorizing,
                onClick = { leaving = 1; if (password.isNotEmpty()) authorize(edited(), null) else app.repo.updateHost(edited()) },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(stringResource(R.string.main_connect), fontSize = 16.sp) }
            if (authorizing) Text(stringResource(R.string.main_authorizing), color = Palette.muted, fontSize = 13.sp)
            authError?.let { Text(it, color = Palette.error, fontSize = 13.sp) }

            askTrust?.let { (config, seen) ->
                AlertDialog(
                    onDismissRequest = { askTrust = null },
                    title = { Text(stringResource(R.string.main_trust_title)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.main_trust_body))
                            Text("${seen.type}\n${seen.fingerprint}", fontFamily = Mono, fontSize = 13.sp)
                        }
                    },
                    confirmButton = { Button(onClick = { askTrust = null; authorize(config, seen) }) { Text(stringResource(R.string.main_trust)) } },
                    dismissButton = { TextButton(onClick = { askTrust = null }) { Text(stringResource(R.string.main_cancel)) } },
                )
            }

            if (servers.any { it.id == editing }) {
                TextButton(onClick = { removing = current }) { Text(stringResource(R.string.main_remove_server), color = Palette.error) }
            }

            LinkLine(link)
            Spacer(Modifier.height(24.dp))
        }
    }

    HostKeyDialogs(active, link)

    removing?.let { sv ->
        AlertDialog(
            onDismissRequest = { removing = null },
            text = { Text(stringResource(R.string.main_remove_server_confirm, sv.label)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    app.repo.removeServer(sv.id)
                    editing = app.settings.host.id
                }) { Text(stringResource(R.string.main_remove), color = Palette.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.main_cancel)) } },
        )
    }
}

@Composable
private fun Step(n: String, title: String, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(rounded(12))
            .background(Palette.surface)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(n, color = Palette.onAccent, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(50)).background(Palette.accent).padding(horizontal = 9.dp, vertical = 2.dp))
            Spacer(Modifier.padding(5.dp))
            Text(title, fontWeight = FontWeight.SemiBold)
        }
        content()
    }
}

@Composable
fun LinkLine(link: LinkState, serverName: String? = null, small: Boolean = false) {
    val (color, text) = when (link) {
        is LinkState.Connected -> Palette.accent to stringResource(R.string.main_link_connected, serverName?.takeIf { it.isNotBlank() } ?: link.coreName)
        is LinkState.Connecting -> Palette.working to
            if (link.attempt > 1) stringResource(R.string.main_link_connecting_attempt, link.attempt) else stringResource(R.string.main_link_connecting)
        is LinkState.Failed -> Palette.error to stringResource(R.string.main_link_failed, link.message, link.retryInSeconds)
        is LinkState.Offline -> Palette.error to stringResource(R.string.main_link_offline, link.message)
        is LinkState.NeedsHostKey -> Palette.blocked to stringResource(R.string.main_link_needs_key)
        is LinkState.HostKeyChanged -> Palette.error to stringResource(R.string.main_link_key_changed)
        LinkState.Idle -> Palette.muted to stringResource(R.string.main_link_idle)
        LinkState.NotConfigured -> Palette.muted to stringResource(R.string.main_link_not_configured)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(if (link is LinkState.Connecting) "working" else null, if (small) 6.dp else 8.dp)
        Spacer(Modifier.padding(if (small) 3.dp else 4.dp))
        Text(text, color = color, fontSize = if (small) 12.sp else 13.sp, maxLines = if (small) 2 else 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/**
 * The app's language: the phone's, or one picked here. Picking one recreates the activity so
 * every screen reloads its strings.
 */
@Composable
private fun LanguageRow() {
    val context = LocalContext.current
    val current = remember { L10n.language(context) }
    var picking by remember { mutableStateOf(false) }
    val systemLabel = stringResource(R.string.main_language_system)
    fun label(tag: String, name: String) = if (tag == "system") systemLabel else name
    val currentName = L10n.LANGUAGES.firstOrNull { it.first == current }?.let { label(it.first, it.second) } ?: systemLabel

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clip(rounded(8)).clickable { picking = true }.padding(vertical = 6.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.main_language))
            Text(currentName, color = Palette.muted, fontSize = 13.sp)
        }
    }

    if (picking) AlertDialog(
        onDismissRequest = { picking = false },
        title = { Text(stringResource(R.string.main_language)) },
        text = {
            Column {
                L10n.LANGUAGES.forEach { (tag, name) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(rounded(8))
                            .clickable {
                                picking = false
                                if (tag != current) {
                                    L10n.setLanguage(tag)
                                    app.rebanho.RebanhoApp.instance.createChannels()
                                    app.rebanho.RebanhoApp.instance.repo.relabel()
                                    context.findActivity()?.recreate()
                                }
                            }
                            .padding(vertical = 2.dp),
                    ) {
                        RadioButton(selected = tag == current, onClick = null)
                        Spacer(Modifier.padding(4.dp))
                        Text(label(tag, name))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.main_cancel)) } },
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Trust on first use: show the fingerprint so it can be compared on the computer. [server]: whose
 * key; [name] says which computer when there are several.
 */
@Composable
fun HostKeyDialogs(server: String, link: LinkState, name: String? = null) {
    val app = RebanhoApp.instance
    val title: @Composable (Int) -> Unit = { res -> Text(stringResource(res) + if (name != null) " · $name" else "") }
    when (link) {
        is LinkState.NeedsHostKey -> AlertDialog(
            onDismissRequest = {},
            title = { title(R.string.main_trust_title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.main_trust_body))
                    Text("${link.seen.type}\n${link.seen.fingerprint}", fontFamily = Mono, fontSize = 13.sp)
                    Text(stringResource(R.string.main_trust_on_mac, "ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub"), color = Palette.muted, fontSize = 12.sp, fontFamily = Mono)
                }
            },
            confirmButton = { Button(onClick = { app.repo.trustHostKey(server, link.seen) }) { Text(stringResource(R.string.main_trust)) } },
            dismissButton = { TextButton(onClick = { app.repo.stop(server) }) { Text(stringResource(R.string.main_cancel)) } },
        )
        is LinkState.HostKeyChanged -> AlertDialog(
            onDismissRequest = {},
            title = { title(R.string.main_key_changed_title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.main_key_changed_body))
                    Text(stringResource(R.string.main_key_before, link.pinnedFingerprint ?: "?"), fontFamily = Mono, fontSize = 12.sp)
                    Text(stringResource(R.string.main_key_now, link.seen.fingerprint), fontFamily = Mono, fontSize = 12.sp, color = Palette.error)
                }
            },
            confirmButton = { TextButton(onClick = { app.repo.trustHostKey(server, link.seen) }) { Text(stringResource(R.string.main_accept_new_key), color = Palette.error) } },
            dismissButton = { Button(onClick = { app.repo.stop(server) }) { Text(stringResource(R.string.main_dont_connect)) } },
        )
        else -> {}
    }
}

fun copy(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, L10n.str(R.string.main_copied), Toast.LENGTH_SHORT).show()
}

fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, L10n.str(R.string.main_send_to_mac)))
}

/**
 * Notifications with the app closed, through a UnifiedPush distributor the person installed
 * (ntfy, NextPush…). Off by default: the messages go through the distributor's server.
 */
@Composable
private fun PushRow() {
    val context = LocalContext.current
    val state by app.rebanho.service.Push.state.collectAsState()
    var pick by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    val on = state !is app.rebanho.service.Push.State.Off && state !is app.rebanho.service.Push.State.Failed
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.more_push_title))
            val line = when (val s = state) {
                app.rebanho.service.Push.State.Off -> stringResource(R.string.more_push_body)
                is app.rebanho.service.Push.State.Waiting -> stringResource(R.string.more_push_waiting)
                is app.rebanho.service.Push.State.On -> stringResource(R.string.more_push_on, java.net.URI(s.endpoint).host ?: s.endpoint)
                is app.rebanho.service.Push.State.Failed -> stringResource(R.string.more_push_failed, s.reason)
            }
            Text(line, color = Palette.muted, fontSize = 13.sp)
        }
        Switch(on, { want ->
            if (!want) app.rebanho.service.Push.unregister(context)
            else {
                val found = app.rebanho.service.Push.distributors(context)
                when (found.size) {
                    0 -> pick = emptyList()
                    1 -> app.rebanho.service.Push.register(context, found.first().first)
                    else -> pick = found
                }
            }
        })
    }
    pick?.let { list ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pick = null },
            title = { Text(stringResource(R.string.more_push_title)) },
            text = {
                Column {
                    if (list.isEmpty()) Text(stringResource(R.string.more_push_no_distributor))
                    list.forEach { (pkg, label) ->
                        androidx.compose.material3.TextButton(onClick = { pick = null; app.rebanho.service.Push.register(context, pkg) }) { Text(label) }
                    }
                }
            },
            confirmButton = {
                if (list.isEmpty()) androidx.compose.material3.TextButton(onClick = {
                    pick = null
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://unifiedpush.org/users/distributors/"))) }
                }) { Text(stringResource(R.string.more_push_get_one)) }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { pick = null }) { Text(stringResource(R.string.more_cancel)) } },
        )
    }
}

/** Settings row: what went wrong, to read and send on from the phone itself. */
@Composable
private fun DiagnosticsRow() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var count by remember { mutableStateOf(app.rebanho.Diagnostics.count()) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clip(rounded(8)).clickable { open = true }.padding(vertical = 6.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.diag_title))
            Text(
                if (count == 0) stringResource(R.string.diag_none) else pluralStringResource(R.plurals.diag_count, count, count),
                color = Palette.muted, fontSize = 13.sp,
            )
        }
    }
    if (!open) return
    var report by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        report = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.rebanho.Diagnostics.report(context) }
    }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.diag_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.diag_body), color = Palette.muted, fontSize = 13.sp)
                val text = report
                if (text == null) CircularProgressIndicator(Modifier.padding(8.dp))
                else androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(
                        text, fontFamily = Mono, fontSize = 10.sp, lineHeight = 13.sp,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(rounded(8)).background(Palette.surface2)
                            .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = report != null, onClick = { report?.let { share(context, it) } }) { Text(stringResource(R.string.diag_share)) }
        },
        dismissButton = {
            Row {
                TextButton(enabled = report != null, onClick = { report?.let { copy(context, "rebanho", it) } }) { Text(stringResource(R.string.diag_copy)) }
                TextButton(onClick = { app.rebanho.Diagnostics.clear(); count = 0; open = false }) { Text(stringResource(R.string.diag_clear)) }
            }
        },
    )
}
