package app.rebanho.data

import android.util.Log
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.protocol.FleetLayout
import app.rebanho.protocol.FleetState
import app.rebanho.protocol.HcApi
import app.rebanho.protocol.HerdrAppDoc
import app.rebanho.protocol.Notification
import app.rebanho.protocol.SpaceView
import app.rebanho.protocol.Terminal
import app.rebanho.protocol.needsAttention
import app.rebanho.ssh.HostKeyMismatchException
import app.rebanho.ssh.HostKeySeen
import app.rebanho.ssh.SshLink
import app.rebanho.ssh.UnknownHostKeyException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

sealed interface LinkState {
    data object NotConfigured : LinkState
    data object Idle : LinkState
    data class Connecting(val attempt: Int) : LinkState
    data class Connected(val coreName: String) : LinkState
    data class NeedsHostKey(val seen: HostKeySeen) : LinkState
    data class HostKeyChanged(val seen: HostKeySeen, val pinnedFingerprint: String?) : LinkState
    data class Failed(val message: String, val retryInSeconds: Int) : LinkState
}

data class FleetUi(
    val spaces: List<SpaceView> = emptyList(),
    val terminals: List<Terminal> = emptyList(),
) {
    val attention get() = terminals.filter { it.needsAttention }
    fun find(address: String?) = terminals.firstOrNull { it.address == address }

    /** Live terminals in dashboard order, for next/previous with L1/R1. */
    val ordered get() = spaces.flatMap { it.terminals }

    /**
     * Open agents, in herdr's own "priority" order: blocked, done, working, idle; then the one
     * whose state changed last.
     */
    val agents: List<Terminal>
        get() = terminals.filter { it.isLive && it.isAgent }
            .sortedWith(compareByDescending<Terminal> { agentPriority(it.statusWord) }.thenByDescending { it.statusMs ?: 0L })

    /** Where a terminal sits, as "space › tab" (the tab only when it says something). */
    fun whereOf(address: String): String? {
        for (space in spaces) for (tab in space.tabs) if (tab.terminals.any { it.address == address }) {
            val showTab = tab.id != app.rebanho.protocol.FleetLayout.OTHER_ID && (space.tabs.size > 1 && tab.name.toIntOrNull() == null)
            return if (showTab) "${space.name} › ${tab.name}" else space.name
        }
        return null
    }
}

val Terminal.isAgent: Boolean
    get() = !status?.app.isNullOrBlank() || app.rebanho.term.Profile.of(this).let {
        it == app.rebanho.term.Profile.CLAUDE || it == app.rebanho.term.Profile.CODEX || it == app.rebanho.term.Profile.AGENT
    }

private fun agentPriority(state: String?) = when (state) {
    "blocked", "error" -> 4
    "done" -> 3
    "working" -> 2
    "idle" -> 1
    else -> 0
}

/**
 * Translates the few fixed (Portuguese) messages the :protocol module's SshLink throws, which has
 * no Android resources; any other message is returned unchanged. For error text shown to the person.
 */
fun describeSshMessage(msg: String): String {
    val timedOut = Regex("""^demorou demais \((\d+)s\)$""").find(msg)
    return when {
        msg == "sem conexão" -> L10n.str(R.string.core_ssh_not_connected)
        msg == "saída grande demais" -> L10n.str(R.string.core_ssh_output_too_big)
        msg == "não deu para ler" -> L10n.str(R.string.core_ssh_read_failed)
        timedOut != null -> L10n.str(R.string.core_ssh_timed_out, timedOut.groupValues[1].toInt())
        else -> msg
    }
}

/** A connection generation: attach streams opened on it die with it. */
/** [ssh] also reads files on the Mac (images tapped in a terminal). */
class Connection(val generation: Int, val api: HcApi, val coreName: String, val ssh: SshLink)

class HerdrRepository(private val settings: Settings, private val scope: CoroutineScope) {
    private val _link = MutableStateFlow<LinkState>(if (settings.host.isComplete) LinkState.Idle else LinkState.NotConfigured)
    val link: StateFlow<LinkState> = _link.asStateFlow()

    private val _fleet = MutableStateFlow(FleetUi())
    val fleet: StateFlow<FleetUi> = _fleet.asStateFlow()

    private val _connection = MutableStateFlow<Connection?>(null)
    val connection: StateFlow<Connection?> = _connection.asStateFlow()

    /** Mobile mods found on the Mac (`~/.config/herdr-app/mobile`), read on each connection and on request. */
    private val _mods = MutableStateFlow<List<app.rebanho.mods.ModInfo>>(emptyList())
    val mods: StateFlow<List<app.rebanho.mods.ModInfo>> = _mods.asStateFlow()

    /** Where the mods live on the Mac and whether the kit is there (null until the first listing). */
    private val _modsHome = MutableStateFlow<app.rebanho.mods.ModListing?>(null)
    val modsHome: StateFlow<app.rebanho.mods.ModListing?> = _modsHome.asStateFlow()

    fun refreshMods() {
        val ssh = _connection.value?.ssh ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                var listing = app.rebanho.mods.ModHost.list(ssh)
                // A Mac set up by an older app gets the newer guide (the mods themselves stay as they are).
                val kit = listing.kit
                if (kit != null && kit < app.rebanho.mods.ModKit.VERSION) {
                    app.rebanho.mods.ModKit.install(ssh, app.rebanho.RebanhoApp.instance, listing.dir, withExample = false)
                    listing = listing.copy(kit = app.rebanho.mods.ModKit.VERSION)
                }
                listing
            }
                .onSuccess { _modsHome.value = it; _mods.value = it.mods }
                .onFailure { Log.w(TAG, "mods", it) }
        }
    }

    private val _statusChanges = MutableSharedFlow<FleetState.Change.StatusChanged>(extraBufferCapacity = 64)
    val statusChanges: SharedFlow<FleetState.Change.StatusChanged> = _statusChanges

    private var loop: Job? = null
    private var generation = 0
    private val wake = Channel<Unit>(Channel.CONFLATED)

    val isRunning get() = loop?.isActive == true

    fun start() {
        if (isRunning || !settings.host.isComplete) return
        loop = scope.launch(Dispatchers.IO) { runLoop() }
    }

    fun stop() {
        loop?.cancel()
        loop = null
        _connection.value = null
        _link.value = if (settings.host.isComplete) LinkState.Idle else LinkState.NotConfigured
    }

    /** Skip the backoff wait (network came back, person tapped "try now"). */
    fun retryNow() {
        if (!isRunning) start() else wake.trySend(Unit)
    }

    private val _servers = MutableStateFlow(settings.servers)
    /** The saved servers; the dashboard switches between them. */
    val servers: StateFlow<List<HostConfig>> = _servers.asStateFlow()

    private val _activeServer = MutableStateFlow(settings.host.id)
    val activeServer: StateFlow<String> = _activeServer.asStateFlow()

    /** Saves a server (new or edited) and connects to it. [trusted]: a host key the person just confirmed. */
    fun updateHost(config: HostConfig, trusted: HostKeySeen? = null) {
        val old = settings.servers.firstOrNull { it.id == config.id }
        val sameServer = old != null && old.host == config.host && old.port == config.port
        val switching = config.id != settings.host.id
        settings.host = when {
            trusted != null -> config.copy(pinnedHostKey = trusted.base64, pinnedFingerprint = trusted.fingerprint)
            sameServer -> config.copy(pinnedHostKey = old!!.pinnedHostKey, pinnedFingerprint = old.pinnedFingerprint)
            else -> config.copy(pinnedHostKey = null, pinnedFingerprint = null)
        }
        reconnect(switching)
    }

    /**
     * Logs in once with the account's password and adds this device's key to its
     * authorized_keys. Throws [UnknownHostKeyException] first time round so the person can check
     * the fingerprint; returns the host key it saw, to pin.
     */
    suspend fun authorizeWithPassword(config: HostConfig, password: String): HostKeySeen = withContext(Dispatchers.IO) {
        val link = SshLink(config.target(), settings.identity, config.pinnedHostKey, password)
        try {
            link.connect()
            link.authorizeKey(settings.identity.authorizedKeysLine)
            link.hostKey ?: throw java.io.IOException("no host key")
        } finally {
            link.close()
        }
    }

    /** Connects to another saved server; what was on screen goes away with the old one. */
    fun switchServer(id: String) {
        if (id == settings.host.id && isRunning) return
        settings.activeServer = id
        reconnect(true)
    }

    fun removeServer(id: String) {
        val wasActive = id == settings.host.id
        settings.removeServer(id)
        if (wasActive) reconnect(true) else _servers.value = settings.servers
    }

    private fun reconnect(otherServer: Boolean) {
        stop()
        if (otherServer) {
            _fleet.value = FleetUi()
            _mods.value = emptyList()
            _modsHome.value = null
        }
        home = null
        _servers.value = settings.servers
        _activeServer.value = settings.host.id
        start()
    }

    fun trustHostKey(seen: HostKeySeen) {
        settings.host = settings.host.copy(pinnedHostKey = seen.base64, pinnedFingerprint = seen.fingerprint)
        _servers.value = settings.servers
        stop()
        start()
    }

    // ---- New spaces and tabs ----

    private var home: String? = null

    /**
     * Makes a space with one tab. With the Herdr window showing this core, the window makes it
     * (named, in its sidebar, without moving the person there); otherwise a terminal labelled
     * into a new space. Returns the new terminal's address when it shows up.
     */
    suspend fun newSpace(name: String, folder: String, command: String): String? = withContext(Dispatchers.IO) {
        val api = requireApi()
        val dir = expand(api, folder)
        val before = _fleet.value.terminals.mapTo(HashSet()) { it.address }
        if (settings.host.windowShowsCore) {
            val args = JSONObject().put("focus", false)
            if (name.isNotBlank()) args.put("name", name.trim())
            dir?.let { args.put("folder", it) }
            splitCommand(command)?.let { args.put("argv", JSONArray(it)) }
            if (window(api, "space.new", args)) return@withContext waitForNew(before)
        }
        val spaceId = "rb" + newServerId().drop(1)
        val tabId = "rt" + newServerId().drop(1)
        api.run(
            emptyList(), cwd = dir, line = command.trim().ifBlank { null },
            labels = mapOf("herdr.space" to spaceId, "herdr.tab" to tabId, "where" to name.trim().ifBlank { dir?.substringAfterLast('/') ?: "~" }),
        ).address
    }

    /** Makes a tab in [space], starting where the space's terminals start. */
    suspend fun newTab(space: SpaceView, name: String, command: String): String? = withContext(Dispatchers.IO) {
        val api = requireApi()
        val dir = space.folder.ifBlank { null } ?: space.terminals.firstOrNull()?.cwd
        val before = _fleet.value.terminals.mapTo(HashSet()) { it.address }
        if (settings.host.windowShowsCore) {
            val args = JSONObject().put("space", space.id).put("focus", false)
            if (name.isNotBlank()) args.put("name", name.trim())
            dir?.let { args.put("folder", it) }
            splitCommand(command)?.let { args.put("argv", JSONArray(it)) }
            if (window(api, "tab.new", args)) return@withContext waitForNew(before)
        }
        val tabId = "rt" + newServerId().drop(1)
        api.run(
            emptyList(), cwd = dir, line = command.trim().ifBlank { null },
            labels = mapOf("herdr.space" to space.id, "herdr.tab" to tabId, "where" to listOf(space.name, name.trim()).filter { it.isNotBlank() }.joinToString(" / ")),
        ).address
    }

    private fun requireApi(): HcApi = _connection.value?.api ?: throw java.io.IOException(L10n.str(R.string.core_not_connected))

    /** Runs `herdr-app do <command> <json>` on the machine; false when there's no window (or no Herdr). */
    private suspend fun window(api: HcApi, command: String, args: JSONObject): Boolean {
        val script = "h=\$(command -v herdr-app 2>/dev/null) || h=\"\$HOME/.local/bin/herdr-app\"; " +
            "[ -x \"\$h\" ] || exit 127; exec \"\$h\" do \"\$1\" \"\$2\""
        val out = runCatching { api.exec(listOf("sh", "-c", script, "sh", command, args.toString()), 20) }.getOrNull() ?: return false
        if (!out.ok || out.stdout.trimStart().startsWith("{\"error\"")) {
            Log.i(TAG, "herdr-app $command: ${out.code} ${(out.stderr + out.stdout).take(300)}")
            return false
        }
        return true
    }

    /** The terminal the window just made: the first new address within a few seconds. */
    private suspend fun waitForNew(before: Set<String>): String? = withTimeoutOrNull(8_000) {
        _fleet.first { f -> f.terminals.any { it.address !in before } }.terminals.first { it.address !in before }.address
    }

    private suspend fun expand(api: HcApi, folder: String): String? {
        val f = folder.trim()
        if (f.isEmpty()) return null
        if (f != "~" && !f.startsWith("~/")) return f
        val h = home ?: api.exec(listOf("sh", "-c", "printf %s \"\$HOME\"")).stdout.trim().also { home = it }
        return h + f.removePrefix("~")
    }

    private suspend fun runLoop() {
        var attempt = 0
        while (true) {
            attempt++
            _link.value = LinkState.Connecting(attempt)
            val config = settings.host
            val ssh = SshLink(config.target(), settings.identity, config.pinnedHostKey)
            try {
                ssh.connect()
                attempt = 0
                session(ssh)
            } catch (e: CancellationException) {
                ssh.close()
                throw e
            } catch (e: UnknownHostKeyException) {
                ssh.close()
                _link.value = LinkState.NeedsHostKey(e.seen)
                return
            } catch (e: HostKeyMismatchException) {
                ssh.close()
                _link.value = LinkState.HostKeyChanged(e.seen, config.pinnedFingerprint)
                return
            } catch (e: Throwable) {
                Log.w(TAG, "link failed", e)
                ssh.close()
                _connection.value = null
                val wait = BACKOFF.getOrElse(attempt - 1) { BACKOFF.last() }
                _link.value = LinkState.Failed(describe(e), wait)
                // Wait, unless someone asks to retry now.
                withTimeoutOrNull(wait * 1000L) { wake.receive() }
            }
        }
    }

    private suspend fun session(ssh: SshLink) {
        val events = ssh.openHc("events")
        val main = ssh.openHc("main")
        try {
            events.connect(framed = false)
            val hello = main.connect(framed = true)
            val api = HcApi(main)
            val fleet = FleetState()
            var layout: HerdrAppDoc? = null

            // Buffer notifications from before the snapshot arrives; the reducer drops old ones by seq.
            val inbox = Channel<Notification>(Channel.UNLIMITED)
            val subscribed = kotlinx.coroutines.CompletableDeferred<Unit>()
            val pump = scope.launch(Dispatchers.IO) {
                events.notifications.onSubscription { subscribed.complete(Unit) }.collect { inbox.send(it) }
            }
            subscribed.await()
            val snap = HcApi(events).subscribe()
            fleet.reset(snap.seq, snap.terminals)
            layout = runCatching { api.herdrAppLayout() }.getOrNull()
            publish(fleet, layout)

            generation++
            _connection.value = Connection(generation, api, hello.core.name, ssh)
            refreshMods()
            _link.value = LinkState.Connected(hello.core.name)

            var layoutJob: Job? = null
            try {
                while (true) {
                    val next = select<Notification?> {
                        inbox.onReceive { it }
                        events.closed.onAwait { null }
                        main.closed.onAwait { null }
                    } ?: break
                    when (val change = fleet.apply(next)) {
                        is FleetState.Change.Layout -> {
                            layoutJob?.cancel()
                            layoutJob = scope.launch(Dispatchers.IO) {
                                delay(250)
                                layout = runCatching { api.herdrAppLayout() }.getOrNull() ?: layout
                                publish(fleet, layout)
                            }
                        }
                        is FleetState.Change.StatusChanged -> {
                            _statusChanges.tryEmit(change)
                            publish(fleet, layout)
                        }
                        FleetState.Change.None -> {}
                        else -> publish(fleet, layout)
                    }
                }
            } finally {
                pump.cancel()
                layoutJob?.cancel()
                _connection.value = null
            }
            throw java.io.IOException(L10n.str(R.string.core_hc_connection_dropped))
        } finally {
            events.close()
            main.close()
            ssh.close()
        }
    }

    private fun publish(fleet: FleetState, layout: HerdrAppDoc?) {
        val terminals = fleet.terminals
        _fleet.value = FleetUi(FleetLayout.group(terminals, layout, L10n.str(R.string.core_other_space)), terminals.filter { it.isLive })
    }

    /** After a language change: renames the "Other" group already on screen. */
    fun relabel() {
        val name = L10n.str(R.string.core_other_space)
        val other = FleetLayout.OTHER_ID
        _fleet.value = _fleet.value.let { f ->
            f.copy(spaces = f.spaces.map { s ->
                if (s.id != other) s else s.copy(name = name, tabs = s.tabs.map { t -> if (t.id == other) t.copy(name = name) else t })
            })
        }
    }

    private fun describe(e: Throwable): String {
        val msg = (e.cause?.message ?: e.message ?: e.javaClass.simpleName)
        return when {
            msg.contains("Auth fail", true) || msg.contains("Auth cancel", true) -> L10n.str(R.string.core_link_auth_refused)
            msg.contains("timeout", true) || msg.contains("timed out", true) -> L10n.str(R.string.core_link_timeout)
            msg.contains("refused", true) -> L10n.str(R.string.core_link_refused)
            msg.contains("UnknownHost", true) || msg.contains("Unable to resolve", true) -> L10n.str(R.string.core_link_unknown_host)
            else -> describeSshMessage(msg)
        }
    }

    companion object {
        private const val TAG = "Rebanho"
        private val BACKOFF = listOf(1, 2, 4, 8, 15, 30)
    }
}

/** A command line as argv, with '…' and "…" quoting; null for none (the shell). */
fun splitCommand(line: String): List<String>? {
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    var quote: Char? = null
    var any = false
    for (c in line.trim()) {
        when {
            quote != null && c == quote -> quote = null
            quote != null -> cur.append(c)
            c == '\'' || c == '"' -> { quote = c; any = true }
            c.isWhitespace() -> { if (cur.isNotEmpty() || any) out += cur.toString(); cur.clear(); any = false }
            else -> cur.append(c)
        }
    }
    if (cur.isNotEmpty() || any) out += cur.toString()
    return out.ifEmpty { null }
}
