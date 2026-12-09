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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.L10n
import app.rebanho.R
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
        val c = connection ?: return@LaunchedEffect
        agents = runCatching { withContext(Dispatchers.IO) { ModKit.agents(c.api, c.ssh) } }.getOrDefault(emptyList())
    }
    return agents
}

@Composable
private fun AgentChips(agents: List<String>?, picked: String?, onPick: (String) -> Unit) {
    when {
        agents == null -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Palette.accent)
            Text("  " + stringResource(R.string.mods_looking_for_agents), color = Palette.muted, fontSize = 13.sp)
        }
        agents.isEmpty() -> Text(
            stringResource(R.string.mods_no_agents),
            color = Palette.muted, fontSize = 13.sp,
        )
        else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            agents.forEach { a ->
                val on = a == picked
                Text(
                    a, color = if (on) Palette.onAccent else Palette.text, fontSize = 14.sp,
                    modifier = Modifier.clip(rounded(14)).background(if (on) Palette.accent else Palette.surface3)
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
        if (ssh == null || dir == null) { error = L10n.str(R.string.mods_no_connection); return }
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
        title = { Text(stringResource(R.string.mods_new_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (firstTime && listing != null) Text(
                    stringResource(R.string.mods_first_time, listing.dir.replace(Regex("^/Users/[^/]+"), "~")),
                    color = Palette.muted, fontSize = 13.sp,
                )
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.mods_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (name.isNotBlank()) Text(stringResource(R.string.mods_folder, slug), color = Palette.idle, fontSize = 12.sp)
                OutlinedTextField(
                    what, { what = it }, label = { Text(stringResource(R.string.mods_what_label)) },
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
                    onClick = { go({ _, _ -> onDismiss(); onOpenMod("exemplo") }, L10n.str(R.string.mods_preparing)) },
                    enabled = working == null,
                ) { Text(stringResource(R.string.mods_just_prepare), color = Palette.accent) }
            }
        },
        confirmButton = {
            val agent = picked
            TextButton(
                enabled = working == null && name.isNotBlank() && what.isNotBlank() && agent != null,
                onClick = {
                    go({ ssh, dir ->
                        if (withContext(Dispatchers.IO) { ModKit.exists(ssh, dir, slug) }) throw java.io.IOException(L10n.str(R.string.mods_exists, slug))
                        val api = connection?.api ?: throw java.io.IOException(L10n.str(R.string.mods_no_herdr))
                        val address = ModKit.launch(api, dir, agent!!, ModKit.createTask(slug, name.trim(), what.trim()), "mod-$slug".take(32))
                        onDismiss()
                        onOpenTerminal(address)
                    }, L10n.str(R.string.mods_opening_agent, agent!!))
                },
            ) { Text(if (agent != null) stringResource(R.string.mods_create_with, agent) else stringResource(R.string.mods_create_with_agent)) }
        },
        dismissButton = {
            Row {
                TextButton(
                    enabled = working == null && name.isNotBlank(),
                    onClick = {
                        go({ ssh, dir ->
                            withContext(Dispatchers.IO) {
                                if (ModKit.exists(ssh, dir, slug)) throw java.io.IOException(L10n.str(R.string.mods_exists, slug))
                                ModKit.createBlank(ssh, context, dir, slug, name.trim(), what.trim())
                            }
                            onDismiss()
                            onOpenMod(slug)
                        }, L10n.str(R.string.mods_creating))
                    },
                ) { Text(stringResource(R.string.mods_blank)) }
                TextButton(onClick = onDismiss, enabled = working == null) { Text(stringResource(R.string.mods_cancel)) }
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
        title = { Text(stringResource(R.string.mods_edit_title, title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    what, { what = it }, label = { Text(stringResource(R.string.mods_what_change)) },
                    minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth(),
                )
                AgentChips(agents, picked) { picked = it }
                Text(stringResource(R.string.mods_edit_hint, slug), color = Palette.muted, fontSize = 13.sp)
                error?.let { Text(it, color = Palette.error, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            val agent = picked
            TextButton(
                enabled = !working && what.isNotBlank() && agent != null && listing != null,
                onClick = {
                    val api = connection?.api ?: run { error = L10n.str(R.string.mods_no_herdr); return@TextButton }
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
            ) { Text(if (agent != null) stringResource(R.string.mods_ask, agent) else stringResource(R.string.mods_ask_agent)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !working) { Text(stringResource(R.string.mods_cancel)) } },
    )
}
