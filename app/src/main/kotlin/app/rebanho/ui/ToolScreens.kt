package app.rebanho.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.data.describeSshMessage
import app.rebanho.ssh.SshLink
import app.rebanho.tools.ChangedFile
import app.rebanho.tools.GitChanges
import app.rebanho.tools.Listening
import app.rebanho.tools.MachineTools
import app.rebanho.tools.RepoState
import app.rebanho.tools.UsageRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun errorText(e: Throwable) = e.message?.let(::describeSshMessage) ?: e.javaClass.simpleName

/** Files marked reviewed, by repository and path, with the diff checksum they were reviewed at. */
private object Reviewed {
    val marks = HashMap<String, String>()
    fun key(root: String, path: String) = "$root\u0000$path"
}

@Composable
private fun ToolTopBar(title: String, subtitle: String?, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(52.dp).background(Palette.surface).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.main_cd_dashboard)) }
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, color = Palette.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
}

/**
 * What the agent changed in its folder's repository: the files, each one's diff, a "reviewed"
 * mark that clears when the file changes again, and discard, commit (of the files picked) and push.
 */
@Composable
fun ChangesScreen(ssh: SshLink, folder: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val git = remember(ssh, folder) { GitChanges(ssh, folder) }
    var state by remember { mutableStateOf<RepoState?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var version by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<ChangedFile?>(null) }
    val picked = remember { mutableStateMapOf<String, Boolean>() }
    var commitOpen by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf<ChangedFile?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reviewTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(version) {
        loading = true
        runCatching { withContext(Dispatchers.IO) { git.state() } }
            .onSuccess { state = it; error = null; picked.keys.retainAll(it.files.map { f -> f.path }.toSet()) }
            .onFailure { error = if (it is GitChanges.NotARepo) L10n.str(R.string.more_git_not_repo) else errorText(it) }
        loading = false
    }
    fun act(what: suspend () -> String?) {
        busy = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { what() } }
                .onSuccess { msg -> msg?.let { Toast.makeText(context, it.lines().lastOrNull { l -> l.isNotBlank() } ?: it, Toast.LENGTH_LONG).show() } }
                .onFailure { Toast.makeText(context, errorText(it), Toast.LENGTH_LONG).show() }
            busy = false
            version++
        }
    }

    open?.let { f ->
        DiffView(git, f, state?.root ?: folder, onBack = { open = null; reviewTick++ })
        return
    }

    val s = state
    Column(Modifier.fillMaxSize()) {
        val sub = s?.let { st ->
            listOfNotNull(
                st.root.replace(Regex("^/(Users|home)/[^/]+"), "~"),
                st.branch.ifBlank { null },
                st.ahead?.takeIf { it > 0 }?.let { "↑$it" }, st.behind?.takeIf { it > 0 }?.let { "↓$it" },
            ).joinToString(" · ")
        }
        ToolTopBar(stringResource(R.string.more_git_title), sub, onBack) {
            if (loading || busy) CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp)
            else IconButton(onClick = { version++ }) { Icon(Icons.Default.Refresh, stringResource(R.string.more_refresh)) }
        }
        when {
            error != null -> Text(error!!, color = Palette.muted, modifier = Modifier.padding(16.dp))
            s == null -> {}
            s.files.isEmpty() -> Text(stringResource(R.string.more_git_clean), color = Palette.muted, modifier = Modifier.padding(16.dp))
            else -> {
                @Suppress("UNUSED_EXPRESSION") reviewTick
                val reviewed = s.files.count { Reviewed.marks[Reviewed.key(s.root, it.path)] == it.sum }
                Text(
                    stringResource(R.string.more_git_summary, s.files.size, reviewed),
                    color = Palette.muted, fontSize = 12.sp, modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
                )
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(s.files, key = { it.path }) { f ->
                        val isReviewed = Reviewed.marks[Reviewed.key(s.root, f.path)] == f.sum
                        Row(
                            Modifier.fillMaxWidth().clickable { open = f }.padding(start = 4.dp, end = 12.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(picked[f.path] == true, { picked[f.path] = it })
                            Text(
                                f.status.trim().ifEmpty { "M" }, fontFamily = Mono, fontSize = 12.sp, modifier = Modifier.width(26.dp),
                                color = when { f.deleted -> Palette.error; f.isNew -> Palette.done; else -> Palette.working },
                            )
                            Column(Modifier.weight(1f)) {
                                Text(f.path.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                                if ('/' in f.path) Text(f.path.substringBeforeLast('/'), color = Palette.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (f.added >= 0) {
                                Text("+${f.added}", color = Palette.done, fontSize = 12.sp, fontFamily = Mono)
                                Spacer(Modifier.width(6.dp))
                                Text("−${f.removed}", color = Palette.error, fontSize = 12.sp, fontFamily = Mono)
                            } else Text(stringResource(R.string.more_git_binary), color = Palette.muted, fontSize = 12.sp)
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                if (isReviewed) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                stringResource(R.string.more_git_reviewed), tint = if (isReviewed) Palette.done else Palette.line,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                val chosen = s.files.filter { picked[it.path] == true }
                Row(Modifier.fillMaxWidth().background(Palette.surface).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        val all = s.files.all { picked[it.path] == true }
                        s.files.forEach { picked[it.path] = !all }
                    }) { Text(stringResource(R.string.more_git_all)) }
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(enabled = !busy && chosen.size == 1, onClick = { discarding = chosen.first() }) { Text(stringResource(R.string.more_git_discard)) }
                    Button(enabled = !busy && chosen.isNotEmpty(), onClick = { commitOpen = true }) { Text(stringResource(R.string.more_git_commit, chosen.size)) }
                }
            }
        }
        if (s != null && s.files.isEmpty() && (s.ahead ?: 0) > 0) {
            Button(onClick = { act { git.push() } }, enabled = !busy, modifier = Modifier.padding(16.dp)) { Text(stringResource(R.string.more_git_push, s.ahead!!)) }
        }
    }

    discarding?.let { f ->
        AlertDialog(
            onDismissRequest = { discarding = null },
            title = { Text(stringResource(R.string.more_git_discard_title)) },
            text = { Text(stringResource(if (f.untracked) R.string.more_git_discard_new else R.string.more_git_discard_body, f.path)) },
            confirmButton = { TextButton(onClick = { discarding = null; act { git.discard(f); null } }) { Text(stringResource(R.string.more_git_discard), color = Palette.error) } },
            dismissButton = { TextButton(onClick = { discarding = null }) { Text(stringResource(R.string.more_cancel)) } },
        )
    }
    if (commitOpen) {
        var message by remember { mutableStateOf("") }
        var andPush by remember { mutableStateOf(false) }
        val chosen = s?.files?.filter { picked[it.path] == true }.orEmpty()
        AlertDialog(
            onDismissRequest = { commitOpen = false },
            title = { Text(stringResource(R.string.more_git_commit, chosen.size)) },
            text = {
                Column {
                    OutlinedTextField(message, { message = it }, placeholder = { Text(stringResource(R.string.more_git_message)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(andPush, { andPush = it })
                        Text(stringResource(R.string.more_git_and_push))
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = message.isNotBlank(), onClick = {
                    commitOpen = false
                    act {
                        val out = git.commit(chosen, message.trim())
                        chosen.forEach { picked.remove(it.path) }
                        if (andPush) out + "\n" + git.push().lines().lastOrNull { it.isNotBlank() }.orEmpty() else out
                    }
                }) { Text(stringResource(R.string.more_git_commit_confirm)) }
            },
            dismissButton = { TextButton(onClick = { commitOpen = false }) { Text(stringResource(R.string.more_cancel)) } },
        )
    }
}

/** One file's diff, colored, with "reviewed" at the bottom. */
@Composable
private fun DiffView(git: GitChanges, f: ChangedFile, root: String, onBack: () -> Unit) {
    var text by remember(f) { mutableStateOf<String?>(null) }
    var error by remember(f) { mutableStateOf<String?>(null) }
    LaunchedEffect(f) {
        runCatching { withContext(Dispatchers.IO) { git.diff(f) } }.onSuccess { text = it }.onFailure { error = errorText(it) }
    }
    androidx.activity.compose.BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        ToolTopBar(f.path.substringAfterLast('/'), f.path, onBack)
        val lines = remember(text) { text?.lines()?.dropWhile { !it.startsWith("@@") && !it.startsWith("Binary") }.orEmpty() }
        when {
            error != null -> Text(error!!, color = Palette.error, modifier = Modifier.weight(1f).padding(16.dp))
            text == null -> Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.TopCenter) { CircularProgressIndicator() }
            else -> LazyColumn(Modifier.weight(1f).fillMaxWidth().background(Palette.termBg)) {
                itemsIndexed(lines) { _, l ->
                    val (bg, fg) = when {
                        l.startsWith("@@") -> Palette.accent.copy(alpha = 0.12f) to Palette.accent
                        l.startsWith("+") -> Palette.done.copy(alpha = 0.14f) to Palette.text
                        l.startsWith("-") -> Palette.error.copy(alpha = 0.14f) to Palette.text
                        else -> androidx.compose.ui.graphics.Color.Transparent to Palette.muted
                    }
                    Text(l.ifEmpty { " " }, fontFamily = Mono, fontSize = 12.sp, color = fg, modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 8.dp, vertical = 1.dp))
                }
            }
        }
        val k = Reviewed.key(root, f.path)
        var reviewed by remember(f) { mutableStateOf(Reviewed.marks[k] == f.sum) }
        Row(Modifier.fillMaxWidth().background(Palette.surface).padding(8.dp), horizontalArrangement = Arrangement.End) {
            Button(onClick = {
                reviewed = !reviewed
                if (reviewed) Reviewed.marks[k] = f.sum else Reviewed.marks.remove(k)
                if (reviewed) onBack()
            }) { Text(stringResource(if (reviewed) R.string.more_git_unreview else R.string.more_git_mark_reviewed)) }
        }
    }
}

/**
 * Programs listening on the computer: one tap opens it in the phone's browser through the SSH
 * link (`localhost` here goes to `localhost` there), nothing exposed on the network.
 */
@Composable
fun PortsDialog(ssh: SshLink, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<List<Listening>?>(null) }
    var typed by remember { mutableStateOf("") }
    LaunchedEffect(ssh) {
        found = runCatching { withContext(Dispatchers.IO) { MachineTools.listening(ssh) } }.getOrDefault(emptyList())
            .filterNot { it.program in SYSTEM_PROGRAMS }
            .sortedWith(compareBy({ l -> if (DEV_SERVERS.any { l.program.startsWith(it) }) 0 else 1 }, { it.port }))
    }
    fun openPort(port: Int) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { ssh.forward(port) } }
                .onSuccess { local ->
                    onDismiss()
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://localhost:$local/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { Toast.makeText(context, "http://localhost:$local/", Toast.LENGTH_LONG).show() }
                }
                .onFailure { Toast.makeText(context, L10n.str(R.string.more_ports_failed, errorText(it)), Toast.LENGTH_LONG).show() }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.more_ports_title)) },
        text = {
            Column {
                Text(stringResource(R.string.more_ports_body), color = Palette.muted, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                val list = found
                when {
                    list == null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    list.isEmpty() -> Text(stringResource(R.string.more_ports_none), color = Palette.muted, fontSize = 13.sp)
                    else -> Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) { list.forEach { l ->
                        val open = ssh.forwards.containsKey(l.port)
                        Row(
                            Modifier.fillMaxWidth().clip(rounded(8)).clickable { openPort(l.port) }.padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(":${l.port}", fontFamily = Mono, color = Palette.accent, modifier = Modifier.width(72.dp))
                            Text(l.program, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (open) Text(stringResource(R.string.more_ports_open), color = Palette.done, fontSize = 12.sp)
                        }
                    } }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        typed, { typed = it.filter(Char::isDigit).take(5) }, singleLine = true,
                        placeholder = { Text(stringResource(R.string.more_ports_other)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(enabled = typed.toIntOrNull()?.let { it in 1..65535 } == true, onClick = { openPort(typed.toInt()) }) { Text(stringResource(R.string.more_ports_go)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.main_close)) } },
    )
}

/** macOS's own listeners (AirPlay, Handoff…), not something to open. */
private val SYSTEM_PROGRAMS = setOf(
    "rapportd", "ControlCe", "ControlCenter", "sharingd", "launchd", "AirPlayXP", "identitys", "remoted",
    // Android emulator, adb and container VM plumbing: ports, but not pages.
    "adb", "qemu-syst", "qemu-system-aarch64", "qemu-system-x86_64", "netsimd", "gvproxy", "com.docke", "vpnkit",
)

/** Programs that usually serve a page; listed first. */
private val DEV_SERVERS = listOf("node", "python", "Python", "ruby", "java", "bun", "deno", "php", "go", "vite", "next", "rails", "uvicorn", "gunicorn", "nginx", "httpd", "caddy", "dotnet", "beam")

/**
 * Claude Code's token use on a computer: today and the last 7 days, by project (named after the
 * agent working there when there is one) and by model. Read from Claude Code's own logs.
 */
@Composable
fun UsageScreen(ssh: SshLink, machine: String, names: Map<String, String>, onBack: () -> Unit) {
    var rows by remember { mutableStateOf<List<UsageRow>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(version) {
        rows = null
        runCatching { withContext(Dispatchers.IO) { MachineTools.claudeUsage(ssh, 7) } }.onSuccess { rows = it; error = null }.onFailure { error = errorText(it) }
    }
    val today = remember { java.time.LocalDate.now().toString() }
    val since = remember { java.time.LocalDate.now().minusDays(6).toString() }
    Column(Modifier.fillMaxSize()) {
        ToolTopBar(stringResource(R.string.more_usage_title), machine, onBack) {
            if (rows == null && error == null) CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp)
            else IconButton(onClick = { version++ }) { Icon(Icons.Default.Refresh, stringResource(R.string.more_refresh)) }
        }
        val all = rows?.filter { it.day >= since }
        when {
            error != null -> Text(error!!, color = Palette.error, modifier = Modifier.padding(16.dp))
            all == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            all.isEmpty() -> Text(stringResource(R.string.more_usage_none), color = Palette.muted, modifier = Modifier.padding(16.dp))
            else -> LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                val todayRows = all.filter { it.day == today }
                item {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        UsageTile(stringResource(R.string.more_usage_today), todayRows.sumOf { it.total }, todayRows.sumOf { it.output }, Modifier.weight(1f))
                        UsageTile(stringResource(R.string.more_usage_week), all.sumOf { it.total }, all.sumOf { it.output }, Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.more_usage_by_day), color = Palette.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                val byDay = all.groupBy { it.day }.mapValues { (_, v) -> v.sumOf { it.total } }.toSortedMap(compareByDescending { it })
                val top = byDay.values.maxOrNull()?.coerceAtLeast(1) ?: 1
                items(byDay.entries.toList(), key = { "d" + it.key }) { (day, total) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(day.substring(5), fontFamily = Mono, fontSize = 12.sp, color = Palette.muted, modifier = Modifier.width(52.dp))
                        Box(Modifier.weight(1f).height(10.dp)) {
                            Box(Modifier.fillMaxWidth(total.toFloat() / top).height(10.dp).clip(rounded(3)).background(Palette.accent))
                        }
                        Text(compact(total), fontSize = 12.sp, modifier = Modifier.width(64.dp).padding(start = 8.dp))
                    }
                }
                item {
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.more_usage_by_project), color = Palette.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                val byProject = all.groupBy { it.project }.map { (p, v) -> p to v }.sortedByDescending { (_, v) -> v.sumOf { it.total } }
                items(byProject, key = { "p" + it.first }) { (p, v) ->
                    val label = names[p] ?: p.substringAfterLast('-').ifBlank { p }
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                            Text(
                                v.filter { it.total > 0 && !it.model.startsWith("<") }.groupBy { it.model }.entries.sortedByDescending { (_, r) -> r.sumOf { it.total } }.joinToString(" · ") { (m, r) -> "${m.removePrefix("claude-")} ${compact(r.sumOf { it.total })}" },
                                color = Palette.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(compact(v.filter { it.day == today }.sumOf { it.total }), fontSize = 13.sp)
                            Text(compact(v.sumOf { it.total }), color = Palette.muted, fontSize = 11.sp)
                        }
                    }
                }
                item {
                    Text(stringResource(R.string.more_usage_note), color = Palette.muted, fontSize = 11.sp, modifier = Modifier.padding(vertical = 16.dp))
                }
            }
        }
    }
}

@Composable
private fun UsageTile(title: String, total: Long, output: Long, modifier: Modifier) {
    Column(modifier.clip(rounded(12)).background(Palette.surface2).padding(12.dp)) {
        Text(title, color = Palette.muted, fontSize = 12.sp)
        Text(compact(total), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.more_usage_output, compact(output)), color = Palette.muted, fontSize = 11.sp)
    }
}

/** 1.2M, 340k, 512. */
private fun compact(n: Long): String = when {
    n >= 1_000_000_000 -> String.format(L10n.locale(), "%.1fB", n / 1e9)
    n >= 1_000_000 -> String.format(L10n.locale(), "%.1fM", n / 1e6)
    n >= 1_000 -> String.format(L10n.locale(), "%.0fk", n / 1e3)
    else -> n.toString()
}
