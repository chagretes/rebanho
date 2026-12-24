package app.rebanho.ui

import androidx.lifecycle.repeatOnLifecycle
import app.rebanho.data.describeSshMessage
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.data.Connection
import app.rebanho.mods.ModHost
import app.rebanho.mods.ModInfo
import app.rebanho.mods.arr
import app.rebanho.mods.obj
import app.rebanho.mods.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * A mobile mod on screen: runs its program on the Mac, draws the tabs, sections and cards it
 * prints, and carries out the actions on them (open, copy, image, terminal, send, run).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModScreen(
    mod: ModInfo,
    connection: Connection?,
    /** The terminal the person last opened here, passed to the mod (it may follow its conversation). */
    terminal: String?,
    onBack: (() -> Unit)?,
    onOpenTerminal: (String) -> Unit,
    /** ✎: ask an agent to change this mod. */
    onEdit: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var view by remember(mod.name) { mutableStateOf<JsonObject?>(null) }
    var tab by remember(mod.name) { mutableStateOf<String?>(null) }
    var modState by remember(mod.name) { mutableStateOf<JsonElement?>(null) }
    var loading by remember(mod.name) { mutableStateOf(false) }
    var busy by remember(mod.name) { mutableStateOf<String?>(null) }
    var error by remember(mod.name) { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf<Pair<String, JsonObject>?>(null) }
    var asking by remember { mutableStateOf<JsonObject?>(null) }
    val currentConnection by rememberUpdatedState(connection)
    val currentTerminal by rememberUpdatedState(terminal)

    lateinit var perform: (JsonObject) -> Unit

    fun call(action: JsonObject?, label: String? = null) {
        val ssh = currentConnection?.ssh ?: run { error = L10n.str(R.string.mods_no_connection); return }
        if (loading) return
        loading = true
        busy = label
        val request = buildJsonObject {
            currentTerminal?.let { put("terminal", it) }
            tab?.let { put("tab", it) }
            modState?.let { put("state", it) }
            action?.let { put("action", it) }
        }
        scope.launch {
            try {
                val reply = withContext(Dispatchers.IO) { ModHost.call(ssh, mod, request) }
                error = null
                // A reply with "keep": true only shows its toast / runs its "then", over the same screen.
                if (reply["keep"] != JsonPrimitive(true)) view = reply
                reply.str("tab")?.let { tab = it }
                reply["state"]?.let { modState = it }
                reply.str("toast")?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
                reply.obj("then")?.let { perform(it) }
            } catch (e: Exception) {
                if (view == null || action != null) error = e.message?.let(::describeSshMessage) ?: e.javaClass.simpleName
                else Toast.makeText(context, "${mod.title}: ${e.message?.let(::describeSshMessage)}", Toast.LENGTH_LONG).show()
            } finally {
                loading = false
                busy = null
            }
        }
    }

    perform = { a ->
        when {
            a.str("open") != null -> try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(a.str("open"))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, L10n.str(R.string.mods_no_app_for_link), Toast.LENGTH_SHORT).show()
            }
            a.str("copy") != null -> {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(mod.title, a.str("copy")))
                Toast.makeText(context, L10n.str(R.string.mods_copied), Toast.LENGTH_SHORT).show()
            }
            a.str("image") != null -> viewing = a.str("image")
            a.str("terminal") != null -> onOpenTerminal(a.str("terminal")!!)
            a.obj("send") != null -> {
                val send = a.obj("send")!!
                val api = currentConnection?.api
                val to = send.str("terminal") ?: currentTerminal
                val text = send.str("text") ?: ""
                if (api != null && to != null) scope.launch {
                    runCatching { withContext(Dispatchers.IO) { api.send(to, text) } }
                        .onSuccess { Toast.makeText(context, L10n.str(R.string.mods_sent_to, to), Toast.LENGTH_SHORT).show() }
                        .onFailure { Toast.makeText(context, L10n.str(R.string.mods_send_failed, it.message?.let(::describeSshMessage) ?: ""), Toast.LENGTH_LONG).show() }
                }
            }
            a.str("tab") != null -> { tab = a.str("tab"); call(null) }
            a.str("run") != null -> {
                val action = buildJsonObject {
                    put("name", a.str("run"))
                    put("args", a.obj("args") ?: JsonObject(emptyMap()))
                }
                val question = a.str("confirm")
                when {
                    a.obj("input") != null -> asking = a
                    question != null -> confirming = question to a
                    else -> call(action, a.str("busy") ?: "…")
                }
            }
            a.containsKey("refresh") -> call(buildJsonObject { put("name", "refresh") })
        }
    }

    LaunchedEffect(mod.name, connection?.generation) { call(null) }
    // Refresh on the mod's own rhythm while it stays on screen.
    val every = (view?.get("refresh") as? JsonPrimitive)?.intOrNull ?: mod.refresh
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(mod.name, every, lifecycleOwner) {
        if (every <= 0) return@LaunchedEffect
        // Paused while the app is off screen; back on, it catches up at once.
        var first = true
        lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            if (!first && !loading) call(null)
            first = false
            while (true) {
                delay(every * 1000L)
                if (!loading) call(null)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Header: back, icon and title, refresh.
        Row(
            Modifier.fillMaxWidth().background(Palette.surface).padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.mods_back), tint = Palette.text) }
            else Spacer(Modifier.width(12.dp))
            Text(mod.icon, fontSize = 22.sp, modifier = Modifier.padding(end = 10.dp))
            Column(Modifier.weight(1f)) {
                Text(view?.str("title") ?: mod.title, color = Palette.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = view?.str("subtitle") ?: mod.description
                if (sub.isNotBlank()) Text(sub, color = Palette.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (onEdit != null) IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, stringResource(R.string.mods_edit_this), tint = Palette.muted) }
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (loading) CircularProgressIndicator(Modifier.size(22.dp), color = Palette.accent, strokeWidth = 2.dp)
                else IconButton(onClick = { call(buildJsonObject { put("name", "refresh") }) }) { Icon(Icons.Filled.Refresh, stringResource(R.string.mods_refresh), tint = Palette.text) }
            }
        }
        if (busy != null && busy != "…") {
            Row(Modifier.fillMaxWidth().background(Palette.surface2).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(busy!!, color = Palette.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
            }
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.accent)
        }

        // Tabs.
        val tabs = view?.arr("tabs")?.mapNotNull { it as? JsonObject }.orEmpty()
        if (tabs.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val current = tab ?: view?.str("tab")
                tabs.forEach { t ->
                    val id = t.str("id") ?: return@forEach
                    val on = id == current
                    val count = t.str("count")
                    Text(
                        (t.str("title") ?: id) + if (count != null) "  $count" else "",
                        color = if (on) Palette.onAccent else Palette.text,
                        fontSize = 14.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.clip(rounded(16))
                            .background(if (on) Palette.accent else Palette.surface2)
                            .clickable(enabled = !on) { tab = id; call(null) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }

        val err = error ?: view?.str("error")
        when {
            err != null -> Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text(stringResource(R.string.mods_failed), color = Palette.error, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(err, color = Palette.muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp))
                TextButton(onClick = { error = null; call(null) }) { Text(stringResource(R.string.mods_retry), color = Palette.accent) }
            }
            view == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.mods_loading, mod.title), color = Palette.muted)
            }
        }

        val sections = view?.arr("sections")?.mapNotNull { it as? JsonObject }.orEmpty()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
            view?.str("note")?.let { note ->
                item { Text(note, color = Palette.muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            }
            sections.forEachIndexed { si, section ->
                section.str("title")?.let { title ->
                    item(key = "s$si") {
                        Text(
                            title.uppercase(), color = Palette.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.sp, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                        )
                    }
                }
                val items = section.arr("items").mapNotNull { it as? JsonObject }
                if (items.isEmpty()) section.str("empty")?.let { empty ->
                    item { Text(empty, color = Palette.idle, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
                }
                items(items) { it -> ModItem(it, onAction = perform) }
            }
        }
    }

    confirming?.let { (question, a) ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            text = { Text(question) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = null
                    call(buildJsonObject { put("name", a.str("run")); put("args", a.obj("args") ?: JsonObject(emptyMap())) }, a.str("busy") ?: "…")
                }) { Text(stringResource(R.string.mods_yes)) }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text(stringResource(R.string.mods_cancel)) } },
        )
    }

    asking?.let { a ->
        val input = a.obj("input")!!
        var text by remember(a) { mutableStateOf(input.str("value") ?: "") }
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(input.str("title") ?: a.str("title") ?: mod.title) },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    text, { text = it }, placeholder = { Text(input.str("placeholder") ?: "") },
                    singleLine = input["multiline"] != JsonPrimitive(true), modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(enabled = text.isNotBlank(), onClick = {
                    asking = null
                    call(buildJsonObject {
                        put("name", a.str("run"))
                        put("args", a.obj("args") ?: JsonObject(emptyMap()))
                        put("text", text)
                    }, a.str("busy") ?: "…")
                }) { Text(stringResource(R.string.mods_ok)) }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.mods_cancel)) } },
        )
    }

    viewing?.let { path ->
        ImageViewer(
            path = path,
            load = { currentConnection?.ssh?.readFile(path) ?: throw java.io.IOException(L10n.str(R.string.mods_no_connection)) },
            onClose = { viewing = null },
        )
    }
}

/** A colour by name, as mods write it. */
private fun tone(name: String?): Color = when (name) {
    "done", "success", "ok" -> Palette.done
    "working", "info" -> Palette.working
    "blocked", "warning" -> Palette.blocked
    "error", "danger" -> Palette.error
    "muted", "dim", "idle" -> Palette.muted
    else -> Palette.accent
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModItem(item: JsonObject, onAction: (JsonObject) -> Unit) {
    val tap = item.obj("tap")
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)
            .clip(rounded(10))
            .background(Palette.surface)
            .then(if (tap != null) Modifier.clickable { onAction(tap) } else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            item.str("icon")?.let { Text(it, fontSize = 18.sp, modifier = Modifier.padding(end = 10.dp)) }
            Column(Modifier.weight(1f)) {
                Text(item.str("title") ?: "", color = Palette.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                item.str("subtitle")?.let { Text(it, color = Palette.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp)) }
            }
            item.obj("badge")?.let { badge ->
                val c = tone(badge.str("tone"))
                Text(
                    badge.str("text") ?: "", color = c, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    modifier = Modifier.padding(start = 8.dp).clip(rounded(10)).background(c.copy(alpha = 0.15f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        item.str("detail")?.let { Text(it, color = Palette.idle, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
        val actions = item.arr("actions").mapNotNull { it as? JsonObject }
        if (actions.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                actions.forEach { a ->
                    val action = a.obj("action") ?: return@forEach
                    val primary = a.str("tone") == "primary"
                    Text(
                        a.str("title") ?: "?",
                        color = if (primary) Palette.onAccent else Palette.text,
                        fontSize = 13.sp,
                        modifier = Modifier.clip(rounded(8))
                            .background(if (primary) Palette.accent else Palette.surface3)
                            .clickable { onAction(action) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}
