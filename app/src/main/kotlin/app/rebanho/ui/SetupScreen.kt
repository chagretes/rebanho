package app.rebanho.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
            .background(Palette.bg)
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "voltar") }
                Text("Conectar ao Herdr", fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(
                "O Rebanho entra no seu Mac por SSH e fala com o herdr-core (hc connect). " +
                    "Nada passa por servidor de terceiros.",
                color = Palette.muted,
            )

            Step("1", "Ligue o SSH no Mac") {
                Text("Ajustes do Sistema → Geral → Compartilhamento → Login Remoto.", color = Palette.muted)
            }

            Step("2", "Autorize a chave deste aparelho") {
                Text("Cole esta linha no fim de ~/.ssh/authorized_keys no Mac:", color = Palette.muted)
                SelectionContainer {
                    Text(
                        pubKey,
                        fontFamily = Mono,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Palette.surface2)
                            .padding(10.dp),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { copy(context, "chave", pubKey) }) {
                        Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.padding(4.dp)); Text("Copiar")
                    }
                    OutlinedButton(onClick = { share(context, "echo '$pubKey' >> ~/.ssh/authorized_keys") }) {
                        Icon(Icons.Default.Share, null); Spacer(Modifier.padding(4.dp)); Text("Enviar comando")
                    }
                }
            }

            Step("3", "Endereço do Mac") {
                OutlinedTextField(
                    host, { host = it.trim() },
                    label = { Text("Host (IP, nome.local ou Tailscale)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        user, { user = it.trim() },
                        label = { Text("Usuário") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        port, { port = it.filter(Char::isDigit).take(5) },
                        label = { Text("Porta") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.widthIn(max = 110.dp),
                    )
                }
                TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Esconder avançado" else "Avançado") }
                if (advanced) {
                    OutlinedTextField(
                        command, { command = it },
                        label = { Text("Comando remoto") },
                        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Mono, fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(onClick = { command = SshTarget.DEFAULT_COMMAND }) { Text("Restaurar padrão") }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Avisar com o app fechado")
                    Text("Mantém a conexão para notificar quando um agente parar esperando você.", color = Palette.muted, fontSize = 13.sp)
                }
                Switch(keepConnected, { keepConnected = it; app.settings.keepConnected = it })
            }

            current.pinnedFingerprint?.let {
                Text("Chave do Mac confiada: $it", color = Palette.muted, fontSize = 12.sp, fontFamily = Mono)
            }

            Button(
                enabled = host.isNotBlank() && user.isNotBlank(),
                onClick = {
                    app.repo.updateHost(
                        HostConfig(host = host, port = port.toIntOrNull() ?: 22, user = user, command = command.ifBlank { SshTarget.DEFAULT_COMMAND })
                    )
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Conectar", fontSize = 16.sp) }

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
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.surface)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(n, color = Palette.bg, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(50)).background(Palette.accent).padding(horizontal = 9.dp, vertical = 2.dp))
            Spacer(Modifier.padding(5.dp))
            Text(title, fontWeight = FontWeight.SemiBold)
        }
        content()
    }
}

@Composable
fun LinkLine(link: LinkState) {
    val (color, text) = when (link) {
        is LinkState.Connected -> Palette.accent to "Conectado a ${link.coreName}"
        is LinkState.Connecting -> Palette.working to if (link.attempt > 1) "Conectando… (tentativa ${link.attempt})" else "Conectando…"
        is LinkState.Failed -> Palette.error to "${link.message} · nova tentativa em ${link.retryInSeconds}s"
        is LinkState.NeedsHostKey -> Palette.blocked to "Confirme a chave do Mac"
        is LinkState.HostKeyChanged -> Palette.error to "A chave do Mac mudou!"
        LinkState.Idle -> Palette.muted to "Desconectado"
        LinkState.NotConfigured -> Palette.muted to "Não configurado"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(if (link is LinkState.Connecting) "working" else null, 8.dp)
        Spacer(Modifier.padding(4.dp))
        Text(text, color = color, fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** Trust on first use: show the fingerprint so it can be compared on the Mac. */
@Composable
fun HostKeyDialogs(link: LinkState) {
    val app = RebanhoApp.instance
    when (link) {
        is LinkState.NeedsHostKey -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Confiar neste Mac?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Primeira conexão. Confira se a impressão digital bate com a do Mac:")
                    Text("${link.seen.type}\n${link.seen.fingerprint}", fontFamily = Mono, fontSize = 13.sp)
                    Text("No Mac: ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub", color = Palette.muted, fontSize = 12.sp, fontFamily = Mono)
                }
            },
            confirmButton = { Button(onClick = { app.repo.trustHostKey(link.seen) }) { Text("Confiar") } },
            dismissButton = { TextButton(onClick = { app.repo.stop() }) { Text("Cancelar") } },
        )
        is LinkState.HostKeyChanged -> AlertDialog(
            onDismissRequest = {},
            title = { Text("A chave do Mac mudou") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Isso acontece quando o Mac foi reinstalado, ou quando alguém está no meio da conexão. Só aceite se você sabe por que mudou.")
                    Text("Antes: ${link.pinnedFingerprint ?: "?"}", fontFamily = Mono, fontSize = 12.sp)
                    Text("Agora: ${link.seen.fingerprint}", fontFamily = Mono, fontSize = 12.sp, color = Palette.error)
                }
            },
            confirmButton = { TextButton(onClick = { app.repo.trustHostKey(link.seen) }) { Text("Aceitar a nova chave", color = Palette.error) } },
            dismissButton = { Button(onClick = { app.repo.stop() }) { Text("Não conectar") } },
        )
        else -> {}
    }
}

fun copy(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "Copiado", Toast.LENGTH_SHORT).show()
}

fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, "Enviar para o Mac"))
}
