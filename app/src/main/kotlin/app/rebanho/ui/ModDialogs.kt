package app.rebanho.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.data.Connection
import app.rebanho.mods.ModKit
import app.rebanho.mods.ModListing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The agents installed on the Mac, as chips; the first is picked. Empty while looking. */
@Composable
private fun rememberAgents(connection: Connection?): List<String>? {
    var agents by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(connection?.generation) {
        val ssh = connection?.ssh ?: return@LaunchedEffect
        agents = runCatching { withContext(Dispatchers.IO) { ModKit.agents(ssh) } }.getOrDefault(emptyList())
    }
    return agents
}

@Composable
private fun AgentChips(agents: List<String>?, picked: String?, onPick: (String) -> Unit) {
    when {
        agents == null -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Palette.accent)
            Text("  procurando agentes no Mac…", color = Palette.muted, fontSize = 13.sp)
        }
        agents.isEmpty() -> Text(
            "Nenhum agente (claude, codex, gemini) no Mac: dá para criar em branco e editar o main.py.",
            color = Palette.muted, fontSize = 13.sp,
        )
        else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            agents.forEach { a ->
                val on = a == picked
                Text(
                    a, color = if (on) Palette.bg else Palette.text, fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (on) Palette.accent else Palette.surface3)
                        .clickable { onPick(a) }.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/**
 * "＋ Novo mod": sets the Mac up the first time (guide + example), then makes the mod with an agent
 * (a terminal on the Mac the person watches from the phone) or from the blank template.
 */
@Composable
fun NewModDialog(
    listing: ModListing?,
    connection: Connection?,
    onDismiss: () -> Unit,
    onOpenTerminal: (String) -> Unit,
    onOpenMod: (String) -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val agents = rememberAgents(connection)
    var picked by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(agents) { if (picked == null) picked = agents?.firstOrNull() }
    var name by remember { mutableStateOf("") }
    var what by remember { mutableStateOf("") }
    var working by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val firstTime = listing?.kit == null

    fun go(block: suspend (ssh: app.rebanho.ssh.SshLink, dir: String) -> Unit, label: String) {
        val ssh = connection?.ssh
        val dir = listing?.dir
        if (ssh == null || dir == null) { error = "Sem conexão com o Mac"; return }
        working = label
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (firstTime) ModKit.install(ssh, context, dir, withExample = true)
                }
                block(ssh, dir)
                onChanged()
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                working = null
            }
        }
    }

    val slug = ModKit.slug(name)
    AlertDialog(
        onDismissRequest = { if (working == null) onDismiss() },
        title = { Text("Novo mod") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (firstTime && listing != null) Text(
                    "Primeiro mod neste Mac: vou criar ${listing.dir.replace(Regex("^/Users/[^/]+"), "~")} com o guia para agentes e um mod de exemplo.",
                    color = Palette.muted, fontSize = 13.sp,
                )
                OutlinedTextField(name, { name = it }, label = { Text("Nome") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (name.isNotBlank()) Text("pasta: $slug/", color = Palette.idle, fontSize = 12.sp)
                OutlinedTextField(
                    what, { what = it }, label = { Text("O que ele deve mostrar ou fazer?") },
                    minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth(),
                )
                AgentChips(agents, picked) { picked = it }
                working?.let {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Palette.accent)
                        Text("  $it", color = Palette.text, fontSize = 13.sp)
                    }
                }
                error?.let { Text(it, color = Palette.error, fontSize = 13.sp) }
                if (firstTime) TextButton(
                    onClick = { go({ _, _ -> onDismiss(); onOpenMod("exemplo") }, "Preparando o Mac…") },
                    enabled = working == null,
                ) { Text("Só preparar e abrir o exemplo", color = Palette.accent) }
            }
        },
        confirmButton = {
            val agent = picked
            TextButton(
                enabled = working == null && name.isNotBlank() && what.isNotBlank() && agent != null,
                onClick = {
                    go({ ssh, dir ->
                        if (withContext(Dispatchers.IO) { ModKit.exists(ssh, dir, slug) }) throw java.io.IOException("Já existe um mod em $slug/")
                        val api = connection?.api ?: throw java.io.IOException("Sem conexão com o herdr")
                        val address = ModKit.launch(api, dir, agent!!, ModKit.createTask(slug, name.trim(), what.trim()), "mod-$slug".take(32))
                        onDismiss()
                        onOpenTerminal(address)
                    }, "Abrindo $agent no Mac…")
                },
            ) { Text(if (agent != null) "Criar com $agent" else "Criar com agente") }
        },
        dismissButton = {
            Row {
                TextButton(
                    enabled = working == null && name.isNotBlank(),
                    onClick = {
                        go({ ssh, dir ->
                            withContext(Dispatchers.IO) {
                                if (ModKit.exists(ssh, dir, slug)) throw java.io.IOException("Já existe um mod em $slug/")
                                ModKit.createBlank(ssh, context, dir, slug, name.trim(), what.trim())
                            }
                            onDismiss()
                            onOpenMod(slug)
                        }, "Criando…")
                    },
                ) { Text("Em branco") }
                TextButton(onClick = onDismiss, enabled = working == null) { Text("Cancelar") }
            }
        },
    )
}

/** ✎ in a mod: what to change, handed to an agent in the mods folder. */
@Composable
fun EditModDialog(
    slug: String,
    title: String,
    listing: ModListing?,
    connection: Connection?,
    onDismiss: () -> Unit,
    onOpenTerminal: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val agents = rememberAgents(connection)
    var picked by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(agents) { if (picked == null) picked = agents?.firstOrNull() }
    var what by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text("Mudar $title") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    what, { what = it }, label = { Text("O que mudar?") },
                    minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth(),
                )
                AgentChips(agents, picked) { picked = it }
                Text("O agente abre num terminal no Mac, na pasta $slug/; o mod se atualiza sozinho quando ele salvar.", color = Palette.muted, fontSize = 13.sp)
                error?.let { Text(it, color = Palette.error, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            val agent = picked
            TextButton(
                enabled = !working && what.isNotBlank() && agent != null && listing != null,
                onClick = {
                    val api = connection?.api ?: run { error = "Sem conexão com o herdr"; return@TextButton }
                    working = true
                    scope.launch {
                        try {
                            val address = ModKit.launch(api, listing!!.dir, agent!!, ModKit.editTask(slug, what.trim()), "mod-$slug".take(32))
                            onDismiss()
                            onOpenTerminal(address)
                        } catch (e: Exception) {
                            error = e.message
                        } finally {
                            working = false
                        }
                    }
                },
            ) { Text(if (agent != null) "Pedir ao $agent" else "Pedir ao agente") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !working) { Text("Cancelar") } },
    )
}
