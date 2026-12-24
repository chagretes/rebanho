package app.rebanho.data

import android.util.Log
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.mods.ModInfo
import app.rebanho.mods.ModListing
import app.rebanho.protocol.FleetLayout
import app.rebanho.protocol.FleetState
import app.rebanho.protocol.HcApi
import app.rebanho.protocol.HerdrAppDoc
import app.rebanho.protocol.Notification
import app.rebanho.protocol.SpaceView
import app.rebanho.protocol.Terminal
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** One saved computer as the screens see it: how the link is, what runs there, its mods. */
data class Machine(
    val server: HostConfig,
    val link: LinkState = LinkState.Idle,
    val fleet: FleetUi = FleetUi(),
    val connection: Connection? = null,
    val mods: List<ModInfo> = emptyList(),
    /** Where the mods live there and whether the kit is there (null until the first listing). */
    val modsHome: ModListing? = null,
    /** This core's permanent id (from hello), to tell when two saved servers reach the same one. */
    val coreId: String? = null,
    /** Computers this core reaches itself, name → core id: their terminals show up as `name/t7`. */
    val remotes: Map<String, String> = emptyMap(),
) {
    val id get() = server.id
    val label get() = server.label
    fun key(t: Terminal) = termKey(id, t.address)
    fun key(address: String) = termKey(id, address)
}

/** A terminal across computers: addresses (t1, t2…) are only unique within one core. */
fun termKey(server: String, address: String) = "$server/$address"
fun keyServer(key: String) = key.substringBefore('/', "")
fun keyAddress(key: String) = key.substringAfter('/')

/**
 * The link to one computer: connects, follows its terminals, and tries again with a growing wait.
 * After [GIVE_UP_AFTER] failures in a row it stops ([LinkState.Offline]) until something asks
 * again: the app coming back to the front, or a tap on "try again".
 */
class ServerLink(
    server: HostConfig,
    private val settings: Settings,
    private val scope: CoroutineScope,
    private val onStatus: (Machine, FleetState.Change.StatusChanged) -> Unit,
) {
    private val _state = MutableStateFlow(Machine(server))
    val state: StateFlow<Machine> = _state.asStateFlow()
    val id = server.id
    private val config get() = _state.value.server

    private var loop: Job? = null
    private var generation = 0
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var home: String? = null

    val isRunning get() = loop?.isActive == true

    /** A new name, address or pinned key; a new address also drops what was on screen. */
    fun update(server: HostConfig) {
        val old = config
        _state.update { it.copy(server = server) }
        if (old.host != server.host || old.port != server.port || old.user != server.user || old.command != server.command) {
            stop()
            _state.update { it.copy(fleet = FleetUi(), mods = emptyList(), modsHome = null) }
            home = null
        }
    }

    fun start() {
        if (isRunning || !config.isComplete) return
        _state.update { it.copy(link = LinkState.Connecting(1)) }
        loop = scope.launch(Dispatchers.IO) { runLoop() }
    }

    fun stop() {
        loop?.cancel()
        loop = null
        _state.update { it.copy(connection = null, link = LinkState.Idle) }
    }

    /** Skip the wait (network back, "try again"), or start over after giving up. */
    fun retryNow() {
        if (!isRunning) start() else wake.trySend(Unit)
    }

    /** Closes the live connection (its socket rode on a network that's gone) and connects again at once. */
    fun reconnect() {
        if (!isRunning) return start()
        val conn = _state.value.connection ?: return retryNow()
        reconnecting = true
        scope.launch(Dispatchers.IO) { conn.ssh.close() }
    }

    @Volatile private var reconnecting = false

    /**
     * The app is off screen: the link checks on itself less often (see [SshLink.keepAliveMs]) and
     * leaves title changes out of its events (see `swapEvents` in [session]).
     */
    @Volatile var background = false
        set(value) {
            if (field == value) return
            field = value
            _state.value.connection?.ssh?.keepAliveMs = keepAlive()
            eventsMode.trySend(Unit)
        }
    private val eventsMode = Channel<Unit>(Channel.CONFLATED)
    /** This computer's shell couldn't run the title filter: the events stay whole. */
    @Volatile private var titleFilterBroken = false
    private fun keepAlive() = if (background) SshLink.KEEPALIVE_BACK else SshLink.KEEPALIVE_FRONT

    /** The connection and address the push watcher was last set up for there. */
    @Volatile private var pushedFor: String? = null

    fun refreshMods() {
        val conn = _state.value.connection ?: return
        val ssh = conn.ssh
        // Notifications with the app closed: the computer's watcher gets this phone's push address.
        val ctx = app.rebanho.RebanhoApp.instance
        val token = app.rebanho.service.Push.token(ctx)
        val url = app.rebanho.service.Push.endpoint
        if (token != null && url != null && pushedFor != "${conn.generation}|$url") {
            pushedFor = "${conn.generation}|$url"
            scope.launch(Dispatchers.IO) { app.rebanho.service.Push.install(ssh, id, token, url) }
        }
        scope.launch(Dispatchers.IO) {
            // Machines added there since: their terminals are relayed (`name/t7`).
            runCatching { conn.api.machines().associate { it.name to it.id } }
                .onSuccess { r -> _state.update { if (it.remotes == r) it else it.copy(remotes = r) } }
        }
        scope.launch(Dispatchers.IO) {
            runCatching {
                var listing = app.rebanho.mods.ModHost.list(ssh)
                // A computer set up by an older app gets the newer guide (the mods themselves stay as they are).
                val kit = listing.kit
                if (kit != null && kit < app.rebanho.mods.ModKit.VERSION) {
                    app.rebanho.mods.ModKit.install(ssh, app.rebanho.RebanhoApp.instance, listing.dir, withExample = false)
                    listing = listing.copy(kit = app.rebanho.mods.ModKit.VERSION)
                }
                listing
            }
                .onSuccess { l -> _state.update { it.copy(modsHome = l, mods = l.mods) } }
                .onFailure { Log.w(TAG, "mods", it) }
        }
    }

    // ---- New spaces and tabs ----

    /**
     * Makes a space with one tab. With the Herdr window showing this core, the window makes it
     * (named, in its sidebar, without moving the person there); otherwise a terminal labelled
     * into a new space. Returns the new terminal's address when it shows up.
     */
    suspend fun newSpace(name: String, folder: String, command: String): String? = withContext(Dispatchers.IO) {
        val api = requireApi()
        val dir = expand(api, folder)
        val before = _state.value.fleet.terminals.mapTo(HashSet()) { it.address }
        if (config.windowShowsCore) {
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
        val before = _state.value.fleet.terminals.mapTo(HashSet()) { it.address }
        if (config.windowShowsCore) {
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

    private fun requireApi(): HcApi = _state.value.connection?.api ?: throw java.io.IOException(L10n.str(R.string.core_not_connected))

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
        _state.first { m -> m.fleet.terminals.any { it.address !in before } }.fleet.terminals.first { it.address !in before }.address
    }

    private suspend fun expand(api: HcApi, folder: String): String? {
        val f = folder.trim()
        if (f.isEmpty()) return null
        if (f != "~" && !f.startsWith("~/")) return f
        val h = home ?: api.exec(listOf("sh", "-c", "printf %s \"\$HOME\"")).stdout.trim().also { home = it }
        return h + f.removePrefix("~")
    }

    // ---- The link ----

    private fun setLink(link: LinkState) = _state.update { it.copy(link = link) }

    private suspend fun runLoop() {
        var failures = 0
        while (true) {
            setLink(LinkState.Connecting(failures + 1))
            val config = config
            val ssh = SshLink(config.target(), settings.identity, config.pinnedHostKey)
            try {
                ssh.keepAliveMs = keepAlive()
                ssh.connect()
                failures = 0
                session(ssh)
            } catch (e: CancellationException) {
                ssh.close()
                throw e
            } catch (e: UnknownHostKeyException) {
                ssh.close()
                setLink(LinkState.NeedsHostKey(e.seen))
                return
            } catch (e: HostKeyMismatchException) {
                ssh.close()
                setLink(LinkState.HostKeyChanged(e.seen, config.pinnedFingerprint))
                return
            } catch (e: Throwable) {
                Log.w(TAG, "link ${config.label} failed", e)
                ssh.close()
                _state.update { it.copy(connection = null) }
                // A reconnect asked for (new network) isn't a failure: straight back in.
                if (reconnecting) {
                    reconnecting = false
                    while (wake.tryReceive().isSuccess) {}
                    continue
                }
                failures++
                if (failures >= GIVE_UP_AFTER) {
                    // Rest until asked again: the app coming back to the front, or "try again".
                    setLink(LinkState.Offline(describe(e)))
                    return
                }
                val wait = BACKOFF.getOrElse(failures - 1) { BACKOFF.last() }
                setLink(LinkState.Failed(describe(e), wait))
                withTimeoutOrNull(wait * 1000L) { wake.receive() }
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun session(ssh: SshLink) {
        var events = ssh.openHc("events")
        var eventsFiltered = false
        val main = ssh.openHc("main")
        // Notifications from every events channel this session opens; the reducer drops old ones by seq.
        val inbox = Channel<Notification>(Channel.UNLIMITED)
        var pump: Job? = null

        /** Starts listening on [conn] (before subscribing, so nothing is lost) and subscribes. */
        suspend fun listen(conn: app.rebanho.protocol.HcConnection): Pair<Job, app.rebanho.protocol.SubscribeResult> {
            val subscribed = kotlinx.coroutines.CompletableDeferred<Unit>()
            val job = scope.launch(Dispatchers.IO) {
                conn.notifications.onSubscription { subscribed.complete(Unit) }.collect { inbox.send(it) }
            }
            subscribed.await()
            return try {
                job to HcApi(conn).subscribe()
            } catch (e: Throwable) {
                job.cancel()
                throw e
            }
        }

        try {
            events.connect(framed = false)
            val hello = main.connect(framed = true)
            val api = HcApi(main)
            val fleet = FleetState()
            var layout: HerdrAppDoc? = null

            val (firstPump, snap) = listen(events)
            pump = firstPump
            fleet.reset(snap.seq, snap.terminals)
            layout = runCatching { api.herdrAppLayout() }.getOrNull()
            publish(fleet, layout)

            val remotes = runCatching { api.machines().associate { it.name to it.id } }.getOrNull()
            generation++
            _state.update {
                it.copy(
                    connection = Connection(generation, api, hello.core.name, ssh),
                    link = LinkState.Connected(hello.core.name),
                    coreId = hello.core.id.ifBlank { null },
                    remotes = remotes ?: it.remotes,
                )
            }
            refreshMods()
            if (background) eventsMode.trySend(Unit)

            /**
             * In the background, the events come through a filter on the computer that leaves out
             * title changes: an agent at work animates its title several times a second, and each
             * one would wake the phone's radio. Back on screen, the full stream again, and its
             * snapshot brings the titles up to date. A computer where the filter doesn't work
             * keeps the full stream.
             */
            suspend fun swapEvents() {
                val want = background && !titleFilterBroken
                if (want == eventsFiltered) return
                val next = ssh.openHc("events", suffix = if (want) TITLE_FILTER else "")
                val (nextPump, s) = try {
                    next.connect(framed = false)
                    listen(next)
                } catch (e: CancellationException) {
                    next.close()
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "events ${if (want) "filtered" else "full"} failed", e)
                    next.close()
                    if (want) titleFilterBroken = true
                    return
                }
                val before = fleet.terminals.associateBy { it.address }
                fleet.reset(s.seq, s.terminals)
                pump?.cancel()
                events.close()
                events = next
                eventsFiltered = want
                pump = nextPump
                publish(fleet, layout)
                // A state that changed while the channels changed hands still notifies.
                for (t in s.terminals) {
                    val old = before[t.address] ?: continue
                    if (old.statusWord != t.statusWord) onStatus(_state.value, FleetState.Change.StatusChanged(t, old.statusWord, t.statusWord))
                }
            }

            var layoutJob: Job? = null
            // Small changes (a title the agent animates, a size) go out at most every PUBLISH_MS:
            // each one rebuilds the dashboard, the widget and the notifications. A state change
            // (blocked, done) still goes out at once.
            var dirtySince = 0L
            try {
                while (true) {
                    val current = events
                    val next = select<Notification?> {
                        inbox.onReceive { it }
                        eventsMode.onReceive { SWAP }
                        current.closed.onAwait {
                            // The filter gave out on its own (the main line is fine): full stream from now on.
                            if (eventsFiltered && !main.closed.isCompleted) titleFilterBroken = true
                            null
                        }
                        main.closed.onAwait { null }
                        if (dirtySince > 0) onTimeout((PUBLISH_MS - (System.currentTimeMillis() - dirtySince)).coerceAtLeast(0)) { FLUSH }
                    } ?: break
                    if (next === SWAP) {
                        swapEvents()
                        continue
                    }
                    if (next === FLUSH) {
                        dirtySince = 0
                        publish(fleet, layout)
                        continue
                    }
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
                            dirtySince = 0
                            publish(fleet, layout)
                            onStatus(_state.value, change)
                        }
                        FleetState.Change.None -> {}
                        FleetState.Change.Snapshot -> {
                            dirtySince = 0
                            publish(fleet, layout)
                        }
                        else -> if (dirtySince == 0L) dirtySince = System.currentTimeMillis()
                    }
                }
            } finally {
                pump?.cancel()
                layoutJob?.cancel()
                _state.update { it.copy(connection = null) }
            }
            throw java.io.IOException(L10n.str(R.string.core_hc_connection_dropped))
        } finally {
            pump?.cancel()
            events.close()
            main.close()
            ssh.close()
        }
    }

    private fun publish(fleet: FleetState, layout: HerdrAppDoc?) {
        val terminals = fleet.terminals
        val ui = FleetUi(FleetLayout.group(terminals, layout, L10n.str(R.string.core_other_space)), terminals.filter { it.isLive })
        _state.update { it.copy(fleet = ui) }
    }

    /** After a language change: renames the "Other" group already on screen. */
    fun relabel() {
        val name = L10n.str(R.string.core_other_space)
        val other = FleetLayout.OTHER_ID
        _state.update { m ->
            val f = m.fleet
            m.copy(fleet = f.copy(spaces = f.spaces.map { s ->
                if (s.id != other) s else s.copy(name = name, tabs = s.tabs.map { t -> if (t.id == other) t.copy(name = name) else t })
            }))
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

        /** How long small fleet changes wait to go out together. */
        private const val PUBLISH_MS = 250L
        /** Marks "the app went to or came from the background" in the session's select. */
        private val SWAP = Notification("rebanho.swap", kotlinx.serialization.json.JsonObject(emptyMap()))
        /**
         * Appended to the `hc connect` command for the background events: drops the title
         * events (JSON escapes quotes inside strings, so this only matches the event type).
         */
        private const val TITLE_FILTER = " | grep --line-buffered -v '\"type\":\"title\"'"
        /** Marks "time to publish" in the session's select. */
        private val FLUSH = Notification("rebanho.flush", kotlinx.serialization.json.JsonObject(emptyMap()))

        /** About two minutes of trying (1+2+4+8+15+30+30 s between eight attempts). */
        const val GIVE_UP_AFTER = 8
    }
}
