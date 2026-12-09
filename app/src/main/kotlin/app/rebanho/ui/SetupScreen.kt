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
import app.rebanho.data.LinkState
import app.rebanho.ssh.SshTarget

@Composable
fun SetupScreen(onBack: (() -> Unit)?) {
    val app = RebanhoApp.instance
    val context = LocalContext.current
    val current = remember { app.settings.host }
    var host by remember { mutableStateOf(current.host) }
    var port by remember { mutableStateOf(current.port.toString()) }
    var user by remember { mutableStateOf(current.user) }
    var command by remember { mutableStateOf(current.command) }
    var advanced by remember { mutableStateOf(current.command != SshTarget.DEFAULT_COMMAND) }
    var keepConnected by remember { mutableStateOf(app.settings.keepConnected) }
    val link by app.repo.link.collectAsState()
    val pubKey = remember { app.settings.identity.authorizedKeysLine }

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

            Step("1", stringResource(R.string.main_step1_title)) {
                Text(stringResource(R.string.main_step1_body), color = Palette.muted)
            }

            Step("2", stringResource(R.string.main_step2_title)) {
                Text(stringResource(R.string.main_step2_body), color = Palette.muted)
                SelectionContainer {
                    Text(
                        pubKey,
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
                    OutlinedButton(onClick = { copy(context, "chave", pubKey) }) {
                        Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.padding(4.dp)); Text(stringResource(R.string.main_copy))
                    }
                    OutlinedButton(onClick = { share(context, "echo '$pubKey' >> ~/.ssh/authorized_keys") }) {
                        Icon(Icons.Default.Share, null); Spacer(Modifier.padding(4.dp)); Text(stringResource(R.string.main_send_command))
                    }
                }
            }

            Step("3", stringResource(R.string.main_step3_title)) {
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

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.main_keep_connected_title))
                    Text(stringResource(R.string.main_keep_connected_body), color = Palette.muted, fontSize = 13.sp)
                }
                Switch(keepConnected, { keepConnected = it; app.settings.keepConnected = it })
            }

            LanguageRow()

            current.pinnedFingerprint?.let {
                Text(stringResource(R.string.main_trusted_key, it), color = Palette.muted, fontSize = 12.sp, fontFamily = Mono)
            }

            Button(
                enabled = host.isNotBlank() && user.isNotBlank(),
                onClick = {
                    app.repo.updateHost(
                        HostConfig(host = host, port = port.toIntOrNull() ?: 22, user = user, command = command.ifBlank { SshTarget.DEFAULT_COMMAND })
                    )
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(stringResource(R.string.main_connect), fontSize = 16.sp) }

            LinkLine(link)
            Spacer(Modifier.height(24.dp))
        }
    }

    HostKeyDialogs(link)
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
fun LinkLine(link: LinkState) {
    val (color, text) = when (link) {
        is LinkState.Connected -> Palette.accent to stringResource(R.string.main_link_connected, link.coreName)
        is LinkState.Connecting -> Palette.working to
            if (link.attempt > 1) stringResource(R.string.main_link_connecting_attempt, link.attempt) else stringResource(R.string.main_link_connecting)
        is LinkState.Failed -> Palette.error to stringResource(R.string.main_link_failed, link.message, link.retryInSeconds)
        is LinkState.NeedsHostKey -> Palette.blocked to stringResource(R.string.main_link_needs_key)
        is LinkState.HostKeyChanged -> Palette.error to stringResource(R.string.main_link_key_changed)
        LinkState.Idle -> Palette.muted to stringResource(R.string.main_link_idle)
        LinkState.NotConfigured -> Palette.muted to stringResource(R.string.main_link_not_configured)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(if (link is LinkState.Connecting) "working" else null, 8.dp)
        Spacer(Modifier.padding(4.dp))
        Text(text, color = color, fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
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

/** Trust on first use: show the fingerprint so it can be compared on the Mac. */
@Composable
fun HostKeyDialogs(link: LinkState) {
    val app = RebanhoApp.instance
    when (link) {
        is LinkState.NeedsHostKey -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.main_trust_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.main_trust_body))
                    Text("${link.seen.type}\n${link.seen.fingerprint}", fontFamily = Mono, fontSize = 13.sp)
                    Text(stringResource(R.string.main_trust_on_mac, "ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub"), color = Palette.muted, fontSize = 12.sp, fontFamily = Mono)
                }
            },
            confirmButton = { Button(onClick = { app.repo.trustHostKey(link.seen) }) { Text(stringResource(R.string.main_trust)) } },
            dismissButton = { TextButton(onClick = { app.repo.stop() }) { Text(stringResource(R.string.main_cancel)) } },
        )
        is LinkState.HostKeyChanged -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.main_key_changed_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.main_key_changed_body))
                    Text(stringResource(R.string.main_key_before, link.pinnedFingerprint ?: "?"), fontFamily = Mono, fontSize = 12.sp)
                    Text(stringResource(R.string.main_key_now, link.seen.fingerprint), fontFamily = Mono, fontSize = 12.sp, color = Palette.error)
                }
            },
            confirmButton = { TextButton(onClick = { app.repo.trustHostKey(link.seen) }) { Text(stringResource(R.string.main_accept_new_key), color = Palette.error) } },
            dismissButton = { Button(onClick = { app.repo.stop() }) { Text(stringResource(R.string.main_dont_connect)) } },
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
